package com.whightepapher.ehlocal.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.whightepapher.ehlocal.core.ExportFormat
import com.whightepapher.ehlocal.data.AppSettings
import com.whightepapher.ehlocal.data.ImportState
import java.util.Locale
import kotlin.math.ceil

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: LibraryViewModel,
    storageGranted: Boolean,
    onBack: () -> Unit,
    onRequestPermission: () -> Unit,
    onPickSaf: () -> Unit,
    onPickImport: () -> Unit,
    onPickExportDir: () -> Unit = {},
) {
    val rootPath by viewModel.rootPath.collectAsStateWithLifecycle()
    val proxy by viewModel.proxy.collectAsStateWithLifecycle()
    val safTree by viewModel.safTree.collectAsStateWithLifecycle()
    val exportDir by viewModel.exportDir.collectAsStateWithLifecycle()
    val exportTree by viewModel.exportTree.collectAsStateWithLifecycle()
    val exportFormat by viewModel.exportFormat.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val importState by viewModel.importState.collectAsStateWithLifecycle()
    val cooldownUntil by viewModel.cooldownUntil.collectAsStateWithLifecycle()
    val cooldownMinutes = if (cooldownUntil > System.currentTimeMillis()) {
        ceil((cooldownUntil - System.currentTimeMillis()) / 60_000.0).toInt().coerceAtLeast(1)
    } else {
        0
    }

    var rootDraft by rememberSaveable(rootPath) { mutableStateOf(rootPath) }
    var proxyDraft by rememberSaveable(proxy) { mutableStateOf(proxy) }
    var exportDraft by rememberSaveable(exportDir) { mutableStateOf(exportDir) }
    var cacheBytes by remember { mutableStateOf(viewModel.thumbnailCacheBytes()) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            Text("下载根目录", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = rootDraft,
                onValueChange = { rootDraft = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text(AppSettings.DEFAULT_ROOT) },
            )
            Text(
                "默认 /sdcard/EHViewer/download。改完保存后建议做一次全量重新扫描。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(16.dp))
            Text("HTTP 代理（可选）", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = proxyDraft,
                onValueChange = { proxyDraft = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text(AppSettings.DEFAULT_PROXY) },
            )
            Text(
                AppSettings.PROXY_HINT,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    viewModel.saveSettings(rootDraft, proxyDraft, exportDraft)
                    onBack()
                }) { Text("保存") }
                OutlinedButton(onClick = {
                    rootDraft = AppSettings.DEFAULT_ROOT
                    proxyDraft = ""
                    exportDraft = AppSettings.DEFAULT_EXPORT_DIR
                }) { Text("恢复默认") }
            }

            HorizontalDivider(Modifier.padding(vertical = 16.dp))

            Text("存储访问", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            Text(
                when {
                    safTree != null -> "当前使用 SAF 目录授权：${safTree.toString().take(60)}…"
                    storageGranted -> "已获得「所有文件访问」权限"
                    else -> "未授权 —— 扫描会失败"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRequestPermission) { Text("所有文件访问") }
                OutlinedButton(onClick = onPickSaf) { Text("目录授权 (SAF)") }
                if (safTree != null) {
                    TextButton(onClick = viewModel::clearSaf) { Text("清除 SAF") }
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 16.dp))

            Text("导出目录（CBZ / ZIP）", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            Text(
                if (exportTree != null) {
                    "已选 SAF 导出目录：${exportTree.toString().take(60)}…（导出优先写这里）"
                } else {
                    "长按卡片 →「导出压缩包 (CBZ)」或「导出 ZIP（纯图片）」直接写下面这个目录，不再弹选择框。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = exportDraft,
                onValueChange = { exportDraft = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = exportTree == null,
                placeholder = { Text(AppSettings.DEFAULT_EXPORT_DIR) },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onPickExportDir) { Text("选导出目录 (SAF)") }
                if (exportTree != null) {
                    TextButton(onClick = viewModel::clearExportSaf) { Text("清除 SAF 导出目录") }
                }
            }
            Text(
                "默认 ${AppSettings.DEFAULT_EXPORT_DIR}（不存在会自动创建）；" +
                    "没有「所有文件访问」权限时，用 SAF 选一个目录。导出只在目标目录里建文件，" +
                    "下载库里的源图片只读、不动。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(16.dp))
            Text("导出格式", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ExportFormat.entries.forEach { format ->
                    FilterChip(
                        selected = exportFormat == format,
                        onClick = { viewModel.setExportFormat(format) },
                        label = { Text(format.pick) },
                    )
                }
            }
            Text(
                exportFormat.hint + "。选择模式顶部的两段开关与这里同步：改哪边都立刻记住（键 exportFormat），" +
                    "下次进选择模式沿用上次的选择；批量与单本导出走同一条 writer 路径。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider(Modifier.padding(vertical = 16.dp))

            Text("本地库", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            Text(
                "共 ${stats.total} 本；无 token：${stats.missingToken} 本（无法获取标签）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "无 token 的目录下没有 .ehviewer（手工拷进来的），拿不到 gid/token 就永远没有标签。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (cooldownMinutes > 0) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(
                        "限流冷却中：还需 $cooldownMinutes 分钟（不会发请求）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    TextButton(onClick = viewModel::clearCooldown) { Text("清除冷却") }
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 16.dp))

            Text("导入标签（离线）", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            Text(
                "从绿e（com.xjs.ehviewer）的 eh.db 或导入用 JSON 里按 gid 取标签、分类、标题和 token。" +
                    "全程不联网，只读你选的这个文件（不改它）；已有标题/分类不会被覆盖；" +
                    "导入的行记「已导入」，gdata 不会再请求它们。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = onPickImport,
                enabled = importState !is ImportState.Running,
            ) {
                Text(if (importState is ImportState.Running) "导入中…" else "选择 eh.db / JSON")
            }
            when (val state = importState) {
                is ImportState.Running -> Text(
                    "正在读文件、按 gid 匹配本地库…",
                    style = MaterialTheme.typography.bodySmall,
                )

                is ImportState.Done -> Text(
                    "${state.summary.message}\n来源：${state.fileName}（${state.sourceRows} 条）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )

                is ImportState.Failed -> Text(
                    "导入失败：${state.message}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )

                ImportState.Idle -> Unit
            }

            HorizontalDivider(Modifier.padding(vertical = 16.dp))

            Text("缩略图缓存", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            Text(
                "占用 ${formatBytes(cacheBytes)}（只存在 App 私有目录，不会写进下载目录）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    viewModel.clearThumbnails { size -> cacheBytes = size }
                }) { Text("清空缩略图缓存") }
                OutlinedButton(onClick = { viewModel.scan(incremental = false) }) { Text("全量重新扫描") }
            }

            HorizontalDivider(Modifier.padding(vertical = 16.dp))

            Text(
                "EHLocal 不会写入、改名、移动或删除下载目录里的任何文件。" +
                    "导出压缩包（CBZ / 纯图片 ZIP）是唯一的写操作，只写上面那个导出目录（默认 Download/EHLocal）；" +
                    "导入标签时只读你通过系统文件选择器选中的那个文件（绿e 的 eh.db / JSON），" +
                    "不会自己去翻绿e 的数据库目录。所有索引与缩略图都在 App 私有目录。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb)
    return String.format(Locale.US, "%.1f MB", kb / 1024.0)
}
