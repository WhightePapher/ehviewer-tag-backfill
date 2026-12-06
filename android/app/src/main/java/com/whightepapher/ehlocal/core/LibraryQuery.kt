package com.whightepapher.ehlocal.core

import androidx.compose.runtime.Immutable

/**
 * 一条本地库记录（只读快照，UI 与过滤逻辑共用）。
 *
 * 组合期会读的派生字符串（标题、副标题、首字、e 站链接、检索用的搜索串）全部在构造时算一次：
 * 构造发生在 DB 读取的 IO 线程上，滚动时不再做 take/trim/replace。
 * `@Immutable` 让 Compose 能跳过没变的卡片（[tags] 虽然是 List，但这条记录里只读不写）。
 */
@Immutable
data class LibraryItem(
    val dirname: String,
    val gid: Long,
    val token: String?,
    val pages: Int?,
    val source: String,
    val coverRef: String?,
    val title: String?,
    val titleJpn: String?,
    val category: String?,
    val tags: List<TagRef>,
    val tagState: Int,
    val tagError: String?,
    /** 目录 mtime（毫秒），主页「下载时间」排序用；老行迁移时从 dir_mtime 回填。 */
    val downloadedAt: Long = 0L,
) {
    val displayTitle: String = firstNonBlank(title, titleJpn) ?: dirname

    /** 标题占位符用的首字（没有封面时显示）。 */
    val initial: String = displayTitle.take(1).ifBlank { "#" }

    /** 卡片第二行右侧的页数文字，空串表示没有页数。 */
    val subtitle: String = pages?.let { "$it 页" }.orEmpty()

    val hasTags: Boolean get() = tagState == TAG_OK || tagState == TAG_IMPORTED

    /** 没有 `.ehviewer` 的书拿不到 token，永远拉不到标签 —— 列表里要标出来。 */
    val hasToken: Boolean = !token.isNullOrBlank()

    val webUrl: String? = firstNonBlank(token)?.let { "https://e-hentai.org/g/$gid/$it/" }

    /**
     * 检索用小写串，构造时拼一次（DB 读取在 IO 线程，过滤在 Dispatchers.Default）。
     * 只放标题和**标签名**：`female:...` 这种带命名空间的词走精确匹配，不靠这张串。
     */
    private val searchBlob: String = buildString {
        append(title.orEmpty().lowercase()).append('\n')
        append(titleJpn.orEmpty().lowercase()).append('\n')
        for (tag in tags) append(tag.name.lowercase()).append('\n')
    }

    fun matchesKeywords(keywords: List<String>): Boolean = keywords.all { matchesKeyword(it) }

    /**
     * 单个关键词：
     *  - 带冒号（`female:big breasts`）→ 按 `namespace:name` 精确匹配标签；
     *  - 不带冒号（`big breasts`）→ 标签名子串，或者标题 / 日文标题子串。
     *
     * 词怎么切由 [QueryLexicon] 决定：库里出现过的完整标签名不会被空格拆开。
     */
    fun matchesKeyword(keyword: String): Boolean {
        val token = keyword.trim().lowercase()
        if (token.isEmpty()) return true
        val colon = token.indexOf(':')
        if (colon > 0) {
            val namespace = token.substring(0, colon).trim()
            val name = token.substring(colon + 1).trim()
            if (name.isEmpty()) return false
            return tags.any { it.namespace.equals(namespace, true) && it.name.equals(name, true) }
        }
        return searchBlob.contains(token)
    }

    /** 选中的标签键（`ns:name`）是否在这一本里；命名空间为空时只比标签名。 */
    fun hasTagKey(key: String): Boolean {
        val colon = key.indexOf(':')
        val namespace = if (colon > 0) key.substring(0, colon).trim() else ""
        val name = (if (colon > 0) key.substring(colon + 1) else key).trim()
        if (name.isEmpty()) return false
        return tags.any {
            it.name.equals(name, true) && (namespace.isEmpty() || it.namespace.equals(namespace, true))
        }
    }

    fun hasTag(key: String): Boolean = tags.any { it.key == key }

    companion object {
        const val TAG_NONE = 0
        const val TAG_OK = 1
        const val TAG_FAILED = 2

        /** 从绿e（SXJ）的 eh.db / JSON 离线导入的标签；不再进 gdata 的待抓列表。 */
        const val TAG_IMPORTED = 3

        /**
         * 待重试：上一轮是连接类失败（代理没开 / 端口不对 / 超时 / DNS）。
         * 下次点「更新标签」会自动带上，不算「失败」。
         */
        const val TAG_RETRY = 4
    }
}

data class TagStat(val tag: TagRef, val count: Int)

/**
 * 标签面板（`female` / `parody` …）顶部的搜索框：**子串匹配、忽略大小写**。
 *
 * 空查询返回全部（清空输入 = 恢复全部）。只过滤面板里的子标签，
 * 不碰主界面的检索框 —— 主界面走的是 [LibraryQuery] 那套语义。
 */
object TagSearch {

    fun matches(name: String, query: String): Boolean {
        val text = query.trim()
        if (text.isEmpty()) return true
        return name.contains(text, ignoreCase = true)
    }

    fun apply(stats: List<TagStat>, query: String): List<TagStat> =
        if (query.isBlank()) stats else stats.filter { matches(it.tag.name, query) }
}

private fun firstNonBlank(vararg values: String?): String? =
    values.firstOrNull { !it.isNullOrBlank() }

/**
 * 标签匹配模式（筛选栏右侧的两段式开关，存 SharedPreferences `tagMatchMode`）。
 */
enum class TagMatchMode {
    /** 全部匹配：选中的每一个标签都要有；关键词里的每一个词都要命中。 */
    ALL,

    /** 任一匹配：任意一个标签命中即可；关键词任意一个命中即可。 */
    ANY;

    companion object {
        fun parse(raw: String?): TagMatchMode =
            if (raw.equals("any", true) || raw.equals("ANY", true)) ANY else ALL
    }
}

/**
 * 关键词切分：用当前库里出现过的标签名 / 标签键做**最长匹配**，
 * 含空格的标签（`big breasts`、`parody:touhou project`）不会被空格拆成两个词。
 *
 * 库里有 `female:big breasts` / `parody:touhou project` 时：
 *  - `big breasts`                               → ["big breasts"]
 *  - `female:big breasts touhou`                 → ["female:big breasts", "touhou"]
 *  - `female:big breasts parody:touhou project`  → 两个完整标签
 * 库里没有的词仍按空格切，保持原来「一个词 = 一个关键词」的搜索体验。
 */
class QueryLexicon private constructor(
    private val phrases: Set<String>,
    private val maxSpan: Int,
) {
    /** 词表为空（空库）时退化为按空格切。 */
    val isEmpty: Boolean get() = phrases.isEmpty()

    fun tokenize(query: String): List<String> {
        val text = query.trim().lowercase()
        if (text.isEmpty()) return emptyList()
        val words = text.split(WHITESPACE).filter { it.isNotEmpty() }
        if (words.size <= 1 || phrases.isEmpty()) return words
        val tokens = ArrayList<String>(words.size)
        var i = 0
        while (i < words.size) {
            var matched = 0
            var span = minOf(maxSpan, words.size - i)
            while (span >= 2) {
                if (phrases.contains(words.subList(i, i + span).joinToString(" "))) {
                    matched = span
                    break
                }
                span--
            }
            if (matched == 0) {
                tokens += words[i]
                i++
            } else {
                tokens += words.subList(i, i + matched).joinToString(" ")
                i += matched
            }
        }
        return tokens
    }

    companion object {
        private val WHITESPACE = Regex("\\s+")

        /** 最长可能命中的词数上限：标签名最多也就几个词，别为长输入做 O(n²) 枚举。 */
        private const val MAX_SPAN = 8

        val EMPTY = QueryLexicon(emptySet(), 1)

        fun of(items: List<LibraryItem>): QueryLexicon {
            if (items.isEmpty()) return EMPTY
            val phrases = HashSet<String>()
            var span = 1
            for (item in items) {
                for (tag in item.tags) {
                    val name = tag.name.lowercase()
                    if (name.isNotEmpty()) {
                        phrases += name
                        span = maxOf(span, wordsIn(name))
                    }
                    val key = tag.key.lowercase()
                    if (key.isNotEmpty() && key != name) {
                        phrases += key
                        span = maxOf(span, wordsIn(key))
                    }
                }
            }
            return if (phrases.isEmpty()) EMPTY else QueryLexicon(phrases, minOf(span, MAX_SPAN))
        }

        private fun wordsIn(text: String): Int = text.split(WHITESPACE).count { it.isNotEmpty() }
    }
}

/**
 * 检索条件：
 *  - [query] 关键词；按 [matchMode] 全部/任一命中，范围 = 标题 / 日文标题 / 标签名。
 *    切词用当前库的标签名做最长匹配（见 [QueryLexicon]），`big breasts` 不会被拆开。
 *  - [categories] 类型多选；空集合 = 不限制（界面上的“默认全选”）
 *  - [tags] 标签筛选（`ns:name`）；[matchMode] = ALL 时每个都要有，ANY 时有任一即可
 *  - 「标签块」和「关键词块」**之间**始终是 AND：两块各按各自模式组合后再取交集
 */
data class LibraryFilter(
    val query: String = "",
    val categories: Set<String> = emptySet(),
    val tags: Set<String> = emptySet(),
    val matchMode: TagMatchMode = TagMatchMode.ALL,
)

object LibraryQuery {

    fun apply(
        items: List<LibraryItem>,
        filter: LibraryFilter,
        lexicon: QueryLexicon = QueryLexicon.of(items),
    ): List<LibraryItem> {
        val keywords = lexicon.tokenize(filter.query)
        val selectedTags = filter.tags.map { it.trim() }.filter { it.isNotEmpty() }
        val matchAll = filter.matchMode == TagMatchMode.ALL
        return items.filter { item ->
            if (filter.categories.isNotEmpty() && item.category !in filter.categories) return@filter false
            val tagHit = when {
                selectedTags.isEmpty() -> true
                matchAll -> selectedTags.all { item.hasTagKey(it) }
                else -> selectedTags.any { item.hasTagKey(it) }
            }
            if (!tagHit) return@filter false
            when {
                keywords.isEmpty() -> true
                matchAll -> keywords.all { item.matchesKeyword(it) }
                else -> keywords.any { item.matchesKeyword(it) }
            }
        }
    }

    /** 各命名空间下的标签频次（降序，同频按名称）。 */
    fun tagCounts(items: List<LibraryItem>): Map<String, List<TagStat>> {
        val counts = HashMap<String, HashMap<String, Int>>()
        for (item in items) {
            for (tag in item.tags) {
                val bucket = counts.getOrPut(tag.namespace) { HashMap() }
                bucket[tag.name] = (bucket[tag.name] ?: 0) + 1
            }
        }
        return counts.entries
            .sortedBy { Namespaces.rank(it.key) }
            .associate { (namespace, bucket) ->
                namespace to bucket.entries
                    .map { TagStat(TagRef(namespace, it.key), it.value) }
                    .sortedWith(compareByDescending<TagStat> { it.count }.thenBy { it.tag.name })
            }
    }

    /** 类型（category）按库内出现频次降序。 */
    fun categoryCounts(items: List<LibraryItem>): List<Pair<String, Int>> =
        items.mapNotNull { it.category?.takeIf(String::isNotBlank) }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { it.key to it.value }
}
