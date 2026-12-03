package com.whightepapher.ehlocal.core

import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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
 * 流式写 CBZ：`ZipOutputStream` 直接套在目标输出流上，一页一页 `copy`，
 * 任何时刻内存里只有 64KB 缓冲 —— 196 页 / 100 MB 的书也不会 OOM。
 *
 * 图片用 **STORED（不压缩）**：图片本身就是压缩格式，再 deflate 既慢又省不下字节；
 * 代价是 Java 的 STORED 条目必须在写之前给出 size / crc，所以每张图多读一遍
 * （预扫只算 CRC 不占内存），仍然是磁盘顺序读，比压缩快得多。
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
     * 写整个 CBZ。
     *
     * @param pages 已排序好的页面（[CbzPage.entryName] 就是 zip 内的文件名）
     * @param comicInfoXml 非空时作为第一个条目写入（阅读器不用扫全包就能读到元数据）
     * @param onProgress (已写的图片数, 图片总数, 已写字节数)；ComicInfo.xml 不计入图片数
     * @param isCancelled 每 64KB 检查一次；返回 true 立即抛 [CbzCancelledException]
     */
    fun write(
        out: OutputStream,
        pages: List<CbzPage>,
        comicInfoXml: String? = null,
        onProgress: (done: Int, total: Int, bytes: Long) -> Unit = { _, _, _ -> },
        isCancelled: () -> Boolean = { false },
    ) {
        val total = pages.size
        var done = 0
        var written = 0L

        ZipOutputStream(BufferedOutputStream(out, BUFFER_SIZE)).use { zip ->
            if (comicInfoXml != null) {
                val bytes = comicInfoXml.toByteArray(Charsets.UTF_8)
                zip.putNextEntry(
                    ZipEntry(ComicInfo.FILE_NAME).apply {
                        method = ZipEntry.STORED
                        size = bytes.size.toLong()
                        compressedSize = size
                        crc = crc32Of(bytes)
                    },
                )
                zip.write(bytes)
                zip.closeEntry()
                written += bytes.size
            }

            for (page in pages) {
                if (isCancelled()) throw CbzCancelledException()
                zip.putNextEntry(
                    ZipEntry(page.entryName).apply {
                        method = ZipEntry.STORED
                        size = page.size
                        compressedSize = page.size
                        crc = page.crc32
                    },
                )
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

            zip.finish()
        }
    }
}
