package com.whightepapher.ehlocal.core

/** `命名空间:标签名`，与 gdata 里的标签字符串一一对应。 */
data class TagRef(val namespace: String, val name: String) {

    val key: String
        get() = if (namespace.isEmpty()) name else "$namespace:$name"

    override fun toString(): String = key

    companion object {
        private const val STORAGE_SEPARATOR = '\n'

        fun parse(raw: String): TagRef? {
            val text = HtmlText.unescape(raw).trim()
            if (text.isEmpty()) return null
            val colon = text.indexOf(':')
            return if (colon <= 0 || colon == text.length - 1) {
                TagRef("other", text)
            } else {
                TagRef(text.substring(0, colon).trim(), text.substring(colon + 1).trim())
            }
        }

        fun parseAll(raw: List<String>): List<TagRef> = raw.mapNotNull(::parse)

        /** 数据库存储：一行一个 `ns:name`。 */
        fun encode(tags: List<TagRef>): String = tags.joinToString(STORAGE_SEPARATOR.toString()) { it.key }

        fun decode(stored: String?): List<TagRef> =
            stored.orEmpty().split(STORAGE_SEPARATOR).mapNotNull { if (it.isBlank()) null else parse(it) }
    }
}

/** 界面里命名空间的分组顺序（未列出的排在最后）。 */
object Namespaces {
    val ORDER = listOf(
        "female", "parody", "character", "artist", "group", "language",
        "male", "mixed", "misc", "other", "reclass", "rows", "cosplayer",
    )

    fun rank(namespace: String): Int = ORDER.indexOf(namespace).let { if (it >= 0) it else ORDER.size }
}
