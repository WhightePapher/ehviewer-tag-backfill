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
        knownDirnames: Set<String>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): ScanOutcome {
        val tree = settings.treeUri
        return if (tree != null) {
            scanSaf(Uri.parse(tree), knownDirnames, onProgress)
        } else {
            scanFileSystem(File(settings.rootPath), knownDirnames, onProgress)
        }
    }

    // ------------------------------------------------------------------ 原始路径

    private fun scanFileSystem(
        root: File,
        known: Set<String>,
        onProgress: (Int, Int) -> Unit,
    ): ScanOutcome {
        if (!root.isDirectory) throw IOException("下载根目录不存在或无法读取：${root.absolutePath}")
        val result = FileLibraryScan.scan(root, known, onProgress)
        return ScanOutcome(
            presentDirnames = result.presentDirnames,
            records = result.records,
            skipped = result.skipped,
            elapsedMs = result.elapsedMs,
            root = root.absolutePath,
        )
    }

    // ------------------------------------------------------------------ SAF 回退

    private fun scanSaf(
        treeUri: Uri,
        known: Set<String>,
        onProgress: (Int, Int) -> Unit,
    ): ScanOutcome {
        val started = System.currentTimeMillis()
        val tree = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IOException("无法打开授权的目录：$treeUri")
        if (!tree.isDirectory) throw IOException("授权的 Uri 不是目录：$treeUri")

        val dirs = tree.listFiles().filter { it.isDirectory }.sortedBy { it.name.orEmpty() }
        val present = ArrayList<String>(dirs.size)
        val records = ArrayList<ScannedRecord>(dirs.size)
        var skipped = 0

        dirs.forEachIndexed { index, dir ->
            val name = dir.name ?: return@forEachIndexed
            present.add(name)
            if (name !in known) {
                val record = try {
                    readSafRecord(dir, name)
                } catch (e: Exception) {
                    null
                }
                if (record != null) records.add(record) else skipped++
            }
            if (index % 5 == 0 || index == dirs.lastIndex) onProgress(index + 1, dirs.size)
        }

        return ScanOutcome(
            presentDirnames = present,
            records = records,
            skipped = skipped,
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
        val cover = children
            .asSequence()
            .filter {
                it.isFile && !it.name.orEmpty().startsWith('.') &&
                    it.name.orEmpty().substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS
            }
            .minByOrNull { it.name.orEmpty() }
            ?.uri
            ?.toString()

        return ScannedRecord(
            dirname = name,
            gid = gid,
            token = info?.token,
            pages = info?.pages,
            source = if (info != null) SOURCE_EHV else SOURCE_DIRNAME,
            cover = cover,
        )
    }

    companion object {
        const val SOURCE_EHV = FileLibraryScan.SOURCE_EHV
        const val SOURCE_DIRNAME = FileLibraryScan.SOURCE_DIRNAME
        val IMAGE_EXTENSIONS = FileLibraryScan.IMAGE_EXTENSIONS
    }
}
