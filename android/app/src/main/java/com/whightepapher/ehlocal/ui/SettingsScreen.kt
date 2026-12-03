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
import com.whightepapher.ehlocal.data.AppSettings
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: LibraryViewModel,
    storageGranted: Boolean,
    onBack: () -> Unit,
    onRequestPermission: () -> Unit,
    onPickSaf: () -> Unit,
) {
    val rootPath by viewModel.rootPath.collectAsStateWithLifecycle()
    val proxy by viewModel.proxy.collectAsStateWithLifecycle()
    val safTree by viewModel.safTree.collectAsStateWithLifecycle()

    var rootDraft by rememberSaveable(rootPath) { mutableStateOf(rootPath) }
    var proxyDraft by rememberSaveable(proxy) { mutableStateOf(proxy) }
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
                "留空 = 直连。开着 Clash 的 TUN 模式时直连就能访问 e-hentai；" +
                    "分应用代理模式则填 http://127.0.0.1:7897。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    viewModel.saveSettings(rootDraft, proxyDraft)
                    onBack()
                }) { Text("保存") }
                OutlinedButton(onClick = {
                    rootDraft = AppSettings.DEFAULT_ROOT
                    proxyDraft = ""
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
                "EHLocal 是只读浏览器：不会写入、改名、移动或删除下载目录里的任何文件，" +
                    "也不会读写 EhViewer 的数据库。所有索引与缩略图都在 App 私有目录。",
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
