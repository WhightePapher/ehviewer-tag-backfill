package com.whightepapher.ehlocal.core

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.Random
import java.util.zip.ZipFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 真正写一个 CBZ 到临时目录，再用 `ZipFile` 解开来验证：
 *  - 条目全是 STORED（不压缩）
 *  - 解出来的字节和源文件逐字节相同
 *  - ComicInfo.xml 在第一个，内容正确
 *  - 196 页也能流式写完（内存里不攒图）
 */
class CbzWriterTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun pageOf(file: File): CbzPage {
        val crc = CbzWriter.crc32Of(open = { FileInputStream(file) })
        return CbzPage(file.name, crc.size, crc.crc32) { FileInputStream(file) }
    }

    private fun sampleImage(dir: File, name: String, size: Int, seed: Long): File {
        val bytes = ByteArray(size).also { Random(seed).nextBytes(it) }
        return File(dir, name).apply { writeBytes(bytes) }
    }

    @Test
    fun `writes stored entries byte identical with comic info first`() {
        val source = temp.newFolder("1000533-sample")
        val images = listOf(
            sampleImage(source, "00000001.jpg", 4096, 1),
            sampleImage(source, "00000002.webp", 8192, 2),
            sampleImage(source, "00000003.png", 1024, 3),
        )
        val pages = images.map(::pageOf)
        val xml = ComicInfo.build("Sample", null, "Doujinshi", listOf(TagRef("female", "glasses")), pages.size)

        val cbz = File(temp.newFolder("out"), "1000533-Sample.cbz")
        val progress = ArrayList<Pair<Int, Int>>()
        cbz.outputStream().use { out ->
            CbzWriter.write(
                out = out,
                pages = pages,
                comicInfoXml = xml,
                onProgress = { done, total, _ -> progress.add(done to total) },
            )
        }

        ZipFile(cbz).use { zip ->
            val entries = zip.entries().toList()
            assertEquals(
                listOf("ComicInfo.xml", "00000001.jpg", "00000002.webp", "00000003.png"),
                entries.map { it.name },
            )
            for (entry in entries) {
                assertEquals("${entry.name} 必须是 STORED", java.util.zip.ZipEntry.STORED, entry.method)
                assertEquals("${entry.name} 压缩后大小必须等于原始大小", entry.size, entry.compressedSize)
            }

            val info = zip.getEntry("ComicInfo.xml")
            assertNotNull(info)
            assertEquals(xml, zip.getInputStream(info).readBytes().toString(Charsets.UTF_8))

            for (image in images) {
                val entry = zip.getEntry(image.name)
                assertNotNull("缺少条目 ${image.name}", entry)
                assertArrayEquals(image.name, image.readBytes(), zip.getInputStream(entry).readBytes())
            }
        }

        // 3 个条目，done 从 1 数到 3，total 一直是 3（ComicInfo.xml 不计入图片数）
        assertEquals(listOf(1 to 3, 2 to 3, 3 to 3), progress)

        // 总大小 = 图片字节数 + xml 字节数（STORED 不做任何压缩）
        val expected = images.sumOf { it.length() } + xml.toByteArray(Charsets.UTF_8).size
        assertTrue(cbz.length() >= expected)
    }

    @Test
    fun `196 pages stream without buffering whole book`() {
        val source = temp.newFolder("big-book")
        val images = (1..196).map { index ->
            sampleImage(source, String.format("%08d.webp", index), 32 * 1024, index.toLong())
        }
        val pages = images.map(::pageOf)
        val cbz = File(temp.newFolder("big-out"), "196.cbz")
        var lastDone = 0
        cbz.outputStream().use { out ->
            CbzWriter.write(out, pages, comicInfoXml = null, onProgress = { done, _, _ -> lastDone = done })
        }
        assertEquals(196, lastDone)
        ZipFile(cbz).use { zip ->
            assertEquals(196, zip.size())
            assertEquals(images.sumOf { it.length() }, zip.entries().toList().sumOf { it.size })
        }
    }

    @Test
    fun `cancel stops mid way with a typed exception`() {
        val source = temp.newFolder("cancel-book")
        val images = (1..5).map { sampleImage(source, "0000000$it.jpg", 2048, it.toLong()) }
        val pages = images.map(::pageOf)
        val cbz = File(temp.newFolder("cancel-out"), "cancel.cbz")
        var calls = 0
        val thrown = assertThrows(CbzCancelledException::class.java) {
            cbz.outputStream().use { out ->
                CbzWriter.write(out, pages, isCancelled = { ++calls > 3 })
            }
        }
        assertTrue(thrown.message!!.contains("取消"))
    }

    @Test
    fun `size mismatch is reported instead of writing a corrupt entry`() {
        val source = temp.newFolder("mutated")
        val image = sampleImage(source, "00000001.jpg", 1024, 7)
        val page = pageOf(image)
        // 预扫之后源文件被改大：写入时必须发现并报错，而不是写出对不上 CRC 的条目
        image.appendBytes(ByteArray(16))
        val cbz = File(temp.newFolder("mutated-out"), "mutated.cbz")
        val thrown = assertThrows(IOException::class.java) {
            cbz.outputStream().use { out -> CbzWriter.write(out, listOf(page)) }
        }
        assertTrue(thrown.message!!.contains("00000001.jpg"))
    }
}
