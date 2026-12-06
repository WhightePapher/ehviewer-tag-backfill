package com.whightepapher.ehlocal.data

import android.app.Application
import android.content.Intent
import android.net.Uri
import com.whightepapher.ehlocal.core.BatchExportSummary
import com.whightepapher.ehlocal.core.BatchRunner
import com.whightepapher.ehlocal.core.BatchSpace
import com.whightepapher.ehlocal.core.CbzCancelledException
import com.whightepapher.ehlocal.core.ExportException
import com.whightepapher.ehlocal.core.ExportFormat
import com.whightepapher.ehlocal.core.ExportPassword
import com.whightepapher.ehlocal.core.FetchGate
import com.whightepapher.ehlocal.core.FetchTarget
import com.whightepapher.ehlocal.core.GdataBatcher
import com.whightepapher.ehlocal.core.HttpUrlConnectionTransport
import com.whightepapher.ehlocal.core.ImportSummary
import com.whightepapher.ehlocal.core.LibraryItem
import com.whightepapher.ehlocal.core.MetaResult
import com.whightepapher.ehlocal.core.ProxyGuard
import com.whightepapher.ehlocal.core.SxjImporter
import com.whightepapher.ehlocal.core.TagFetchRunner
import com.whightepapher.ehlocal.core.TagRunOutcome
import com.whightepapher.ehlocal.core.TagStore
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
        /** 连接类失败（待重试），不算进 [failed]。 */
        val retry: Int = 0,
    ) : FetchState

    data class Done(
        val ok: Int,
        val failed: Int,
        val attempted: Int,
        val aborted: Boolean,
        val message: String?,
        val remaining: Int,
        val cooldownUntil: Long?,
        /** 本轮落成「待重试」的条数（tag_state=4）。 */
        val retry: Int = 0,
    ) : FetchState

    /** 冷却期内点「更新标签 / 重试失败」：一个请求都不发。 */
    data class Cooldown(val remainingMinutes: Int, val until: Long) : FetchState

    /** 代理预检没过：一个请求都没发，一行都没写。 */
    data class ProxyBlocked(val message: String) : FetchState

    data class Failed(val message: String) : FetchState
}

sealed interface ImportState {
    data object Idle : ImportState
    data object Running : ImportState

    data class Done(
        val summary: ImportSummary,
        val fileName: String,
        /** 数据源里一共有多少条 gid（含库里没有的）。 */
        val sourceRows: Int,
    ) : ImportState

    data class Failed(val message: String) : ImportState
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

    private val _importState = MutableStateFlow<ImportState>(ImportState.Idle)
    val importState: StateFlow<ImportState> = _importState.asStateFlow()

    private val _exportState = MutableStateFlow<ExportState>(ExportState.Idle)
    val exportState: StateFlow<ExportState> = _exportState.asStateFlow()

    private val _batchState = MutableStateFlow<BatchExportState>(BatchExportState.Idle)
    val batchState: StateFlow<BatchExportState> = _batchState.asStateFlow()

    /** 导出取消标志：和抓取一样用普通 volatile，不 cancel Job（写盘循环不挂起）。 */
    @Volatile
    private var exportCancel = false

    /** 批量导出的取消标志（同样不 cancel Job：串行循环自己检查）。 */
    @Volatile
    private var batchCancel = false

    /** 空间不够时暂存待导出的书 + 格式，等用户点「仍要继续」。 */
    private var pendingBatch: PendingBatch? = null

    /** 待确认的一批：书 + 用户在选择模式里挑的格式 + 当时输入的四位数字密码（null = 不加密）。 */
    private data class PendingBatch(
        val items: List<LibraryItem>,
        val format: ExportFormat,
        val password: String?,
    )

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
     * 温和抓取：只取 `tag_state IN (0, 4)` 且 token 非空的 gid（4 = 连接类失败，下次自动带上），
     * 单次最多 200 本；每批落库，中断后再点就是断点续传。
     *
     * 开跑前先做一次 1.5s 的代理 TCP 预检：连不上就整批不跑、一行不写
     * （以前会把 1718 本逐本写成「连接被拒」，看着像扫不上）。冷却期内直接返回提示，不发请求。
     */
    suspend fun updateTags(includeFailed: Boolean = false) {
        if (_fetchState.value is FetchState.Running) return
        cooldownRemainingMinutes()?.let { minutes ->
            _fetchState.value = FetchState.Cooldown(minutes, _cooldownUntil.value)
            return
        }
        fetchAbort = false
        try {
            // 预检在置 Running 之前：失败时按钮还是可点的，也不会写任何 tag_state。
            val gate = withContext(io) { ProxyGuard.check(settings.proxy) }
            if (gate is FetchGate.Blocked) {
                _fetchState.value = FetchState.ProxyBlocked(gate.reason)
                return
            }
            _fetchState.value = FetchState.Running(0, 0, 0, 0, null)
            withContext(io) {
                val store = object : TagStore {
                    override fun resetFailed() = db.resetFailed()

                    override fun pendingTargets(includeFailed: Boolean): List<FetchTarget> =
                        db.pendingTargets(includeFailed)

                    override fun applyResults(results: Map<Long, MetaResult>) = db.applyResults(results)
                }
                val batcher = GdataBatcher(
                    transport = HttpUrlConnectionTransport(settings.proxy),
                )
                val outcome = TagFetchRunner.run(
                    gate = gate,
                    store = store,
                    batcher = batcher,
                    includeFailed = includeFailed,
                    onProgress = { progress ->
                        _fetchState.value = FetchState.Running(
                            done = progress.done,
                            total = progress.total,
                            ok = progress.ok,
                            failed = progress.failed,
                            message = progress.message,
                            retry = progress.retry,
                        )
                    },
                    shouldContinue = { !fetchAbort },
                )
                when (outcome) {
                    is TagRunOutcome.Blocked ->
                        _fetchState.value = FetchState.ProxyBlocked(outcome.reason)

                    TagRunOutcome.NothingToDo ->
                        _fetchState.value = FetchState.Done(0, 0, 0, false, null, 0, null)

                    is TagRunOutcome.Done -> {
                        val run = outcome.run
                        run.cooldownUntil?.let(::setCooldown)
                        _fetchState.value = FetchState.Done(
                            ok = run.ok,
                            failed = run.failed,
                            attempted = run.attempted,
                            aborted = run.aborted,
                            message = run.abortMessage,
                            remaining = run.remaining,
                            cooldownUntil = run.cooldownUntil,
                            retry = run.retry,
                        )
                    }
                }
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

    /**
     * 从绿e（SXJ）的 `eh.db` 或导出 JSON 离线导入标签 / 分类。
     *
     * 全程零网络：读文件 → 按 gid 和本地库对齐 → 落库，没有一处 HTTP 调用。
     * 已经抓全（`tag_state=1`）的行不会被降级；导入的行记 `tag_state=3`，gdata 不会再请求它们。
     * 重复导入写的是同一批值，数字不变、标签不堆。
     */
    suspend fun importTags(uri: Uri, displayName: String? = null) {
        if (_importState.value is ImportState.Running) return
        _importState.value = ImportState.Running
        val name = displayName?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "所选文件"
        try {
            withContext(io) {
                val source = SxjImportSource.read(app, uri, name)
                if (source.isEmpty()) throw IllegalArgumentException("文件里没有可导入的 gid")
                val plan = SxjImporter.plan(source, db.localSnapshots())
                db.applyImport(plan.updates)
                _importState.value = ImportState.Done(plan.summary, name, source.size)
            }
            reload()
        } catch (e: CancellationException) {
            _importState.value = ImportState.Idle
            throw e
        } catch (e: Exception) {
            _importState.value = ImportState.Failed(readableImportError(e))
        }
    }

    fun clearImportState() {
        if (_importState.value !is ImportState.Running) _importState.value = ImportState.Idle
    }

    /**
     * 一键导出：把这本书的图片流式打包（CBZ = 图片 + ComicInfo.xml；ZIP = 只有图片，
     * 条目重排 00000001 起，给 EH 导入用），写到导出目录（SAF 选过就写那里，否则
     * `/sdcard/Download/EHLocal`）。只读源目录，只写目标目录；取消/失败会删掉半成品。
     */
    suspend fun export(
        item: LibraryItem,
        format: ExportFormat = ExportFormat.DEFAULT,
        password: String? = null,
    ) {
        if (_exportState.value is ExportState.Running) return
        val batch = _batchState.value
        if (batch is BatchExportState.Running || batch is BatchExportState.Checking) return
        exportCancel = false
        _exportState.value = ExportState.Running(item.displayTitle, ExportState.Phase.Prepare, 0, 0)
        try {
            val outcome = withContext(io) {
                CbzExporter(app, settings).export(
                    item = item,
                    format = format,
                    password = password,
                    onState = { state ->
                        if (state is ExportState.Running) _exportState.value = state
                    },
                    isCancelled = { exportCancel },
                )
            }
            _exportState.value = ExportState.Done(
                path = outcome.path,
                sizeBytes = outcome.sizeBytes,
                pages = outcome.pages,
                overwritten = outcome.overwritten,
                encrypted = outcome.encrypted,
            )
        } catch (e: CbzCancelledException) {
            _exportState.value = ExportState.Cancelled(deletedPartial = true)
        } catch (e: ExportException) {
            _exportState.value = ExportState.Failed(e.message ?: "导出失败")
        } catch (e: CancellationException) {
            _exportState.value = ExportState.Cancelled(deletedPartial = true)
            throw e
        } catch (e: Exception) {
            _exportState.value = ExportState.Failed("${e.javaClass.simpleName}：${e.message ?: "未知错误"}")
        }
    }

    fun cancelExport() {
        if (_exportState.value is ExportState.Running) exportCancel = true
    }

    fun clearExportState() {
        if (_exportState.value !is ExportState.Running) _exportState.value = ExportState.Idle
    }

    // ------------------------------------------------------------ 多选批量导出

    /**
     * 多选批量导出：**串行**（一本导完再导下一本），写到和单本导出同一个目标目录。
     *
     * [format] 是用户在选择模式顶部两段开关里挑的格式，走的是和单本导出完全同一条 writer 路径
     * （[ExportRecipe] 决定条目名与是否写 ComicInfo.xml）。
     *
     * [password] 是当时输入的四位数字（null = 不加密）：**所有书共用同一个密码**，
     * 不做每本询问、也不做每本随机；它只在内存里跟着这一轮跑，不落盘。
     *
     * 开跑前先估一下总大小：不够就停在 [BatchExportState.SpaceWarning] 等用户确认，
     * 确认走 [confirmBatchSpace]。单本失败记录原因继续下一本；取消只中断当前这本。
     */
    suspend fun exportBatch(
        items: List<LibraryItem>,
        format: ExportFormat = ExportFormat.DEFAULT,
        password: String? = null,
    ) {
        if (items.isEmpty()) return
        when (_batchState.value) {
            is BatchExportState.Checking, is BatchExportState.Running -> return
            else -> Unit
        }
        if (_exportState.value is ExportState.Running) return
        batchCancel = false
        val safePassword = ExportPassword.parse(password)
        val exporter = CbzExporter(app, settings)
        _batchState.value = BatchExportState.Checking(items.size)
        val (needed, available) = withContext(io) {
            exporter.estimateBytes(items) to exporter.availableBytes()
        }
        if (BatchSpace.needsConfirm(needed, available)) {
            pendingBatch = PendingBatch(items, format, safePassword)
            _batchState.value = BatchExportState.SpaceWarning(needed, available, items.size)
            return
        }
        runBatch(items, format, safePassword, exporter)
    }

    /** 用户看过「预计需要 X，可用 Y」后仍然要继续（格式 / 密码沿用确认前挑的那一套）。 */
    suspend fun confirmBatchSpace() {
        val pending = pendingBatch ?: return
        pendingBatch = null
        runBatch(pending.items, pending.format, pending.password, CbzExporter(app, settings))
    }

    /** 空间提示里点「不要了」。 */
    fun dismissBatchSpace() {
        pendingBatch = null
        if (_batchState.value is BatchExportState.SpaceWarning) _batchState.value = BatchExportState.Idle
    }

    private suspend fun runBatch(
        items: List<LibraryItem>,
        format: ExportFormat,
        password: String?,
        exporter: CbzExporter,
    ) = withContext(io) {
        val summary = try {
            // 串行 / 单本失败继续 / 取消只停当前这本：调度规则全在 BatchRunner（有单测）
            BatchRunner.run(
                items = items,
                gid = { it.gid },
                title = { it.displayTitle },
                exportOne = { item, onProgress ->
                    exporter.export(
                        item = item,
                        format = format,
                        password = password,
                        onState = { state ->
                            if (state is ExportState.Running) {
                                onProgress(
                                    state.done,
                                    state.total,
                                    state.phase == ExportState.Phase.Prepare,
                                )
                            }
                        },
                        isCancelled = { batchCancel },
                    )
                },
                isCancelled = { batchCancel },
                onProgress = { progress ->
                    _batchState.value = BatchExportState.Running(
                        index = progress.index,
                        total = progress.total,
                        title = progress.title,
                        phase = if (progress.preparing) ExportState.Phase.Prepare else ExportState.Phase.Write,
                        done = progress.done,
                        pages = progress.pages,
                        succeeded = progress.succeeded,
                        failed = progress.failed,
                    )
                },
                format = format,
                encrypted = password != null,
            )
        } catch (e: CancellationException) {
            _batchState.value = BatchExportState.Cancelled(
                BatchExportSummary(
                    items.size,
                    0,
                    emptyList(),
                    cancelled = true,
                    format = format,
                    encrypted = password != null,
                ),
            )
            throw e
        }
        _batchState.value =
            if (summary.cancelled) BatchExportState.Cancelled(summary) else BatchExportState.Done(summary)
    }

    /** 批量导出中点取消：当前这本中断（删 tmp），已完成的保留。 */
    fun cancelBatch() {
        when (_batchState.value) {
            is BatchExportState.Running, is BatchExportState.Checking -> batchCancel = true
            is BatchExportState.SpaceWarning -> dismissBatchSpace()
            else -> Unit
        }
    }

    fun clearBatchState() {
        when (_batchState.value) {
            is BatchExportState.Running, is BatchExportState.Checking -> Unit
            else -> _batchState.value = BatchExportState.Idle
        }
    }

    /** 记住 SAF 选的导出目录（写权限）：导出时不再弹选择框。 */
    fun useExportSaf(uri: Uri) {
        try {
            app.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (_: Exception) {
            // 某些文件管理器不给持久授权，本次会话仍可用
        }
        settings.exportTreeUri = uri.toString()
    }

    fun clearExportSaf() {
        settings.exportTreeUri = null
    }

    private fun readableImportError(e: Exception): String = when (e) {
        is IllegalArgumentException -> e.message ?: "文件内容不对"
        is java.io.IOException -> "读取失败：${e.message ?: e.javaClass.simpleName}"
        else -> "${e.javaClass.simpleName}：${e.message ?: "未知错误"}"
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
