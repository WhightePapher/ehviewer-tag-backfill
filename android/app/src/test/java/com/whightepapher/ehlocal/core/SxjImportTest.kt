package com.whightepapher.ehlocal.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 绿e（SXJ）离线导入的纯逻辑：标签拆分、`None` 处理、category 位标志映射、JSON 解析、合并计划幂等。
 *
 * 打开真实 `sxj_sample_eh.db` 的那部分在 [com.whightepapher.ehlocal.SxjDbImportTest]。
 */
class SxjImportTest {

    // ------------------------------------------------------------------ category

    @Test
    fun `category bits follow SXJ EhConfig constants`() {
        // 数值与 app/src/main/java/com/hippo/ehviewer/client/EhConfig.java 一致，不是猜的
        assertEquals("Misc", SxjCategory.fromBits(0x1))
        assertEquals("Doujinshi", SxjCategory.fromBits(0x2))
        assertEquals("Manga", SxjCategory.fromBits(0x4))
        assertEquals("Artist CG", SxjCategory.fromBits(0x8))
        assertEquals("Game CG", SxjCategory.fromBits(0x10))
        assertEquals("Image Set", SxjCategory.fromBits(0x20))
        assertEquals("Cosplay", SxjCategory.fromBits(0x40))
        assertEquals("Asian Porn", SxjCategory.fromBits(0x80))
        assertEquals("Non-H", SxjCategory.fromBits(0x100))
        assertEquals("Western", SxjCategory.fromBits(0x200))
        // UNKNOWN = 0x400，以及任何没列出来的值：归 Unknown，绝不默认成 Doujinshi
        assertEquals("Unknown", SxjCategory.fromBits(0x400))
        assertEquals("Unknown", SxjCategory.fromBits(0x800))
        assertNull(SxjCategory.fromBits(null))
    }

    @Test
    fun `category names from json normalize ehutils spellings`() {
        assertEquals("Artist CG", SxjCategory.fromName("artistcg"))
        assertEquals("Image Set", SxjCategory.fromName("Image Sets"))
        assertEquals("Non-H", SxjCategory.fromName("non-h"))
        assertEquals("Doujinshi", SxjCategory.fromName("Doujinshi"))
        assertEquals("Unknown", SxjCategory.fromName("不认识"))
        assertNull(SxjCategory.fromName(null))
        assertNull(SxjCategory.fromName("  "))
    }

    // ------------------------------------------------------------------ 标签列

    @Test
    fun `tag columns split on comma and drop None`() {
        assertEquals(
            listOf("female:females only", "female:big breasts"),
            SxjTags.parseColumn("female", "females only, big breasts").map { it.key },
        )
        assertEquals(emptyList<String>(), SxjTags.parseColumn("misc", "None").map { it.key })
        assertEquals(emptyList<String>(), SxjTags.parseColumn("misc", "  ").map { it.key })
        assertEquals(emptyList<String>(), SxjTags.parseColumn("misc", null).map { it.key })
        // SXJ 会把 None 和真标签混写在一列里
        assertEquals(listOf("language:chinese"), SxjTags.parseColumn("language", "None,Chinese").map { it.key })
        // 命名空间和标签名统一小写
        assertEquals(listOf("artist:yohane"), SxjTags.parseColumn("ARTIST", "Yohane").map { it.key })
    }

    @Test
    fun `tag keys from json keep namespace and lowercase`() {
        assertEquals("female:big breasts", SxjTags.parseTag("Female:Big Breasts")?.key)
        assertEquals("other:no namespace", SxjTags.parseTag("no namespace")?.key)
        assertNull(SxjTags.parseTag("None"))
        assertNull(SxjTags.parseTag(""))
    }

    // ------------------------------------------------------------------ DB 行合成

    @Test
    fun `db rows merge downloads and tag tables`() {
        val downloads = listOf(
            mapOf("GID" to 1, "TOKEN" to "tok1", "TITLE" to "Title 1", "TITLE_JPN" to "None", "CATEGORY" to 2),
            mapOf("GID" to 2, "TOKEN" to "tok2", "TITLE" to "Title 2", "TITLE_JPN" to "タイトル", "CATEGORY" to 32),
        )
        val tagRows = listOf(
            mapOf("GID" to 1, "FEMALE" to "fems, big breasts", "ARTIST" to "None", "MISC" to null),
        )

        val rows = SxjDbRows.build(downloads, tagRows)
        assertEquals(2, rows.size)

        val first = rows.first { it.gid == 1L }
        assertEquals("tok1", first.token)
        assertEquals("Title 1", first.title)
        assertNull(first.titleJpn) // "None" 当成空
        assertEquals("Doujinshi", first.category)
        assertEquals(listOf("female:fems", "female:big breasts"), first.tags.map { it.key })

        val second = rows.first { it.gid == 2L }
        assertEquals("Image Set", second.category)
        assertEquals("タイトル", second.titleJpn)
        assertTrue(second.tags.isEmpty())
    }

    // ------------------------------------------------------------------ JSON

    @Test
    fun `json fixture parses tags None and categories`() {
        val rows = SxjJson.parse(resource("sxj_sample.json"))
        assertEquals(3, rows.size)

        val first = rows.first { it.gid == 200001L }
        assertEquals("JSON Doujinshi Sample", first.title)
        assertEquals("JSON 同人誌", first.titleJpn)
        assertEquals("tok200001", first.token)
        assertEquals("Doujinshi", first.category)
        // "None" 和空串被丢掉，剩下三条
        assertEquals(
            listOf("female:big breasts", "parody:touhou project", "language:chinese"),
            first.tags.map { it.key },
        )

        val second = rows.first { it.gid == 200002L }
        assertNull(second.token) // "" 当成空
        assertNull(second.title)
        assertEquals("Artist CG", second.category)
        assertEquals(listOf("artist:someone"), second.tags.map { it.key })

        val third = rows.first { it.gid == 200003L }
        assertEquals("Unknown", third.category)
        assertTrue(third.tags.isEmpty())
    }

    // ------------------------------------------------------------------ 合并计划

    @Test
    fun `plan only fills blanks and marks imported rows`() {
        val source = listOf(
            SxjGallery(
                gid = 1, token = "src1", title = "来源标题", categoryBits = SxjCategory.DOUJINSHI,
                tags = listOf(TagRef("female", "big breasts")),
            ),
            SxjGallery(
                gid = 2, token = "src2", title = "来源标题 2", categoryBits = SxjCategory.IMAGE_SET,
                tags = listOf(TagRef("language", "chinese")),
            ),
            SxjGallery(gid = 3, token = "src3", tags = listOf(TagRef("parody", "touhou project"))),
        )
        val local = listOf(
            LocalGallery(
                dirname = "1-a", gid = 1, token = "local1", title = "本地标题", titleJpn = null,
                category = null, tags = emptyList(), tagState = LibraryItem.TAG_NONE,
                source = FileLibraryScan.SOURCE_EHV,
            ),
            LocalGallery(
                dirname = "2-b", gid = 2, token = null, title = null, titleJpn = null,
                category = null, tags = emptyList(), tagState = LibraryItem.TAG_NONE,
                source = FileLibraryScan.SOURCE_DIRNAME,
            ),
        )

        val plan = SxjImporter.plan(source, local)
        assertEquals(2, plan.summary.matched)
        assertEquals(2, plan.summary.tagged)
        assertEquals(1, plan.summary.tokens) // 只有 2-b 没有 .ehviewer
        assertEquals(1, plan.summary.skipped) // gid 3 库里没有
        assertEquals(2, plan.summary.rows)

        val first = plan.updates.first { it.dirname == "1-a" }
        assertNull(first.title) // 本地已有标题：不覆盖
        assertNull(first.token) // 本地已有 token：不覆盖
        assertEquals("Doujinshi", first.category)
        assertEquals(LibraryItem.TAG_IMPORTED, first.tagState)
        assertEquals(listOf("female:big breasts"), first.tags.map { it.key })

        val second = plan.updates.first { it.dirname == "2-b" }
        assertEquals("来源标题 2", second.title)
        assertEquals("src2", second.token)
        assertEquals("Image Set", second.category)
        assertEquals(LibraryItem.TAG_IMPORTED, second.tagState)
    }

    @Test
    fun `import twice does not stack tags and keeps numbers`() {
        val source = listOf(
            SxjGallery(
                gid = 7, token = "t7", title = "T", categoryBits = SxjCategory.MANGA,
                tags = listOf(TagRef("female", "fems"), TagRef("language", "chinese")),
            ),
        )
        val initial = listOf(
            LocalGallery(
                dirname = "7-x", gid = 7, token = null, title = null, titleJpn = null,
                category = null, tags = emptyList(), tagState = LibraryItem.TAG_NONE,
                source = FileLibraryScan.SOURCE_DIRNAME,
            ),
        )

        val firstPlan = SxjImporter.plan(source, initial)
        val afterFirst = applyTo(initial, firstPlan.updates)
        val secondPlan = SxjImporter.plan(source, afterFirst)
        val afterSecond = applyTo(afterFirst, secondPlan.updates)

        assertEquals(firstPlan.summary, secondPlan.summary)
        assertEquals(afterFirst, afterSecond)
        assertEquals(
            listOf("female:fems", "language:chinese"),
            afterSecond.single().tags.map { it.key },
        )
    }

    @Test
    fun `already fetched rows are not downgraded`() {
        val source = listOf(
            SxjGallery(gid = 9, tags = listOf(TagRef("female", "fems"))),
        )
        val local = listOf(
            LocalGallery(
                dirname = "9-a", gid = 9, token = "t9", title = "gdata 标题", titleJpn = null,
                category = "Manga", tags = listOf(TagRef("parody", "original")),
                tagState = LibraryItem.TAG_OK, source = FileLibraryScan.SOURCE_EHV,
            ),
        )

        val plan = SxjImporter.plan(source, local)
        val update = plan.updates.single()
        assertEquals(LibraryItem.TAG_OK, update.tagState) // 不降级
        assertEquals(0, plan.summary.tagged)
        // 标签仍然并集，但顺序稳定
        assertEquals(listOf("female:fems", "parody:original"), update.tags.map { it.key })
    }

    // ------------------------------------------------------------------ 工具

    private fun applyTo(local: List<LocalGallery>, updates: List<GalleryUpdate>): List<LocalGallery> {
        val byDirname = updates.associateBy { it.dirname }
        return local.map { row ->
            val update = byDirname[row.dirname] ?: return@map row
            row.copy(
                tags = update.tags,
                title = update.title ?: row.title,
                titleJpn = update.titleJpn ?: row.titleJpn,
                category = update.category ?: row.category,
                token = update.token ?: row.token,
                tagState = update.tagState,
            )
        }
    }

    private fun resource(name: String): String =
        javaClass.classLoader!!.getResourceAsStream(name)!!.use { it.readBytes().toString(Charsets.UTF_8) }
}
