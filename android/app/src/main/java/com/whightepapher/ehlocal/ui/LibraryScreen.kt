package com.whightepapher.ehlocal.ui

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AssistChip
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.whightepapher.ehlocal.core.LibraryItem
import com.whightepapher.ehlocal.core.TagStat
import com.whightepapher.ehlocal.data.CoverStore
import com.whightepapher.ehlocal.data.FetchState
import com.whightepapher.ehlocal.data.LibraryStats
import com.whightepapher.ehlocal.data.Opener
import com.whightepapher.ehlocal.data.ScanState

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
    val query by viewModel.query.collectAsStateWithLifecycle()
    val selectedCategories by viewModel.categories.collectAsStateWithLifecycle()
    val selectedTags by viewModel.tags.collectAsStateWithLifecycle()
    val tagStats by viewModel.tagStats.collectAsStateWithLifecycle()
    val categoryCounts by viewModel.categoryCounts.collectAsStateWithLifecycle()
    val scanState by viewModel.scanState.collectAsStateWithLifecycle()
    val fetchState by viewModel.fetchState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var sheetNamespace by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("EHLocal", fontWeight = FontWeight.SemiBold)
                        Text(
                            "${stats.total} 本 · 已有标签 ${stats.withTags}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.scan(incremental = true) }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "重新扫描（增量）")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "设置")
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (!storageGranted) {
                PermissionCard(onRequestPermission = onRequestPermission, onPickSaf = onPickSaf)
            }

            OutlinedTextField(
                value = query,
                onValueChange = viewModel::setQuery,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                singleLine = true,
                placeholder = { Text("搜标题 / 标签，空格分隔多个词") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            )

            StatusBar(
                stats = stats,
                scanState = scanState,
                fetchState = fetchState,
                onUpdateTags = { viewModel.updateTags(includeFailed = false) },
                onRetryFailed = { viewModel.updateTags(includeFailed = true) },
                onCancel = viewModel::cancelFetch,
            )

            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item {
                    AssistChip(
                        onClick = viewModel::clearCategories,
                        label = { Text("全部类型") },
                        enabled = true,
                    )
                }
                items(categoryCounts, key = { it.first }) { entry ->
                    FilterChip(
                        selected = selectedCategories.isNotEmpty() && entry.first in selectedCategories,
                        onClick = { viewModel.toggleCategory(entry.first) },
                        label = { Text("${entry.first} ${entry.second}") },
                    )
                }
            }

            if (selectedTags.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(selectedTags.toList(), key = { it }) { key ->
                        InputChip(
                            selected = true,
                            onClick = { viewModel.toggleTag(key) },
                            label = { Text(key, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            }

            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(tagStats.keys.map { it }.toList(), key = { it }) { namespace ->
                    val count = tagStats[namespace]?.size ?: 0
                    AssistChip(
                        onClick = { sheetNamespace = namespace },
                        label = { Text("$namespace ($count)") },
                    )
                }
            }

            Box(Modifier.weight(1f)) {
                if (items.isEmpty()) {
                    EmptyState(stats = stats, hasQuery = query.isNotBlank() || selectedTags.isNotEmpty())
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(items, key = { it.dirname }) { item ->
                            GalleryCard(
                                item = item,
                                covers = viewModel.covers,
                                onClick = {
                                    val opened = Opener.openImage(context, item.coverRef.orEmpty())
                                    if (!opened) toast(context, "打不开：这张图可能不在，或没有图片查看器")
                                },
                                onCopyPath = {
                                    clipboard.setText(AnnotatedString(viewModel.pathOf(item)))
                                    toast(context, "已复制路径")
                                },
                                onCopyUrl = {
                                    item.webUrl?.let { clipboard.setText(AnnotatedString(it)) }
                                    toast(context, "已复制 e 站链接")
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    val namespace = sheetNamespace
    if (namespace != null) {
        TagFilterSheet(
            namespace = namespace,
            stats = tagStats[namespace].orEmpty(),
            selected = selectedTags,
            onToggle = viewModel::toggleTag,
            onClear = viewModel::clearTags,
            onDismiss = { sheetNamespace = null },
        )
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

@Composable
private fun StatusBar(
    stats: LibraryStats,
    scanState: ScanState,
    fetchState: FetchState,
    onUpdateTags: () -> Unit,
    onRetryFailed: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "标签 ${stats.withTags}/${stats.total}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (stats.failedTags > 0) {
                TextButton(onClick = onRetryFailed) { Text("重试失败 ${stats.failedTags}") }
            }
            Spacer(Modifier.weight(1f))
            when (val running = fetchState) {
                is FetchState.Running -> {
                    Text(
                        "${running.done}/${running.total}",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    TextButton(onClick = onCancel) { Text("取消") }
                }

                else -> Button(onClick = onUpdateTags, enabled = stats.total > 0) { Text("更新标签") }
            }
        }

        when (val state = scanState) {
            is ScanState.Running -> {
                val percent = if (state.total > 0) state.done.toFloat() / state.total else 0f
                LinearProgressIndicator(progress = { percent }, modifier = Modifier.fillMaxWidth())
                Text(
                    if (state.total > 0) "扫描 ${state.done}/${state.total}" else "扫描中…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            is ScanState.Done -> Text(
                "扫描完成：处理 ${state.scanned} 个目录，跳过 ${state.skipped} 个，耗时 ${state.elapsedMs / 1000} 秒",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            is ScanState.Failed -> Text(
                "扫描失败：${state.message}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )

            ScanState.Idle -> Unit
        }

        when (val state = fetchState) {
            is FetchState.Running -> {
                val percent = if (state.total > 0) state.done.toFloat() / state.total else 0f
                LinearProgressIndicator(progress = { percent }, modifier = Modifier.fillMaxWidth())
                Text(
                    buildString {
                        append("标签 ${state.done}/${state.total}（成功 ${state.ok}，失败 ${state.failed}")
                        state.message?.let { append("，$it") }
                        append("）")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            is FetchState.Done -> Text(
                "标签更新完成：成功 ${state.ok}，失败 ${state.failed}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    }
}

@Composable
private fun EmptyState(stats: LibraryStats, hasQuery: Boolean) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                when {
                    stats.total == 0 -> "还没有扫描到本子"
                    hasQuery -> "没有匹配的结果"
                    else -> "列表为空"
                },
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
    onClick: () -> Unit,
    onCopyPath: () -> Unit,
    onCopyUrl: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }

    Column(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface)
            .combinedClickable(onClick = onClick, onLongClick = { menuOpen = true }),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(0.72f)
                .background(Color(0xFF0E1013)),
        ) {
            var shown by remember(item.dirname, item.coverRef) { mutableStateOf<Bitmap?>(null) }
            LaunchedEffect(item.dirname, item.coverRef) {
                shown = item.coverRef?.let { ref -> covers.load(item.dirname, ref) }
            }
            val preview = shown
            if (preview != null) {
                androidx.compose.foundation.Image(
                    bitmap = preview.asImageBitmap(),
                    contentDescription = item.displayTitle,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    item.displayTitle.take(1),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("复制目录路径") },
                    onClick = { menuOpen = false; onCopyPath() },
                )
                DropdownMenuItem(
                    text = { Text("复制 e 站链接") },
                    enabled = item.webUrl != null,
                    onClick = { menuOpen = false; onCopyUrl() },
                )
                DropdownMenuItem(
                    text = { Text("用图片查看器打开") },
                    onClick = { menuOpen = false; onClick() },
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
                    item.pages?.let { "$it 页" }.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TagFilterSheet(
    namespace: String,
    stats: List<TagStat>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("标签 · $namespace", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "同命名空间内 OR，跨命名空间 AND",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (selected.isNotEmpty()) {
                    TextButton(onClick = onClear) { Text("清空") }
                }
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(stats, key = { it.tag.key }) { stat ->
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
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun toast(context: android.content.Context, message: String) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}
