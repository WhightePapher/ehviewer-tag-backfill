package com.whightepapher.ehlocal.data

import android.content.Context
import com.whightepapher.ehlocal.core.ExportFormat
import com.whightepapher.ehlocal.core.SortOrder
import com.whightepapher.ehlocal.core.TagMatchMode

/** 轻量设置：下载根目录 / 可选 HTTP 代理 / SAF 目录授权 / 限流冷却期 / 标签匹配模式。 */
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

    /** CBZ 导出的默认目录（没有 SAF 导出目录时用），默认 `/sdcard/Download/EHLocal`。 */
    var exportDirPath: String
        get() = prefs.getString(KEY_EXPORT_DIR, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_EXPORT_DIR
        set(value) {
            val normalized = value.trim().ifBlank { DEFAULT_EXPORT_DIR }
            prefs.edit().putString(KEY_EXPORT_DIR, normalized).apply()
        }

    /** 用户上次用 SAF 选的导出目录；有就优先写到那里（导出本身不再弹选择框）。 */
    var exportTreeUri: String?
        get() = prefs.getString(KEY_EXPORT_TREE, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove(KEY_EXPORT_TREE) else putString(KEY_EXPORT_TREE, value)
            }.apply()
        }

    /**
     * 被 e-hentai 限流后的冷却截止时间（epoch millis，0 = 没有冷却）。
     * 从限流页的 `The ban expires in X hours Y minutes` 解析出来，冷却期内一个请求都不发。
     */
    var cooldownUntil: Long
        get() = prefs.getLong(KEY_COOLDOWN, 0L)
        set(value) = prefs.edit().putLong(KEY_COOLDOWN, value.coerceAtLeast(0L)).apply()

    fun clearCooldown() {
        prefs.edit().remove(KEY_COOLDOWN).apply()
    }

    /**
     * 标签匹配模式：默认「全部匹配」（交集），可切「任一匹配」（并集）。
     * 存字符串而不是序号，以后加模式不会读错旧值。
     */
    var tagMatchMode: TagMatchMode
        get() = TagMatchMode.parse(prefs.getString(KEY_TAG_MATCH, null))
        set(value) = prefs.edit().putString(KEY_TAG_MATCH, value.name.lowercase()).apply()

    /**
     * 批量导出的默认格式：CBZ / ZIP（纯图片）二选一，默认 CBZ。
     * 单本长按菜单里两项并列，不受这个设置影响。
     */
    var exportFormat: ExportFormat
        get() = ExportFormat.parse(prefs.getString(KEY_EXPORT_FORMAT, null))
        set(value) = prefs.edit().putString(KEY_EXPORT_FORMAT, value.name.lowercase()).apply()

    /**
     * 筛选面板是否展开。默认折叠：搜索框下面只留一条扁筛选栏，把屏幕让给封面网格。
     * 用户手动展开/收起后记住，下次启动保持（验收项 3）。
     */
    var filterPanelExpanded: Boolean
        get() = prefs.getBoolean(KEY_FILTER_PANEL, false)
        set(value) = prefs.edit().putBoolean(KEY_FILTER_PANEL, value).apply()

    /**
     * 主页排序键，存名字（不是序号），加新选项不会读错旧值。
     * 默认「下载时间 新→旧」——刚下完的书要能立刻出现在首屏。
     */
    var sortOrder: SortOrder
        get() = SortOrder.parse(prefs.getString(KEY_SORT_ORDER, null))
        set(value) = prefs.edit().putString(KEY_SORT_ORDER, value.name.lowercase()).apply()

    /** 有 SAF 目录授权时优先走 SAF（用户拒绝了「所有文件访问」时的回退路径）。 */
    val useSaf: Boolean get() = !treeUri.isNullOrBlank()

    companion object {
        private const val PREFS = "ehlocal"
        private const val KEY_ROOT = "root_path"
        private const val KEY_PROXY = "proxy"
        private const val KEY_TREE = "tree_uri"
        private const val KEY_EXPORT_DIR = "export_dir"
        private const val KEY_EXPORT_TREE = "export_tree_uri"
        private const val KEY_COOLDOWN = "cooldown_until"
        private const val KEY_TAG_MATCH = "tagMatchMode"
        private const val KEY_FILTER_PANEL = "filterPanelExpanded"
        private const val KEY_EXPORT_FORMAT = "exportFormat"
        private const val KEY_SORT_ORDER = "sortOrder"

        const val DEFAULT_ROOT = "/sdcard/EHViewer/download"

        /** 导出默认落在 Download/EHLocal：文件管理器里直接能看到，拔卡/拷走都方便。 */
        const val DEFAULT_EXPORT_DIR = "/sdcard/Download/EHLocal"

        /** Clash Meta / Clash for Android 的混合端口。 */
        const val DEFAULT_PROXY = "http://127.0.0.1:7890"

        const val PROXY_HINT =
            "Clash Meta / Clash for Android 一般是 http://127.0.0.1:7890；" +
                "Clash Verge / 部分电脑客户端是 7897。留空 = 直连。"
    }
}
