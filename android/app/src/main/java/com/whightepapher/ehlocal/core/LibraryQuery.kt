package com.whightepapher.ehlocal.core

/** 一条本地库记录（只读快照，UI 与过滤逻辑共用）。 */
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
) {
    val displayTitle: String
        get() = title?.takeIf { it.isNotBlank() }
            ?: titleJpn?.takeIf { it.isNotBlank() }
            ?: dirname

    val hasTags: Boolean get() = tagState == TAG_OK

    val webUrl: String?
        get() = token?.takeIf { it.isNotBlank() }?.let { "https://e-hentai.org/g/$gid/$it/" }

    private val searchBlob: String by lazy {
        buildString {
            append(title.orEmpty().lowercase()).append('\n')
            append(titleJpn.orEmpty().lowercase()).append('\n')
            for (tag in tags) {
                append(tag.key.lowercase()).append('\n')
                append(tag.name.lowercase()).append('\n')
            }
        }
    }

    fun matchesKeywords(keywords: List<String>): Boolean =
        keywords.all { searchBlob.contains(it) }

    fun hasTagIn(namespace: String, names: Collection<String>): Boolean =
        tags.any { it.namespace == namespace && it.name in names }

    fun hasTag(key: String): Boolean = tags.any { it.key == key }

    companion object {
        const val TAG_NONE = 0
        const val TAG_OK = 1
        const val TAG_FAILED = 2
    }
}

data class TagStat(val tag: TagRef, val count: Int)

/**
 * 检索条件：
 *  - [query] 空格分隔的关键词，全部命中（AND），范围 = 标题 / 日文标题 / 所有标签
 *  - [categories] 类型多选；空集合 = 不限制（界面上的“默认全选”）
 *  - [tags] 标签筛选：同一命名空间内 OR，跨命名空间 AND
 */
data class LibraryFilter(
    val query: String = "",
    val categories: Set<String> = emptySet(),
    val tags: Set<String> = emptySet(),
) {
    val keywords: List<String>
        get() = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }

    private val tagsByNamespace: Map<String, Set<String>> by lazy {
        tags.groupBy({ it.substringBefore(':', "") }, { it.substringAfter(':', it) })
            .mapValues { it.value.toSet() }
    }

    fun matches(item: LibraryItem): Boolean {
        if (categories.isNotEmpty() && item.category !in categories) return false
        if (keywords.isNotEmpty() && !item.matchesKeywords(keywords)) return false
        for ((namespace, names) in tagsByNamespace) {
            if (!item.hasTagIn(namespace, names)) return false
        }
        return true
    }
}

object LibraryQuery {

    fun apply(items: List<LibraryItem>, filter: LibraryFilter): List<LibraryItem> =
        items.filter(filter::matches)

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
