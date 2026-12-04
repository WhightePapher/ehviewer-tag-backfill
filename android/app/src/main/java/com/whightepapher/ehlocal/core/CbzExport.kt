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
     * 超长标题在哪里断开，**顺序即优先级**：空格 → `]` → `)` → `】` → `-` → `_`。
     * 空白放在最前是因为「断开词」比「断开括号」更自然；括号类留在后面兜住
     * `... [Chi` 这种半截方括号。
     */
    private val BOUNDARIES = listOf(' ', ']', ')', '】', '-', '_')

    /** 截断后要抹掉的尾部字符：空白 + 分隔符 + 悬空的开括号。 */
    private fun isTailJunk(ch: Char): Boolean =
        ch.isWhitespace() || ch == '-' || ch == '_' || ch == '.' || ch == ',' || ch == ';' ||
            ch == '(' || ch == '[' || ch == '【' || ch == '（'

    /**
     * 第 1、2 步：非法字符 `/ \ : * ? " < > |` 与控制字符换成 `_`，
     * 连续空白压成一个空格，去掉首尾空白与尾部多余的 `.`。
     *
     * 只剩 `_` / `.` / 空格（原标题全是非法字符）时返回空串 —— 这种名字没有信息，
     * 交给 gid 兜底，不要留个 `___` 给用户。
     */
    fun cleanTitle(raw: String?): String {
        val text = raw.orEmpty()
        val sb = StringBuilder(text.length)
        var lastSpace = false
        for (ch in text) {
            // 换行/制表/全角空格都是空白，先压成空格；剩下的控制字符（\u0001 之类）才换 `_`
            val out = when {
                ch.isWhitespace() -> ' '
                ch in ILLEGAL -> '_'
                ch.code < 0x20 || ch.code == 0x7F -> '_'
                else -> ch
            }
            if (out.isWhitespace()) {
                if (!lastSpace) sb.append(' ')
                lastSpace = true
            } else {
                sb.append(out)
                lastSpace = false
            }
        }
        val trimmed = sb.toString().trim().trimEnd('.').trim()
        return if (trimmed.all { it == '_' || it == '.' || it == ' ' }) "" else trimmed
    }

    /**
     * 第 3、4 步：超过 [max] 个字符时，在 [BOUNDARIES] 里按优先级找最后一个边界字符，
     * 在那里断开（括号类保留边界字符本身，空格则直接丢掉）；
     * 一个边界都没有才硬切 [max]。切完再去掉尾部空白 / 分隔符 / 悬空开括号，
     * 所以不会留下 `... [Chi` 这种半截括号。
     */
    fun truncateAtBoundary(title: String, max: Int = MAX_TITLE_CHARS): String {
        if (max <= 0) return ""
        if (title.length <= max) return title
        val cut = boundaryCut(title, max)
        return trimTail(title.substring(0, cut))
    }

    private fun boundaryCut(text: String, max: Int): Int {
        for (boundary in BOUNDARIES) {
            val index = text.lastIndexOf(boundary, max - 1)
            if (index < 0) continue
            // `]` `)` `】` 是闭合符号，留着它们；空格只作为断点，不带进文件名。
            val cut = if (boundary == ' ') index else index + 1
            if (cut > 0) return cut
        }
        var cut = max.coerceAtMost(text.length)
        // 硬切时别把代理对（emoji）劈成两半，否则文件名会出现乱码方块。
        if (cut > 1 && Character.isHighSurrogate(text[cut - 1])) cut -= 1
        return cut
    }

    private fun trimTail(text: String): String {
        var end = text.length
        while (end > 0 && isTailJunk(text[end - 1])) end--
        return text.substring(0, end).trim()
    }

    /** 清洗 + 边界截断后的标题（可能为空串，表示只能用 gid）。 */
    fun sanitizeTitle(raw: String?): String = truncateAtBoundary(cleanTitle(raw))

    /**
     * `<gid>-<标题><ext>`；标题清洗后为空就只留 `<gid><ext>`。
     * [extension] 默认 `.cbz`，纯图片 ZIP 传 `.zip`（两种包只差后缀与包内是否多一个 xml）。
     */
    fun baseName(gid: Long, title: String?, extension: String = EXTENSION): String {
        val clean = sanitizeTitle(title)
        return if (clean.isEmpty()) "$gid$extension" else "$gid-$clean$extension"
    }

    /**
     * 目标目录里已有同名文件时怎么办：
     *  - 没有 → 直接用；
     *  - 同名的前缀就是这本的 gid（重复导出同一本）→ 仍然用它，导出覆盖并在结果里说「已覆盖」；
     *  - 别的书撞了名字 → 依次尝试 ` (2)`、` (3)`…，绝不覆盖别人的文件。
     */
    fun planName(
        gid: Long,
        title: String?,
        existing: Set<String>,
        extension: String = EXTENSION,
    ): String {
        val base = baseName(gid, title, extension)
        if (base !in existing) return base
        if (base.startsWith("$gid-") || base == "$gid$extension") return base
        return numbered(base, existing, extension)
    }

    /** `xxx.cbz` → `xxx (2).cbz`、`xxx (3).cbz`… 取第一个不冲突的。 */
    fun numbered(base: String, existing: Set<String>, extension: String = EXTENSION): String {
        val stem = base.removeSuffix(extension)
        var index = 2
        while (true) {
            val candidate = "$stem ($index)$extension"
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

/** 纯图片 ZIP 的一个条目：源文件名 → 包内条目名。 */
data class ZipImage(val sourceName: String, val entryName: String)

/**
 * 纯图片 ZIP 的包内条目：解开只有图片，没有任何 xml / 隐藏文件 / 目录条目。
 *
 * 条目名强制重排成 `00000001.<ext>`（**8 位补零**），扩展名沿用源文件名里的那一段（大小写也不动）。
 * EH 的「导入本地压缩包」是按包内条目顺序认页数的：编号连续、无空号、无子目录前缀，
 * 页数才等于条目数、翻页顺序才对。
 */
object ZipImages {

    /** 补零位数：`00000001`，够 9999 万页。 */
    const val DIGITS = 8

    /** 第 [index] 页（1 起）的条目名：`00000001.jpg`。 */
    fun entryName(index: Int, sourceName: String): String {
        val ext = sourceName.substringAfterLast('.', "")
        return index.toString().padStart(DIGITS, '0') + "." + ext
    }

    /** 按文件名升序重排，返回源名 → 条目名。 */
    fun numbered(sourceNames: List<String>): List<ZipImage> =
        sourceNames.sorted().mapIndexed { index, name -> ZipImage(name, entryName(index + 1, name)) }

    /** 过滤（只图片、跳过隐藏文件/子目录）+ 排序 + 重排，导出流程直接用这个。 */
    fun select(entries: List<DirEntry>): List<ZipImage> = numbered(CbzImages.select(entries))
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
