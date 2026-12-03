package com.whightepapher.ehlocal

import com.whightepapher.ehlocal.core.HtmlText
import com.whightepapher.ehlocal.core.Json
import com.whightepapher.ehlocal.core.SpiderInfoParser
import com.whightepapher.ehlocal.core.TagRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpiderInfoParserTest {

    // 与仓库根目录 tests/test_ehbackfill.py 的 fixture 完全一致
    private val v2 = """
        VERSION=2
        0
        1234567
        a1b2c3d4e5
        0
        0
        0
        20
        0 1111aaaa
        1 2222bbbb
    """.trimIndent()

    private val v1 = """
        0
        7654321
        deadbeef01
        0
        0
        12
        0 1111aaaa
    """.trimIndent()

    @Test
    fun `parses v2 spider info`() {
        val info = SpiderInfoParser.parse(v2)
        assertEquals(1234567L, info?.gid)
        assertEquals("a1b2c3d4e5", info?.token)
        assertEquals(20, info?.pages)
        assertEquals(2, info?.version)
    }

    // 真机导出的真实 .ehviewer（gid 1000533，24 页），头是 `VERSION2` 无等号
    private val v2RealDevice = """
        VERSION2
        00000017
        1000533
        5bb16c3617
        1
        2
        20
        24
        0 500f950d69
        1 d77d0589af
    """.trimIndent()

    @Test
    fun `parses real device v2 head without equals sign`() {
        val info = SpiderInfoParser.parse(v2RealDevice)
        assertEquals(1000533L, info?.gid)
        assertEquals("5bb16c3617", info?.token)
        assertEquals(24, info?.pages)
        assertEquals(2, info?.version)
    }

    @Test
    fun `rejects unknown version without equals sign`() {
        val v3 = v2RealDevice.replaceFirst("VERSION2", "VERSION3")
        assertNull(SpiderInfoParser.parse(v3))
    }

    @Test
    fun `parses v1 spider info`() {
        val info = SpiderInfoParser.parse(v1)
        assertEquals(7654321L, info?.gid)
        assertEquals("deadbeef01", info?.token)
        assertEquals(12, info?.pages)
        assertEquals(1, info?.version)
    }

    @Test
    fun `rejects garbage`() {
        assertNull(SpiderInfoParser.parse("not a spider info"))
        assertNull(SpiderInfoParser.parse(""))
        assertNull(SpiderInfoParser.parse("VERSION=3\n0\n123\ntok\n"))
    }

    @Test
    fun `rejects blank token so caller falls back to dirname`() {
        val noToken = "VERSION=2\n0\n1234567\n\n0\n0\n0\n20\n"
        assertNull(SpiderInfoParser.parse(noToken))
    }

    @Test
    fun `keeps gid when pages line is broken`() {
        val brokenPages = "VERSION=2\n0\n1234567\ntok123\n0\n0\n0\nnot-a-number\n"
        val info = SpiderInfoParser.parse(brokenPages)
        assertEquals(1234567L, info?.gid)
        assertNull(info?.pages)
    }

    @Test
    fun `dirname fallback extracts gid`() {
        assertEquals(1234567L, SpiderInfoParser.gidFromDirName("1234567-Some Doujin"))
        assertEquals(123L, SpiderInfoParser.gidFromDirName("123-x"))
        assertNull(SpiderInfoParser.gidFromDirName("12-too-short"))
        assertNull(SpiderInfoParser.gidFromDirName("no-gid-here"))
    }

    @Test
    fun `handles CRLF line endings`() {
        val crlf = "VERSION=2\r\n0\r\n4242\r\nabc\r\n0\r\n0\r\n0\r\n7\r\n"
        val info = SpiderInfoParser.parse(crlf)
        assertEquals(4242L, info?.gid)
        assertEquals("abc", info?.token)
        assertEquals(7, info?.pages)
    }
}

class HtmlTextTest {

    @Test
    fun `unescapes numeric and named entities`() {
        assertEquals("Artist's Work", HtmlText.unescape("Artist&#039;s Work"))
        assertEquals("A & B", HtmlText.unescape("A &amp; B"))
        assertEquals("\"quoted\"", HtmlText.unescape("&quot;quoted&quot;"))
        assertEquals("x<y>z", HtmlText.unescape("x&lt;y&gt;z"))
        assertEquals("\u4e2d", HtmlText.unescape("&#20013;"))
        assertEquals("\u4e2d", HtmlText.unescape("&#x4e2d;"))
    }

    @Test
    fun `leaves unknown entities untouched`() {
        assertEquals("&unknown;", HtmlText.unescape("&unknown;"))
        assertEquals("plain", HtmlText.unescape("plain"))
    }
}

class TagRefTest {

    @Test
    fun `splits namespace and name`() {
        assertEquals(TagRef("female", "big breasts"), TagRef.parse("female:big breasts"))
        assertEquals("female:big breasts", TagRef.parse("female:big breasts")?.key)
    }

    @Test
    fun `unescapes names`() {
        assertEquals("artist:someone's", TagRef.parse("artist:someone&#039;s")?.key)
    }

    @Test
    fun `tags without namespace go to other`() {
        assertEquals(TagRef("other", "solo"), TagRef.parse("solo"))
    }

    @Test
    fun `encode and decode round trip`() {
        val tags = listOf(TagRef("female", "big breasts"), TagRef("parody", "touhou project"))
        assertEquals(tags, TagRef.decode(TagRef.encode(tags)))
    }
}

class JsonTest {

    @Test
    fun `parses nested gdata shape`() {
        val text = """{"gmetadata":[{"gid":123,"title":"A\u0027B","tags":["female:big breasts"],"filecount":20}]}"""
        val root = Json.obj(Json.parse(text))
        val list = Json.array(root["gmetadata"])
        assertEquals(1, list.size)
        val item = Json.obj(list[0])
        assertEquals(123L, Json.long(item["gid"]))
        assertEquals("A'B", Json.string(item["title"]))
        assertEquals(listOf("female:big breasts"), Json.array(item["tags"]).mapNotNull(Json::string))
    }

    @Test
    fun `returns null for malformed json`() {
        assertNull(Json.parseOrNull("{\"a\":}"))
        assertNull(Json.parseOrNull("<html>blocked</html>"))
    }

    @Test
    fun `parses escaped unicode and nested arrays`() {
        val value = Json.parse("""{"a":[[1,"x"],[2,"y"]],"b":true,"c":null}""")
        val obj = Json.obj(value)
        val pairs = Json.array(obj["a"])
        assertEquals(2, pairs.size)
        assertEquals(2L, Json.long(Json.array(pairs[1])[0]))
        assertTrue(obj["b"] as Boolean)
    }
}
