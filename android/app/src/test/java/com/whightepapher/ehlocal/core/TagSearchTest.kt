package com.whightepapher.ehlocal.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 标签面板内的子标签搜索：子串、忽略大小写；清空输入恢复全部；数量照常带在结果里。
 */
class TagSearchTest {

    private val female = listOf(
        TagStat(TagRef("female", "yuri"), 12),
        TagStat(TagRef("female", "sole female"), 40),
        TagStat(TagRef("female", "Yuri-Only"), 3),
        TagStat(TagRef("female", "glasses"), 7),
    )

    @Test
    fun `substring match ignores case`() {
        val hits = TagSearch.apply(female, "yuri")

        assertEquals(listOf("yuri", "Yuri-Only"), hits.map { it.tag.name })
        assertEquals(listOf(12, 3), hits.map { it.count })
    }

    @Test
    fun `match is case insensitive in either direction`() {
        assertTrue(TagSearch.matches("YURI", "yuri"))
        assertTrue(TagSearch.matches("yuri", "YURI"))
        assertTrue(TagSearch.matches("Sole Female", "FEMALE"))
        assertFalse(TagSearch.matches("glasses", "yuri"))
    }

    @Test
    fun `blank query restores everything`() {
        assertEquals(female, TagSearch.apply(female, ""))
        assertEquals(female, TagSearch.apply(female, "   "))
    }

    @Test
    fun `no hit returns empty list`() {
        assertTrue(TagSearch.apply(female, "zzz").isEmpty())
    }
}
