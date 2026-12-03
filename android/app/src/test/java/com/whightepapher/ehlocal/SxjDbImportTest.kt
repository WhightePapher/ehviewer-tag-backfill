package com.whightepapher.ehlocal

import com.whightepapher.ehlocal.core.FileLibraryScan
import com.whightepapher.ehlocal.core.GalleryUpdate
import com.whightepapher.ehlocal.core.ImportSql
import com.whightepapher.ehlocal.core.LibraryItem
import com.whightepapher.ehlocal.core.LibrarySchema
import com.whightepapher.ehlocal.core.LocalGallery
import com.whightepapher.ehlocal.core.ScanSql
import com.whightepapher.ehlocal.core.ScannedRecord
import com.whightepapher.ehlocal.core.SxjDbRows
import com.whightepapher.ehlocal.core.SxjImporter
import com.whightepapher.ehlocal.core.TagRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager

/**
 * A 路径（直接读绿e 的 `eh.db`）的端到端单测：打开仓库里的合成样本
 * `app/src/test/resources/sxj_sample_eh.db`（DOWNLOADS 8 行 / Gallery_Tags 5 行），
 * 用同一套 schema（[LibrarySchema]）和同一套列映射（[ScanSql] / [ImportSql]）建一张真的本地库，
 * 验证标签拆分、`None`、category 位标志、token 补齐、tag_state=3、幂等、重复扫描不抹 token。
 *
 * 生产代码用 Android 的 `SQLiteDatabase.openDatabase`，这里用 sqlite-jdbc 打开同一个文件；
 * 行解析、映射、合并逻辑都是同一份 core 代码。
 */
class SxjDbImportTest {

    @Test
    fun `fixture db maps category bits tags and None`() {
        val rows = withDb(fixtureFile()) { conn ->
            SxjDbRows.build(readTable(conn, "DOWNLOADS"), readTable(conn, "Gallery_Tags"))
        }
        assertEquals(8, rows.size)
        fun gid(id: Long) = rows.first { it.gid == id }

        // token 全在 DOWNLOADS 里：没有 .ehviewer 的那几本靠这一列
        assertEquals("eeeeeeeeee", gid(100005).token)

        // 标题能自证类型的三本
        assertEquals("Image Set", gid(100005).category) // [Pixiv] sample_user → 0x20
        assertEquals("Manga", gid(100002).category) // A Published Manga Volume 1 → 0x4
        assertEquals("Game CG", gid(100004).category) // Game CG Pack → 0x10

        // 其余按 SXJ 的 EhConfig 位标志（注意样本里 0x1 / 0x8 那两行的标题是噪声，别信标题）
        assertEquals("Doujinshi", gid(100001).category) // 0x2
        assertEquals("Misc", gid(100003).category) // 0x1
        assertEquals("Artist CG", gid(100008).category) // 0x8
        assertEquals("Non-H", gid(100006).category) // 0x100
        assertEquals("Unknown", gid(100007).category) // 0x400 = EhUtils.UNKNOWN，不是 Western

        // 每个命名空间一列、逗号分隔、None 当空
        assertEquals(
            listOf(
                "artist:yohane", "character:eiki shiki", "female:females only", "group:ao",
                "language:chinese", "language:translated", "parody:touhou project",
            ).sorted(),
            gid(100001).tags.map { it.key }.sorted(),
        )
        assertEquals(
            listOf("artist:test author", "language:chinese"),
            gid(100002).tags.map { it.key }.sorted(),
        )
        assertEquals(listOf("language:english"), gid(100007).tags.map { it.key })

        // 没有 Gallery_Tags 行：只有 DOWNLOADS 里的 token / 标题 / 分类
        assertTrue(gid(100005).tags.isEmpty())
        assertEquals("[Pixiv] sample_user (123456)", gid(100005).title)
    }

    @Test
    fun `import into a real galleries table is complete and idempotent`() {
        val source = withDb(fixtureFile()) { conn ->
            SxjDbRows.build(readTable(conn, "DOWNLOADS"), readTable(conn, "Gallery_Tags"))
        }

        val dbFile = Files.createTempFile("ehlocal-import", ".db").toFile().apply { deleteOnExit() }
        withDb(dbFile) { conn ->
            for (statement in LibrarySchema.STATEMENTS) exec(conn, statement)
            seedLibrary(conn)

            // ---- 第一次导入
            val plan = SxjImporter.plan(source, loadLocal(conn))
            assertEquals(6, plan.summary.matched) // 100001..100006 在库里
            assertEquals(4, plan.summary.tagged) // 100001/2/3/6 有标签
            assertEquals(3, plan.summary.tokens) // 100003/4/5 没有 .ehviewer
            assertEquals(2, plan.summary.skipped) // 100007/100008 库里没有
            applyPlan(conn, plan.updates)

            assertEquals(4, count(conn, "SELECT COUNT(*) FROM galleries WHERE tag_state = 3"))
            assertEquals(6, count(conn, "SELECT COUNT(*) FROM galleries"))

            // 本地已有标题、token 的不覆盖
            assertEquals("本地标题", text(conn, "SELECT title FROM galleries WHERE gid = 100001"))
            assertEquals("tok100001", text(conn, "SELECT token FROM galleries WHERE gid = 100001"))
            // 本地为空的补上
            assertEquals(
                "[Test Author] A Published Manga Volume 1",
                text(conn, "SELECT title FROM galleries WHERE gid = 100002"),
            )
            // [Pixiv] 那本：Image Set
            assertEquals("Image Set", text(conn, "SELECT category FROM galleries WHERE gid = 100005"))
            // 没有 .ehviewer 的三本：token 从 DOWNLOADS 补上
            assertEquals("cccccccccc", text(conn, "SELECT token FROM galleries WHERE gid = 100003"))
            assertEquals("dddddddddd", text(conn, "SELECT token FROM galleries WHERE gid = 100004"))
            assertEquals("eeeeeeeeee", text(conn, "SELECT token FROM galleries WHERE gid = 100005"))
            // 只有 DOWNLOADS、没有标签的那两本仍然是待抓（tag_state=0）
            assertEquals(0, count(conn, "SELECT tag_state FROM galleries WHERE gid = 100005"))

            val tagsAfterFirst = tagsColumn(conn)
            // 导入的行不再进 gdata 待抓列表：只有 100004/100005 还剩 pending
            assertEquals(2, count(conn, "SELECT COUNT(*) FROM galleries WHERE tag_state = 0 AND token <> ''"))
            // "None" 不会变成标签
            assertFalse(TagRef.decode(tagsColumn(conn)["100002-x"]).any { it.name == "none" })

            // ---- 第二次导入：数字不变、标签不堆
            val second = SxjImporter.plan(source, loadLocal(conn))
            assertEquals(plan.summary, second.summary)
            applyPlan(conn, second.updates)
            assertEquals(4, count(conn, "SELECT COUNT(*) FROM galleries WHERE tag_state = 3"))
            assertEquals(tagsAfterFirst, tagsColumn(conn))

            val tagsOf100001 = TagRef.decode(tagsColumn(conn)["100001-x"])
            assertEquals(7, tagsOf100001.size) // 两次导入后仍是 7 条
            assertTrue(tagsOf100001.any { it.key == "parody:touhou project" })

            // ---- 增量扫描把 mtime 变了 / 重解析：不能把导入补上的 token 抹掉
            val rescan = ScanSql.updateValues(
                ScannedRecord(
                    dirname = "100005-x",
                    gid = 100005,
                    token = null,
                    pages = 20,
                    source = FileLibraryScan.SOURCE_DIRNAME,
                    cover = null,
                    dirMtime = 1700000999000,
                )
            )
            assertFalse("没有 .ehviewer 的目录重扫时不该写 token", rescan.containsKey("token"))
            applyColumns(conn, "100005-x", rescan)
            assertEquals("eeeeeeeeee", text(conn, "SELECT token FROM galleries WHERE dirname = '100005-x'"))
        }
    }

    // ------------------------------------------------------------------ 样本

    private fun fixtureFile(): File {
        val stream = javaClass.classLoader!!.getResourceAsStream("sxj_sample_eh.db")
            ?: error("缺少测试样本 sxj_sample_eh.db")
        val temp = Files.createTempFile("sxj-fixture", ".db").toFile().apply { deleteOnExit() }
        stream.use { input -> temp.outputStream().use { input.copyTo(it) } }
        return temp
    }

    // ------------------------------------------------------------------ 本地库

    private data class SeedRow(
        val dirname: String,
        val gid: Long,
        val token: String?,
        val title: String?,
        val source: String,
    )

    private fun seedLibrary(conn: Connection) {
        val rows = listOf(
            SeedRow("100001-x", 100001L, "tok100001", "本地标题", FileLibraryScan.SOURCE_EHV),
            SeedRow("100002-x", 100002L, "tok100002", null, FileLibraryScan.SOURCE_EHV),
            SeedRow("100003-x", 100003L, null, null, FileLibraryScan.SOURCE_DIRNAME),
            SeedRow("100004-x", 100004L, null, null, FileLibraryScan.SOURCE_DIRNAME),
            SeedRow("100005-x", 100005L, null, null, FileLibraryScan.SOURCE_DIRNAME),
            SeedRow("100006-x", 100006L, "tok100006", null, FileLibraryScan.SOURCE_EHV),
        )
        for (row in rows) {
            conn.prepareStatement(
                "INSERT INTO galleries (dirname, gid, token, title, source) VALUES (?, ?, ?, ?, ?)"
            ).use { st ->
                st.setString(1, row.dirname)
                st.setLong(2, row.gid)
                st.setString(3, row.token)
                st.setString(4, row.title)
                st.setString(5, row.source)
                st.executeUpdate()
            }
        }
    }

    private fun loadLocal(conn: Connection): List<LocalGallery> {
        val out = ArrayList<LocalGallery>()
        conn.createStatement().use { st ->
            st.executeQuery(
                "SELECT dirname, gid, token, title, title_jpn, category, tags, tag_state, source FROM galleries"
            ).use { rs ->
                while (rs.next()) {
                    out.add(
                        LocalGallery(
                            dirname = rs.getString(1),
                            gid = rs.getLong(2),
                            token = rs.getString(3),
                            title = rs.getString(4),
                            titleJpn = rs.getString(5),
                            category = rs.getString(6),
                            tags = TagRef.decode(rs.getString(7)),
                            tagState = rs.getInt(8),
                            source = rs.getString(9),
                        )
                    )
                }
            }
        }
        return out
    }

    private fun applyPlan(conn: Connection, updates: List<GalleryUpdate>) {
        for (update in updates) applyColumns(conn, update.dirname, ImportSql.updateValues(update, NOW))
    }

    private fun applyColumns(conn: Connection, dirname: String, columns: Map<String, Any?>) {
        val sql = "UPDATE galleries SET " + columns.keys.joinToString(", ") { "$it = ?" } + " WHERE dirname = ?"
        conn.prepareStatement(sql).use { st ->
            columns.values.forEachIndexed { index, value -> st.setObject(index + 1, value) }
            st.setString(columns.size + 1, dirname)
            st.executeUpdate()
        }
    }

    private fun tagsColumn(conn: Connection): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        conn.createStatement().use { st ->
            st.executeQuery("SELECT dirname, COALESCE(tags, '') FROM galleries ORDER BY dirname").use { rs ->
                while (rs.next()) out[rs.getString(1)] = rs.getString(2)
            }
        }
        return out
    }

    // ------------------------------------------------------------------ JDBC 工具

    private fun <T> withDb(file: File, block: (Connection) -> T): T =
        DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use(block)

    private fun readTable(conn: Connection, table: String): List<Map<String, Any?>> {
        val out = ArrayList<Map<String, Any?>>()
        conn.createStatement().use { st ->
            st.executeQuery("SELECT * FROM $table").use { rs ->
                val meta = rs.metaData
                while (rs.next()) {
                    val row = LinkedHashMap<String, Any?>()
                    for (index in 1..meta.columnCount) row[meta.getColumnName(index)] = rs.getObject(index)
                    out.add(row)
                }
            }
        }
        return out
    }

    private fun exec(conn: Connection, sql: String) {
        conn.createStatement().use { it.execute(sql) }
    }

    private fun count(conn: Connection, sql: String): Int =
        conn.createStatement().use { st -> st.executeQuery(sql).use { rs -> if (rs.next()) rs.getInt(1) else -1 } }

    private fun text(conn: Connection, sql: String): String? =
        conn.createStatement().use { st -> st.executeQuery(sql).use { rs -> if (rs.next()) rs.getString(1) else null } }

    private companion object {
        const val NOW = 1_700_000_000_000L

        init {
            Class.forName("org.sqlite.JDBC")
        }
    }
}
