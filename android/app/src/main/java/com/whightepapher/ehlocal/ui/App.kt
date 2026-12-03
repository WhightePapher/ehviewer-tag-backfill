package com.whightepapher.ehlocal.ui

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.whightepapher.ehlocal.data.StorageAccess

private const val SCREEN_LIBRARY = "library"
private const val SCREEN_SETTINGS = "settings"

@Composable
fun EhlocalRoot() {
    val viewModel: LibraryViewModel = viewModel()
    val context = LocalContext.current
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val safTree by viewModel.safTree.collectAsStateWithLifecycle()

    var screen by rememberSaveable { mutableStateOf(SCREEN_LIBRARY) }
    var permissionEpoch by remember { mutableIntStateOf(0) }

    // 从系统设置回来后重新检查一次权限
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permissionEpoch++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val storageGranted = remember(permissionEpoch, safTree) {
        safTree != null || StorageAccess.hasAllFilesAccess(context)
    }

    val settingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { permissionEpoch++ }

    val readPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { permissionEpoch++ }

    val safLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            viewModel.useSaf(uri)
            viewModel.scan(incremental = false)
        }
    }

    val requestPermission: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // 先试「本应用」的授权页，OEM 没有这个入口时退到系统列表页
            val candidates = listOf(
                StorageAccess.allFilesSettingsIntent(context),
                StorageAccess.allFilesSettingsListIntent(context),
            )
            var launched = false
            for (intent in candidates) {
                try {
                    settingsLauncher.launch(intent)
                    launched = true
                    break
                } catch (_: Exception) {
                    // 换下一个入口
                }
            }
            if (!launched) {
                Toast.makeText(
                    context,
                    "打不开系统授权页，请到「设置 → 应用 → 特殊权限 → 所有文件访问」手动开启",
                    Toast.LENGTH_LONG,
                ).show()
            }
        } else {
            readPermissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    val pickSaf: () -> Unit = { safLauncher.launch(null) }

    // 首次授权后自动全量扫描一次（数据库为空时）
    LaunchedEffect(storageGranted, stats.total) {
        if (storageGranted && stats.total == 0) {
            viewModel.scan(incremental = false)
        }
    }

    when (screen) {
        SCREEN_SETTINGS -> SettingsScreen(
            viewModel = viewModel,
            storageGranted = storageGranted,
            onBack = { screen = SCREEN_LIBRARY },
            onRequestPermission = requestPermission,
            onPickSaf = pickSaf,
        )

        else -> LibraryScreen(
            viewModel = viewModel,
            storageGranted = storageGranted,
            onRequestPermission = requestPermission,
            onPickSaf = pickSaf,
            onOpenSettings = { screen = SCREEN_SETTINGS },
        )
    }
}
