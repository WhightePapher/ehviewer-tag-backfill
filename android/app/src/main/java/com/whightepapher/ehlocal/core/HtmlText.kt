package com.whightepapher.ehlocal.core

/**
 * E-Hentai 的 gdata 接口返回的是 HTML 转义文本（`&#039;`、`&amp;` 等），
 * 入库/展示前统一还原。只处理数值实体与常见命名实体。
 */
object HtmlText {

    fun unescape(input: String): String {
        if ('&' !in input) return input
        val out = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (c == '&') {
                val semi = input.indexOf(';', i + 1)
                if (semi in (i + 2)..(i + 12)) {
                    val decoded = decodeEntity(input.substring(i + 1, semi))
                    if (decoded != null) {
                        out.append(decoded)
                        i = semi + 1
                        continue
                    }
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun decodeEntity(entity: String): String? = when {
        entity.startsWith("#x") || entity.startsWith("#X") ->
            entity.substring(2).toIntOrNull(16)?.let(::codePoint)
        entity.startsWith("#") ->
            entity.substring(1).toIntOrNull()?.let(::codePoint)
        else -> when (entity.lowercase()) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            "nbsp" -> "\u00A0"
            else -> null
        }
    }

    private fun codePoint(value: Int): String? {
        if (value <= 0 || value > 0x10FFFF) return null
        return try {
            String(Character.toChars(value))
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
