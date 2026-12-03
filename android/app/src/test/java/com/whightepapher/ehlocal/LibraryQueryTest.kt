package com.whightepapher.ehlocal

import com.whightepapher.ehlocal.core.LibraryFilter
import com.whightepapher.ehlocal.core.LibraryItem
import com.whightepapher.ehlocal.core.LibraryQuery
import com.whightepapher.ehlocal.core.TagRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryQueryTest {

    private fun item(
        dirname: String,
        title: String? = null,
        titleJpn: String? = null,
        category: String? = "Doujinshi",
        tags: List<String> = emptyList(),
        gid: Long = dirname.hashCode().toLong() and 0xFFFFFF,
    ) = LibraryItem(
        dirname = dirname,
        gid = gid,
        token = "tok",
        pages = 20,
        source = ".ehviewer",
        coverRef = "/sdcard/EHViewer/download/$dirname/0001.jpg",
        title = title,
        titleJpn = titleJpn,
        category = category,
        tags = TagRef.parseAll(tags),
        tagState = LibraryItem.TAG_OK,
        tagError = null,
    )

    private val library = listOf(
        item(
            "1-a", title = "Big Breasts Paradise", titleJpn = "巨乳楽園", category = "Doujinshi",
            tags = listOf("female:big breasts", "parody:touhou project", "language:chinese"),
        ),
        item(
            "2-b", title = "Touhou Chronicle", titleJpn = "東方クロニクル", category = "Manga",
            tags = listOf("parody:touhou project", "female:small breasts", "language:japanese"),
        ),
        item(
            "3-c", title = "Quiet Life", category = "Non-H",
            tags = listOf("parody:original", "male:solo"),
        ),
        item("4-d", title = "Untagged Book", category = null, tags = emptyList()),
    )

    @Test
    fun `single keyword matches title jpn title and tags`() {
        val filter = LibraryFilter(query = "big breasts")
        // 空格分隔 = AND："small breasts" 不含 "big"，不命中
        assertEquals(listOf("1-a"), LibraryQuery.apply(library, filter).map { it.dirname })
        // 单个词 "breasts" 能同时命中 1-a 和 2-b（标签名包含）
        assertEquals(
            listOf("1-a", "2-b"),
            LibraryQuery.apply(library, LibraryFilter(query = "breasts")).map { it.dirname },
        )
    }

    @Test
    fun `keywords are ANDed`() {
        val filter = LibraryFilter(query = "big breasts touhou")
        assertEquals(listOf("1-a"), LibraryQuery.apply(library, filter).map { it.dirname })
    }

    @Test
    fun `keyword matches japanese title`() {
        val filter = LibraryFilter(query = "巨乳")
        assertEquals(listOf("1-a"), LibraryQuery.apply(library, filter).map { it.dirname })
    }

    @Test
    fun `keyword matches bare tag name too`() {
        val filter = LibraryFilter(query = "solo")
        assertEquals(listOf("3-c"), LibraryQuery.apply(library, filter).map { it.dirname })
    }

    @Test
    fun `empty filter returns everything`() {
        assertEquals(library, LibraryQuery.apply(library, LibraryFilter()))
    }

    @Test
    fun `category filter keeps only selected type`() {
        val filter = LibraryFilter(categories = setOf("Non-H"))
        assertEquals(listOf("3-c"), LibraryQuery.apply(library, filter).map { it.dirname })
    }

    @Test
    fun `category filter is multi select`() {
        val filter = LibraryFilter(categories = setOf("Manga", "Non-H"))
        assertEquals(listOf("2-b", "3-c"), LibraryQuery.apply(library, filter).map { it.dirname })
    }

    @Test
    fun `same namespace tags are ORed`() {
        val filter = LibraryFilter(tags = setOf("female:big breasts", "female:small breasts"))
        assertEquals(listOf("1-a", "2-b"), LibraryQuery.apply(library, filter).map { it.dirname })
    }

    @Test
    fun `different namespaces are ANDed`() {
        val filter = LibraryFilter(tags = setOf("female:big breasts", "parody:touhou project"))
        assertEquals(listOf("1-a"), LibraryQuery.apply(library, filter).map { it.dirname })

        val noMatch = LibraryFilter(tags = setOf("female:big breasts", "parody:original"))
        assertTrue(LibraryQuery.apply(library, noMatch).isEmpty())
    }

    @Test
    fun `tag filter combined with keyword`() {
        val filter = LibraryFilter(query = "touhou", tags = setOf("parody:touhou project"))
        assertEquals(listOf("1-a", "2-b"), LibraryQuery.apply(library, filter).map { it.dirname })
        val narrowed = filter.copy(query = "paradise")
        assertEquals(listOf("1-a"), LibraryQuery.apply(library, narrowed).map { it.dirname })
    }

    @Test
    fun `tag counts are grouped by namespace and sorted`() {
        val counts = LibraryQuery.tagCounts(library)
        assertEquals(listOf("female", "parody", "language", "male"), counts.keys.toList())
        val parody = counts.getValue("parody")
        assertEquals(TagStatView("touhou project", 2), TagStatView(parody[0].tag.name, parody[0].count))
        assertTrue(counts.getValue("female").any { it.tag.name == "big breasts" && it.count == 1 })
        assertFalse(counts.containsKey(""))
    }

    @Test
    fun `range of tag filters rejects unknown tag`() {
        val filter = LibraryFilter(tags = setOf("parody:does not exist"))
        assertTrue(LibraryQuery.apply(library, filter).isEmpty())
    }

    @Test
    fun `category counts sorted descending`() {
        val counts = LibraryQuery.categoryCounts(library)
        assertEquals(listOf("Doujinshi", "Manga", "Non-H"), counts.map { it.first })
        assertTrue(counts.all { it.second == 1 })
    }

    @Test
    fun `item without category is filtered out when categories selected`() {
        val filter = LibraryFilter(categories = setOf("Doujinshi"))
        assertFalse(LibraryQuery.apply(library, filter).any { it.dirname == "4-d" })
    }
}

private data class TagStatView(val name: String, val count: Int)
