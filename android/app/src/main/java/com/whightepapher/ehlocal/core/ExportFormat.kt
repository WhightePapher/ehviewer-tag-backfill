package com.whightepapher.ehlocal.core

/**
 * 导出格式（长按菜单两个入口 / 设置页「默认格式」/ 批量导出都读这里）。
 *
 * - [CBZ]：图片 + `ComicInfo.xml`，Komga / Mihon / Tachiyomi 认这个元数据。
 * - [ZIP]：**只有图片**，条目重排成 `00000001.<ext>` 起、无空号、无子目录前缀，
 *   专门给 EH（`moe.tarsin.ehviewer.cc`）的「导入本地压缩包」。
 *   EH 按包内条目数算页数，CBZ 里那枚 `ComicInfo.xml` 会被它多算一页，所以给 EH 用选 ZIP。
 *
 * 两种都是 ZIP 容器、不加密、STORED（不压缩），区别只在包内是否多一个 xml。
 */
enum class ExportFormat(
    /** 目标文件后缀，含点。 */
    val extension: String,
    /** 设置页/菜单里的短名。 */
    val label: String,
    /** 选择模式两段开关上的文字：比 [label] 长一点，一眼看出包里有什么。 */
    val pick: String,
    /** 一句话说明（UI 里就显示这段）。 */
    val hint: String,
) {
    CBZ(
        extension = ".cbz",
        label = "CBZ",
        pick = "CBZ 压缩包",
        hint = "图片 + ComicInfo.xml（Komga / Mihon 认元数据）",
    ),
    ZIP(
        extension = ".zip",
        label = "ZIP（纯图片）",
        pick = "纯图片 ZIP",
        hint = "只有图片、条目从 00000001 起连续编号；给 EH 导入本地压缩包用这个",
    ),
    ;

    companion object {
        /** 批量导出与单本菜单的默认值：CBZ（老用户行为不变）。 */
        val DEFAULT = CBZ

        /** SharedPreferences 存字符串（`cbz` / `zip`），以后加格式不会读错旧值。 */
        fun parse(raw: String?): ExportFormat =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}
