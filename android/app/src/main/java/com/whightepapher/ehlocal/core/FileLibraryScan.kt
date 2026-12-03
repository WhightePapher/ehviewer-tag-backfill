package com.whightepapher.ehlocal.core

import java.io.File

/** 扫描到的一条记录（纯 JVM 数据，便于单测）。 */
data class ScannedRecord(
    val dirname: String,
    val gid: Long,
    val token: String?,
    val pages: Int?,
    val source: String,
    val cover: String?,
)

data class FileScanResult(
    val presentDirnames: List<String>,
    val records: List<ScannedRecord>,
    val skipped: Int,
    val elapsedMs: Long,
)

/**
 * 原始路径模式下的扫描实现（不依赖 Android，可在 JVM 上直接跑单测）。
 *
 * 只读：只有 listFiles / readText，没有任何写操作。
 * 单个目录解析失败只记 skipped，不影响整体。
 */
object FileLibraryScan {

    const val SOURCE_EHV = ".ehviewer"
    const val SOURCE_DIRNAME = "dirname"

    val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif")

    fun scan(
        root: File,
        known: Set<String> = emptySet(),
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): FileScanResult {
        val started = System.currentTimeMillis()
        require(root.isDirectory) { "不是目录或不可读：${root.absolutePath}" }

        val dirs = root.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name } ?: emptyList()
        val present = ArrayList<String>(dirs.size)
        val records = ArrayList<ScannedRecord>(dirs.size)
        var skipped = 0

        dirs.forEachIndexed { index, dir ->
            val name = dir.name
            present.add(name)
            if (name !in known) {
                val record = try {
                    readRecord(dir)
                } catch (e: Exception) {
                    null
                }
                if (record != null) records.add(record) else skipped++
            }
            if (index % 25 == 0 || index == dirs.lastIndex) onProgress(index + 1, dirs.size)
        }

        return FileScanResult(
            presentDirnames = present,
            records = records,
            skipped = skipped,
            elapsedMs = System.currentTimeMillis() - started,
        )
    }

    fun readRecord(dir: File): ScannedRecord? {
        val name = dir.name
        val info = try {
            val spider = File(dir, SOURCE_EHV)
            if (spider.isFile && spider.length() in 1L..1_000_000L) {
                SpiderInfoParser.parse(spider.readText(Charsets.US_ASCII))
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }

        val gid = info?.gid ?: SpiderInfoParser.gidFromDirName(name) ?: return null
        val cover = try {
            firstImage(dir)?.absolutePath
        } catch (e: Exception) {
            null
        }
        return ScannedRecord(
            dirname = name,
            gid = gid,
            token = info?.token,
            pages = info?.pages,
            source = if (info != null) SOURCE_EHV else SOURCE_DIRNAME,
            cover = cover,
        )
    }

    fun firstImage(dir: File): File? =
        dir.listFiles()
            ?.asSequence()
            ?.filter { it.isFile && !it.name.startsWith('.') && it.extension.lowercase() in IMAGE_EXTENSIONS }
            ?.minByOrNull { it.name }
}
