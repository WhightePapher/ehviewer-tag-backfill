package com.whightepapher.ehlocal.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.net.Uri
import com.whightepapher.ehlocal.core.SxjDbRows
import com.whightepapher.ehlocal.core.SxjGallery
import com.whightepapher.ehlocal.core.SxjJson
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * 读用户通过 SAF（`ACTION_OPEN_DOCUMENT`）选中的文件：绿e 的 `eh.db` 或导出 JSON。
 *
 * **只读用户选的文件**：SAF Uri 不一定是真实路径，SQLite 需要随机访问，所以复制一份到 App 私有
 * 缓存目录再以只读模式打开，读完立刻删掉。原始文件一个字节都不写。
 */
object SxjImportSource {

    const val SQLITE_HEADER = "SQLite format 3\u0000"
    private const val MAX_JSON_BYTES = 64L * 1024 * 1024

    fun read(context: Context, uri: Uri, displayName: String? = null): List<SxjGallery> {
        val head = readHead(context, uri)
        val jsonByName = displayName?.lowercase()?.let { it.endsWith(".json") || it.endsWith(".txt") } == true
        return when {
            head.startsWith(SQLITE_HEADER) -> readDb(context, uri)
            head.trimStart().startsWith("{") -> readJson(context, uri)
            jsonByName -> readJson(context, uri)
            else -> throw IllegalArgumentException("认不出文件格式：既不是绿e的 eh.db（SQLite），也不是导入用 JSON")
        }
    }

    // ------------------------------------------------------------------ 嗅探

    private fun readHead(context: Context, uri: Uri): String {
        val buffer = ByteArray(64)
        val read = context.contentResolver.openInputStream(uri)?.use { it.read(buffer) }
            ?: throw IOException("打不开所选文件")
        if (read <= 0) throw IllegalArgumentException("所选文件是空的")
        val bom = if (read >= 3 &&
            buffer[0] == 0xEF.toByte() && buffer[1] == 0xBB.toByte() && buffer[2] == 0xBF.toByte()
        ) 3 else 0
        return String(buffer, bom, read - bom, Charsets.ISO_8859_1)
    }

    // ------------------------------------------------------------------ SQLite

    private fun readDb(context: Context, uri: Uri): List<SxjGallery> {
        val temp = File.createTempFile("sxj-import", ".db", context.cacheDir)
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            } ?: throw IOException("打不开所选文件")
            val db = try {
                SQLiteDatabase.openDatabase(temp.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            } catch (e: SQLiteException) {
                throw IllegalArgumentException("打不开这个 .db：${e.message}")
            }
            try {
                return SxjDbRows.build(
                    downloads = table(db, "DOWNLOADS"),
                    tagRows = table(db, "Gallery_Tags"),
                )
            } finally {
                db.close()
            }
        } finally {
            temp.delete()
        }
    }

    private fun table(db: SQLiteDatabase, name: String): List<Map<String, Any?>> {
        val out = ArrayList<Map<String, Any?>>()
        try {
            db.rawQuery("SELECT * FROM $name", null).use { cursor ->
                while (cursor.moveToNext()) out.add(cursor.row())
            }
        } catch (e: SQLiteException) {
            if (name == "DOWNLOADS") {
                throw IllegalArgumentException("这不是绿e的 eh.db：找不到 DOWNLOADS 表（${e.message}）")
            }
            // 老版本没有 Gallery_Tags：只导入 token / 标题 / 分类
        }
        return out
    }

    private fun Cursor.row(): Map<String, Any?> {
        val row = LinkedHashMap<String, Any?>(columnCount)
        for (index in 0 until columnCount) {
            row[getColumnName(index)] = if (isNull(index)) null else getString(index)
        }
        return row
    }

    // ------------------------------------------------------------------ JSON

    private fun readJson(context: Context, uri: Uri): List<SxjGallery> {
        val text = context.contentResolver.openInputStream(uri)?.use { input ->
            String(input.readCapped(MAX_JSON_BYTES), Charsets.UTF_8)
        } ?: throw IOException("打不开所选文件")
        return try {
            SxjJson.parse(text)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("JSON 格式不对：${e.message}")
        }
    }

    private fun InputStream.readCapped(limit: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = read(buffer)
            if (read <= 0) break
            total += read
            if (total > limit) throw IllegalArgumentException("JSON 文件超过 ${limit / 1024 / 1024} MB")
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}
