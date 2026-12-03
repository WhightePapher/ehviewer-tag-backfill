package com.whightepapher.ehlocal.core

/**
 * 导出一本漫画为 CBZ 的纯逻辑：文件名清洗 / 图片筛选排序 / ComicInfo.xml 生成。
 *
 * 这里不碰 Android（没有 File、Uri、Context），JVM 单测直接跑；
 * 真正的磁盘/SAF 读写与状态机在 `data/CbzExporter.kt`，zip 写入在 [CbzWriter]。
 */
object CbzNames {

    /** 目标文件名固定后缀。 */
    const val EXTENSION = ".cbz"

    /** 标题正文最多保留的字符数（不含 `<gid>-` 与 `.cbz`）。 */
    const val MAX_TITLE_CHARS = 80

    /** FAT/exFAT、Windows 与 SAF 都不喜欢的字符。 */
    private const val ILLEGAL = "/\\:*?\"<>|"

    /**
     * 标题清洗：去掉 `/ \ : * ? " < > |`、所有控制字符（含换行/制表），
     * 截到 [MAX_TITLE_CHARS] 个字符并去掉首尾空白。
     */
    fun sanitizeTitle(raw: String?): String {
        val text = raw.orEmpty()
        val sb = StringBuilder(text.length)
        for (ch in text) {
            if (ch in ILLEGAL) continue
            if (ch.code < 0x20 || ch.code == 0x7F) continue
            sb.append(ch)
        }
        return sb.toString().trim().take(MAX_TITLE_CHARS).trim()
    }

    /** `<gid>-<标题>.cbz`；标题清洗后为空就只留 `<gid>.cbz`。 */
    fun baseName(gid: Long, title: String?): String {
        val clean = sanitizeTitle(title)
        return if (clean.isEmpty()) "$gid$EXTENSION" else "$gid-$clean$EXTENSION"
    }

    /**
     * 目标目录里已有同名文件时怎么办：
     *  - 没有 → 直接用；
     *  - 同名的前缀就是这本的 gid（重复导出同一本）→ 仍然用它，导出覆盖并在结果里说「已覆盖」；
     *  - 别的书撞了名字 → 依次尝试 ` (2)`、` (3)`…，绝不覆盖别人的文件。
     */
    fun planName(gid: Long, title: String?, existing: Set<String>): String {
        val base = baseName(gid, title)
        if (base !in existing) return base
        if (base.startsWith("$gid-") || base == "$gid$EXTENSION") return base
        return numbered(base, existing)
    }

    /** `xxx.cbz` → `xxx (2).cbz`、`xxx (3).cbz`… 取第一个不冲突的。 */
    fun numbered(base: String, existing: Set<String>): String {
        val stem = base.removeSuffix(EXTENSION)
        var index = 2
        while (true) {
            val candidate = "$stem ($index)$EXTENSION"
            if (candidate !in existing) return candidate
            index++
        }
    }
}

/** 目录里的一个条目：只需要名字 + 是不是子目录，方便单测造样本。 */
data class DirEntry(val name: String, val isDirectory: Boolean = false)

object CbzImages {

    /** 只打包这几种；比较时忽略大小写（`.JPG` 也算）。 */
    val EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

    /** 隐藏文件（`.ehviewer`、`.nomedia`）一律不打包。 */
    fun isImageName(name: String): Boolean {
        if (name.isEmpty() || name.startsWith(".")) return false
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in EXTENSIONS
    }

    /**
     * 过滤 + 排序：跳过子目录、隐藏文件、非图片；剩下的按文件名升序
     * （绿e 存的是 `00000001.webp`，字典序就是页序）。
     */
    fun select(entries: List<DirEntry>): List<String> =
        entries.asSequence()
            .filter { !it.isDirectory && isImageName(it.name) }
            .map { it.name }
            .sorted()
            .toList()
}

/**
 * `ComicInfo.xml`：Komga / Tachiyomi / Mihon 都认这个文件名。
 * 字段全部来自本地库已有的数据，不额外联网。
 */
object ComicInfo {

    const val FILE_NAME = "ComicInfo.xml"

    const val NOTES = "Exported by EHLocal"

    /** XML 文本转义：`& < > " '`。 */
    fun escape(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /** `<SIMPLE_LANGUAGE=ZH>` 的等价物：标签里有 `language:chinese`。 */
    fun hasChineseLanguage(tags: List<TagRef>): Boolean =
        tags.any { it.namespace == "language" && it.name.equals("chinese", ignoreCase = true) }

    /** 标签拼成 `ns:name, ns:name`（数据库里是换行分隔的 `ns:name`）。 */
    fun tagsText(tags: List<TagRef>): String =
        tags.joinToString(", ") { it.key.trim() }.trim()

    fun build(
        title: String,
        titleJpn: String?,
        category: String?,
        tags: List<TagRef>,
        pageCount: Int,
        languageZh: Boolean = hasChineseLanguage(tags),
    ): String {
        val sb = StringBuilder(512)
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        sb.append("<ComicInfo>\n")
        appendElement(sb, "Title", title.ifBlank { "Untitled" })
        titleJpn?.takeIf { it.isNotBlank() }?.let { appendElement(sb, "Series", it) }
        category?.takeIf { it.isNotBlank() }?.let { appendElement(sb, "Genre", it) }
        tagsText(tags).takeIf { it.isNotEmpty() }?.let { appendElement(sb, "Tags", it) }
        appendElement(sb, "PageCount", pageCount.toString())
        if (languageZh) appendElement(sb, "LanguageISO", "zh")
        appendElement(sb, "Notes", NOTES)
        sb.append("</ComicInfo>\n")
        return sb.toString()
    }

    private fun appendElement(sb: StringBuilder, name: String, value: String) {
        sb.append("  <").append(name).append('>')
        sb.append(escape(value))
        sb.append("</").append(name).append(">\n")
    }
}
