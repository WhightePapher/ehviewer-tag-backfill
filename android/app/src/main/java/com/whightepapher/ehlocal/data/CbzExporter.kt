package com.whightepapher.ehlocal.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.whightepapher.ehlocal.core.BatchExportSummary
import com.whightepapher.ehlocal.core.CbzCancelledException
import com.whightepapher.ehlocal.core.CbzImages
import com.whightepapher.ehlocal.core.CbzNames
import com.whightepapher.ehlocal.core.CbzPage
import com.whightepapher.ehlocal.core.CbzWriter
import com.whightepapher.ehlocal.core.ComicInfo
import com.whightepapher.ehlocal.core.DirEntry
import com.whightepapher.ehlocal.core.ExportException
import com.whightepapher.ehlocal.core.ExportFormat
import com.whightepapher.ehlocal.core.ExportPaths
import com.whightepapher.ehlocal.core.ExportPassword
import com.whightepapher.ehlocal.core.ExportRecipe
import com.whightepapher.ehlocal.core.LibraryItem
import com.whightepapher.ehlocal.core.LocalCbzTarget
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream

/** 导出过程对外暴露的状态（UI 直接显示）。 */
sealed interface ExportState {
    data object Idle : ExportState

    enum class Phase { Prepare, Write }

    /**
     * [Phase.Prepare]：预扫 CRC（STORED 要求先知道大小/CRC，只读不写）；
     * [Phase.Write]：真正往 zip 里写。
     */
    data class Running(
        val title: String,
        val phase: Phase,
        val done: Int,
        val total: Int,
    ) : ExportState

    data class Done(
        val path: String,
        val sizeBytes: Long,
        val pages: Int,
        /** 目标目录里本来就有同名文件，这次覆盖了它。 */
        val overwritten: Boolean,
        /** 这次用了四位数字密码（结果文案要写出来）。 */
        val encrypted: Boolean = false,
    ) : ExportState

    data class Failed(val message: String) : ExportState

    /** 用户返回键取消：写了一半的文件已经删掉。 */
    data class Cancelled(val deletedPartial: Boolean) : ExportState
}

/**
 * 多选批量导出的状态（串行：一本导完再导下一本）。
 *
 * 每本书内部的预扫/写入进度复用 [ExportState.Running] 的 [ExportState.Phase]，
 * 外面再套一层「第几本 / 共几本」，UI 就能拼出
 * `正在导出 3/12：书名… (45/196)`。
 */
sealed interface BatchExportState {
    data object Idle : BatchExportState

    /** 开跑前的预扫：估算总大小 + 查可用空间。 */
    data class Checking(val total: Int) : BatchExportState

    /** 空间不够：等用户确认「仍要继续」；[items] 暂存在仓库里。 */
    data class SpaceWarning(val neededBytes: Long, val availableBytes: Long, val total: Int) : BatchExportState

    data class Running(
        /** 当前第几本（1 起）。 */
        val index: Int,
        val total: Int,
        val title: String,
        val phase: ExportState.Phase,
        /** 当前这本已写页数 / 总页数。 */
        val done: Int,
        val pages: Int,
        val succeeded: Int,
        val failed: Int,
    ) : BatchExportState

    data class Done(val summary: BatchExportSummary) : BatchExportState

    data class Cancelled(val summary: BatchExportSummary) : BatchExportState
}

/** 导出失败且原因可以直接给用户看（定义在 core，SAF 与本地两种实现共用）。 */

data class ExportOutcome(
    val path: String,
    val sizeBytes: Long,
    val pages: Int,
    val overwritten: Boolean,
    val encrypted: Boolean = false,
)

/**
 * 把一本本地漫画打包成压缩包（CBZ = 图片 + ComicInfo.xml；ZIP = 只有图片）。
 *
 * 读：`<下载根目录>/<dirname>/` 下的图片（SAF 授权时走 DocumentFile），**只读**。
 * 写：默认 `/sdcard/Download/EHLocal/`；设置里选过 SAF 目录就写那里。**只写目标目录**。
 * 内存：全程 [CbzWriter] 流式写，64KB 缓冲，不整张读图。
 */
class CbzExporter(
    private val context: Context,
    private val settings: AppSettings,
) {

    private val resolver: ContentResolver get() = context.contentResolver

    /**
     * 导出一本。`password` 为 null 时与以前完全同一条路径（JDK STORED，逐字节一致）；
     * 非 null 时整本用 ZipCrypto 加密（四位数字，批量导出时由调用方传同一个）。
     */
    fun export(
        item: LibraryItem,
        format: ExportFormat = ExportFormat.DEFAULT,
        password: String? = null,
        onState: (ExportState) -> Unit,
        isCancelled: () -> Boolean,
    ): ExportOutcome {
        // 密码只接受恰好 4 位数字；UI 的确定按钮已经拦过，这里是最后一道（也不进日志）。
        if (password != null && !ExportPassword.isValid(password)) {
            throw ExportException("导出密码必须是 4 位数字")
        }
        val title = item.displayTitle
        val source = openSource(item.dirname)
        try {
            val names = CbzImages.select(source.entries())
            if (names.isEmpty()) {
                throw ExportException(
                    "这个目录里没有图片（只认 jpg/jpeg/png/webp/gif/bmp）：${source.displayPath}",
                )
            }
            // CBZ / 纯图片 ZIP 共用同一套 writer，差别只有条目名与是否写 ComicInfo.xml，全在 ExportRecipe 里定。
            val recipe = ExportRecipe.of(format, names)
            val target = resolveTarget()
            val existing = target.existingNames()
            val fileName = CbzNames.planName(item.gid, title, existing, recipe.extension)
            val overwritten = fileName in existing

            val comicInfo = if (recipe.writeComicInfo) {
                ComicInfo.build(
                    title = title,
                    titleJpn = item.titleJpn,
                    category = item.category,
                    tags = item.tags,
                    pageCount = names.size,
                )
            } else {
                null
            }

            // 第一遍：只算 size / CRC（不缓存内容），否则 STORED 条目没法写。
            val pages = ArrayList<CbzPage>(names.size)
            for ((index, name) in names.withIndex()) {
                if (isCancelled()) throw CbzCancelledException()
                onState(ExportState.Running(title, ExportState.Phase.Prepare, index, names.size))
                val handle = source.handle(name)
                val entryName = recipe.entryNames[index]
                val crc = CbzWriter.crc32Of(handle::open, isCancelled)
                pages += CbzPage(entryName, crc.size, crc.crc32, handle::open)
            }

            // 第二遍：流式写。写失败/取消都删掉半成品。
            val sink = target.sink(fileName)
            var written = 0L
            try {
                sink.open().use { out ->
                    CbzWriter.write(
                        out = out,
                        pages = pages,
                        comicInfoXml = comicInfo,
                        password = password,
                        onProgress = { done, total, bytes ->
                            written = bytes
                            onState(ExportState.Running(title, ExportState.Phase.Write, done, total))
                        },
                        isCancelled = isCancelled,
                    )
                }
                sink.commit()
            } catch (t: Throwable) {
                sink.abort()
                throw t
            }

            val estimated = written
            return ExportOutcome(
                path = sink.displayPath,
                sizeBytes = sink.sizeOr(estimated),
                pages = pages.size,
                overwritten = overwritten,
                encrypted = password != null,
            )
        } finally {
            source.close()
        }
    }

    /**
     * 批量导出前的空间预估：各目录里**会被打包的图片**（跳过隐藏文件/非图片）大小之和。
     * CBZ 用 STORED 不压缩，所以图片大小之和基本就是 cbz 大小。
     * 目录不存在/读不到就按 0 算 —— 那本书稍后正式导出时会报出自己的失败原因。
     */
    fun estimateBytes(items: List<LibraryItem>): Long = items.sumOf { item ->
        runCatching {
            val source = openSource(item.dirname)
            try {
                source.imageBytes()
            } finally {
                source.close()
            }
        }.getOrDefault(0L)
    }

    /** 目标分区可用空间；SAF 导出的目录拿不到 statvfs，返回 -1 表示「不知道，别拦」。 */
    fun availableBytes(): Long {
        if (settings.exportTreeUri != null) return -1
        val dir = File(settings.exportDirPath)
        val anchor = if (dir.exists()) dir else dir.parentFile ?: dir
        return runCatching { anchor.usableSpace }.getOrDefault(-1L)
    }

    // ---------------------------------------------------------------- 源目录

    private interface PageHandle {
        val name: String
        fun open(): InputStream
    }

    private interface PageSource {
        val displayPath: String
        fun entries(): List<DirEntry>
        fun handle(name: String): PageHandle

        /** 这本会被打进去的图片总字节数（只 stat，不读内容）。 */
        fun imageBytes(): Long

        fun close() {}
    }

    /** `.ehviewer` 里的下载根目录 / SAF 授权目录，两者都只读。 */
    private fun openSource(dirname: String): PageSource {
        val tree = settings.treeUri
        return if (tree != null) openSafSource(Uri.parse(tree), dirname) else openFileSource(dirname)
    }

    private fun openFileSource(dirname: String): PageSource {
        val dir = File(settings.rootPath, dirname)
        if (!dir.isDirectory) throw ExportException("源目录不存在：${dir.absolutePath}")
        return object : PageSource {
            override val displayPath: String = dir.absolutePath

            override fun entries(): List<DirEntry> =
                dir.listFiles().orEmpty().map { DirEntry(it.name, it.isDirectory) }

            override fun handle(name: String): PageHandle {
                val file = File(dir, name)
                return object : PageHandle {
                    override val name: String = file.name
                    override fun open(): InputStream = FileInputStream(file)
                }
            }

            override fun imageBytes(): Long =
                CbzImages.select(entries()).sumOf { File(dir, it).length() }
        }
    }

    private fun openSafSource(treeUri: Uri, dirname: String): PageSource {
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw ExportException("打不开授权的下载目录：$treeUri")
        val dir = root.findFile(dirname)
            ?: throw ExportException("源目录不存在：${safBasePath(treeUri)}/$dirname")
        if (!dir.isDirectory) throw ExportException("源路径不是目录：${safBasePath(treeUri)}/$dirname")
        return object : PageSource {
            override val displayPath: String = "${safBasePath(treeUri)}/$dirname"

            override fun entries(): List<DirEntry> =
                dir.listFiles().map { DirEntry(it.name.orEmpty(), it.isDirectory) }

            override fun handle(name: String): PageHandle {
                val doc = dir.findFile(name) ?: throw ExportException("源图片不见了：$name")
                return object : PageHandle {
                    override val name: String = name
                    override fun open(): InputStream =
                        resolver.openInputStream(doc.uri) ?: throw java.io.IOException("打不开源图片：$name")
                }
            }

            override fun imageBytes(): Long =
                CbzImages.select(entries()).sumOf { dir.findFile(it)?.length() ?: 0L }
        }
    }

    // ---------------------------------------------------------------- 目标目录

    private interface Sink {
        val displayPath: String
        fun open(): OutputStream
        fun commit()
        fun abort()
        fun sizeOr(estimated: Long): Long
    }

    private interface ExportTarget {
        val displayPath: String
        fun existingNames(): Set<String>
        fun sink(fileName: String): Sink
    }

    private fun resolveTarget(): ExportTarget {
        val tree = settings.exportTreeUri
        if (tree != null) return SafTarget(Uri.parse(tree))
        val dir = File(settings.exportDirPath)
        // 硬约束：绝不往下载库（或其子目录）里写，配置错了就直接报错。
        ExportPaths.validate(dir, File(settings.rootPath))
        return FileTarget(dir)
    }

    /** 默认目录：`/sdcard/Download/EHLocal/`，不存在就建。先写 `.tmp`，成功后再改名。 */
    private inner class FileTarget(private val dir: File) : ExportTarget {
        override val displayPath: String = "${dir.absolutePath.trimEnd('/')}/"

        override fun existingNames(): Set<String> = LocalCbzTarget.existingNames(dir)

        override fun sink(fileName: String): Sink {
            val fileSink = LocalCbzTarget.sink(dir, fileName)
            return object : Sink {
                override val displayPath: String = fileSink.target.absolutePath
                override fun open(): OutputStream = fileSink.open()
                override fun commit() = fileSink.commit()
                override fun abort() = fileSink.abort()
                override fun sizeOr(estimated: Long): Long = fileSink.sizeOr(estimated)
            }
        }
    }

    /** SAF 目录（用户自己挑的导出目录）：同名先删再建 = 覆盖；取消删掉刚建的文档。 */
    private inner class SafTarget(private val treeUri: Uri) : ExportTarget {
        private val base = safBasePath(treeUri)

        private fun tree(): DocumentFile {
            val dir = DocumentFile.fromTreeUri(context, treeUri)
                ?: throw ExportException("打不开导出目录：$treeUri")
            if (!dir.isDirectory) throw ExportException("导出目录不是一个文件夹：$treeUri")
            if (!dir.canWrite()) throw ExportException("目标目录不可写：$base")
            return dir
        }

        override val displayPath: String = "$base/"

        override fun existingNames(): Set<String> = tree().listFiles().mapNotNull { it.name }.toSet()

        override fun sink(fileName: String): Sink {
            val dir = tree()
            dir.findFile(fileName)?.let { old ->
                if (!old.delete()) throw ExportException("目标已存在且无法覆盖：$base/$fileName")
            }
            val doc = dir.createFile(MIME_CBZ, fileName)
                ?: throw ExportException("目标目录不可写：$base（建不了文件 $fileName）")
            val out = try {
                resolver.openOutputStream(doc.uri, "wt")
            } catch (e: Exception) {
                doc.delete()
                throw ExportException("写不了目标文件：$base/$fileName（${e.message ?: "未知错误"}）")
            } ?: run {
                doc.delete()
                throw ExportException("写不了目标文件：$base/$fileName")
            }
            return object : Sink {
                override val displayPath: String = "$base/$fileName"
                private var done = false

                override fun open(): OutputStream = out

                override fun commit() {
                    done = true
                }

                override fun abort() {
                    runCatching { out.close() }
                    if (!done) doc.delete()
                }

                override fun sizeOr(estimated: Long): Long = estimated
            }
        }
    }

    // ---------------------------------------------------------------- 杂项

    /** SAF tree Uri → 人类可读路径（`primary:Download/EHLocal` → `/sdcard/Download/EHLocal`）。 */
    private fun safBasePath(uri: Uri): String {
        val id = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
            ?: return uri.toString()
        val volume = id.substringBefore(':', "")
        val path = id.substringAfter(':', "")
        val base = when {
            volume.equals("primary", ignoreCase = true) -> "/sdcard"
            volume.equals("home", ignoreCase = true) -> "/storage/emulated/0/Documents"
            volume.isEmpty() -> ""
            else -> "/storage/$volume"
        }
        return (if (path.isEmpty()) base else "$base/$path").trimEnd('/')
    }

    companion object {
        /** 有些文件管理器按 mime 补后缀，用通用二进制类型最安全。 */
        private const val MIME_CBZ = "application/octet-stream"

        /** 兼容旧调用点：格式化实现已经挪到 core 的 [com.whightepapher.ehlocal.core.ExportBytes]。 */
        fun formatBytes(bytes: Long): String = com.whightepapher.ehlocal.core.ExportBytes.format(bytes)
    }
}
