package com.whightepapher.ehlocal.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.whightepapher.ehlocal.core.ExportFormat
import com.whightepapher.ehlocal.core.ExportPassword
import com.whightepapher.ehlocal.core.FilterFingerprint
import com.whightepapher.ehlocal.core.FilterSummary
import com.whightepapher.ehlocal.core.FilterSummaryText
import com.whightepapher.ehlocal.core.LibraryItem
import com.whightepapher.ehlocal.core.SelectionGuard
import com.whightepapher.ehlocal.core.SelectionSnapshot
import com.whightepapher.ehlocal.core.SelectionState
import com.whightepapher.ehlocal.core.SortOrder
import com.whightepapher.ehlocal.core.TagMatchMode
import com.whightepapher.ehlocal.core.TagSearch
import com.whightepapher.ehlocal.core.TagStat
import com.whightepapher.ehlocal.data.BatchExportState
import com.whightepapher.ehlocal.data.CoverStore
import com.whightepapher.ehlocal.data.CbzExporter
import com.whightepapher.ehlocal.data.ExportState
import com.whightepapher.ehlocal.data.FetchState
import com.whightepapher.ehlocal.data.LibraryStats
import com.whightepapher.ehlocal.data.Opener
import com.whightepapher.ehlocal.data.ScanState
import kotlin.math.ceil

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    storageGranted: Boolean,
    onRequestPermission: () -> Unit,
    onPickSaf: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val items by viewModel.filtered.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val selectedCategories by viewModel.categories.collectAsStateWithLifecycle()
    val selectedTags by viewModel.tags.collectAsStateWithLifecycle()
    val matchMode by viewModel.matchMode.collectAsStateWithLifecycle()
    val sortOrder by viewModel.sortOrder.collectAsStateWithLifecycle()
    val filterActive by viewModel.filterActive.collectAsStateWithLifecycle()
    val tagStats by viewModel.tagStats.collectAsStateWithLifecycle()
    val categoryCounts by viewModel.categoryCounts.collectAsStateWithLifecycle()
    val scanState by viewModel.scanState.collectAsStateWithLifecycle()
    val fetchState by viewModel.fetchState.collectAsStateWithLifecycle()
    val cooldownUntil by viewModel.cooldownUntil.collectAsStateWithLifecycle()
    val exportState by viewModel.exportState.collectAsStateWithLifecycle()
    val batchState by viewModel.batchState.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val exportFormat by viewModel.exportFormat.collectAsStateWithLifecycle()

    // 本次选择模式的四位数字导出密码：只在内存里（不写 SharedPreferences、不落库、不进日志），
    // 退出选择模式就清空 —— 所以用 remember 而不是 rememberSaveable（后者会进 SavedState 落盘）。
    var exportPassword by remember { mutableStateOf<String?>(null) }
    var passwordDialogOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var sheetNamespace by remember { mutableStateOf<String?>(null) }

    // 筛选面板展开状态（默认折叠，存 SharedPreferences：杀进程重开也保持）。
    val panelExpanded by viewModel.filterPanelExpanded.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    // 网格状态提到这里：列表短暂变空（比如搜索中）再回来时滚动位置不会丢。
    val gridState = rememberLazyGridState()

    // 批量导出是否在跑：跑的时候导出按钮禁用（串行，正在写盘）。
    val batchRunning = batchState is BatchExportState.Running || batchState is BatchExportState.Checking

    // 多选导出的选择模式：长按直接进来（长按的那本自动勾上），单击勾选 / 取消勾选。
    val selection = remember { SelectionModel() }

    // 当前筛选条件指纹 + 排序键：进选择模式时拍一张快照，之后只按「筛选变了」清空选择。
    val filterFingerprint = remember(query, selectedCategories, selectedTags, matchMode) {
        FilterFingerprint.of(query, selectedCategories, selectedTags, matchMode)
    }
    val viewSnapshot = remember(filterFingerprint, sortOrder) {
        SelectionSnapshot(filterFingerprint, sortOrder)
    }
    val snapshotRef = remember { SnapshotRef() }
    snapshotRef.value = viewSnapshot

    // 卡片只拿这一个稳定对象，不再每个 item 各系三个 lambda。
    val actions = remember(context, clipboard, viewModel, selection) {
        CardActions(
            onOpen = { item ->
                val opened = Opener.openImage(context, item.coverRef.orEmpty())
                if (!opened) toast(context, "打不开：这张图可能不在，或没有图片查看器")
            },
            onCopyPath = { item ->
                clipboard.setText(AnnotatedString(viewModel.pathOf(item)))
                toast(context, "已复制路径")
            },
            onCopyUrl = { item ->
                item.webUrl?.let { clipboard.setText(AnnotatedString(it)) }
                toast(context, "已复制 e 站链接")
            },
            onCopyGid = { item ->
                clipboard.setText(AnnotatedString(item.gid.toString()))
                toast(context, "已复制 gid ${item.gid}")
            },
            onStartSelection = { item ->
                // 长按 = 直接进选择模式，并把这本勾上（不再先弹菜单）
                selection.startWith(item, snapshotRef.value)
            },
        )
    }

    val namespaces = remember(tagStats) { tagStats.keys.toList() }

    // 冷却期内点「更新标签」只弹提示：状态里已经是 Cooldown，这里补一句 toast。
    LaunchedEffect(fetchState) {
        val state = fetchState
        if (state is FetchState.Cooldown) {
            toast(context, "上次被限流，还需等待 ${state.remainingMinutes} 分钟")
        }
        if (state is FetchState.ProxyBlocked) {
            // 预检没过：整批一行都没写，给一次明确提示，别让人以为「扫不上」
            toast(context, state.message, long = true)
        }
    }

    // 「增量扫描完成：共 N 个目录…」不再常驻占一行，改成一次性 snackbar。
    LaunchedEffect(scanState) {
        val state = scanState
        if (state is ScanState.Done) snackbarHostState.showSnackbar(scanDoneMessage(state))
    }

    // 改筛选条件 / 搜索词 → 清空选择并提示（避免导出屏幕上看不见的书）；切排序不动选择。
    LaunchedEffect(filterFingerprint) {
        if (selection.count > 0 && SelectionGuard.shouldClear(selection.active, selection.snapshot, viewSnapshot)) {
            selection.clear()
            toast(context, "筛选变了，已清空选择")
        }
    }

    // 导出完成（成功 / 取消）→ 清空选择、退出选择模式。
    LaunchedEffect(batchState) {
        if (batchState is BatchExportState.Done || batchState is BatchExportState.Cancelled) {
            if (selection.active) selection.clear()
        }
    }

    // 退出选择模式（返回键 / × / 导出完成）→ 密码立刻清空，下次进来要重新输入。
    LaunchedEffect(selection.active) {
        if (!selection.active) {
            exportPassword = null
            passwordDialogOpen = false
        }
    }

    // 导出中按返回键 = 取消：停下并删掉写了一半的文件（不退出 App）。
    // 多选模式下返回键 = 退出选择模式（批量导出进行中则先取消当前这本）。
    BackHandler(
        enabled = batchRunning || exportState is ExportState.Running || selection.active,
    ) {
        when {
            batchRunning -> viewModel.cancelBatch()
            exportState is ExportState.Running -> viewModel.cancelExport()
            else -> selection.clear()
        }
    }

    LaunchedEffect(exportState) {
        when (val state = exportState) {
            is ExportState.Done -> toast(context, exportDoneMessage(state), long = true)
            is ExportState.Failed -> toast(context, "导出失败：${state.message}", long = true)
            is ExportState.Cancelled -> toast(
                context,
                if (state.deletedPartial) "已取消导出（没有留下半成品）" else "已取消导出",
            )
            else -> Unit
        }
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = {
                        if (selection.active) {
                            Text("已选 ${selection.count} 本", fontWeight = FontWeight.SemiBold)
                        } else {
                            Column {
                                Text("EHLocal", fontWeight = FontWeight.SemiBold)
                                Text(
                                    if (filterActive) {
                                        "命中 ${items.size} / 共 ${stats.total} 本"
                                    } else {
                                        "${stats.total} 本 · 已有标签 ${stats.withTags}/${stats.total}"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    actions = {
                        if (selection.active) {
                            TextButton(
                                onClick = {
                                    // 全选 = 当前筛选结果全部勾上（不是只勾看得见的一屏）
                                    selection.selectAll(items)
                                    toast(context, "已全选 ${items.size} 本")
                                },
                                enabled = items.isNotEmpty() && !batchRunning,
                            ) { Text("全选") }
                            TextButton(
                                onClick = { selection.clearPicked() },
                                enabled = selection.count > 0 && !batchRunning,
                            ) { Text("清空") }
                            IconButton(onClick = { selection.clear() }) {
                                Icon(Icons.Filled.Close, contentDescription = "退出选择模式")
                            }
                        } else {
                            IconButton(onClick = { viewModel.scan(incremental = true) }) {
                                Icon(Icons.Filled.Refresh, contentDescription = "重新扫描（增量）")
                            }
                            IconButton(onClick = onOpenSettings) {
                                Icon(Icons.Filled.Settings, contentDescription = "设置")
                            }
                        }
                    },
                )
            },
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                // 选择模式工具栏：格式两段开关 + 导出 + ⋮ 单本动作（仅在恰好选中 1 本时可用）
                if (selection.active) {
                    SelectionBar(
                        count = selection.count,
                        format = exportFormat,
                        password = exportPassword,
                        only = selection.only,
                        busy = batchRunning,
                        onFormat = viewModel::setExportFormat,
                        onPassword = { passwordDialogOpen = true },
                        onExport = {
                            val picked = selection.chosen
                            if (picked.isEmpty()) {
                                toast(context, "先选几本再导出")
                            } else {
                                viewModel.exportBatch(picked, exportFormat, exportPassword)
                            }
                        },
                        actions = actions,
                    )
                }

                if (!storageGranted) {
                    PermissionCard(onRequestPermission = onRequestPermission, onPickSaf = onPickSaf)
                }

                SearchField(viewModel)

                // 折叠态：搜索框下面只留这一条扁栏（52dp，≤64dp），其余控件收进面板。
                FilterBar(
                    summary = FilterSummaryText.of(selectedCategories, selectedTags, matchMode),
                    hits = items.size,
                    total = stats.total,
                    expanded = panelExpanded,
                    fetchState = fetchState,
                    sortShort = sortOrder.short,
                    onToggle = viewModel::toggleFilterPanel,
                )

                // 展开态：从这条栏下方展开，带展开/收起动画（不是瞬变）。
                AnimatedVisibility(
                    visible = panelExpanded,
                    enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                    exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
                ) {
                    FilterPanel(
                        stats = stats,
                        scanState = scanState,
                        fetchState = fetchState,
                        cooldownUntil = cooldownUntil,
                        categoryCounts = categoryCounts,
                        selectedCategories = selectedCategories,
                        matchMode = matchMode,
                        sortOrder = sortOrder,
                        namespaces = namespaces,
                        tagStats = tagStats,
                        selectedTags = selectedTags,
                        onUpdateTags = { viewModel.updateTags(includeFailed = false) },
                        onRetryFailed = { viewModel.updateTags(includeFailed = true) },
                        onSortOrder = viewModel::setSortOrder,
                        onCancelFetch = viewModel::cancelFetch,
                        onClearCategories = viewModel::clearCategories,
                        onToggleCategory = viewModel::toggleCategory,
                        onMatchMode = viewModel::setMatchMode,
                        onOpenNamespace = { sheetNamespace = it },
                        onToggleTag = viewModel::toggleTag,
                        onClearTags = viewModel::clearTags,
                        onCollapse = viewModel::toggleFilterPanel,
                    )
                }

                ExportStatusBar(
                    state = exportState,
                    onCancel = viewModel::cancelExport,
                    onDismiss = viewModel::clearExportState,
                )

                BatchExportBar(
                    state = batchState,
                    onCancel = viewModel::cancelBatch,
                )

                Box(Modifier.weight(1f)) {
                    if (items.isEmpty()) {
                        EmptyState(stats = stats)
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(2),
                            state = gridState,
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            items(
                                items = items,
                                key = { it.dirname },
                                contentType = { "card" },
                            ) { item ->
                                GalleryCard(
                                    item = item,
                                    covers = viewModel.covers,
                                    actions = actions,
                                    selection = selection,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 空间不够才弹：确认后继续，取消就什么都不做（一本都还没开始）。
        val spaceWarning = batchState as? BatchExportState.SpaceWarning
        if (spaceWarning != null) {
            AlertDialog(
                onDismissRequest = viewModel::dismissBatchSpace,
                title = { Text("空间可能不够") },
                text = {
                    Text(
                        com.whightepapher.ehlocal.core.BatchSpace.message(
                            needed = spaceWarning.neededBytes,
                            available = spaceWarning.availableBytes,
                        ) + "\n共 ${spaceWarning.total} 本。中途某一本写不进去会记下原因、继续下一本。",
                    )
                },
                confirmButton = {
                    TextButton(onClick = viewModel::confirmBatchSpace) { Text("仍要继续") }
                },
                dismissButton = {
                    TextButton(onClick = viewModel::dismissBatchSpace) { Text("不要了") }
                },
            )
        }

        // 密码输入框（只在选择模式里能打开）：确定 = 用输入的数字，清除 = 不加密。
        if (passwordDialogOpen && selection.active) {
            PasswordDialog(
                onDismiss = { passwordDialogOpen = false },
                onConfirm = { value ->
                    exportPassword = value
                    passwordDialogOpen = false
                },
            )
        }

        // 批量结束（成功/取消）都弹结果：成功 X / 失败 Y + 每本失败原因。
        val finished = batchState
        if (finished is BatchExportState.Done || finished is BatchExportState.Cancelled) {
            val summary = when (finished) {
                is BatchExportState.Done -> finished.summary
                is BatchExportState.Cancelled -> finished.summary
                else -> null
            }
            if (summary != null) {
                AlertDialog(
                    onDismissRequest = viewModel::clearBatchState,
                    title = {
                        Text(
                            "批量导出 · ${summary.format.pick}" + if (summary.encrypted) "（加密）" else "",
                        )
                    },
                    text = { Text(summary.report()) },
                    confirmButton = {
                        TextButton(onClick = viewModel::clearBatchState) { Text("知道了") }
                    },
                )
            }
        }
    }

    val namespace = sheetNamespace
    if (namespace != null) {
        TagFilterSheet(
            namespace = namespace,
            stats = tagStats[namespace].orEmpty(),
            selected = selectedTags,
            mode = matchMode,
            onToggle = viewModel::toggleTag,
            onClear = viewModel::clearTags,
            onDismiss = { sheetNamespace = null },
        )
    }
}

/**
 * 搜索框自己订阅输入状态：敲字只重组这一小块，不会把整个网格带着一起重组。
 * 过滤侧在 ViewModel 里做了 150ms debounce。
 */
@Composable
private fun SearchField(viewModel: LibraryViewModel) {
    val query by viewModel.query.collectAsStateWithLifecycle()
    OutlinedTextField(
        value = query,
        onValueChange = viewModel::setQuery,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        singleLine = true,
        placeholder = { Text("搜标题 / 标签，空格分隔多个词") },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
    )
}

/**
 * 筛选栏右侧的两段式开关：全部匹配（交集，默认）/ 任一匹配（并集）。
 * 故意不用 Switch：两个词都要看得见、状态一眼能读出来，点哪边就切哪边。
 */
@Composable
private fun MatchModeSwitch(mode: TagMatchMode, onChange: (TagMatchMode) -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        ModeTab("全部匹配", selected = mode == TagMatchMode.ALL) { onChange(TagMatchMode.ALL) }
        ModeTab("任一匹配", selected = mode == TagMatchMode.ANY) { onChange(TagMatchMode.ANY) }
    }
}

@Composable
private fun ModeTab(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = MaterialTheme.typography.labelSmall,
        color = if (selected) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

/** 卡片回调收拢成一个 @Stable 对象：所有卡片共用同一个实例，重组时参数保持相等。 */
@Stable
private class CardActions(
    val onOpen: (LibraryItem) -> Unit,
    val onCopyPath: (LibraryItem) -> Unit,
    val onCopyUrl: (LibraryItem) -> Unit,
    val onCopyGid: (LibraryItem) -> Unit,
    /** 长按 = 直接进选择模式，并把这一本勾上（不再先弹菜单）。 */
    val onStartSelection: (LibraryItem) -> Unit,
)

/**
 * 选择模式的界面状态：里面装的是纯逻辑的 [SelectionState]（core，有单测），
 * 外面套一层 `mutableStateOf` 让卡片能重组。
 *
 * 卡片只在「模式切换」和「自己是否被选中」这两种情况需要重组，
 * 搜索框/筛选条完全不受影响。
 */
@Stable
private class SelectionModel {
    var state by mutableStateOf(SelectionState.EMPTY)
        private set

    /** 进入选择模式那一刻的筛选/排序快照：之后只按「筛选变没变」决定清不清空。 */
    var snapshot by mutableStateOf<SelectionSnapshot?>(null)
        private set

    val active: Boolean get() = state.active

    val count: Int get() = state.count

    val chosen: List<LibraryItem> get() = state.chosen

    /** 恰好选中 1 本时的那一本，否则 null（单本专属动作只对它可用）。 */
    val only: LibraryItem? get() = state.only

    fun contains(dirname: String): Boolean = state.contains(dirname)

    fun startWith(item: LibraryItem, snapshot: SelectionSnapshot) {
        state = state.startWith(item)
        this.snapshot = snapshot
    }

    fun toggle(item: LibraryItem) {
        state = state.toggle(item)
    }

    fun selectAll(items: Collection<LibraryItem>) {
        state = state.selectAll(items)
    }

    /** 清空勾选但留在选择模式里（N=0，导出按钮禁用）。 */
    fun clearPicked() {
        state = state.deselectAll()
    }

    /** 退出选择模式。 */
    fun clear() {
        state = state.clear()
        snapshot = null
    }
}

/** 当前筛选/排序快照的「最新值」：长按发生在卡片回调里，不能每次重组都重建 CardActions。 */
private class SnapshotRef {
    var value: SelectionSnapshot = SelectionSnapshot(FilterFingerprint())
}

/**
 * 选择模式工具栏（顶部栏下面两行）：
 *  - 第一行：两段开关挑导出格式（CBZ 压缩包 / 纯图片 ZIP），紧跟一个「密码」按钮；
 *  - 第二行：格式说明（CBZ + 密码时换成警示）+ 「导出 N 本」+ ⋮ 单本动作菜单。
 *
 * 原来三组控件挤一行，加了密码按钮后窄屏会把导出按钮/⋮ 挤出屏幕，所以拆成两行；
 * 交互不变（点格式就切、点导出开跑）。格式选择直接写 SharedPreferences `exportFormat`，
 * **密码不写任何地方**，只活在本次选择模式会话里。
 */
@Composable
private fun SelectionBar(
    count: Int,
    format: ExportFormat,
    password: String?,
    only: LibraryItem?,
    busy: Boolean,
    onFormat: (ExportFormat) -> Unit,
    onPassword: () -> Unit,
    onExport: () -> Unit,
    actions: CardActions,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f))
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FormatSwitch(format = format, onChange = onFormat)
            Spacer(Modifier.width(8.dp))
            PasswordChip(password = password, onClick = onPassword)
            Spacer(Modifier.weight(1f))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 选了 CBZ 又设了密码：格式说明换成警示（不弹窗打断），提醒 Komga / Mihon / EH 打不开。
            val cbzEncrypted = format == ExportFormat.CBZ && password != null
            Text(
                if (cbzEncrypted) {
                    "加密后的 CBZ 在 Komga / Mihon / EH 里打不开，只用于自己留档"
                } else {
                    format.hint
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (cbzEncrypted) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                fontWeight = if (cbzEncrypted) FontWeight.SemiBold else null,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
            Button(onClick = onExport, enabled = count > 0 && !busy) {
                Text(if (count > 0) "导出 $count 本" else "导出")
            }
            SelectionOverflow(only = only, actions = actions)
        }
    }
}

/**
 * 密码按钮：未设置显示 `密码`，设置后显示 `密码 4 位` —— **不回显具体数字**
 * （选择模式常在公共场合滑，屏幕上的数字就是密码本身）。
 */
@Composable
private fun PasswordChip(password: String?, onClick: () -> Unit) {
    val set = password != null
    Text(
        ExportPassword.label(password),
        style = MaterialTheme.typography.labelMedium,
        color = if (set) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (set) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

/**
 * 四位数字密码输入框：`KeyboardType.NumberPassword`、只收数字、最多 4 位；
 * 不足 4 位时「确定」置灰。`清除` = 这一轮不加密（把已设的密码清掉），
 * 点外面关掉 = 什么都不改。已设置的密码不回显（重新打开输入框是空的）。
 */
@Composable
private fun PasswordDialog(onDismiss: () -> Unit, onConfirm: (String?) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导出密码") },
        text = {
            Column {
                Text(
                    "4 位数字，这次批量导出所有书共用同一个密码；退出选择模式就清空（不保存、不进日志）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { input ->
                        text = input.filter { ch -> ch in '0'..'9' }.take(ExportPassword.LENGTH)
                    },
                    singleLine = true,
                    label = { Text("4 位数字") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text) }, enabled = ExportPassword.isValid(text)) {
                Text("确定")
            }
        },
        dismissButton = {
            TextButton(onClick = { onConfirm(null) }) { Text("清除") }
        },
    )
}

/** 导出格式两段开关：两个选项都看得见，点哪边就切哪边（切完立刻记进 SharedPreferences）。 */
@Composable
private fun FormatSwitch(format: ExportFormat, onChange: (ExportFormat) -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (option in ExportFormat.entries) {
            val selected = option == format
            Text(
                option.pick,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .clickable { onChange(option) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
    }
}

/**
 * 选择模式里的 `⋮` 溢出菜单：只放**单本专属动作**（复制目录路径 / 复制 e 站链接 / 复制 gid /
 * 用图片查看器打开）。恰好选中 1 本时可用；选中 0 本或多本时这几项置灰。
 */
@Composable
private fun SelectionOverflow(only: LibraryItem?, actions: CardActions) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = "更多（单本动作）")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val item = only
            if (item == null) {
                DropdownMenuItem(
                    text = {
                        Text(
                            "单本动作：先只选 1 本",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    enabled = false,
                    onClick = {},
                )
            }
            DropdownMenuItem(
                text = { Text("复制目录路径") },
                enabled = item != null,
                onClick = {
                    open = false
                    item?.let(actions.onCopyPath)
                },
            )
            DropdownMenuItem(
                text = { Text("复制 e 站链接") },
                enabled = item?.webUrl != null,
                onClick = {
                    open = false
                    item?.let(actions.onCopyUrl)
                },
            )
            DropdownMenuItem(
                text = { Text("复制 gid") },
                enabled = item != null,
                onClick = {
                    open = false
                    item?.let(actions.onCopyGid)
                },
            )
            DropdownMenuItem(
                text = { Text("用图片查看器打开") },
                enabled = item != null,
                onClick = {
                    open = false
                    item?.let(actions.onOpen)
                },
            )
        }
    }
}

@Composable
private fun PermissionCard(onRequestPermission: () -> Unit, onPickSaf: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(12.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text("需要读取下载目录", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                "EHLocal 只读取 /sdcard/EHViewer/download 下的图片与 .ehviewer 文件，" +
                    "不写入、不改名、不删除任何文件。Android 11 起需要「所有文件访问」权限才能扫描这个目录；" +
                    "不想给这个权限的话，用下面的目录授权（SAF）选同一个文件夹。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onRequestPermission) { Text("去授权") }
                OutlinedButton(onClick = onPickSaf) { Text("目录授权 (SAF)") }
            }
        }
    }
}

/**
 * 折叠态的扁筛选栏（52dp，硬要求 ≤64dp）：`筛选 · 3` + 生效筛选摘要 + 命中数。
 * 面板收起时这一行就是唯一能看出「筛了什么」的地方，所以摘要必须写清类型 / 标签数 / 匹配模式。
 */
@Composable
private fun FilterBar(
    summary: FilterSummary,
    hits: Int,
    total: Int,
    expanded: Boolean,
    fetchState: FetchState,
    sortShort: String,
    onToggle: () -> Unit,
) {
    val running = fetchState as? FetchState.Running
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f))) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .clickable(onClick = onToggle)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onToggle,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
            ) {
                Text(
                    buildString {
                        append("筛选")
                        if (!summary.isEmpty) append(" · ").append(summary.activeCount)
                        append(if (expanded) " ▴" else " ▾")
                    },
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                summary.text,
                style = MaterialTheme.typography.labelSmall,
                color = if (summary.isEmpty) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            // 面板收着也能看出当前排序（面板里有完整下拉）
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    "排序 $sortShort",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Text(
                    "命中 $hits / $total",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        // 更新标签在跑时给一条 2dp 细进度：面板收着也知道还在动。
        if (running != null) {
            val percent = if (running.total > 0) running.done.toFloat() / running.total else 0f
            LinearProgressIndicator(progress = { percent }, modifier = Modifier.fillMaxWidth().height(2.dp))
        }
    }
}

/**
 * 展开态的筛选面板：更新标签（进度 / 熔断 / 冷却）、类型、匹配模式、命名空间、
 * 已选标签（每个 chip 带 × + 清空）、底部「收起」。
 */
@Composable
private fun FilterPanel(
    stats: LibraryStats,
    scanState: ScanState,
    fetchState: FetchState,
    cooldownUntil: Long,
    categoryCounts: List<Pair<String, Int>>,
    selectedCategories: Set<String>,
    matchMode: TagMatchMode,
    sortOrder: SortOrder,
    namespaces: List<String>,
    tagStats: Map<String, List<TagStat>>,
    selectedTags: Set<String>,
    onUpdateTags: () -> Unit,
    onRetryFailed: () -> Unit,
    onSortOrder: (SortOrder) -> Unit,
    onCancelFetch: () -> Unit,
    onClearCategories: () -> Unit,
    onToggleCategory: (String) -> Unit,
    onMatchMode: (TagMatchMode) -> Unit,
    onOpenNamespace: (String) -> Unit,
    onToggleTag: (String) -> Unit,
    onClearTags: () -> Unit,
    onCollapse: () -> Unit,
) {
    val coolingMinutes = remainingMinutes(cooldownUntil)
    var sortMenuOpen by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.18f))
            .padding(bottom = 2.dp),
    ) {
        // 第一行：排序下拉 + 更新标签（排序只重排筛选结果，不动命中集合）
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "排序",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Box {
                TextButton(onClick = { sortMenuOpen = true }) {
                    Text("${sortOrder.label} ▾", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
                DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                    for (option in SortOrder.options) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (option == sortOrder) "✓ ${option.label}" else option.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            },
                            onClick = {
                                sortMenuOpen = false
                                onSortOrder(option)
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            when (val running = fetchState) {
                is FetchState.Running -> {
                    Text("本次 ${running.done}/${running.total}", style = MaterialTheme.typography.labelMedium)
                    TextButton(onClick = onCancelFetch) { Text("取消") }
                }

                else -> Button(onClick = onUpdateTags, enabled = stats.total > 0) { Text("更新标签") }
            }
        }

        // 第二行：标签覆盖率 + 两种失败角标（待重试 = 连接类，失败 = 服务端明确错误）
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "标签 ${stats.withTags}/${stats.total}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (stats.retryTags > 0) {
                // 下次点「更新标签」会自动带上；这里点一下就是立即重试
                TextButton(onClick = onRetryFailed) { Text("待重试 ${stats.retryTags}") }
            }
            if (stats.failedTags > 0) {
                TextButton(onClick = onRetryFailed) { Text("失败 ${stats.failedTags}") }
            }
        }

        if (coolingMinutes > 0) {
            Text(
                "上次被限流，还需等待 $coolingMinutes 分钟（冷却期内不会发任何请求）",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        when (val state = scanState) {
            is ScanState.Running -> {
                val percent = if (state.total > 0) state.done.toFloat() / state.total else 0f
                LinearProgressIndicator(progress = { percent }, modifier = Modifier.fillMaxWidth())
                Text(
                    if (state.total > 0) {
                        "增量补扫 ${state.done}/${state.total}（只处理新增 / 变化的目录）"
                    } else {
                        "核对目录中…"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 扫描完成那行常驻文字改成一次性 snackbar（见 LibraryScreen 顶层的 LaunchedEffect）。
            is ScanState.Failed -> Text(
                "扫描失败：${state.message}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )

            else -> Unit
        }

        when (val state = fetchState) {
            is FetchState.Running -> {
                val percent = if (state.total > 0) state.done.toFloat() / state.total else 0f
                LinearProgressIndicator(progress = { percent }, modifier = Modifier.fillMaxWidth())
                Text(
                    buildString {
                        append("本次 ${state.done}/${state.total}（成功 ${state.ok}，失败 ${state.failed}")
                        if (state.retry > 0) append("，待重试 ${state.retry}")
                        append("）")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                state.message?.let { message ->
                    Text(
                        "最近错误：$message",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            is FetchState.Done -> Column {
                if (state.attempted == 0 && state.remaining == 0 && !state.aborted) {
                    Text(
                        "没有待更新的标签（已成功的不会重发）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        buildString {
                            append("标签更新完成：成功 ${state.ok}，失败 ${state.failed}")
                            if (state.retry > 0) append("，待重试 ${state.retry}")
                            if (state.aborted) append("（已停止）")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.remaining > 0) {
                        Text(
                            "本次已处理 ${state.attempted} 本，还有 ${state.remaining} 本未抓，稍后再点一次",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                state.message?.let { message ->
                    Text(
                        "停止原因：$message",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            is FetchState.Cooldown -> Text(
                "上次被限流，还需等待 ${state.remainingMinutes} 分钟，本次一个请求都没发",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )

            is FetchState.ProxyBlocked -> Text(
                state.message,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )

            is FetchState.Failed -> Text(
                "标签更新失败：${state.message}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )

            FetchState.Idle -> if (stats.total > 0 && stats.withTags == 0) {
                Text(
                    "标签需要联网更新（点「更新标签」）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // 类型筛选（全部类型 = 清空）
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item {
                AssistChip(
                    onClick = onClearCategories,
                    label = { Text("全部类型") },
                    enabled = true,
                )
            }
            items(categoryCounts, key = { it.first }) { entry ->
                FilterChip(
                    selected = selectedCategories.isNotEmpty() && entry.first in selectedCategories,
                    onClick = { onToggleCategory(entry.first) },
                    label = { Text("${entry.first} ${entry.second}") },
                )
            }
        }

        // 匹配模式 + 说明文字
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "标签匹配",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            MatchModeSwitch(mode = matchMode, onChange = onMatchMode)
        }
        Text(
            if (matchMode == TagMatchMode.ALL) {
                "全部匹配 = 同时带这些标签的才显示（关键词也要全部命中）"
            } else {
                "任一匹配 = 带其中任意一个标签就显示，关键词任一命中；标签与关键词之间仍取交集"
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
        )

        // 命名空间条：点开是标签面板
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(namespaces, key = { it }) { namespace ->
                val count = tagStats[namespace]?.size ?: 0
                AssistChip(
                    onClick = { onOpenNamespace(namespace) },
                    label = { Text("$namespace ($count)") },
                )
            }
        }

        // 已选标签：每个 chip 带 × 单独移除，旁边「清空」
        if (selectedTags.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LazyRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(selectedTags.toList(), key = { it }) { key ->
                        InputChip(
                            selected = true,
                            onClick = { onToggleTag(key) },
                            label = { Text(key, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingIcon = {
                                Text(
                                    "×",
                                    style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier
                                        .clickable { onToggleTag(key) }
                                        .padding(horizontal = 2.dp),
                                )
                            },
                        )
                    }
                }
                TextButton(onClick = onClearTags) { Text("清空") }
            }
        } else {
            Text(
                "还没选标签：点上面的命名空间挑",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
            )
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onCollapse) { Text("收起 ▴") }
        }
    }
}

/** 扫描完成的一次性提示（snackbar），不再常驻占一行。 */
private fun scanDoneMessage(state: ScanState.Done): String = buildString {
    append(if (state.incremental) "增量扫描完成：" else "全量扫描完成：")
    append("共 ${state.totalDirs} 个目录，处理 ${state.scanned} 个")
    if (state.unchanged > 0) append("，未变化 ${state.unchanged} 个")
    if (state.skipped > 0) append("，跳过 ${state.skipped} 个")
    append("，耗时 ${state.elapsedMs / 1000} 秒")
}

private fun remainingMinutes(until: Long, now: Long = System.currentTimeMillis()): Int {
    if (until <= now) return 0
    return ceil((until - now) / 60_000.0).toInt().coerceAtLeast(1)
}

@Composable
private fun EmptyState(stats: LibraryStats) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                if (stats.total == 0) "还没有扫描到本子" else "没有匹配的结果",
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                if (stats.total == 0) "授权后点右上角刷新开始扫描" else "换个关键词或清掉筛选试试",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryCard(
    item: LibraryItem,
    covers: CoverStore,
    actions: CardActions,
    selection: SelectionModel,
) {
    val selecting = selection.active
    val checked = selecting && selection.contains(item.dirname)
    val shape = RoundedCornerShape(10.dp)

    Column(
        Modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .then(
                // 选中态：明显的一圈主色描边（卡片本身不加 padding，描边不挤内容）
                if (checked) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape) else Modifier,
            )
            .combinedClickable(
                onClick = {
                    // 选择模式下单击 = 勾选/取消勾选；平时单击还是打开图片查看器
                    if (selection.active) selection.toggle(item) else actions.onOpen(item)
                },
                onLongClick = {
                    // 长按 = 直接进选择模式（这本自动勾上）；已经在选择模式里就当普通勾选
                    if (selection.active) selection.toggle(item) else actions.onStartSelection(item)
                },
            ),
    ) {
        Box {
            CoverThumb(
                item = item,
                covers = covers,
                modifier = Modifier.fillMaxWidth().aspectRatio(0.72f),
            )
            if (!item.hasToken) {
                Text(
                    "无 token",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onError,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.error.copy(alpha = 0.9f))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
            if (checked) {
                Text(
                    "✓ 已选",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(MaterialTheme.colorScheme.primary)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }

        Column(Modifier.padding(8.dp)) {
            Text(
                item.displayTitle,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                item.category?.let { category ->
                    Text(
                        category,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(MaterialTheme.colorScheme.secondary.copy(alpha = 0.15f))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    item.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 封面只从 [CoverStore] 的共享状态读，卡片自己不留 bitmap 状态；
 * 读封面结果的重组范围也就缩到了这一个 composable 里。
 */
@Composable
private fun CoverThumb(item: LibraryItem, covers: CoverStore, modifier: Modifier) {
    val preview by covers.state(item.dirname)

    LaunchedEffect(item.dirname, item.coverRef, covers.generation) {
        covers.ensure(item.dirname, item.coverRef)
    }
    DisposableEffect(item.dirname) {
        covers.markVisible(item.dirname)
        onDispose { covers.markHidden(item.dirname) }
    }

    Box(modifier.background(Color(0xFF0E1013))) {
        val bitmap = preview
        if (bitmap != null) {
            androidx.compose.foundation.Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = item.displayTitle,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                item.initial,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
}

/** 某个命名空间下的标签全表（面板内可再搜子标签）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TagFilterSheet(
    namespace: String,
    stats: List<TagStat>,
    selected: Set<String>,
    mode: TagMatchMode,
    onToggle: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    // 面板内搜索：只过滤这张表里的子标签。状态是局部的，主界面检索框完全不受影响。
    var query by rememberSaveable(namespace) { mutableStateOf("") }
    val shown = remember(stats, query) { TagSearch.apply(stats, query) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                // 键盘弹出时整块内容上移，列表底部的标签不会被输入法挡住。
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("标签 · $namespace", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (mode == TagMatchMode.ALL) {
                            "全部匹配：选中的标签都要有（跨命名空间也是）"
                        } else {
                            "任一匹配：有其中任意一个标签就显示"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (selected.isNotEmpty()) {
                    TextButton(onClick = onClear) { Text("清空") }
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("在 $namespace 里搜子标签，例如 yuri") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Filled.Close, contentDescription = "清空搜索")
                        }
                    }
                },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "命中 ${shown.size} 个",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (query.isNotBlank() && shown.size != stats.size) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "（共 ${stats.size} 个）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(shown, key = { it.tag.key }) { stat ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onToggle(stat.tag.key) }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilterChip(
                            selected = stat.tag.key in selected,
                            onClick = { onToggle(stat.tag.key) },
                            label = { Text(stat.tag.name) },
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            stat.count.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (shown.isEmpty()) {
                    item {
                        Text(
                            "没有含「${query.trim()}」的标签",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 16.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun exportDoneMessage(state: ExportState.Done): String {
    val encrypted = if (state.encrypted) "，加密" else ""
    val overwritten = if (state.overwritten) "（已覆盖同名文件）" else ""
    return "已导出：${state.path}（${CbzExporter.formatBytes(state.sizeBytes)}，${state.pages} 页$encrypted）$overwritten"
}

/**
 * 批量导出的一行状态：`正在导出 3/12：书名… (45/196)`，右侧「取消」。
 * 结果和空间提示都走对话框，这里只在跑的时候占一行。
 */
@Composable
private fun BatchExportBar(state: BatchExportState, onCancel: () -> Unit) {
    when (state) {
        BatchExportState.Idle -> Unit

        is BatchExportState.Checking -> Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "正在估算空间（共 ${state.total} 本）…",
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onCancel) { Text("取消") }
        }

        is BatchExportState.SpaceWarning -> Unit

        is BatchExportState.Running -> {
            val percent = if (state.pages > 0) state.done.toFloat() / state.pages else 0f
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                LinearProgressIndicator(progress = { percent }, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        buildString {
                            append("正在导出 ")
                            append(state.index).append('/').append(state.total).append("：")
                            append(shortTitle(state.title))
                            if (state.pages > 0) {
                                if (state.phase == ExportState.Phase.Prepare) append("（统计 ")
                                else append(" (")
                                append(state.done).append('/').append(state.pages)
                                append(if (state.phase == ExportState.Phase.Prepare) "）" else ")")
                            }
                        },
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "成功 ${state.succeeded} / 失败 ${state.failed}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = onCancel) { Text("取消") }
                }
            }
        }

        is BatchExportState.Done, is BatchExportState.Cancelled -> Unit
    }
}

/** 进度行里只留 24 个字，长标题不至于把「(45/196)」挤出去。 */
private fun shortTitle(title: String): String =
    if (title.length <= 24) title else title.take(24) + "…"

/** 导出进度条 / 结果一行：导出中显示「正在导出 37/196 …」，可直接取消。 */
@Composable
private fun ExportStatusBar(
    state: ExportState,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    when (state) {
        ExportState.Idle -> Unit

        is ExportState.Running -> {
            val percent = if (state.total > 0) state.done.toFloat() / state.total else 0f
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                LinearProgressIndicator(progress = { percent }, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when {
                            state.total <= 0 && state.phase == ExportState.Phase.Prepare -> "正在准备导出…"
                            state.phase == ExportState.Phase.Prepare -> "正在统计 ${state.done}/${state.total} …"
                            else -> "正在导出 ${state.done}/${state.total} …"
                        },
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        state.title,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onCancel) { Text("取消") }
                }
            }
        }

        is ExportState.Done -> ExportResultRow(
            text = exportDoneMessage(state),
            color = MaterialTheme.colorScheme.primary,
            action = "知道了",
            onAction = onDismiss,
        )

        is ExportState.Failed -> ExportResultRow(
            text = "导出失败：${state.message}",
            color = MaterialTheme.colorScheme.error,
            action = "关闭",
            onAction = onDismiss,
        )

        is ExportState.Cancelled -> ExportResultRow(
            text = if (state.deletedPartial) "已取消导出（没有留下半成品）" else "已取消导出",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            action = "关闭",
            onAction = onDismiss,
        )
    }
}

@Composable
private fun ExportResultRow(text: String, color: Color, action: String, onAction: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onAction) { Text(action) }
    }
}

private fun toast(context: android.content.Context, message: String, long: Boolean = false) {
    Toast.makeText(context, message, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
}
