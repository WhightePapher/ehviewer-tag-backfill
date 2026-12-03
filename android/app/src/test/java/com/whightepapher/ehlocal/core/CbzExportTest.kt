package com.whightepapher.ehlocal.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 导出相关的纯逻辑：文件名清洗、重名规则、ComicInfo.xml、图片筛选排序。 */
class CbzExportTest {

    @get:Rule
    val temp = TemporaryFolder()

    // ------------------------------------------------------------------ 文件名

    @Test
    fun `sanitize drops illegal chars and control chars`() {
        val raw = "a/b\\c:d*e?f\"g<h>i|j\nk\tl\u0001m"
        assertEquals("abcdefghijklm", CbzNames.sanitizeTitle(raw))
    }

    @Test
    fun `sanitize trims and truncates to 80 chars`() {
        val long = "タ".repeat(120)
        val clean = CbzNames.sanitizeTitle("  $long  ")
        assertEquals(80, clean.length)
        assertEquals("x", CbzNames.sanitizeTitle(" x "))
    }

    @Test
    fun `file name is gid dash title dot cbz`() {
        assertEquals("1000533-Sample Book.cbz", CbzNames.baseName(1000533, "Sample Book"))
        // 标题没了就只剩 gid，不能出现空标题或悬浮的连字符
        assertEquals("42.cbz", CbzNames.baseName(42, "///"))
        assertEquals("42.cbz", CbzNames.baseName(42, null))
    }

    @Test
    fun `collision with same book keeps name so export overwrites`() {
        val name = "1000533-Sample.cbz"
        assertEquals(name, CbzNames.planName(1000533, "Sample", setOf(name)))
    }

    @Test
    fun `same name from the same book is overwritten not numbered`() {
        val existing = setOf("1000533-Sample.cbz", "1000533-Sample (2).cbz")
        // 文件名里带 gid = 就是这本书自己之前导出的，直接覆盖（结果里会写「已覆盖」）
        assertEquals("1000533-Sample.cbz", CbzNames.planName(1000533, "Sample", existing))
    }

    @Test
    fun `numbered picks the first free suffix`() {
        assertEquals(
            "1000533-Sample (2).cbz",
            CbzNames.numbered("1000533-Sample.cbz", setOf("1000533-Sample.cbz")),
        )
        assertEquals(
            "1000533-Sample (3).cbz",
            CbzNames.numbered(
                "1000533-Sample.cbz",
                setOf("1000533-Sample.cbz", "1000533-Sample (2).cbz"),
            ),
        )
        assertEquals(
            "1000533-Fresh.cbz",
            CbzNames.planName(1000533, "Fresh", setOf("1000533-Sample.cbz", "1000533-Sample (2).cbz")),
        )
    }

    // ------------------------------------------------------------------ ComicInfo

    @Test
    fun `comic info carries title series genre tags page count and language`() {
        val tags = listOf(
            TagRef("female", "big breasts"),
            TagRef("parody", "touhou project"),
            TagRef("language", "chinese"),
        )
        val xml = ComicInfo.build(
            title = "标题 & <标签>",
            titleJpn = "原作 \"タイトル\"",
            category = "Doujinshi",
            tags = tags,
            pageCount = 196,
        )
        assertTrue(xml.startsWith("<?xml version=\"1.0\" encoding=\"utf-8\"?>"))
        assertTrue(xml.contains("<Title>标题 &amp; &lt;标签&gt;</Title>"))
        assertTrue(xml.contains("<Series>原作 &quot;タイトル&quot;</Series>"))
        assertTrue(xml.contains("<Genre>Doujinshi</Genre>"))
        assertTrue(xml.contains("<Tags>female:big breasts, parody:touhou project, language:chinese</Tags>"))
        assertTrue(xml.contains("<PageCount>196</PageCount>"))
        assertTrue(xml.contains("<LanguageISO>zh</LanguageISO>"))
        assertTrue(xml.contains("<Notes>Exported by EHLocal</Notes>"))
        assertTrue(xml.trimEnd().endsWith("</ComicInfo>"))
    }

    @Test
    fun `comic info omits series language and genre when absent`() {
        val xml = ComicInfo.build(
            title = "Only Title",
            titleJpn = "  ",
            category = null,
            tags = listOf(TagRef("female", "glasses")),
            pageCount = 3,
        )
        assertFalse(xml.contains("<Series>"))
        assertFalse(xml.contains("<Genre>"))
        assertFalse(xml.contains("<LanguageISO>"))
        assertTrue(xml.contains("<PageCount>3</PageCount>"))
    }

    @Test
    fun `escape covers all five xml entities`() {
        assertEquals("&amp;&lt;&gt;&quot;&apos;", ComicInfo.escape("&<>\"'"))
    }

    @Test
    fun `language is zh only for the chinese tag`() {
        assertTrue(ComicInfo.hasChineseLanguage(listOf(TagRef("language", "Chinese"))))
        assertFalse(ComicInfo.hasChineseLanguage(listOf(TagRef("language", "japanese"))))
        assertFalse(ComicInfo.hasChineseLanguage(listOf(TagRef("female", "chinese"))))
    }

    // ------------------------------------------------------------------ 图片筛选

    @Test
    fun `only images are selected in name order and hidden entries skipped`() {
        val root = temp.newFolder("1000533-sample")
        File(root, "00000010.PNG").writeBytes(byteArrayOf(1))
        File(root, "00000002.webp").writeBytes(byteArrayOf(2))
        File(root, "00000001.jpg").writeBytes(byteArrayOf(3))
        File(root, "00000003.jpeg").writeText("x")
        File(root, "00000004.GIF").writeText("x")
        File(root, "00000005.bmp").writeText("x")
        File(root, ".ehviewer").writeText("VERSION2")
        File(root, ".nomedia").writeText("")
        File(root, "notes.txt").writeText("ignore")
        root.resolve("subdir").mkdirs()

        val entries = root.listFiles().orEmpty().map { DirEntry(it.name, it.isDirectory) }
        assertEquals(
            listOf("00000001.jpg", "00000002.webp", "00000003.jpeg", "00000004.GIF", "00000005.bmp", "00000010.PNG"),
            CbzImages.select(entries),
        )
    }

    @Test
    fun `extension check is case insensitive and dotfiles are not images`() {
        assertTrue(CbzImages.isImageName("page.JPG"))
        assertTrue(CbzImages.isImageName("page.WebP"))
        assertFalse(CbzImages.isImageName(".jpg"))
        assertFalse(CbzImages.isImageName(".ehviewer"))
        assertFalse(CbzImages.isImageName("cover.jpg.bak"))
        assertFalse(CbzImages.isImageName("noext"))
    }
}
