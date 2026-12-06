package com.whightepapher.ehlocal.core

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 排序的五个要求：时间双向、页数双向、标题忽略大小写与标点、gid 新→旧，
 * 每个方向同值都要以 dirname 兜底（顺序可复现）。
 */
class LibrarySortTest {

    private fun item(
        dirname: String,
        gid: Long = 1000L,
        title: String? = null,
        pages: Int? = null,
        downloadedAt: Long = 0L,
    ) = LibraryItem(
        dirname = dirname,
        gid = gid,
        token = "t",
        pages = pages,
        source = ".ehviewer",
        coverRef = null,
        title = title,
        titleJpn = null,
        category = "Doujinshi",
        tags = emptyList(),
        tagState = LibraryItem.TAG_OK,
        tagError = null,
        downloadedAt = downloadedAt,
    )

    private fun dirs(items: List<LibraryItem>) = items.map { it.dirname }

    @Test
    fun `newest first by downloaded at with dirname tie break`() {
        val items = listOf(
            item("200-b", downloadedAt = 200),
            item("200-a", downloadedAt = 200),
            item("300-c", downloadedAt = 300),
            item("100-d", downloadedAt = 100),
        )
        assertEquals(listOf("300-c", "200-a", "200-b", "100-d"), dirs(LibrarySort.apply(items, SortOrder.NEWEST)))
    }

    @Test
    fun `oldest first and never-scanned rows go last`() {
        val items = listOf(
            item("b", downloadedAt = 200),
            item("zero", downloadedAt = 0),
            item("a", downloadedAt = 100),
            item("c", downloadedAt = 100),
        )
        assertEquals(listOf("a", "c", "b", "zero"), dirs(LibrarySort.apply(items, SortOrder.OLDEST)))
    }

    @Test
    fun `pages descending puts books without page counts last`() {
        val items = listOf(
            item("small", pages = 20),
            item("none1", pages = null),
            item("big", pages = 196),
            item("none2", pages = null),
            item("mid", pages = 60),
        )
        assertEquals(
            listOf("big", "mid", "small", "none1", "none2"),
            dirs(LibrarySort.apply(items, SortOrder.PAGES_DESC)),
        )
    }

    @Test
    fun `pages ascending puts books without page counts last`() {
        val items = listOf(
            item("small", pages = 20),
            item("none1", pages = null),
            item("big", pages = 196),
            item("none2", pages = null),
            item("mid", pages = 60),
        )
        assertEquals(
            listOf("small", "mid", "big", "none1", "none2"),
            dirs(LibrarySort.apply(items, SortOrder.PAGES_ASC)),
        )
    }

    @Test
    fun `title sort ignores case and punctuation and breaks ties by dirname`() {
        assertEquals(
            LibrarySort.titleKey("The 100 Girlfriends!"),
            LibrarySort.titleKey("the_100_girlfriends"),
        )
        val items = listOf(
            item("z", title = "banana"),
            item("200-b", title = "The 100 Girlfriends!"),
            item("200-a", title = "the_100_girlfriends"),
            item("a", title = "Apple!"),
        )
        assertEquals(
            listOf("a", "z", "200-a", "200-b"),
            dirs(LibrarySort.apply(items, SortOrder.TITLE_ASC)),
        )
    }

    @Test
    fun `gid descending approximates posting time`() {
        val items = listOf(
            item("old", gid = 3967417),
            item("new", gid = 4381285),
            item("mid", gid = 4366502),
        )
        assertEquals(
            listOf("new", "mid", "old"),
            dirs(LibrarySort.apply(items, SortOrder.GID_DESC)),
        )
    }

    @Test
    fun `sorting only reorders filtered hits`() {
        val items = listOf(
            item("hit-old", gid = 1, title = "elf mama", downloadedAt = 100),
            item("miss", gid = 2, title = "touhou", downloadedAt = 300),
            item("hit-new", gid = 3, title = "elf mama 2", downloadedAt = 200),
        )
        val hits = LibraryQuery.apply(items, LibraryFilter(query = "elf mama"))
        assertEquals(setOf("hit-new", "hit-old"), hits.map { it.dirname }.toSet())
        assertEquals(
            listOf("hit-new", "hit-old"),
            dirs(LibrarySort.apply(hits, SortOrder.NEWEST)),
        )
    }

    @Test
    fun `sort order persists by name and defaults to newest`() {
        assertEquals(SortOrder.NEWEST, SortOrder.parse(null))
        assertEquals(SortOrder.NEWEST, SortOrder.parse("newest"))
        assertEquals(SortOrder.PAGES_ASC, SortOrder.parse("pages_asc"))
        assertEquals(SortOrder.NEWEST, SortOrder.parse("no-such-order"))
        assertEquals(6, SortOrder.options.size)
        assertEquals(SortOrder.NEWEST.label, SortOrder.options.first().label)
    }

    @Test
    fun `sorting is stable regardless of input order`() {
        val a = item("same-b", downloadedAt = 500)
        val b = item("same-a", downloadedAt = 500)
        assertEquals(
            dirs(LibrarySort.apply(listOf(a, b), SortOrder.NEWEST)),
            dirs(LibrarySort.apply(listOf(b, a), SortOrder.NEWEST)),
        )
    }
}
