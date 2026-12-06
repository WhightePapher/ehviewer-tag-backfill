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
            downloaded_at INTEGER NOT NULL DEFAULT 0,
            updated_at  INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        "CREATE INDEX idx_galleries_gid ON galleries(gid)",
        "CREATE INDEX idx_galleries_state ON galleries(tag_state)",
    )

    /** v1 → v2：记住每个目录的 mtime，冷启动只补扫新增 / 变化的目录。 */
    const val ALTER_V2_DIR_MTIME = "ALTER TABLE galleries ADD COLUMN dir_mtime INTEGER NOT NULL DEFAULT 0"

    /** v2 → v3：主页「下载时间」排序用的目录 mtime（毫秒，和 dir_mtime 同源但语义独立）。 */
    const val ALTER_V3_DOWNLOADED_AT =
        "ALTER TABLE galleries ADD COLUMN downloaded_at INTEGER NOT NULL DEFAULT 0"

    /** v3：老行的 downloaded_at 直接从已经记下的 dir_mtime 回填（幂等）。 */
    const val BACKFILL_V3_DOWNLOADED_AT =
        "UPDATE galleries SET downloaded_at = dir_mtime WHERE downloaded_at = 0 AND dir_mtime > 0"

    /**
     * v3：旧版本在代理没开时把**每一本**都写成 `tag_state=2` + 「连接被拒…」，
     * 看起来像扫不上标签。升级后一次性把这些「连接类失败」改成 4（待重试），
     * 下次点「更新标签」会自动带上。改过的行不再是 2，所以重复执行无副作用（幂等）。
     * 服务端明确错误的（HTTP 404 / token 无效）保持 2。
     */
    val MIGRATE_V3_RETRY_STATE: String = """
        UPDATE galleries
        SET tag_state = ${LibraryItem.TAG_RETRY}
        WHERE tag_state = ${LibraryItem.TAG_FAILED}
          AND (
            tag_error LIKE '连接被拒%'
            OR tag_error LIKE '连接超时%'
            OR tag_error LIKE 'timed out%'
            OR tag_error LIKE 'UnknownHost%'
            OR tag_error LIKE '域名解析失败%'
          )
    """.trimIndent()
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
        "downloaded_at" to record.downloadedAt,
    ).apply {
        if (!record.token.isNullOrBlank()) put("token", record.token)
    }
}

/** 抓取失败的落库列（状态由 [FailKind] 决定：4 待重试 / 2 失败）。 */
object TagSql {

    fun failedValues(kind: FailKind, error: String, now: Long = System.currentTimeMillis()): Map<String, Any?> =
        linkedMapOf(
            "tag_state" to if (kind == FailKind.RETRY) LibraryItem.TAG_RETRY else LibraryItem.TAG_FAILED,
            "tag_error" to error,
            "updated_at" to now,
        )

    /**
     * 增量抓取的取数条件：`tag_state=4`（待重试）永远算待抓，下次点「更新标签」自动带上；
     * 只有「重试失败」才把 2（服务端明确错误）也放进计划。
     */
    fun pendingStateClause(includeFailed: Boolean): String =
        if (includeFailed) {
            "(tag_state IN (${LibraryItem.TAG_NONE}, ${LibraryItem.TAG_RETRY}) OR " +
                "tag_state = ${LibraryItem.TAG_FAILED})"
        } else {
            "tag_state IN (${LibraryItem.TAG_NONE}, ${LibraryItem.TAG_RETRY})"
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
