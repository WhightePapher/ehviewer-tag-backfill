package com.whightepapher.ehlocal.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多选选择集合与它的生命周期规则：
 *  - 长按进入 = 模式打开且这本已勾上；
 *  - 单击 = 增删一个；全选 = 当前筛选结果全部勾上；清空 = 留在模式里但 N=0；退出 = 整个关掉；
 *  - 切排序 **保留**已选集合，改筛选条件 / 搜索词 **清空**。
 */
class SelectionTest {

    private fun item(dirname: String, gid: Long = 1000L) = LibraryItem(
        dirname = dirname,
        gid = gid,
        token = "t",
        pages = 10,
        source = ".ehviewer",
        coverRef = null,
        title = dirname,
        titleJpn = null,
        category = "Doujinshi",
        tags = emptyList(),
        tagState = LibraryItem.TAG_OK,
        tagError = null,
    )

    @Test
    fun `long press starts selection with that one book checked`() {
        val selection = SelectionState.EMPTY.startWith(item("a"))

        assertTrue(selection.active)
        assertEquals(1, selection.count)
        assertTrue(selection.contains("a"))
        assertEquals(listOf("a"), selection.chosen.map { it.dirname })
        assertEquals("a", selection.only?.dirname)
    }

    @Test
    fun `toggle adds and removes one book`() {
        val a = item("a")
        val b = item("b")

        val two = SelectionState.EMPTY.startWith(a).toggle(b)
        assertEquals(2, two.count)
        assertTrue(two.contains("b"))
        // 恰好 2 本时没有「单本动作」可用的对象
        assertNull(two.only)

        val backToOne = two.toggle(b)
        assertEquals(1, backToOne.count)
        assertFalse(backToOne.contains("b"))
        assertEquals("a", backToOne.only?.dirname)

        val zero = backToOne.toggle(a)
        assertEquals(0, zero.count)
        assertTrue(zero.isEmpty)
        // 取消勾选到 0 本时仍在选择模式里（导出按钮由界面禁用）
        assertTrue(zero.active)
    }

    @Test
    fun `select all takes every visible book in order`() {
        val items = listOf(item("a"), item("b"), item("c"))
        val selection = SelectionState.EMPTY.startWith(item("b")).selectAll(items)

        assertEquals(3, selection.count)
        // 先勾的 b 保持原位，其余按传入顺序补在后面
        assertEquals(listOf("b", "a", "c"), selection.chosen.map { it.dirname })
    }

    @Test
    fun `select all twice does not duplicate`() {
        val items = listOf(item("a"), item("b"))
        val once = SelectionState.EMPTY.selectAll(items)
        val twice = once.selectAll(items)

        assertEquals(once, twice)
        assertEquals(2, twice.count)
    }

    @Test
    fun `select all on an empty filter result changes nothing`() {
        val selection = SelectionState.EMPTY.startWith(item("a"))
        assertEquals(selection, selection.selectAll(emptyList()))
    }

    @Test
    fun `clear picked stays in selection mode with zero books`() {
        val cleared = SelectionState.EMPTY.startWith(item("a")).toggle(item("b")).deselectAll()

        assertTrue(cleared.active)
        assertEquals(0, cleared.count)
        assertTrue(cleared.isEmpty)
    }

    @Test
    fun `clear exits selection mode`() {
        val exited = SelectionState.EMPTY.startWith(item("a")).clear()

        assertFalse(exited.active)
        assertEquals(0, exited.count)
    }

    // ------------------------------------------------------------ 选择的生命周期

    private fun snapshot(
        query: String = "",
        categories: Set<String> = emptySet(),
        tags: Set<String> = emptySet(),
        mode: TagMatchMode = TagMatchMode.ALL,
        sort: SortOrder = SortOrder.DEFAULT,
    ) = SelectionSnapshot(FilterFingerprint.of(query, categories, tags, mode), sort)

    @Test
    fun `changing sort keeps the selection`() {
        val started = snapshot(sort = SortOrder.NEWEST)
        val afterSort = snapshot(sort = SortOrder.PAGES_DESC)

        assertFalse(SelectionGuard.shouldClear(active = true, snapshot = started, current = afterSort))
    }

    @Test
    fun `changing the search word clears the selection`() {
        val started = snapshot(query = "")
        val typed = snapshot(query = "yuri")

        assertTrue(SelectionGuard.shouldClear(active = true, snapshot = started, current = typed))
    }

    @Test
    fun `query whitespace alone does not clear`() {
        val started = snapshot(query = "yuri")
        val padded = snapshot(query = "  yuri  ")

        assertEquals(started.filter, padded.filter)
        assertFalse(SelectionGuard.shouldClear(active = true, snapshot = started, current = padded))
    }

    @Test
    fun `changing category tags or match mode clears the selection`() {
        val started = snapshot()

        assertTrue(
            SelectionGuard.shouldClear(true, started, snapshot(categories = setOf("Doujinshi"))),
        )
        assertTrue(
            SelectionGuard.shouldClear(true, started, snapshot(tags = setOf("female:yuri"))),
        )
        assertTrue(
            SelectionGuard.shouldClear(true, started, snapshot(mode = TagMatchMode.ANY)),
        )
    }

    @Test
    fun `inactive selection or a missing snapshot never clears`() {
        val started = snapshot()
        val changed = snapshot(query = "yuri")

        assertFalse(SelectionGuard.shouldClear(active = false, snapshot = started, current = changed))
        assertFalse(SelectionGuard.shouldClear(active = true, snapshot = null, current = changed))
    }
}
