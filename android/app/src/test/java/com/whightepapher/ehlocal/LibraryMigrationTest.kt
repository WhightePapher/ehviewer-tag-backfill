package com.whightepapher.ehlocal

import com.whightepapher.ehlocal.core.FailKind
import com.whightepapher.ehlocal.core.LibraryItem
import com.whightepapher.ehlocal.core.LibrarySchema
import com.whightepapher.ehlocal.core.TagSql
import java.io.File
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v2 → v3 迁移：老库里那批「代理没开时写的 tag_state=2 + 连接被拒」要批量改成 4（待重试），
 * 而且重复执行不能再动任何行；`downloaded_at` 从已经记下的 dir_mtime 回填。
 *
 * 用 sqlite-jdbc 建一张 **v2 形状**的表（没有 downloaded_at），和生产 onUpgrade 用同一份
 * [LibrarySchema] SQL 推进，保证测的不是另写的一套语句。
 */
class LibraryMigrationTest {

    /** v2 的表结构（v3 之前的样子）。 */
    private val V2_SCHEMA = """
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
    """.trimIndent()

    private data class Row(val dirname: String, val gid: Long, val state: Int, val error: String?, val dirMtime: Long)

    private fun rows() = listOf(
        Row("4366502-refused", 4366502L, 2, "连接被拒（ConnectException，代理端口对不对？）", 1_700_000_001_000L),
        Row("4381705-timeout", 4381705L, 2, "连接超时（SocketTimeoutException）", 1_700_000_002_000L),
        Row("4381285-timed-out", 4381285L, 2, "timed out", 1_700_000_003_000L),
        Row("3967417-unknown-host", 3967417L, 2, "UnknownHost（api.e-hentai.org）", 0L),
        Row("100005-dns", 100005L, 2, "域名解析失败（UnknownHostException，检查 DNS / 代理）", 1_700_000_004_000L),
        Row("404-permanent", 404L, 2, "HTTP 404 Not Found", 1_700_000_005_000L),
        Row("token-permanent", 405L, 2, "Key missing, or incorrect key provided.", 1_700_000_006_000L),
        Row("already-ok", 406L, 1, null, 1_700_000_007_000L),
        Row("never-scanned", 407L, 0, null, 0L),
    )

    private fun newV2Db(): Connection {
        val file: File = Files.createTempFile("ehlocal-v2", ".db").toFile().apply { deleteOnExit() }
        val conn = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}")
        exec(conn, V2_SCHEMA)
        for (row in rows()) {
            conn.prepareStatement(
                "INSERT INTO galleries (dirname, gid, token, source, tag_state, tag_error, dir_mtime) " +
                    "VALUES (?, ?, 'tok', '.ehviewer', ?, ?, ?)"
            ).use { st ->
                st.setString(1, row.dirname)
                st.setLong(2, row.gid)
                st.setInt(3, row.state)
                st.setString(4, row.error)
                st.setLong(5, row.dirMtime)
                st.executeUpdate()
            }
        }
        return conn
    }

    @Test
    fun `upgrade moves only connection-class failures to retry and backfills downloaded at`() {
        newV2Db().use { conn ->
            // 生产 onUpgrade(oldVersion=2, newVersion=3) 的三条语句
            exec(conn, LibrarySchema.ALTER_V3_DOWNLOADED_AT)
            exec(conn, LibrarySchema.BACKFILL_V3_DOWNLOADED_AT)
            exec(conn, LibrarySchema.MIGRATE_V3_RETRY_STATE)

            assertEquals(4, state(conn, "4366502-refused"))
            assertEquals(4, state(conn, "4381705-timeout"))
            assertEquals(4, state(conn, "4381285-timed-out"))
            assertEquals(4, state(conn, "3967417-unknown-host"))
            assertEquals(4, state(conn, "100005-dns"))

            // 服务端明确错误保持 2，已成功/待抓的也不动
            assertEquals(2, state(conn, "404-permanent"))
            assertEquals(2, state(conn, "token-permanent"))
            assertEquals(1, state(conn, "already-ok"))
            assertEquals(0, state(conn, "never-scanned"))

            // 失败原因保留（用户还能看到为什么）
            assertEquals("HTTP 404 Not Found", text(conn, "SELECT tag_error FROM galleries WHERE dirname = '404-permanent'"))

            // downloaded_at = dir_mtime；没记过 mtime 的仍是 0
            assertEquals(1_700_000_001_000L, longValue(conn, "SELECT downloaded_at FROM galleries WHERE dirname = '4366502-refused'"))
            assertEquals(0L, longValue(conn, "SELECT downloaded_at FROM galleries WHERE dirname = '3967417-unknown-host'"))
        }
    }

    @Test
    fun `migration and backfill are idempotent`() {
        newV2Db().use { conn ->
            exec(conn, LibrarySchema.ALTER_V3_DOWNLOADED_AT)
            exec(conn, LibrarySchema.BACKFILL_V3_DOWNLOADED_AT)
            exec(conn, LibrarySchema.MIGRATE_V3_RETRY_STATE)

            val retryAfterFirst = count(conn, "SELECT COUNT(*) FROM galleries WHERE tag_state = 4")
            val failedAfterFirst = count(conn, "SELECT COUNT(*) FROM galleries WHERE tag_state = 2")
            val stampsAfterFirst = downloadedStamps(conn)

            // 再跑两遍：改过的行不再是 2，UPDATE 命中 0 行
            repeat(2) {
                exec(conn, LibrarySchema.BACKFILL_V3_DOWNLOADED_AT)
                exec(conn, LibrarySchema.MIGRATE_V3_RETRY_STATE)
            }

            assertEquals(5, retryAfterFirst)
            assertEquals(2, failedAfterFirst)
            assertEquals(retryAfterFirst, count(conn, "SELECT COUNT(*) FROM galleries WHERE tag_state = 4"))
            assertEquals(failedAfterFirst, count(conn, "SELECT COUNT(*) FROM galleries WHERE tag_state = 2"))
            assertEquals(stampsAfterFirst, downloadedStamps(conn))
            assertEquals(9, count(conn, "SELECT COUNT(*) FROM galleries"))
            // 4 待重试的行仍然带着解释原因
            assertEquals(
                "连接超时（SocketTimeoutException）",
                text(conn, "SELECT tag_error FROM galleries WHERE dirname = '4381705-timeout'"),
            )
        }
    }

    @Test
    fun `retry rows are picked up by the normal incremental query`() {
        newV2Db().use { conn ->
            exec(conn, LibrarySchema.ALTER_V3_DOWNLOADED_AT)
            exec(conn, LibrarySchema.MIGRATE_V3_RETRY_STATE)

            // 生产 LibraryDb.pendingTargets 用的就是这份条件（含 token 过滤）
            val clause = TagSql.pendingStateClause(includeFailed = false)
            val planned = ArrayList<String>()
            conn.createStatement().use { st ->
                st.executeQuery(
                    "SELECT dirname FROM galleries WHERE token IS NOT NULL AND token <> '' AND $clause ORDER BY dirname"
                ).use { rs -> while (rs.next()) planned.add(rs.getString(1)) }
            }

            // 0 + 4 都进计划；2（404 / token 无效）不进来
            assertEquals(
                listOf(
                    "100005-dns",
                    "3967417-unknown-host",
                    "4366502-refused",
                    "4381285-timed-out",
                    "4381705-timeout",
                    "never-scanned",
                ).sorted(),
                planned.sorted(),
            )
            assertEquals(6, planned.size) // 5 个待重试 + 1 个原本待抓
            assertNull(planned.firstOrNull { it.contains("404") })
            assertNull(planned.firstOrNull { it.contains("token-permanent") })

            // 「重试失败」才把 2 放进来
            val withFailed = TagSql.pendingStateClause(includeFailed = true)
            assertEquals(
                8,
                count(conn, "SELECT COUNT(*) FROM galleries WHERE token IS NOT NULL AND token <> '' AND $withFailed"),
            )
        }
    }

    @Test
    fun `failed kind chooses state 4 or 2 when writing results`() {
        newV2Db().use { conn ->
            exec(conn, LibrarySchema.ALTER_V3_DOWNLOADED_AT)
            val now = 1_700_000_100_000L

            applyColumns(conn, "4366502-refused", TagSql.failedValues(FailKind.RETRY, "连接被拒（ConnectException）", now))
            applyColumns(conn, "404-permanent", TagSql.failedValues(FailKind.PERMANENT, "HTTP 404 Not Found", now))

            assertEquals(LibraryItem.TAG_RETRY, state(conn, "4366502-refused"))
            assertEquals(LibraryItem.TAG_FAILED, state(conn, "404-permanent"))
            assertEquals(now, longValue(conn, "SELECT updated_at FROM galleries WHERE dirname = '4366502-refused'"))
        }
    }

    // ------------------------------------------------------------------ JDBC 工具

    private fun state(conn: Connection, dirname: String): Int =
        count(conn, "SELECT tag_state FROM galleries WHERE dirname = '$dirname'")

    private fun downloadedStamps(conn: Connection): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        conn.createStatement().use { st ->
            st.executeQuery("SELECT dirname, downloaded_at FROM galleries ORDER BY dirname").use { rs ->
                while (rs.next()) out[rs.getString(1)] = rs.getLong(2)
            }
        }
        return out
    }

    private fun applyColumns(conn: Connection, dirname: String, columns: Map<String, Any?>) {
        val sql = "UPDATE galleries SET " + columns.keys.joinToString(", ") { "$it = ?" } + " WHERE dirname = ?"
        conn.prepareStatement(sql).use { st ->
            columns.values.forEachIndexed { index, value -> st.setObject(index + 1, value) }
            st.setString(columns.size + 1, dirname)
            st.executeUpdate()
        }
    }

    private fun exec(conn: Connection, sql: String) {
        conn.createStatement().use { it.execute(sql) }
    }

    private fun count(conn: Connection, sql: String): Int =
        conn.createStatement().use { st -> st.executeQuery(sql).use { rs -> if (rs.next()) rs.getInt(1) else -1 } }

    /** 时间戳（dir_mtime / downloaded_at）超出 Int，必须按 Long 读。 */
    private fun longValue(conn: Connection, sql: String): Long =
        conn.createStatement().use { st -> st.executeQuery(sql).use { rs -> if (rs.next()) rs.getLong(1) else -1L } }

    private fun text(conn: Connection, sql: String): String? =
        conn.createStatement().use { st -> st.executeQuery(sql).use { rs -> if (rs.next()) rs.getString(1) else null } }

    private companion object {
        init {
            Class.forName("org.sqlite.JDBC")
        }
    }
}
