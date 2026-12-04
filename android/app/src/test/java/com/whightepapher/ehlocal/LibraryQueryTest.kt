package com.whightepapher.ehlocal

import com.whightepapher.ehlocal.core.LibraryFilter
import com.whightepapher.ehlocal.core.LibraryItem
import com.whightepapher.ehlocal.core.LibraryQuery
import com.whightepapher.ehlocal.core.QueryLexicon
import com.whightepapher.ehlocal.core.TagMatchMode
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

    /** 多标签/跨命名空间用的小库：每本带哪些标签一眼能看清。 */
    private val multi = listOf(
        item("both", title = "Both Tags", tags = listOf("female:big breasts", "female:yuri")),
        item("big-only", title = "Huge", tags = listOf("female:big breasts")),
        item("yuri-only", title = "Yuri Days", tags = listOf("female:yuri")),
        item("touhou", title = "Touhou Book", tags = listOf("female:yuri", "parody:touhou project")),
    )

    private fun hits(library: List<LibraryItem>, filter: LibraryFilter): List<String> =
        LibraryQuery.apply(library, filter).map { it.dirname }

    @Test
    fun `single keyword matches title jpn title and tags`() {
        // "big breasts" 是库里出现过的完整标签名 → 不会被拆成 big + breasts
        assertEquals(listOf("1-a"), hits(library, LibraryFilter(query = "big breasts")))
        // 单个词 "breasts" 能同时命中 1-a 和 2-b（标签名包含）
        assertEquals(listOf("1-a", "2-b"), hits(library, LibraryFilter(query = "breasts")))
    }

    @Test
    fun `keywords are ANDed by default`() {
        assertEquals(listOf("1-a"), hits(library, LibraryFilter(query = "big breasts touhou")))
    }

    @Test
    fun `keyword matches japanese title`() {
        assertEquals(listOf("1-a"), hits(library, LibraryFilter(query = "巨乳")))
    }

    @Test
    fun `keyword matches bare tag name too`() {
        assertEquals(listOf("3-c"), hits(library, LibraryFilter(query = "solo")))
    }

    @Test
    fun `colon keyword matches namespace and tag name exactly`() {
        assertEquals(listOf("1-a"), hits(library, LibraryFilter(query = "female:big breasts")))
        // 命名空间不对就不是同一本
        assertTrue(hits(library, LibraryFilter(query = "male:big breasts")).isEmpty())
        // 标签名必须完整相等：子串不算
        assertTrue(hits(library, LibraryFilter(query = "female:big")).isEmpty())
    }

    @Test
    fun `spaced tag name is not split into two keywords`() {
        val tricky = listOf(
            // 标题里有 big、标签里有 breasts：按空格拆开会误命中
            item("title-only", title = "Big Sister Story", tags = listOf("female:small breasts")),
            item("real", title = "Ordinary", tags = listOf("female:big breasts")),
        )
        assertEquals(listOf("real"), hits(tricky, LibraryFilter(query = "big breasts")))
    }

    @Test
    fun `compound colon keywords are ANDed`() {
        val books = listOf(
            item("a", tags = listOf("female:big breasts", "parody:touhou project")),
            item("b", tags = listOf("female:big breasts")),
            item("c", tags = listOf("parody:touhou project")),
        )
        val filter = LibraryFilter(query = "female:big breasts parody:touhou project")
        assertEquals(listOf("a"), hits(books, filter))
        assertEquals(listOf("a", "b", "c"), hits(books, filter.copy(matchMode = TagMatchMode.ANY)))
    }

    @Test
    fun `mode any matches any keyword`() {
        // "touhou" 命中 1-a / 2-b，"quiet" 命中 3-c；任一匹配 = 三本都要
        val filter = LibraryFilter(query = "touhou quiet", matchMode = TagMatchMode.ANY)
        assertEquals(listOf("1-a", "2-b", "3-c"), hits(library, filter))
        // 默认全部匹配时两个词都得有 → 没有一本同时满足
        assertTrue(hits(library, filter.copy(matchMode = TagMatchMode.ALL)).isEmpty())
    }

    @Test
    fun `all mode needs every selected tag in the same namespace`() {
        val filter = LibraryFilter(tags = setOf("female:big breasts", "female:yuri"))
        assertEquals(listOf("both"), hits(multi, filter))
    }

    @Test
    fun `any mode matches any selected tag in the same namespace`() {
        val filter = LibraryFilter(tags = setOf("female:big breasts", "female:yuri"), matchMode = TagMatchMode.ANY)
        assertEquals(listOf("both", "big-only", "yuri-only", "touhou"), hits(multi, filter))
    }

    @Test
    fun `cross namespace tags follow the same mode`() {
        val selected = setOf("female:yuri", "parody:touhou project")
        assertEquals(listOf("touhou"), hits(multi, LibraryFilter(tags = selected)))
        assertEquals(
            listOf("both", "yuri-only", "touhou"),
            hits(multi, LibraryFilter(tags = selected, matchMode = TagMatchMode.ANY)),
        )
    }

    @Test
    fun `tag block and keyword block are intersected in any mode`() {
        // 标签任一（big breasts / yuri）+ 关键词任一（touhou）；两块之间仍是交集
        val filter = LibraryFilter(
            query = "touhou",
            tags = setOf("female:big breasts", "female:yuri"),
            matchMode = TagMatchMode.ANY,
        )
        assertEquals(listOf("touhou"), hits(multi, filter))
    }

    @Test
    fun `any mode result is a superset of all mode`() {
        val selected = setOf("female:big breasts", "female:yuri")
        val all = hits(multi, LibraryFilter(tags = selected)).toSet()
        val any = hits(multi, LibraryFilter(tags = selected, matchMode = TagMatchMode.ANY)).toSet()
        assertTrue(any.containsAll(all))
        assertTrue(any.size > all.size)
    }

    @Test
    fun `lexicon keeps known tag names whole and splits unknown words`() {
        val lexicon = QueryLexicon.of(library)
        assertEquals(listOf("big breasts"), lexicon.tokenize("big breasts"))
        assertEquals(
            listOf("female:big breasts", "parody:touhou project"),
            lexicon.tokenize("female:big breasts parody:touhou project"),
        )
        assertEquals(listOf("big breasts", "touhou"), lexicon.tokenize("big breasts touhou"))
        assertEquals(listOf("hello", "world"), lexicon.tokenize("hello world"))
        assertEquals(emptyList<String>(), lexicon.tokenize("   "))
    }

    @Test
    fun `lexicon of an empty library falls back to whitespace`() {
        assertEquals(listOf("big", "breasts"), QueryLexicon.of(emptyList()).tokenize("big breasts"))
        assertEquals(listOf("big", "breasts"), QueryLexicon.EMPTY.tokenize("big breasts"))
    }

    @Test
    fun `tag match mode parses stored preference values`() {
        assertEquals(TagMatchMode.ANY, TagMatchMode.parse("any"))
        assertEquals(TagMatchMode.ANY, TagMatchMode.parse("ANY"))
        assertEquals(TagMatchMode.ALL, TagMatchMode.parse("all"))
        assertEquals(TagMatchMode.ALL, TagMatchMode.parse(null))
        assertEquals(TagMatchMode.ALL, TagMatchMode.parse("garbage"))
    }

    @Test
    fun `empty filter returns everything`() {
        assertEquals(library, LibraryQuery.apply(library, LibraryFilter()))
    }

    @Test
    fun `category filter keeps only selected type`() {
        assertEquals(listOf("3-c"), hits(library, LibraryFilter(categories = setOf("Non-H"))))
    }

    @Test
    fun `category filter is multi select`() {
        assertEquals(listOf("2-b", "3-c"), hits(library, LibraryFilter(categories = setOf("Manga", "Non-H"))))
    }

    @Test
    fun `different namespaces are ANDed by default`() {
        assertEquals(
            listOf("1-a"),
            hits(library, LibraryFilter(tags = setOf("female:big breasts", "parody:touhou project"))),
        )
        assertTrue(hits(library, LibraryFilter(tags = setOf("female:big breasts", "parody:original"))).isEmpty())
    }

    @Test
    fun `tag filter combined with keyword`() {
        val filter = LibraryFilter(query = "touhou", tags = setOf("parody:touhou project"))
        assertEquals(listOf("1-a", "2-b"), hits(library, filter))
        assertEquals(listOf("1-a"), hits(library, filter.copy(query = "paradise")))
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
        assertTrue(hits(library, LibraryFilter(tags = setOf("parody:does not exist"))).isEmpty())
    }

    @Test
    fun `category counts sorted descending`() {
        val counts = LibraryQuery.categoryCounts(library)
        assertEquals(listOf("Doujinshi", "Manga", "Non-H"), counts.map { it.first })
        assertTrue(counts.all { it.second == 1 })
    }

    @Test
    fun `item without category is filtered out when categories selected`() {
        assertFalse(hits(library, LibraryFilter(categories = setOf("Doujinshi"))).contains("4-d"))
    }
}

private data class TagStatView(val name: String, val count: Int)
