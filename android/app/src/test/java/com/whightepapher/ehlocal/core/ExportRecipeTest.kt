package com.whightepapher.ehlocal.core

import java.io.File
import java.io.FileInputStream
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 格式切换 → 打包参数切换：同一批图片
 *  - CBZ：条目名沿用源文件名、写 ComicInfo.xml、后缀 `.cbz`；
 *  - 纯图片 ZIP：条目重排成 `00000001.<ext>`、不写 ComicInfo.xml、后缀 `.zip`。
 *
 * 最后一条用真的 [CbzWriter] 各写一个包，证明两种格式产出的是不同的包（不是只改了后缀）。
 */
class ExportRecipeTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val images = listOf("00000001.jpg", "00000002.png", "00000010.webp")

    @Test
    fun `cbz keeps source names and writes comic info`() {
        val recipe = ExportRecipe.of(ExportFormat.CBZ, images)

        assertEquals(images, recipe.entryNames)
        assertTrue(recipe.writeComicInfo)
        assertEquals(".cbz", recipe.extension)
        assertEquals("CBZ 压缩包", recipe.label)
        assertEquals(3, recipe.entryCount)
    }

    @Test
    fun `zip renumbers entries and skips comic info`() {
        val recipe = ExportRecipe.of(ExportFormat.ZIP, images)

        assertEquals(
            listOf("00000001.jpg", "00000002.png", "00000003.webp"),
            recipe.entryNames,
        )
        assertFalse(recipe.writeComicInfo)
        assertEquals(".zip", recipe.extension)
        assertEquals("纯图片 ZIP", recipe.label)
    }

    @Test
    fun `switching format produces different archives from the same images`() {
        val source = temp.newFolder("2020202-sample")
        sample(source, "00000001.jpg", 1024, 1)
        sample(source, "00000002.png", 2048, 2)
        sample(source, "00000003.webp", 512, 3)

        val cbz = writeArchive(ExportFormat.CBZ, source, File(temp.newFolder("cbz"), "sample.cbz"))
        val zip = writeArchive(ExportFormat.ZIP, source, File(temp.newFolder("zip"), "sample.zip"))

        ZipFile(cbz).use { zf ->
            val names = zf.entries().toList().map { it.name }
            // ComicInfo.xml 写在第一个条目，后面按源文件名
            assertEquals(listOf(ComicInfo.FILE_NAME, "00000001.jpg", "00000002.png", "00000003.webp"), names)
            assertEquals(ZipEntry.STORED, zf.getEntry(ComicInfo.FILE_NAME)!!.method)
        }

        ZipFile(zip).use { zf ->
            val entries = zf.entries().toList()
            assertEquals(
                listOf("00000001.jpg", "00000002.png", "00000003.webp"),
                entries.map { it.name },
            )
            // 关键差别：纯图片 ZIP 里没有 ComicInfo.xml（EH 会把它多算一页）
            assertNull(zf.getEntry(ComicInfo.FILE_NAME))
            assertTrue(entries.all { it.method == ZipEntry.STORED })
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `zip refuses unsorted names instead of scrambling page order`() {
        ExportRecipe.of(ExportFormat.ZIP, listOf("00000002.png", "00000001.jpg"))
    }

    /** 按格式选好条目名 / ComicInfo，再用真的 [CbzWriter] 写一个包出来。 */
    private fun writeArchive(format: ExportFormat, sourceDir: File, out: File): File {
        val names = CbzImages.select(sourceDir.listFiles().orEmpty().map { DirEntry(it.name, it.isDirectory) })
        val recipe = ExportRecipe.of(format, names)
        val pages = names.mapIndexed { index, name ->
            val file = File(sourceDir, name)
            val crc = CbzWriter.crc32Of(open = { FileInputStream(file) })
            CbzPage(recipe.entryNames[index], crc.size, crc.crc32) { FileInputStream(file) }
        }
        val comicInfo = if (recipe.writeComicInfo) {
            ComicInfo.build(
                title = "sample",
                titleJpn = null,
                category = "Doujinshi",
                tags = emptyList(),
                pageCount = pages.size,
            )
        } else {
            null
        }
        out.outputStream().use { stream -> CbzWriter.write(out = stream, pages = pages, comicInfoXml = comicInfo) }
        return out
    }

    private fun sample(dir: File, name: String, size: Int, seed: Long): File {
        val bytes = ByteArray(size).also { Random(seed).nextBytes(it) }
        return File(dir, name).apply { writeBytes(bytes) }
    }
}
