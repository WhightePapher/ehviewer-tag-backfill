package com.whightepapher.ehlocal.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File

/** 存储权限判定 / 引导（MANAGE_EXTERNAL_STORAGE → SAF 回退）。 */
object StorageAccess {

    fun hasAllFilesAccess(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
        }

    /** SAF 授权过就不需要 MANAGE_EXTERNAL_STORAGE。 */
    fun canRead(context: Context, settings: AppSettings): Boolean =
        settings.useSaf || hasAllFilesAccess(context)

    /** 「所有文件访问」授权页；部分 OEM 没有按应用的入口，调用方应继续尝试 [allFilesSettingsListIntent]。 */
    fun allFilesSettingsIntent(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            )
        } else {
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}"),
            )
        }

    /** 兜底：系统的「所有文件访问」列表页 / 应用详情页。 */
    fun allFilesSettingsListIntent(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        } else {
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}"),
            )
        }
}

/** 用系统图片查看器打开原图（只读 Uri，不复制、不改名）。 */
object Opener {

    fun openImage(context: Context, ref: String): Boolean {
        val uri = try {
            if (ref.startsWith("content://")) {
                Uri.parse(ref)
            } else {
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    File(ref).canonicalFile,
                )
            }
        } catch (e: Exception) {
            return false
        }
        val mime = mimeFor(ref)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            false
        }
    }

    fun mimeFor(ref: String): String = when (ref.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "avif" -> "image/avif"
        else -> "image/jpeg"
    }
}
