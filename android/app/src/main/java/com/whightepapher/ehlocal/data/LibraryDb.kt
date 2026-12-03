package com.whightepapher.ehlocal.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.whightepapher.ehlocal.core.FetchTarget
import com.whightepapher.ehlocal.core.GalleryMeta
import com.whightepapher.ehlocal.core.LibraryItem
import com.whightepapher.ehlocal.core.MetaResult
import com.whightepapher.ehlocal.core.ScannedRecord
import com.whightepapher.ehlocal.core.TagRef

data class ScanOutcome(
    val presentDirnames: List<String>,
    val records: List<ScannedRecord>,
    val skipped: Int,
    val elapsedMs: Long,
    val root: String,
)

data class LibraryStats(
    val total: Int = 0,
    val withTags: Int = 0,
    val failedTags: Int = 0,
    val pendingTags: Int = 0,
    val missingToken: Int = 0,
) {
    val tagCoverage: Float get() = if (total == 0) 0f else withTags.toFloat() / total
}

/**
 * 本地索引库（App 私有 SQLite）。
 * 只存元数据，不写任何东西到下载目录 —— 这是「不影响绿e」的核心保证。
 */
class LibraryDb(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE galleries (
                dirname     TEXT PRIMARY KEY NOT NULL,
                gid         INTEGER NOT NULL,
                token       TEXT,
                pages       INTEGER,
                filecount   INTEGER,
                source      TEXT NOT NULL,
                cover       TEXT,
                title       TEXT,
                title_jpn   TEXT,
                category    TEXT,
                tags        TEXT,
                tag_state   INTEGER NOT NULL DEFAULT 0,
                tag_error   TEXT,
                updated_at  INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_galleries_gid ON galleries(gid)")
        db.execSQL("CREATE INDEX idx_galleries_state ON galleries(tag_state)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 只有 v1；未来版本在这里做迁移
    }

    /** 写入扫描结果，并按「当前目录清单」清掉已被删除的条目。返回 (新增/更新数, 删除数)。 */
    fun writeScan(records: List<ScannedRecord>, presentDirnames: Collection<String>): Pair<Int, Int> {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (record in records) {
                val values = ContentValues().apply {
                    put("dirname", record.dirname)
                    put("gid", record.gid)
                    put("token", record.token)
                    put("pages", record.pages)
                    put("source", record.source)
                    put("cover", record.cover)
                }
                val updated = db.update("galleries", values, "dirname = ?", arrayOf(record.dirname))
                if (updated == 0) {
                    db.insertWithOnConflict("galleries", null, values, SQLiteDatabase.CONFLICT_IGNORE)
                }
            }

            val present = presentDirnames.toHashSet()
            val existing = ArrayList<String>()
            db.rawQuery("SELECT dirname FROM galleries", null).use { cursor ->
                while (cursor.moveToNext()) existing.add(cursor.getString(0))
            }
            var removed = 0
            for (name in existing) {
                if (name !in present) {
                    db.delete("galleries", "dirname = ?", arrayOf(name))
                    removed++
                }
            }
            db.setTransactionSuccessful()
            return records.size to removed
        } finally {
            db.endTransaction()
        }
    }

    /** 待拉标签的 gid（已有 token 的才查得到）。 */
    fun pendingTargets(includeFailed: Boolean): List<FetchTarget> {
        val stateClause = if (includeFailed) "(tag_state = 0 OR tag_state = 2)" else "tag_state = 0"
        val sql = """
            SELECT gid, token FROM galleries
            WHERE token IS NOT NULL AND token <> '' AND $stateClause
            GROUP BY gid
            ORDER BY gid
        """.trimIndent()
        val out = ArrayList<FetchTarget>()
        readableDatabase.rawQuery(sql, null).use { cursor ->
            while (cursor.moveToNext()) {
                out.add(FetchTarget(gid = cursor.getLong(0), token = cursor.getString(1)))
            }
        }
        return out
    }

    fun knownGidsWithTags(): Set<Long> {
        val out = HashSet<Long>()
        readableDatabase.rawQuery("SELECT gid FROM galleries WHERE tag_state = 1", null).use { cursor ->
            while (cursor.moveToNext()) out.add(cursor.getLong(0))
        }
        return out
    }

    fun applyResults(results: Map<Long, MetaResult>) {
        if (results.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val now = System.currentTimeMillis()
            for ((gid, result) in results) {
                when (result) {
                    is MetaResult.Ok -> db.update(
                        "galleries",
                        metaValues(result.meta, now),
                        "gid = ?",
                        arrayOf(gid.toString()),
                    )

                    is MetaResult.Failed -> db.update(
                        "galleries",
                        ContentValues().apply {
                            put("tag_state", LibraryItem.TAG_FAILED)
                            put("tag_error", result.error)
                            put("updated_at", now)
                        },
                        "gid = ?",
                        arrayOf(gid.toString()),
                    )
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun metaValues(meta: GalleryMeta, now: Long): ContentValues = ContentValues().apply {
        put("title", meta.title)
        put("title_jpn", meta.titleJpn)
        put("category", meta.category)
        put("tags", TagRef.encode(meta.tags))
        put("filecount", meta.fileCount)
        put("tag_state", LibraryItem.TAG_OK)
        putNull("tag_error")
        put("updated_at", now)
    }

    /** 把一个已标记失败的条目标记回待更新（“重试失败”按钮）。 */
    fun resetFailed() {
        writableDatabase.execSQL(
            "UPDATE galleries SET tag_state = 0, tag_error = NULL WHERE tag_state = 2"
        )
    }

    fun loadItems(): List<LibraryItem> {
        val out = ArrayList<LibraryItem>()
        val sql = """
            SELECT dirname, gid, token, COALESCE(pages, filecount), source, cover,
                   title, title_jpn, category, tags, tag_state, tag_error
            FROM galleries
            ORDER BY dirname COLLATE NOCASE
        """.trimIndent()
        readableDatabase.rawQuery(sql, null).use { cursor ->
            while (cursor.moveToNext()) {
                out.add(
                    LibraryItem(
                        dirname = cursor.getString(0),
                        gid = cursor.getLong(1),
                        token = if (cursor.isNull(2)) null else cursor.getString(2),
                        pages = if (cursor.isNull(3)) null else cursor.getInt(3),
                        source = cursor.getString(4),
                        coverRef = if (cursor.isNull(5)) null else cursor.getString(5),
                        title = if (cursor.isNull(6)) null else cursor.getString(6),
                        titleJpn = if (cursor.isNull(7)) null else cursor.getString(7),
                        category = if (cursor.isNull(8)) null else cursor.getString(8),
                        tags = TagRef.decode(if (cursor.isNull(9)) null else cursor.getString(9)),
                        tagState = cursor.getInt(10),
                        tagError = if (cursor.isNull(11)) null else cursor.getString(11),
                    )
                )
            }
        }
        return out
    }

    fun stats(): LibraryStats {
        readableDatabase.rawQuery(
            """
            SELECT COUNT(*),
                   SUM(CASE WHEN tag_state = 1 THEN 1 ELSE 0 END),
                   SUM(CASE WHEN tag_state = 2 THEN 1 ELSE 0 END),
                   SUM(CASE WHEN tag_state = 0 AND token IS NOT NULL AND token <> '' THEN 1 ELSE 0 END),
                   SUM(CASE WHEN token IS NULL OR token = '' THEN 1 ELSE 0 END)
            FROM galleries
            """.trimIndent(),
            null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) return LibraryStats()
            return LibraryStats(
                total = cursor.getInt(0),
                withTags = cursor.getInt(1),
                failedTags = cursor.getInt(2),
                pendingTags = cursor.getInt(3),
                missingToken = cursor.getInt(4),
            )
        }
    }

    fun dirnames(): Set<String> {
        val out = HashSet<String>()
        readableDatabase.rawQuery("SELECT dirname FROM galleries", null).use { cursor ->
            while (cursor.moveToNext()) out.add(cursor.getString(0))
        }
        return out
    }

    fun clearAll() {
        writableDatabase.execSQL("DELETE FROM galleries")
    }

    companion object {
        private const val DB_NAME = "ehlocal.db"
        private const val DB_VERSION = 1
    }
}
