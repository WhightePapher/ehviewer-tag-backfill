package com.whightepapher.ehlocal.core

/**
 * 极小的 JSON 解析器，只覆盖 E-Hentai `gdata` 接口用到的结构
 * （对象 / 数组 / 字符串 / 数字 / 布尔 / null）。
 *
 * 不引第三方序列化库：APK 体积敏感，且纯 JVM 单测无需 Robolectric。
 */
object Json {

    fun parse(text: String): Any? = Parser(text).let { it.skipWhitespace(); it.readValue() }

    fun parseOrNull(text: String): Any? = try {
        parse(text)
    } catch (_: Exception) {
        null
    }

    fun obj(value: Any?): Map<String, Any?> = value as? Map<String, Any?> ?: emptyMap()

    fun array(value: Any?): List<Any?> = value as? List<Any?> ?: emptyList()

    fun string(value: Any?): String? = value as? String

    fun long(value: Any?): Long? = when (value) {
        is Double -> value.toLong()
        is String -> value.trim().toLongOrNull()
        is Boolean -> if (value) 1L else 0L
        else -> null
    }

    fun double(value: Any?): Double? = when (value) {
        is Double -> value
        is String -> value.trim().toDoubleOrNull()
        else -> null
    }

    private class Parser(private val text: String) {
        private var pos = 0

        fun skipWhitespace() {
            while (pos < text.length && text[pos].isWhitespace()) pos++
        }

        fun readValue(): Any? {
            skipWhitespace()
            if (pos >= text.length) fail("unexpected end of input")
            return when (val c = text[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> { expect("true"); true }
                'f' -> { expect("false"); false }
                'n' -> { expect("null"); null }
                else -> if (c == '-' || c.isDigit()) readNumber() else fail("unexpected '$c'")
            }
        }

        private fun readObject(): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            pos++ // {
            skipWhitespace()
            if (pos < text.length && text[pos] == '}') { pos++; return map }
            while (true) {
                skipWhitespace()
                if (pos >= text.length || text[pos] != '"') fail("expected object key")
                val key = readString()
                skipWhitespace()
                if (pos >= text.length || text[pos] != ':') fail("expected ':'")
                pos++
                map[key] = readValue()
                skipWhitespace()
                if (pos >= text.length) fail("unterminated object")
                when (text[pos]) {
                    ',' -> pos++
                    '}' -> { pos++; return map }
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        private fun readArray(): List<Any?> {
            val list = ArrayList<Any?>()
            pos++ // [
            skipWhitespace()
            if (pos < text.length && text[pos] == ']') { pos++; return list }
            while (true) {
                list.add(readValue())
                skipWhitespace()
                if (pos >= text.length) fail("unterminated array")
                when (text[pos]) {
                    ',' -> pos++
                    ']' -> { pos++; return list }
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        private fun readString(): String {
            pos++ // opening quote
            val sb = StringBuilder()
            while (pos < text.length) {
                val c = text[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= text.length) fail("unterminated escape")
                        when (val e = text[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > text.length) fail("bad unicode escape")
                                val hex = text.substring(pos, pos + 4)
                                pos += 4
                                val code = hex.toIntOrNull(16) ?: fail("bad unicode escape")
                                sb.append(code.toChar())
                            }
                            else -> fail("bad escape '\\$e'")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            fail("unterminated string")
        }

        private fun readNumber(): Double {
            val start = pos
            if (pos < text.length && text[pos] == '-') pos++
            while (pos < text.length && (text[pos].isDigit() || text[pos] in ".eE+-")) pos++
            return text.substring(start, pos).toDoubleOrNull() ?: fail("bad number")
        }

        private fun expect(literal: String) {
            if (!text.startsWith(literal, pos)) fail("expected $literal")
            pos += literal.length
        }

        private fun fail(message: String): Nothing =
            throw IllegalArgumentException("JSON: $message at $pos")
    }
}
