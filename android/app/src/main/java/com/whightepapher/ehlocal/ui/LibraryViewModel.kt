package com.whightepapher.ehlocal.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.whightepapher.ehlocal.EhlocalApp
import com.whightepapher.ehlocal.core.ExportFormat
import com.whightepapher.ehlocal.core.LibraryFilter
import com.whightepapher.ehlocal.core.LibraryItem
import com.whightepapher.ehlocal.core.LibraryQuery
import com.whightepapher.ehlocal.core.LibrarySort
import com.whightepapher.ehlocal.core.QueryLexicon
import com.whightepapher.ehlocal.core.SortOrder
import com.whightepapher.ehlocal.core.TagMatchMode
import com.whightepapher.ehlocal.core.TagStat
import com.whightepapher.ehlocal.data.CoverStore
import com.whightepapher.ehlocal.data.ExportState
import com.whightepapher.ehlocal.data.LibraryStats
import com.whightepapher.ehlocal.data.ScanState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class LibraryViewModel(app: Application) : AndroidViewModel(app) {

    private val repository = (app as EhlocalApp).repository

    val items: StateFlow<List<LibraryItem>> = repository.items
    val stats: StateFlow<LibraryStats> = repository.stats
    val scanState = repository.scanState
    val fetchState = repository.fetchState
    val importState = repository.importState
    val exportState = repository.exportState
    val batchState = repository.batchState
    val cooldownUntil = repository.cooldownUntil
    val covers: CoverStore = repository.covers

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _categories = MutableStateFlow<Set<String>>(emptySet())
    val categories: StateFlow<Set<String>> = _categories.asStateFlow()

    private val _tags = MutableStateFlow<Set<String>>(emptySet())
    val tags: StateFlow<Set<String>> = _tags.asStateFlow()

    private val _matchMode = MutableStateFlow(repository.settings.tagMatchMode)
    val matchMode: StateFlow<TagMatchMode> = _matchMode.asStateFlow()

    /** 主页排序键（默认下载时间新→旧），改了立刻写 SharedPreferences。 */
    private val _sortOrder = MutableStateFlow(repository.settings.sortOrder)
    val sortOrder: StateFlow<SortOrder> = _sortOrder.asStateFlow()

    /** 筛选面板展开状态：默认折叠，改了立刻写 SharedPreferences。 */
    private val _filterPanelExpanded = MutableStateFlow(repository.settings.filterPanelExpanded)
    val filterPanelExpanded: StateFlow<Boolean> = _filterPanelExpanded.asStateFlow()

    private val _rootPath = MutableStateFlow(repository.settings.rootPath)
    val rootPath: StateFlow<String> = _rootPath.asStateFlow()

    private val _proxy = MutableStateFlow(repository.settings.proxy)
    val proxy: StateFlow<String> = _proxy.asStateFlow()

    private val _safTree = MutableStateFlow(repository.settings.treeUri)
    val safTree: StateFlow<String?> = _safTree.asStateFlow()

    private val _exportDir = MutableStateFlow(repository.settings.exportDirPath)
    val exportDir: StateFlow<String> = _exportDir.asStateFlow()

    private val _exportTree = MutableStateFlow(repository.settings.exportTreeUri)
    val exportTree: StateFlow<String?> = _exportTree.asStateFlow()

    /** 批量导出的默认格式（CBZ / ZIP），设置页可改，立刻生效。 */
    private val _exportFormat = MutableStateFlow(repository.settings.exportFormat)
    val exportFormat: StateFlow<ExportFormat> = _exportFormat.asStateFlow()

    /** 搜索框输入 150ms 后才参与过滤：敲字不会每一下都重算 1713 条。 */
    @OptIn(FlowPreview::class)
    private val debouncedQuery = _query.debounce(150).distinctUntilChanged()

    /**
     * 筛选在 Dispatchers.Default 上算（搜索串已在 [LibraryItem] 构造时拼好），
     * 结果去重后再进 UI，避免等价结果把整个网格刷一遍。
     *
     * 顺序是「先筛选（LibraryQuery）→ 再排序（LibrarySort）」：排序只重排命中集合，
     * 不会把筛选结果搞乱；同值以 dirname 兜底，顺序可复现。
     *
     * [indexed] 里带着按当前标签名建好的词表：敲关键词时不用每次重扫 1700 本的标签，
     * 切到「任一匹配」也只是换一个 all/any，列表还是同一条链路。
     */
    private val indexed: StateFlow<IndexedLibrary> = items
        .map { IndexedLibrary(it, QueryLexicon.of(it)) }
        .flowOn(Dispatchers.Default)
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            IndexedLibrary(emptyList(), QueryLexicon.EMPTY),
        )

    /** 匹配模式 + 排序键合成一个下游流：combine 的 5 参重载不够用，先合并再喂。 */
    private val viewOptions: Flow<ViewOptions> =
        combine(_matchMode, _sortOrder) { mode, sort -> ViewOptions(mode, sort) }

    val filtered: StateFlow<List<LibraryItem>> =
        combine(indexed, debouncedQuery, _categories, _tags, viewOptions) { library, query, categories, tags, options ->
            val hits = LibraryQuery.apply(
                library.items,
                LibraryFilter(query, categories, tags, options.matchMode),
                library.lexicon,
            )
            LibrarySort.apply(hits, options.sortOrder)
        }
            .flowOn(Dispatchers.Default)
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 顶部统计用：有没有在筛选（关键词 / 类型 / 标签）。只在状态变化时发，不跟着每个字符重组。 */
    val filterActive: StateFlow<Boolean> =
        combine(debouncedQuery, _categories, _tags) { query, categories, tags ->
            query.isNotBlank() || categories.isNotEmpty() || tags.isNotEmpty()
        }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val tagStats: StateFlow<Map<String, List<TagStat>>> = items
        .map { LibraryQuery.tagCounts(it) }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val categoryCounts: StateFlow<List<Pair<String, Int>>> = items
        .map { LibraryQuery.categoryCounts(it) }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch { repository.reload() }
    }

    fun setQuery(value: String) {
        _query.value = value
    }

    /**
     * 默认「全选」= 空集合（不过滤）。第一次点某个类型时只看这一类，
     * 再点其它类型就变成多选；全部取消后回到「全选」。
     */
    fun toggleCategory(category: String) {
        val current = _categories.value
        _categories.value = when {
            current.isEmpty() -> setOf(category)
            category in current -> current - category
            else -> current + category
        }
    }

    fun clearCategories() {
        _categories.value = emptySet()
    }

    fun toggleTag(key: String) {
        val current = _tags.value
        _tags.value = if (key in current) current - key else current + key
    }

    fun clearTags() {
        _tags.value = emptySet()
    }

    /** 切「全部匹配 / 任一匹配」：立即生效，同时写进 SharedPreferences（下次启动保持）。 */
    fun setMatchMode(mode: TagMatchMode) {
        if (_matchMode.value == mode) return
        _matchMode.value = mode
        repository.settings.tagMatchMode = mode
    }

    /** 切主页排序：立即重排，同时写进 SharedPreferences `sortOrder`（重启保持）。 */
    fun setSortOrder(order: SortOrder) {
        if (_sortOrder.value == order) return
        _sortOrder.value = order
        repository.settings.sortOrder = order
    }

    /** 展开 / 收起筛选面板（折叠时只留一条扁筛选栏，把屏幕让给封面网格）。 */
    fun toggleFilterPanel() {
        val next = !_filterPanelExpanded.value
        _filterPanelExpanded.value = next
        repository.settings.filterPanelExpanded = next
    }

    fun scan(incremental: Boolean) {
        viewModelScope.launch { repository.scan(incremental) }
    }

    fun updateTags(includeFailed: Boolean = false) {
        viewModelScope.launch { repository.updateTags(includeFailed) }
    }

    fun cancelFetch() {
        repository.cancelFetch()
    }

    /** 离线导入绿e（SXJ）的 eh.db / JSON：不发请求。 */
    fun importTags(uri: Uri, displayName: String? = null) {
        viewModelScope.launch { repository.importTags(uri, displayName) }
    }

    fun clearImportState() {
        repository.clearImportState()
    }

    /** 一键导出（不弹选择框：目录来自设置或默认 Download/EHLocal）。[format] 决定 CBZ / 纯图片 ZIP。 */
    fun export(
        item: LibraryItem,
        format: ExportFormat = ExportFormat.DEFAULT,
        password: String? = null,
    ) {
        if (repository.exportState.value is ExportState.Running) return
        viewModelScope.launch { repository.export(item, format, password) }
    }

    fun cancelExport() {
        repository.cancelExport()
    }

    fun clearExportState() {
        repository.clearExportState()
    }

    /**
     * 多选批量导出（串行）：点「导出」直接开跑，不弹框。
     * [format] 来自选择模式顶部的两段开关（默认沿用上次选择，存 SharedPreferences `exportFormat`）。
     * [password] 是选择模式里输入的四位数字（null = 不加密）：整批共用这一个，只活在本次会话。
     */
    fun exportBatch(
        items: List<LibraryItem>,
        format: ExportFormat = _exportFormat.value,
        password: String? = null,
    ) {
        if (items.isEmpty()) return
        viewModelScope.launch { repository.exportBatch(items, format, password) }
    }

    /** 空间不足提示里点「仍要继续」。 */
    fun confirmBatchSpace() {
        viewModelScope.launch { repository.confirmBatchSpace() }
    }

    fun dismissBatchSpace() {
        repository.dismissBatchSpace()
    }

    fun cancelBatch() {
        repository.cancelBatch()
    }

    fun clearBatchState() {
        repository.clearBatchState()
    }

    fun clearCooldown() {
        repository.clearCooldown()
    }

    /** 冷启动：先用数据库缓存秒开列表，再后台增量补扫新增/变化的目录。 */
    fun autoScan() {
        if (repository.scanState.value is ScanState.Running) return
        viewModelScope.launch { repository.scan(incremental = true) }
    }

    fun saveSettings(rootPath: String, proxy: String, exportDir: String = _exportDir.value) {
        repository.settings.rootPath = rootPath
        repository.settings.proxy = proxy
        repository.settings.exportDirPath = exportDir
        _rootPath.value = repository.settings.rootPath
        _proxy.value = repository.settings.proxy
        _exportDir.value = repository.settings.exportDirPath
    }

    fun useSaf(uri: Uri) {
        repository.useSaf(uri)
        _safTree.value = uri.toString()
    }

    fun clearSaf() {
        repository.clearSaf()
        _safTree.value = null
    }

    /** SAF 选导出目录（带写权限）：导出时优先写这里。 */
    fun useExportSaf(uri: Uri) {
        repository.useExportSaf(uri)
        _exportTree.value = uri.toString()
    }

    fun clearExportSaf() {
        repository.clearExportSaf()
        _exportTree.value = null
    }

    /** 设置页 / 选择模式顶部两段开关切导出格式：CBZ / 纯图片 ZIP，立刻写 SharedPreferences `exportFormat`。 */
    fun setExportFormat(format: ExportFormat) {
        if (_exportFormat.value == format) return
        repository.settings.exportFormat = format
        _exportFormat.value = repository.settings.exportFormat
    }

    fun clearThumbnails(onDone: (Long) -> Unit = {}) {
        viewModelScope.launch {
            repository.clearThumbnails()
            onDone(repository.thumbnailCacheBytes())
        }
    }

    fun thumbnailCacheBytes(): Long = repository.thumbnailCacheBytes()

    fun pathOf(item: LibraryItem): String =
        if (item.coverRef?.startsWith("content://") == true) item.dirname
        else "${repository.settings.rootPath.trimEnd('/')}/${item.dirname}"
}

/** 库快照 + 由它算出的关键词词表；只在 items 变化时重建一次。 */
private data class IndexedLibrary(val items: List<LibraryItem>, val lexicon: QueryLexicon)

/** 会影响「显示哪几本、按什么顺序」的两个用户选项。 */
private data class ViewOptions(val matchMode: TagMatchMode, val sortOrder: SortOrder)
