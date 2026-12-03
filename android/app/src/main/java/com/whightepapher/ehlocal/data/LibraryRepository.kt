package com.whightepapher.ehlocal.data

import android.app.Application
import android.content.Intent
import android.net.Uri
import com.whightepapher.ehlocal.core.GdataBatcher
import com.whightepapher.ehlocal.core.HttpUrlConnectionTransport
import com.whightepapher.ehlocal.core.LibraryItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.ceil

sealed interface ScanState {
    data object Idle : ScanState
    data class Running(val done: Int, val total: Int) : ScanState
    data class Done(
        /** 本次真正解析的目录数（增量时只是新增/变化的那些）。 */
        val scanned: Int,
        val skipped: Int,
        val unchanged: Int,
        val totalDirs: Int,
        val elapsedMs: Long,
        val root: String,
        val incremental: Boolean,
    ) : ScanState

    data class Failed(val message: String) : ScanState
}

sealed interface FetchState {
    data object Idle : FetchState
    data class Running(
        /** 本次已处理 / 本次计划（≤200），不是整库数。 */
        val done: Int,
        val total: Int,
        val ok: Int,
        val failed: Int,
        val message: String?,
    ) : FetchState

    data class Done(
        val ok: Int,
        val failed: Int,
        val attempted: Int,
        val aborted: Boolean,
        val message: String?,
        val remaining: Int,
        val cooldownUntil: Long?,
    ) : FetchState

    /** 冷却期内点「更新标签 / 重试失败」：一个请求都不发。 */
    data class Cooldown(val remainingMinutes: Int, val until: Long) : FetchState

    data class Failed(val message: String) : FetchState
}

/**
 * 组合层：数据库 + 扫描 + 标签更新 + 缩略图。
 * 所有磁盘操作都在 Dispatchers.IO，UI 只读 StateFlow。
 */
class LibraryRepository(private val app: Application) {

    val settings = AppSettings(app)
    val covers = CoverStore(app)

    private val db = LibraryDb(app)
    private val io = Dispatchers.IO
    private val scanLock = Mutex()

    private val _items = MutableStateFlow<List<LibraryItem>>(emptyList())
    val items: StateFlow<List<LibraryItem>> = _items.asStateFlow()

    private val _stats = MutableStateFlow(LibraryStats())
    val stats: StateFlow<LibraryStats> = _stats.asStateFlow()

    private val _scanState = MutableStateFlow<ScanState>(ScanState.Idle)
    val scanState: StateFlow<ScanState> = _scanState.asStateFlow()

    private val _fetchState = MutableStateFlow<FetchState>(FetchState.Idle)
    val fetchState: StateFlow<FetchState> = _fetchState.asStateFlow()

    private val _cooldownUntil = MutableStateFlow(settings.cooldownUntil)
    val cooldownUntil: StateFlow<Long> = _cooldownUntil.asStateFlow()

    @Volatile
    private var fetchAbort = false

    suspend fun reload() = withContext(io) {
        _items.value = db.loadItems()
        _stats.value = db.stats()
    }

    /**
     * 扫描下载目录。[incremental] = true 时只解析「数据库里没有的目录」和
     * 「mtime 变了的目录」，没变的直接复用数据库缓存（冷启动靠这个秒开）。
     * 无论哪种模式都会核对一遍目录清单、清掉已删除的条目。
     */
    suspend fun scan(incremental: Boolean) {
        if (_scanState.value is ScanState.Running) return
        scanLock.withLock {
            _scanState.value = ScanState.Running(0, 0)
            try {
                val outcome = withContext(io) {
                    val known = if (incremental) db.scanSnapshots() else emptyMap()
                    val result = LibraryScanner(app).scan(settings, known) { done, total ->
                        // 只对真正需要解析的目录报进度：没变化时不会出现「扫描 1376/1713」
                        if (total > 0) _scanState.value = ScanState.Running(done, total)
                    }
                    db.writeScan(result.records, result.presentDirnames)
                    db.stampMtimes(result.stampedMtimes)
                    result
                }
                reload()
                _scanState.value = ScanState.Done(
                    scanned = outcome.records.size,
                    skipped = outcome.skipped,
                    unchanged = outcome.unchanged,
                    totalDirs = outcome.presentDirnames.size,
                    elapsedMs = outcome.elapsedMs,
                    root = outcome.root,
                    incremental = incremental,
                )
            } catch (e: CancellationException) {
                _scanState.value = ScanState.Idle
                throw e
            } catch (e: Exception) {
                _scanState.value = ScanState.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /**
     * 温和抓取：只取 tag_state=0 且 token 非空的 gid，单次最多 200 本；
     * 每批落库，中断后再点就是断点续传。冷却期内直接返回提示，不发请求。
     */
    suspend fun updateTags(includeFailed: Boolean = false) {
        if (_fetchState.value is FetchState.Running) return
        cooldownRemainingMinutes()?.let { minutes ->
            _fetchState.value = FetchState.Cooldown(minutes, _cooldownUntil.value)
            return
        }
        fetchAbort = false
        _fetchState.value = FetchState.Running(0, 0, 0, 0, null)
        try {
            withContext(io) {
                if (includeFailed) db.resetFailed()
                val plan = db.pendingTargets(includeFailed = false)
                if (plan.isEmpty()) {
                    _fetchState.value = FetchState.Done(0, 0, 0, false, null, 0, null)
                    return@withContext
                }
                val batcher = GdataBatcher(
                    transport = HttpUrlConnectionTransport(settings.proxy),
                )
                val run = batcher.run(
                    targets = plan,
                    onProgress = { progress ->
                        _fetchState.value = FetchState.Running(
                            done = progress.done,
                            total = progress.total,
                            ok = progress.ok,
                            failed = progress.failed,
                            message = progress.message,
                        )
                    },
                    onBatch = { batch -> db.applyResults(batch) },
                    shouldContinue = { !fetchAbort },
                )
                run.cooldownUntil?.let(::setCooldown)
                _fetchState.value = FetchState.Done(
                    ok = run.ok,
                    failed = run.failed,
                    attempted = run.attempted,
                    aborted = run.aborted,
                    message = run.abortMessage,
                    remaining = run.remaining,
                    cooldownUntil = run.cooldownUntil,
                )
            }
            reload()
        } catch (e: CancellationException) {
            _fetchState.value = FetchState.Idle
            throw e
        } catch (e: Exception) {
            _fetchState.value = FetchState.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    fun cancelFetch() {
        fetchAbort = true
    }

    /** 冷却还剩几分钟（向上取整）；不在冷却期返回 null。 */
    fun cooldownRemainingMinutes(now: Long = System.currentTimeMillis()): Int? {
        val until = settings.cooldownUntil
        if (until <= now) return null
        _cooldownUntil.value = until
        return ceil((until - now) / 60_000.0).toInt().coerceAtLeast(1)
    }

    fun clearCooldown() {
        settings.clearCooldown()
        _cooldownUntil.value = 0L
        if (_fetchState.value is FetchState.Cooldown) _fetchState.value = FetchState.Idle
    }

    private fun setCooldown(until: Long) {
        settings.cooldownUntil = until
        _cooldownUntil.value = until
    }

    suspend fun clearThumbnails() = withContext(io) { covers.clear() }

    fun thumbnailCacheBytes(): Long = covers.cacheSizeBytes()

    /** 采用 SAF（ACTION_OPEN_DOCUMENT_TREE 返回的 tree Uri），用于拒绝「所有文件访问」时的回退。 */
    fun useSaf(uri: Uri) {
        try {
            app.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        } catch (_: Exception) {
            // 某些文件管理器不给持久授权，本次会话仍可用
        }
        settings.treeUri = uri.toString()
    }

    fun clearSaf() {
        settings.treeUri = null
    }
}
