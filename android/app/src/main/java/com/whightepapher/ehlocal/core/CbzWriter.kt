package com.whightepapher.ehlocal.core

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import net.lingala.zip4j.io.outputstream.ZipOutputStream as Zip4jOutputStream
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod

/** 用户取消导出：调用方负责删掉写了一半的目标文件。 */
class CbzCancelledException : RuntimeException("导出已取消")

/** 一张待写入 zip 的图：STORED 要求先知道大小和 CRC，所以两者都预计算好。 */
class CbzPage(
    val entryName: String,
    val size: Long,
    val crc32: Long,
    /** 每次调用都返回一个从头开始的新流（预扫和写入各一次）。 */
    val open: () -> InputStream,
)

/**
 * 流式写 CBZ / 纯图片 ZIP：`ZipOutputStream` 直接套在目标输出流上，一页一页 `copy`，
 * 任何时刻内存里只有 64KB 缓冲 —— 196 页 / 100 MB 的书也不会 OOM。
 *
 * 图片用 **STORED（不压缩）**：图片本身就是压缩格式，再 deflate 既慢又省不下字节；
 * 代价是 Java 的 STORED 条目必须在写之前给出 size / crc，所以每张图多读一遍
 * （预扫只算 CRC 不占内存），仍然是磁盘顺序读，比压缩快得多。
 *
 * ## 可选密码（[write] 的 `password`）
 *
 * 有密码时只是**换一个 zip 容器**（zip4j 的流式 writer），entry 的名字、顺序、STORED、
 * 进度、取消、流式内存占用全部走同一段循环 —— 没有第二套导出实现。
 *
 * - 加密方式固定 **ZipCrypto**（`ZIP_STANDARD`），不用 AES-256：Windows 资源管理器
 *   原生只认 ZipCrypto，主人会在 PC 上双击打开；AES 的包资源管理器弹完密码也解不开。
 * - 四位数字密码只是「防随手打开」，不是安全加密（ZipCrypto 本身可破，一万种组合秒级穷举）。
 * - 无密码时仍然用 JDK `ZipOutputStream`，产出与加密码之前**逐字节一致**。
 */
object CbzWriter {

    const val BUFFER_SIZE = 64 * 1024

    data class Crc32Result(val size: Long, val crc32: Long)

    /** 预扫：只算大小和 CRC，不把内容留在内存里。 */
    fun crc32Of(open: () -> InputStream, isCancelled: () -> Boolean = { false }): Crc32Result {
        val crc = CRC32()
        var size = 0L
        open().use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                if (isCancelled()) throw CbzCancelledException()
                val read = input.read(buffer)
                if (read < 0) break
                crc.update(buffer, 0, read)
                size += read
            }
        }
        return Crc32Result(size, crc.value)
    }

    private fun crc32Of(bytes: ByteArray): Long = CRC32().apply { update(bytes) }.value

    /**
     * 写整个压缩包。
     *
     * @param pages 已排序好的页面（[CbzPage.entryName] 就是 zip 内的文件名）
     * @param comicInfoXml 非空时作为第一个条目写入（阅读器不用扫全包就能读到元数据）
     * @param password 非空（必须是 [ExportPassword.isValid] 的四位数字）时整包用 ZipCrypto 加密；
     *   一次批量导出的所有书共用调用方传进来的同一个密码，这里不做任何随机化
     * @param onProgress (已写的图片数, 图片总数, 已写字节数)；ComicInfo.xml 不计入图片数
     * @param isCancelled 每 64KB 检查一次；返回 true 立即抛 [CbzCancelledException]
     */
    fun write(
        out: OutputStream,
        pages: List<CbzPage>,
        comicInfoXml: String? = null,
        password: String? = null,
        onProgress: (done: Int, total: Int, bytes: Long) -> Unit = { _, _, _ -> },
        isCancelled: () -> Boolean = { false },
    ) {
        if (password != null) {
            require(ExportPassword.isValid(password)) { "密码必须是 4 位数字" }
        }
        val total = pages.size
        var done = 0
        var written = 0L

        val sink: ZipSink = if (password == null) {
            PlainZipSink(out)
        } else {
            EncryptedZipSink(out, password)
        }

        sink.use { zip ->
            if (comicInfoXml != null) {
                val bytes = comicInfoXml.toByteArray(Charsets.UTF_8)
                zip.putEntry(ComicInfo.FILE_NAME, bytes.size.toLong(), crc32Of(bytes))
                zip.write(bytes, 0, bytes.size)
                zip.closeEntry()
                written += bytes.size
            }

            for (page in pages) {
                if (isCancelled()) throw CbzCancelledException()
                zip.putEntry(page.entryName, page.size, page.crc32)
                page.open().use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var copied = 0L
                    while (true) {
                        if (isCancelled()) throw CbzCancelledException()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (copied + read > page.size) {
                            throw IOException(
                                "图片在导出过程中变了：${page.entryName}" +
                                    "（预期 ${page.size} 字节，实际更多）",
                            )
                        }
                        zip.write(buffer, 0, read)
                        copied += read
                        written += read
                    }
                    if (copied != page.size) {
                        throw IOException("图片在导出过程中变了：${page.entryName}（预期 ${page.size} 字节，读到 $copied）")
                    }
                }
                zip.closeEntry()
                done += 1
                onProgress(done, total, written)
            }
        }
    }

    /**
     * 两种容器共用的最小接口：开条目（带 size/CRC）、写字节、关条目。
     * 上面的循环只认这个接口，所以「有密码」只是换实现，不是换流程。
     */
    private interface ZipSink : Closeable {
        fun putEntry(name: String, size: Long, crc: Long)
        fun write(buffer: ByteArray, offset: Int, length: Int)
        fun closeEntry()
    }

    /** 无密码：原来的 JDK 实现（STORED + 预扫 size/CRC），行为与加密码之前完全一致。 */
    private class PlainZipSink(out: OutputStream) : ZipSink {
        private val zip = ZipOutputStream(BufferedOutputStream(out, BUFFER_SIZE))

        override fun putEntry(name: String, size: Long, crc: Long) {
            zip.putNextEntry(
                ZipEntry(name).apply {
                    method = ZipEntry.STORED
                    this.size = size
                    compressedSize = size
                    this.crc = crc
                },
            )
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) = zip.write(buffer, offset, length)

        override fun closeEntry() = zip.closeEntry()

        override fun close() {
            zip.finish()
            zip.close()
        }
    }

    /**
     * 有密码：zip4j 流式 writer，条目仍是 STORED（图片不需要再压一遍），
     * 加密方式固定 ZipCrypto —— 见类注释里为什么不用 AES-256。
     *
     * zip4j 的 STORED 条目也要求先给 `entrySize` / `entryCRC`，正好用预扫结果，
     * 所以这里和 JDK 路径共用同一份 [CbzPage]。
     */
    private class EncryptedZipSink(out: OutputStream, password: String) : ZipSink {
        private val zip = Zip4jOutputStream(BufferedOutputStream(out, BUFFER_SIZE), password.toCharArray())

        override fun putEntry(name: String, size: Long, crc: Long) {
            val parameters = ZipParameters().apply {
                fileNameInZip = name
                compressionMethod = CompressionMethod.STORE
                entrySize = size
                entryCRC = crc
                isEncryptFiles = true
                encryptionMethod = EncryptionMethod.ZIP_STANDARD
            }
            zip.putNextEntry(parameters)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) = zip.write(buffer, offset, length)

        override fun closeEntry() {
            zip.closeEntry()
        }

        override fun close() = zip.close()
    }
}
