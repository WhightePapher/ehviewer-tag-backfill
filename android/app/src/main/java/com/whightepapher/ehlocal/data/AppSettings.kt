package com.whightepapher.ehlocal.data

import android.content.Context

/** 轻量设置：下载根目录 / 可选 HTTP 代理 / SAF 目录授权。 */
class AppSettings(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var rootPath: String
        get() = prefs.getString(KEY_ROOT, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_ROOT
        set(value) {
            val normalized = value.trim().ifBlank { DEFAULT_ROOT }
            prefs.edit().putString(KEY_ROOT, normalized).apply()
        }

    var proxy: String
        get() = prefs.getString(KEY_PROXY, null).orEmpty()
        set(value) = prefs.edit().putString(KEY_PROXY, value.trim()).apply()

    var treeUri: String?
        get() = prefs.getString(KEY_TREE, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().apply { if (value.isNullOrBlank()) remove(KEY_TREE) else putString(KEY_TREE, value) }.apply()
        }

    /** 有 SAF 目录授权时优先走 SAF（用户拒绝了「所有文件访问」时的回退路径）。 */
    val useSaf: Boolean get() = !treeUri.isNullOrBlank()

    companion object {
        private const val PREFS = "ehlocal"
        private const val KEY_ROOT = "root_path"
        private const val KEY_PROXY = "proxy"
        private const val KEY_TREE = "tree_uri"

        const val DEFAULT_ROOT = "/sdcard/EHViewer/download"
        const val DEFAULT_PROXY = "http://127.0.0.1:7897"
    }
}
