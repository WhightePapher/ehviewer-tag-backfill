package com.whightepapher.ehlocal.core

import java.io.File
import java.io.FileInputStream
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import net.lingala.zip4j.ZipFile as Zip4jFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 导出加密的两条路径都真的写包、真的读回：
 *
 *  1. **无密码**：产出必须和加加密分支之前一致 —— 同一套条目名、全 STORED、CBZ 有 ComicInfo.xml、
 *     纯图片 ZIP 从 `00000001` 起编号且没有 xml；
 *  2. **有密码**：条目仍然是 STORED，加密方式是 **ZipCrypto**（`ZIP_STANDARD`，不是 AES-256，
 *     否则 Windows 资源管理器打不开），右密码能读回原字节，错密码必须失败。
 */
class EncryptedExportTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun sample(dir: File, name: String, size: Int, seed: Long): File =
        File(dir, name).apply { writeBytes(ByteArray(size).also { Random(seed).nextBytes(it) }) }

    private fun pagesOf(dir: File, sourceNames: List<String>, entryNames: List<String> = sourceNames): List<CbzPage> =
        sourceNames.mapIndexed { index, name ->
            val file = File(dir, name)
            val crc = CbzWriter.crc32Of(open = { FileInputStream(file) })
            CbzPage(entryNames[index], crc.size, crc.crc32) { FileInputStream(file) }
        }

    /** 纯图片 ZIP 的条目名：走生产同一条 `ZipImages` 重排。 */
    private fun zipEntryNames(sourceNames: List<String>): List<String> =
        ZipImages.numbered(sourceNames).map { it.entryName }

    private fun cbzFixture(): Pair<File, List<File>> {
        val source = temp.newFolder("1000533-encrypted-sample")
        val images = listOf(
            sample(source, "00000001.jpg", 4096, 1),
            sample(source, "00000002.webp", 8192, 2),
            sample(source, "00000003.png", 1024, 3),
        )
        return source to images
    }

    // ------------------------------------------------------------ 无密码路径

    @Test
    fun `no password cbz keeps the pre-encryption entry names and stored flags`() {
        val (source, images) = cbzFixture()
        val xml = ComicInfo.build("Sample", null, "Doujinshi", listOf(TagRef("female", "glasses")), images.size)
        val cbz = File(temp.newFolder("plain-cbz"), "1000533-Sample.cbz")
        cbz.outputStream().use { out ->
            CbzWriter.write(out, pagesOf(source, images.map { it.name }), comicInfoXml = xml)
        }

        ZipFile(cbz).use { zip ->
            val entries = zip.entries().toList()
            assertEquals(
                listOf("ComicInfo.xml", "00000001.jpg", "00000002.webp", "00000003.png"),
                entries.map { it.name },
            )
            for (entry in entries) {
                assertEquals("${entry.name} 必须仍是 STORED", ZipEntry.STORED, entry.method)
                assertEquals("${entry.name} 压缩后大小必须等于原始大小", entry.size, entry.compressedSize)
            }
            assertEquals(xml, zip.getInputStream(zip.getEntry(ComicInfo.FILE_NAME)).readBytes().toString(Charsets.UTF_8))
            for (image in images) {
                assertArrayEquals(image.readBytes(), zip.getInputStream(zip.getEntry(image.name)).readBytes())
            }
            // 无密码 = 没有任何加密标记
            assertFalse(entries.any { (it.extra?.isNotEmpty() == true) })
        }
    }

    @Test
    fun `no password pure image zip keeps numbered names and no comic info`() {
        val (source, images) = cbzFixture()
        val pages = pagesOf(source, images.map { it.name }, zipEntryNames(images.map { it.name }))
        val zip = File(temp.newFolder("plain-zip"), "1000533-Sample.zip")
        zip.outputStream().use { out -> CbzWriter.write(out, pages, comicInfoXml = null) }

        ZipFile(zip).use { zf ->
            val entries = zf.entries().toList()
            assertEquals(listOf("00000001.jpg", "00000002.webp", "00000003.png"), entries.map { it.name })
            assertTrue(entries.all { it.method == ZipEntry.STORED })
            assertNull(zf.getEntry(ComicInfo.FILE_NAME))
        }
    }

    // ------------------------------------------------------------ 有密码路径

    @Test
    fun `encrypted cbz is zipcrypto stored and opens only with the password`() {
        val (source, images) = cbzFixture()
        val xml = ComicInfo.build("Sample", null, "Doujinshi", listOf(TagRef("female", "glasses")), images.size)
        val cbz = File(temp.newFolder("enc-cbz"), "1000533-Sample.cbz")
        cbz.outputStream().use { out ->
            CbzWriter.write(out, pagesOf(source, images.map { it.name }), comicInfoXml = xml, password = "1234")
        }

        val reader = Zip4jFile(cbz, "1234".toCharArray())
        val headers = reader.fileHeaders
        // 条目名、顺序和 ComicInfo 位置都与无密码时一致 —— 加密不改打包规则
        assertEquals(
            listOf("ComicInfo.xml", "00000001.jpg", "00000002.webp", "00000003.png"),
            headers.map { it.fileName },
        )
        for (header in headers) {
            assertTrue("${header.fileName} 必须标记加密", header.isEncrypted)
            // ZipCrypto（资源管理器原生能开），**不是** AES-256
            assertEquals(EncryptionMethod.ZIP_STANDARD, header.encryptionMethod)
            // 图片仍然不压缩
            assertEquals(CompressionMethod.STORE, header.compressionMethod)
        }

        val unpacked = temp.newFolder("enc-cbz-out")
        reader.extractAll(unpacked.absolutePath)
        assertEquals(xml, File(unpacked, ComicInfo.FILE_NAME).readText())
        for (image in images) {
            assertArrayEquals(image.name, image.readBytes(), File(unpacked, image.name).readBytes())
        }

        // 错密码必须解不开（不是默默输出垃圾）
        val wrong = temp.newFolder("wrong-password")
        assertThrows(ZipException::class.java) {
            Zip4jFile(cbz, "9999".toCharArray()).extractAll(wrong.absolutePath)
        }
    }

    @Test
    fun `encrypted pure image zip keeps numbered names no comic info and 0000 password works`() {
        val (source, images) = cbzFixture()
        val entryNames = zipEntryNames(images.map { it.name })
        val zip = File(temp.newFolder("enc-zip"), "1000533-Sample.zip")
        zip.outputStream().use { out ->
            CbzWriter.write(
                out = out,
                pages = pagesOf(source, images.map { it.name }, entryNames),
                comicInfoXml = null,
                password = "0000",
            )
        }

        val reader = Zip4jFile(zip, "0000".toCharArray())
        val headers = reader.fileHeaders
        assertEquals(entryNames, headers.map { it.fileName })
        assertNull(headers.firstOrNull { it.fileName == ComicInfo.FILE_NAME })
        for (header in headers) {
            assertTrue(header.isEncrypted)
            assertEquals(EncryptionMethod.ZIP_STANDARD, header.encryptionMethod)
            assertEquals(CompressionMethod.STORE, header.compressionMethod)
        }

        val unpacked = temp.newFolder("enc-zip-out")
        reader.extractAll(unpacked.absolutePath)
        for (image in images) {
            val entryName = entryNames[images.indexOf(image)]
            assertArrayEquals(image.name, image.readBytes(), File(unpacked, entryName).readBytes())
        }
    }

    @Test
    fun `cancellation still stops an encrypted write`() {
        val (source, images) = cbzFixture()
        val cbz = File(temp.newFolder("cancel-enc"), "cancel.cbz")
        var calls = 0
        assertThrows(CbzCancelledException::class.java) {
            cbz.outputStream().use { out ->
                CbzWriter.write(
                    out = out,
                    pages = pagesOf(source, images.map { it.name }),
                    password = "1234",
                    isCancelled = { ++calls > 2 },
                )
            }
        }
        assertTrue(calls > 2)
    }

    @Test
    fun `writer refuses a password that is not four digits`() {
        val out = temp.newFile("invalid.cbz").outputStream()
        out.use {
            assertThrows(IllegalArgumentException::class.java) {
                CbzWriter.write(it, emptyList(), password = "123")
            }
        }
    }
}
