package com.whightepapher.ehlocal

import com.whightepapher.ehlocal.core.LibraryFilter
import com.whightepapher.ehlocal.core.LibraryItem
import com.whightepapher.ehlocal.core.LibraryQuery
import com.whightepapher.ehlocal.core.TagRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 组合期不再算派生字符串，所以这些字段必须在构造时就正确 —— 这里把规则钉住。
 */
class LibraryItemDerivedTest {

    private fun item(
        dirname: String = "1000533-some-dir",
        title: String? = null,
        titleJpn: String? = null,
        token: String? = "abc123",
        pages: Int? = 42,
        tags: List<String> = emptyList(),
    ) = LibraryItem(
        dirname = dirname,
        gid = 1000533L,
        token = token,
        pages = pages,
        source = ".ehviewer",
        coverRef = "/sdcard/EHViewer/download/$dirname/0001.jpg",
        title = title,
        titleJpn = titleJpn,
        category = "Doujinshi",
        tags = TagRef.parseAll(tags),
        tagState = LibraryItem.TAG_OK,
        tagError = null,
    )

    @Test
    fun `display title prefers english title`() {
        val entry = item(title = "Big Breasts Paradise", titleJpn = "巨乳楽園")
        assertEquals("Big Breasts Paradise", entry.displayTitle)
        assertEquals("B", entry.initial)
    }

    @Test
    fun `display title falls back to japanese title then dirname`() {
        assertEquals("巨乳楽園", item(titleJpn = "巨乳楽園").displayTitle)
        assertEquals("1000533-some-dir", item().displayTitle)
    }

    @Test
    fun `blank titles are treated as missing`() {
        val entry = item(title = "   ", titleJpn = "", dirname = "fallback-dir")
        assertEquals("fallback-dir", entry.displayTitle)
        assertEquals("f", entry.initial)
    }

    @Test
    fun `subtitle is the precomputed page label`() {
        assertEquals("42 页", item(pages = 42).subtitle)
        assertEquals("", item(pages = null).subtitle)
    }

    @Test
    fun `web url needs a real token`() {
        assertEquals("https://e-hentai.org/g/1000533/abc123/", item().webUrl)
        assertNull(item(token = "").webUrl)
        assertNull(item(token = null).webUrl)
    }

    @Test
    fun `precomputed search data keeps filter semantics`() {
        val library = listOf(
            item(dirname = "a", title = "Touhou Chronicle", tags = listOf("parody:touhou project")),
            item(dirname = "b", title = "Quiet Life", tags = listOf("male:solo")),
        )
        assertEquals(
            listOf("a"),
            LibraryQuery.apply(library, LibraryFilter(query = "touhou")).map { it.dirname },
        )
        assertEquals(
            listOf("b"),
            LibraryQuery.apply(library, LibraryFilter(query = "solo")).map { it.dirname },
        )
    }

    @Test
    fun `copy keeps derived fields consistent`() {
        val base = item(title = "Original")
        val copy = base.copy(title = "Renamed")
        assertEquals("Renamed", copy.displayTitle)
        assertEquals("R", copy.initial)
        assertTrue(copy.webUrl!!.startsWith("https://e-hentai.org/g/1000533/"))
    }
}
