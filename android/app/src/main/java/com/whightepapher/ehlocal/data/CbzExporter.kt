package com.whightepapher.ehlocal.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.whightepapher.ehlocal.core.CbzCancelledException
import com.whightepapher.ehlocal.core.CbzImages
import com.whightepapher.ehlocal.core.CbzNames
import com.whightepapher.ehlocal.core.CbzPage
import com.whightepapher.ehlocal.core.CbzWriter
import com.whightepapher.ehlocal.core.ComicInfo
import com.whightepapher.ehlocal.core.DirEntry
import com.whightepapher.ehlocal.core.ExportException
import com.whightepapher.ehlocal.core.ExportPaths
import com.whightepapher.ehlocal.core.LibraryItem
import com.whightepapher.ehlocal.core.LocalCbzTarget
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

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
    ) : ExportState

    data class Failed(val message: String) : ExportState

    /** 用户返回键取消：写了一半的文件已经删掉。 */
    data class Cancelled(val deletedPartial: Boolean) : ExportState
}

/** 导出失败且原因可以直接给用户看（定义在 core，SAF 与本地两种实现共用）。 */

data class ExportOutcome(
    val path: String,
    val sizeBytes: Long,
    val pages: Int,
    val overwritten: Boolean,
)

/**
 * 把一本本地漫画打包成 CBZ。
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

    fun export(
        item: LibraryItem,
        onState: (ExportState) -> Unit,
        isCancelled: () -> Boolean,
    ): ExportOutcome {
        val title = item.displayTitle
        val source = openSource(item.dirname)
        try {
            val names = CbzImages.select(source.entries())
            if (names.isEmpty()) {
                throw ExportException(
                    "这个目录里没有图片（只认 jpg/jpeg/png/webp/gif/bmp）：${source.displayPath}",
                )
            }
            val target = resolveTarget()
            val existing = target.existingNames()
            val fileName = CbzNames.planName(item.gid, title, existing)
            val overwritten = fileName in existing

            val comicInfo = ComicInfo.build(
                title = title,
                titleJpn = item.titleJpn,
                category = item.category,
                tags = item.tags,
                pageCount = names.size,
            )

            // 第一遍：只算 size / CRC（不缓存内容），否则 STORED 条目没法写。
            val pages = ArrayList<CbzPage>(names.size)
            for ((index, name) in names.withIndex()) {
                if (isCancelled()) throw CbzCancelledException()
                onState(ExportState.Running(title, ExportState.Phase.Prepare, index, names.size))
                val handle = source.handle(name)
                val crc = CbzWriter.crc32Of(handle::open, isCancelled)
                pages += CbzPage(handle.name, crc.size, crc.crc32, handle::open)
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
            )
        } finally {
            source.close()
        }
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

        fun formatBytes(bytes: Long): String {
            if (bytes < 1024) return "$bytes B"
            val mb = bytes / 1024.0 / 1024.0
            if (mb < 1) return String.format(Locale.US, "%.0f KB", bytes / 1024.0)
            return String.format(Locale.US, "%.1f MB", mb)
        }
    }
}
