package com.whightepapher.ehlocal.core

import java.io.File
import java.io.FileInputStream
import java.util.Random
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 纯图片 ZIP：条目名强制重排（8 位补零、连续、无子目录前缀、扩展名沿用源文件），
 * 包内只有图片、全 STORED、没有 ComicInfo.xml / 隐藏文件。
 */
class ZipExportTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `renumbers out of order source names with mixed extensions`() {
        // 故意乱序 + 混合扩展名（含大写）：排序后 002.jpg, 10.webp, a.png, z.JPG
        val images = ZipImages.numbered(listOf("z.JPG", "10.webp", "a.png", "002.jpg"))

        assertEquals(listOf("002.jpg", "10.webp", "a.png", "z.JPG"), images.map { it.sourceName })
        assertEquals(
            listOf("00000001.jpg", "00000002.webp", "00000003.png", "00000004.JPG"),
            images.map { it.entryName },
        )
    }

    @Test
    fun `entry names are 8 digit zero padded and gapless`() {
        val names = (1..37).reversed().map { "page-$it.jpg" }
        val images = ZipImages.numbered(names)

        assertEquals(37, images.size)
        assertEquals("00000001.jpg", images.first().entryName)
        assertEquals("00000037.jpg", images.last().entryName)
        images.forEachIndexed { index, image ->
            val expected = (index + 1).toString().padStart(8, '0') + ".jpg"
            assertEquals(expected, image.entryName)
        }
    }

    @Test
    fun `pure image selection skips directories hidden files and non images`() {
        val entries = listOf(
            DirEntry("00000003.png"),
            DirEntry(".nomedia"),
            DirEntry(".ehviewer"),
            DirEntry("notes.txt"),
            DirEntry("Thumbs.db"),
            DirEntry("Cover.JPEG"),
            DirEntry("sub", isDirectory = true),
            DirEntry("00000001.webp"),
        )

        val images = ZipImages.select(entries)

        assertEquals(listOf("00000001.webp", "00000003.png", "Cover.JPEG"), images.map { it.sourceName })
        assertEquals(listOf("00000001.webp", "00000002.png", "00000003.JPEG"), images.map { it.entryName })
    }

    @Test
    fun `zip file holds only renumbered images and no comic info`() {
        val source = temp.newFolder("1010101-sample")
        val raw = listOf(
            sample(source, "00000002.png", 2048, 2),
            sample(source, "00000001.jpg", 1024, 1),
            sample(source, "00000003.webp", 4096, 3),
        )

        val pages = ZipImages.select(raw.map { DirEntry(it.name) }).map { image ->
            val file = File(source, image.sourceName)
            val crc = CbzWriter.crc32Of(open = { FileInputStream(file) })
            CbzPage(image.entryName, crc.size, crc.crc32) { FileInputStream(file) }
        }
        val zip = File(temp.newFolder("out"), "1010101-sample.zip")
        zip.outputStream().use { out -> CbzWriter.write(out = out, pages = pages, comicInfoXml = null) }

        ZipFile(zip).use { zf ->
            val entries = zf.entries().toList()
            assertEquals(3, entries.size)
            assertEquals(
                listOf("00000001.jpg", "00000002.png", "00000003.webp"),
                entries.map { it.name },
            )
            assertTrue(entries.all { it.method == java.util.zip.ZipEntry.STORED })
            assertNull(zf.getEntry(ComicInfo.FILE_NAME))
            assertTrue(entries.none { it.name.contains('/') || it.name.startsWith(".") })
        }
    }

    @Test
    fun `zip target name keeps title and uses zip extension`() {
        assertEquals("3967417-Sample Book.zip", CbzNames.baseName(3967417, "Sample Book", ExportFormat.ZIP.extension))
        assertEquals(
            "3967417-Sample Book (2).zip",
            CbzNames.numbered(
                "3967417-Sample Book.zip",
                setOf("3967417-Sample Book.zip"),
                ExportFormat.ZIP.extension,
            ),
        )
        assertEquals(ExportFormat.CBZ, ExportFormat.parse(null))
        assertEquals(ExportFormat.CBZ, ExportFormat.parse("nonsense"))
        assertEquals(ExportFormat.ZIP, ExportFormat.parse("ZIP"))
    }

    private fun sample(dir: File, name: String, size: Int, seed: Long): File {
        val bytes = ByteArray(size).also { Random(seed).nextBytes(it) }
        return File(dir, name).apply { writeBytes(bytes) }
    }
}
