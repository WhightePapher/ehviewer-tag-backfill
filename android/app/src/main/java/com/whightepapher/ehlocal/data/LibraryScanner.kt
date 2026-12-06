package com.whightepapher.ehlocal.data

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.whightepapher.ehlocal.core.FileLibraryScan
import com.whightepapher.ehlocal.core.ScannedRecord
import com.whightepapher.ehlocal.core.SpiderInfoParser
import java.io.File
import java.io.IOException

/**
 * 扫下载根目录：读每个子目录的 `.ehviewer`，失败时用目录名兜底。
 *
 * **只读**：这里只有 listFiles / readText / openInputStream，
 * 没有任何 create / delete / rename / write 调用。
 */
class LibraryScanner(private val context: Context) {

    fun scan(
        settings: AppSettings,
        knownMtimes: Map<String, Long>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): ScanOutcome {
        val tree = settings.treeUri
        return if (tree != null) {
            scanSaf(Uri.parse(tree), knownMtimes, onProgress)
        } else {
            scanFileSystem(File(settings.rootPath), knownMtimes, onProgress)
        }
    }

    // ------------------------------------------------------------------ 原始路径

    private fun scanFileSystem(
        root: File,
        known: Map<String, Long>,
        onProgress: (Int, Int) -> Unit,
    ): ScanOutcome {
        if (!root.isDirectory) throw IOException("下载根目录不存在或无法读取：${root.absolutePath}")
        val result = FileLibraryScan.scan(root, known, onProgress)
        return ScanOutcome(
            presentDirnames = result.presentDirnames,
            records = result.records,
            skipped = result.skipped,
            unchanged = result.unchanged,
            stampedMtimes = result.stampedMtimes,
            elapsedMs = result.elapsedMs,
            root = root.absolutePath,
        )
    }

    // ------------------------------------------------------------------ SAF 回退

    private fun scanSaf(
        treeUri: Uri,
        known: Map<String, Long>,
        onProgress: (Int, Int) -> Unit,
    ): ScanOutcome {
        val started = System.currentTimeMillis()
        val tree = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IOException("无法打开授权的目录：$treeUri")
        if (!tree.isDirectory) throw IOException("授权的 Uri 不是目录：$treeUri")

        val dirs = tree.listFiles().filter { it.isDirectory }.sortedBy { it.name.orEmpty() }
        val present = ArrayList<String>(dirs.size)
        val pending = ArrayList<DocumentFile>(dirs.size)
        val stamps = HashMap<String, Long>()
        var unchanged = 0

        for (dir in dirs) {
            val name = dir.name ?: continue
            present.add(name)
            val mtime = dir.lastModified()
            val cached = known[name]
            when {
                cached == null -> pending.add(dir)
                cached != 0L && cached == mtime -> unchanged++
                cached == 0L -> {
                    unchanged++
                    stamps[name] = mtime
                }

                else -> pending.add(dir)
            }
        }

        val records = ArrayList<ScannedRecord>(pending.size)
        var skipped = 0
        pending.forEachIndexed { index, dir ->
            val name = dir.name ?: return@forEachIndexed
            val record = try {
                readSafRecord(dir, name)
            } catch (e: Exception) {
                null
            }
            if (record != null) records.add(record) else skipped++
            if (index % 5 == 0 || index == pending.lastIndex) onProgress(index + 1, pending.size)
        }

        return ScanOutcome(
            presentDirnames = present,
            records = records,
            skipped = skipped,
            unchanged = unchanged,
            stampedMtimes = stamps,
            elapsedMs = System.currentTimeMillis() - started,
            root = treeUri.toString(),
        )
    }

    private fun readSafRecord(dir: DocumentFile, name: String): ScannedRecord? {
        val children = dir.listFiles()
        val spider = children.firstOrNull { it.isFile && it.name == ".ehviewer" }
        val info = try {
            spider?.let { file ->
                context.contentResolver.openInputStream(file.uri)?.use { stream ->
                    SpiderInfoParser.parse(stream.readBytes().toString(Charsets.US_ASCII))
                }
            }
        } catch (e: Exception) {
            null
        }

        val gid = info?.gid ?: SpiderInfoParser.gidFromDirName(name) ?: return null
        val images = children
            .asSequence()
            .filter {
                it.isFile && !it.name.orEmpty().startsWith('.') &&
                    it.name.orEmpty().substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS
            }
            .sortedBy { it.name.orEmpty() }
            .toList()
        val cover = images.firstOrNull()?.uri?.toString()
        val mtime = dir.lastModified()

        return ScannedRecord(
            dirname = name,
            gid = gid,
            token = info?.token,
            // 页数优先取 `.ehviewer` 里记的；没有再数目录里的图片文件
            pages = info?.pages?.takeIf { it > 0 } ?: images.size.takeIf { it > 0 },
            source = if (info != null) SOURCE_EHV else SOURCE_DIRNAME,
            cover = cover,
            dirMtime = mtime,
            downloadedAt = mtime,
        )
    }

    companion object {
        const val SOURCE_EHV = FileLibraryScan.SOURCE_EHV
        const val SOURCE_DIRNAME = FileLibraryScan.SOURCE_DIRNAME
        val IMAGE_EXTENSIONS = FileLibraryScan.IMAGE_EXTENSIONS
    }
}
