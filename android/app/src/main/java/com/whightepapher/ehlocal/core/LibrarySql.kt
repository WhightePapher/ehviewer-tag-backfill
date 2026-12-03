package com.whightepapher.ehlocal.core

/**
 * 本地索引库 `galleries` 的建表 SQL 与「某次写入要动哪些列」的换算。
 *
 * 放在 core（纯 Kotlin、不 import Android）是为了让 JVM 单测能用同一个 schema 和同一套列映射
 * 建一张真的 SQLite 表来验证导入/扫描的落库结果，而不是在测试里另写一份 SQL。
 */
object LibrarySchema {

    const val TABLE = "galleries"

    val STATEMENTS: List<String> = listOf(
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
            dir_mtime   INTEGER NOT NULL DEFAULT 0,
            updated_at  INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        "CREATE INDEX idx_galleries_gid ON galleries(gid)",
        "CREATE INDEX idx_galleries_state ON galleries(tag_state)",
    )

    /** v1 → v2：记住每个目录的 mtime，冷启动只补扫新增 / 变化的目录。 */
    const val ALTER_V2_DIR_MTIME = "ALTER TABLE galleries ADD COLUMN dir_mtime INTEGER NOT NULL DEFAULT 0"
}

/** 扫描写库要动的列。 */
object ScanSql {

    /**
     * token 只在 `.ehviewer` 里真读到的时候才写。
     *
     * 否则一个「没有 `.ehviewer`、token 由导入补上」的目录，下次增量扫描（mtime 变了、重解析）时
     * 会把 token 写成 NULL，那 9 本又回到拉不到标签的状态。
     */
    fun updateValues(record: ScannedRecord): Map<String, Any?> = linkedMapOf<String, Any?>(
        "gid" to record.gid,
        "pages" to record.pages,
        "source" to record.source,
        "cover" to record.cover,
        "dir_mtime" to record.dirMtime,
    ).apply {
        if (!record.token.isNullOrBlank()) put("token", record.token)
    }
}

/** 导入写库要动的列。`null` = 不覆盖本地已有值。 */
object ImportSql {

    fun updateValues(update: GalleryUpdate, now: Long = System.currentTimeMillis()): Map<String, Any?> {
        val values = LinkedHashMap<String, Any?>()
        values["tags"] = TagRef.encode(update.tags)
        update.title?.let { values["title"] = it }
        update.titleJpn?.let { values["title_jpn"] = it }
        update.category?.let { values["category"] = it }
        update.token?.let { values["token"] = it }
        values["tag_state"] = update.tagState
        // 导入的标签不是“抓取失败”，顺手清掉上一次的失败原因
        if (update.tagState != LibraryItem.TAG_FAILED) values["tag_error"] = null
        values["updated_at"] = now
        return values
    }
}
