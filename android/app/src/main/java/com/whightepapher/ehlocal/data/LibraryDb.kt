package com.whightepapher.ehlocal.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.whightepapher.ehlocal.core.FetchTarget
import com.whightepapher.ehlocal.core.GalleryMeta
import com.whightepapher.ehlocal.core.GalleryUpdate
import com.whightepapher.ehlocal.core.ImportSql
import com.whightepapher.ehlocal.core.LibraryItem
import com.whightepapher.ehlocal.core.LibrarySchema
import com.whightepapher.ehlocal.core.LocalGallery
import com.whightepapher.ehlocal.core.MetaResult
import com.whightepapher.ehlocal.core.ScanSql
import com.whightepapher.ehlocal.core.ScannedRecord
import com.whightepapher.ehlocal.core.TagRef
import com.whightepapher.ehlocal.core.TagSql

data class ScanOutcome(
    val presentDirnames: List<String>,
    val records: List<ScannedRecord>,
    val skipped: Int,
    val unchanged: Int = 0,
    /** v1 旧行只补记 mtime 的目录。 */
    val stampedMtimes: Map<String, Long> = emptyMap(),
    val elapsedMs: Long,
    val root: String,
)

data class LibraryStats(
    val total: Int = 0,
    val withTags: Int = 0,
    /** 服务端明确错误（tag_state=2），只在「重试失败」时复位。 */
    val failedTags: Int = 0,
    /** 连接类失败（tag_state=4），下次点「更新标签」自动带上。 */
    val retryTags: Int = 0,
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
        for (statement in LibrarySchema.STATEMENTS) db.execSQL(statement)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v2：记住每个目录的 mtime，冷启动只补扫新增/变化的目录
        if (oldVersion < 2) {
            db.execSQL(LibrarySchema.ALTER_V2_DIR_MTIME)
        }
        // v3：主页排序要的 downloaded_at；老行先回填，再把「连接类失败」改成待重试
        if (oldVersion < 3) {
            db.execSQL(LibrarySchema.ALTER_V3_DOWNLOADED_AT)
            db.execSQL(LibrarySchema.BACKFILL_V3_DOWNLOADED_AT)
            db.execSQL(LibrarySchema.MIGRATE_V3_RETRY_STATE)
        }
    }

    /** 写入扫描结果，并按「当前目录清单」清掉已被删除的条目。返回 (新增/更新数, 删除数)。 */
    fun writeScan(records: List<ScannedRecord>, presentDirnames: Collection<String>): Pair<Int, Int> {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (record in records) {
                val values = ScanSql.updateValues(record).toContentValues()
                    .apply { put("dirname", record.dirname) }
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

    /**
     * 待拉标签的 gid（已有 token 的才查得到）。
     *
     * `tag_state=4`（连接类失败）永远算待抓：下次点「更新标签」会自动带上；
     * 只有「重试失败」才把 2 也一起放进来。
     */
    fun pendingTargets(includeFailed: Boolean): List<FetchTarget> {
        val stateClause = TagSql.pendingStateClause(includeFailed)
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
                        TagSql.failedValues(result.kind, result.error, now).toContentValues(),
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
                   title, title_jpn, category, tags, tag_state, tag_error, downloaded_at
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
                        downloadedAt = if (cursor.isNull(12)) 0L else cursor.getLong(12),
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
                   SUM(CASE WHEN tag_state IN (1, 3) THEN 1 ELSE 0 END),
                   SUM(CASE WHEN tag_state = 2 THEN 1 ELSE 0 END),
                   SUM(CASE WHEN tag_state = 4 THEN 1 ELSE 0 END),
                   SUM(CASE WHEN tag_state IN (0, 4) AND token IS NOT NULL AND token <> '' THEN 1 ELSE 0 END),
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
                retryTags = cursor.getInt(3),
                pendingTags = cursor.getInt(4),
                missingToken = cursor.getInt(5),
            )
        }
    }

    /** 导入用：本地库当前的所有行（按 gid 对齐）。 */
    fun localSnapshots(): List<LocalGallery> {
        val out = ArrayList<LocalGallery>()
        readableDatabase.rawQuery(
            "SELECT dirname, gid, token, title, title_jpn, category, tags, tag_state, source FROM galleries",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out.add(
                    LocalGallery(
                        dirname = cursor.getString(0),
                        gid = cursor.getLong(1),
                        token = if (cursor.isNull(2)) null else cursor.getString(2),
                        title = if (cursor.isNull(3)) null else cursor.getString(3),
                        titleJpn = if (cursor.isNull(4)) null else cursor.getString(4),
                        category = if (cursor.isNull(5)) null else cursor.getString(5),
                        tags = TagRef.decode(if (cursor.isNull(6)) null else cursor.getString(6)),
                        tagState = cursor.getInt(7),
                        source = cursor.getString(8),
                    )
                )
            }
        }
        return out
    }

    /** 写入导入计划。重复导入写的是同一批值，不会堆标签。 */
    fun applyImport(updates: List<GalleryUpdate>): Int {
        if (updates.isEmpty()) return 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            val now = System.currentTimeMillis()
            var written = 0
            for (update in updates) {
                val values = ImportSql.updateValues(update, now).toContentValues()
                written += db.update("galleries", values, "dirname = ?", arrayOf(update.dirname))
            }
            db.setTransactionSuccessful()
            return written
        } finally {
            db.endTransaction()
        }
    }

    fun dirnames(): Set<String> {
        val out = HashSet<String>()
        readableDatabase.rawQuery("SELECT dirname FROM galleries", null).use { cursor ->
            while (cursor.moveToNext()) out.add(cursor.getString(0))
        }
        return out
    }

    /** 数据库里已有记录、只是 mtime 未知：只补记 mtime（和排序用的 downloaded_at），不碰其它列。 */
    fun stampMtimes(stamps: Map<String, Long>) {
        if (stamps.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((dirname, mtime) in stamps) {
                db.execSQL(
                    "UPDATE galleries SET dir_mtime = ?, " +
                        "downloaded_at = CASE WHEN downloaded_at = 0 THEN ? ELSE downloaded_at END " +
                        "WHERE dirname = ?",
                    arrayOf(mtime, mtime, dirname),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** dirname → 上次扫描时的目录 mtime（增量扫描的缓存）。 */
    fun scanSnapshots(): Map<String, Long> {
        val out = HashMap<String, Long>()
        readableDatabase.rawQuery("SELECT dirname, dir_mtime FROM galleries", null).use { cursor ->
            while (cursor.moveToNext()) out[cursor.getString(0)] = cursor.getLong(1)
        }
        return out
    }

    fun clearAll() {
        writableDatabase.execSQL("DELETE FROM galleries")
    }

    companion object {
        private const val DB_NAME = "ehlocal.db"
        private const val DB_VERSION = 3
    }
}

/** 列名 → 值（`null` 走 putNull，让它真的写 NULL）。 */
private fun Map<String, Any?>.toContentValues(): ContentValues = ContentValues().apply {
    for ((key, value) in this@toContentValues) {
        when (value) {
            null -> putNull(key)
            is Int -> put(key, value)
            is Long -> put(key, value)
            is Float -> put(key, value)
            is Double -> put(key, value)
            is Boolean -> put(key, value)
            else -> put(key, value.toString())
        }
    }
}
