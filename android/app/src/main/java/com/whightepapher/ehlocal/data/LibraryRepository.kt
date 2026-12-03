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

sealed interface ScanState {
    data object Idle : ScanState
    data class Running(val done: Int, val total: Int) : ScanState
    data class Done(
        val scanned: Int,
        val skipped: Int,
        val elapsedMs: Long,
        val root: String,
        val incremental: Boolean,
    ) : ScanState

    data class Failed(val message: String) : ScanState
}

sealed interface FetchState {
    data object Idle : FetchState
    data class Running(
        val done: Int,
        val total: Int,
        val ok: Int,
        val failed: Int,
        val message: String?,
    ) : FetchState

    data class Done(val ok: Int, val failed: Int, val total: Int, val aborted: Boolean) : FetchState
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

    @Volatile
    private var fetchAbort = false

    suspend fun reload() = withContext(io) {
        _items.value = db.loadItems()
        _stats.value = db.stats()
    }

    /**
     * 扫描下载目录。[incremental] = true 时只解析数据库里没有的新目录，
     * 但仍然会核对一遍目录清单、清掉已删除的条目。
     */
    suspend fun scan(incremental: Boolean) {
        if (_scanState.value is ScanState.Running) return
        scanLock.withLock {
            _scanState.value = ScanState.Running(0, 0)
            try {
                val outcome = withContext(io) {
                    val known = if (incremental) db.dirnames() else emptySet()
                    val result = LibraryScanner(app).scan(settings, known) { done, total ->
                        _scanState.value = ScanState.Running(done, total)
                    }
                    db.writeScan(result.records, result.presentDirnames)
                    result
                }
                reload()
                _scanState.value = ScanState.Done(
                    scanned = outcome.records.size,
                    skipped = outcome.skipped,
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

    /** 分批拉 gdata；每批落库，所以中断后再点一次就是断点续跑。 */
    suspend fun updateTags(includeFailed: Boolean = false) {
        if (_fetchState.value is FetchState.Running) return
        fetchAbort = false
        _fetchState.value = FetchState.Running(0, 0, 0, 0, null)
        try {
            withContext(io) {
                if (includeFailed) db.resetFailed()
                val plan = db.pendingTargets(includeFailed = false)
                if (plan.isEmpty()) {
                    _fetchState.value = FetchState.Done(0, 0, 0, false)
                    return@withContext
                }
                val batcher = GdataBatcher(
                    transport = HttpUrlConnectionTransport(settings.proxy),
                )
                var ok = 0
                var failed = 0
                batcher.run(
                    targets = plan,
                    onProgress = { progress ->
                        ok = progress.ok
                        failed = progress.failed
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
                _fetchState.value = FetchState.Done(
                    ok = ok,
                    failed = failed,
                    total = plan.size,
                    aborted = fetchAbort,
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
