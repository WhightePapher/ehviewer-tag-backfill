package com.whightepapher.ehlocal.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FilterSummaryTest {

    @Test
    fun `没有筛选时给出占位文案而不是空串`() {
        val summary = FilterSummaryText.of(emptySet(), emptySet(), TagMatchMode.ALL)
        assertEquals(0, summary.activeCount)
        assertEquals(FilterSummaryText.NONE, summary.text)
        assertTrue(summary.isEmpty)
    }

    @Test
    fun `一个类型加三个标签`() {
        val summary = FilterSummaryText.of(
            categories = setOf("Doujinshi"),
            tags = setOf("female:big breasts", "parody:touhou project", "character:reimu"),
            mode = TagMatchMode.ALL,
        )
        assertEquals("Doujinshi · 3 个标签 · 全部匹配", summary.text)
        assertEquals(4, summary.activeCount)
    }

    @Test
    fun `多个类型只说第一个加数量`() {
        val summary = FilterSummaryText.of(
            categories = setOf("Manga", "Doujinshi"),
            tags = emptySet(),
            mode = TagMatchMode.ANY,
        )
        assertEquals("Doujinshi 等 2 类 · 任一匹配", summary.text)
        // 2 个类型 + 任一匹配 1
        assertEquals(3, summary.activeCount)
    }

    @Test
    fun `只有标签时也要能看出筛了标签`() {
        val summary = FilterSummaryText.of(emptySet(), setOf("female:big breasts"), TagMatchMode.ALL)
        assertEquals("1 个标签 · 全部匹配", summary.text)
        assertEquals(1, summary.activeCount)
    }

    @Test
    fun `切到任一匹配时计数加一`() {
        val all = FilterSummaryText.of(setOf("Doujinshi"), setOf("a:x", "b:y"), TagMatchMode.ALL)
        val any = FilterSummaryText.of(setOf("Doujinshi"), setOf("a:x", "b:y"), TagMatchMode.ANY)
        assertEquals(all.activeCount + 1, any.activeCount)
    }

    @Test
    fun `空白与重复的筛选值不计入`() {
        val summary = FilterSummaryText.of(
            categories = setOf("Doujinshi", " Doujinshi ", " "),
            tags = setOf("female:x", "female:x", ""),
            mode = TagMatchMode.ALL,
        )
        assertEquals("Doujinshi · 1 个标签 · 全部匹配", summary.text)
        assertEquals(2, summary.activeCount)
    }
}
