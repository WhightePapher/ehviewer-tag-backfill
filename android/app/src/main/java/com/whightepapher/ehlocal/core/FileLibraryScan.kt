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
    /** 目录的 lastModified：下次增量扫描据此判断要不要重新解析。 */
    val dirMtime: Long = 0L,
    /** 目录 mtime（毫秒），主页「下载时间」排序用；与 [dirMtime] 同源。 */
    val downloadedAt: Long = dirMtime,
)

data class FileScanResult(
    val presentDirnames: List<String>,
    val records: List<ScannedRecord>,
    val skipped: Int,
    /** 目录没变、直接复用数据库缓存的数量。 */
    val unchanged: Int,
    /** 数据库里已有记录但 mtime 未知（v1 升级上来的）：只补记 mtime，不重新解析。 */
    val stampedMtimes: Map<String, Long>,
    val elapsedMs: Long,
)

/**
 * 原始路径模式下的扫描实现（不依赖 Android，可在 JVM 上直接跑单测）。
 *
 * 只读：只有 listFiles / readText，没有任何写操作。
 * 单个目录解析失败只记 skipped，不影响整体。
 *
 * 增量：调用方给「上次扫描时每个目录的 mtime」，只有新增目录和 mtime 变了的目录才解析；
 * 没变的目录完全不读 `.ehviewer`，所以补扫 0 个变化时是一次纯 stat。
 */
object FileLibraryScan {

    const val SOURCE_EHV = ".ehviewer"
    const val SOURCE_DIRNAME = "dirname"

    val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif")

    fun scan(
        root: File,
        knownMtimes: Map<String, Long> = emptyMap(),
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): FileScanResult {
        val started = System.currentTimeMillis()
        require(root.isDirectory) { "不是目录或不可读：${root.absolutePath}" }

        val dirs = root.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name } ?: emptyList()
        val present = ArrayList<String>(dirs.size)
        val pending = ArrayList<File>(dirs.size)
        val stamps = HashMap<String, Long>()
        var unchanged = 0

        for (dir in dirs) {
            present.add(dir.name)
            val mtime = dir.lastModified()
            val cached = knownMtimes[dir.name]
            when {
                cached == null -> pending.add(dir) // 新目录：解析
                cached != 0L && cached == mtime -> unchanged++ // 没变：复用缓存
                cached == 0L -> {
                    // v1 升级上来的旧行：已经有解析结果，只补记 mtime，不重扫整库
                    unchanged++
                    stamps[dir.name] = mtime
                }

                else -> pending.add(dir) // 变了：重新解析
            }
        }

        val records = ArrayList<ScannedRecord>(pending.size)
        var skipped = 0
        pending.forEachIndexed { index, dir ->
            val record = try {
                readRecord(dir)
            } catch (e: Exception) {
                null
            }
            if (record != null) records.add(record) else skipped++
            if (index % 25 == 0 || index == pending.lastIndex) onProgress(index + 1, pending.size)
        }

        return FileScanResult(
            presentDirnames = present,
            records = records,
            skipped = skipped,
            unchanged = unchanged,
            stampedMtimes = stamps,
            elapsedMs = System.currentTimeMillis() - started,
        )
    }

    fun readRecord(dir: File): ScannedRecord? {
        val name = dir.name
        val mtime = dir.lastModified()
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
        val images = try {
            imageFiles(dir)
        } catch (e: Exception) {
            emptyList()
        }
        return ScannedRecord(
            dirname = name,
            gid = gid,
            token = info?.token,
            // 页数优先取 `.ehviewer` 里记的；没有再数目录里的图片文件
            pages = info?.pages?.takeIf { it > 0 } ?: images.size.takeIf { it > 0 },
            source = if (info != null) SOURCE_EHV else SOURCE_DIRNAME,
            cover = images.firstOrNull()?.absolutePath,
            dirMtime = mtime,
            downloadedAt = mtime,
        )
    }

    /** 目录里的图片文件（按文件名排序，跳过隐藏文件）。 */
    fun imageFiles(dir: File): List<File> =
        dir.listFiles()
            ?.filter { it.isFile && !it.name.startsWith('.') && it.extension.lowercase() in IMAGE_EXTENSIONS }
            ?.sortedBy { it.name }
            .orEmpty()

    fun firstImage(dir: File): File? = imageFiles(dir).firstOrNull()
}
