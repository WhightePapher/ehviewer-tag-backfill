package com.whightepapher.ehlocal.core

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileLibraryScanTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun writeSpiderV2(dir: File, gid: Long, token: String, pages: Int) {
        dir.mkdirs()
        File(dir, ".ehviewer").writeText(
            "VERSION=2\n0\n$gid\n$token\n0\n0\n0\n$pages\n0 1111aaaa\n",
            Charsets.US_ASCII,
        )
    }

    private fun writeSpiderV1(dir: File, gid: Long, token: String, pages: Int) {
        dir.mkdirs()
        File(dir, ".ehviewer").writeText(
            "0\n$gid\n$token\n0\n0\n$pages\n0 1111aaaa\n",
            Charsets.US_ASCII,
        )
    }

    @Test
    fun `scans v2 v1 dirname fallback and skips unknown`() {
        val root = temp.newFolder("download")

        val a = File(root, "1234567-Some Doujin")
        writeSpiderV2(a, 1234567, "a1b2c3d4e5", 20)
        // 顺序打乱 + 非图片杂项，确认封面挑的是字典序第一张图
        File(a, "0002.jpg").writeBytes(byteArrayOf(1, 2, 3))
        File(a, "0001.jpg").writeBytes(byteArrayOf(4, 5, 6))
        File(a, "notes.txt").writeText("ignore me")

        val b = File(root, "7654321-No Spider Info")
        b.mkdirs()
        File(b, "0001.png").writeBytes(byteArrayOf(1))

        val c = File(root, "999999-V1 Book")
        writeSpiderV1(c, 999999, "deadbeef01", 12)

        val d = File(root, "not-a-gallery")
        d.mkdirs()
        File(d, "0001.jpg").writeBytes(byteArrayOf(1))

        val progress = ArrayList<Int>()
        val result = FileLibraryScan.scan(root) { done, _ -> progress.add(done) }

        assertEquals(listOf("1234567-Some Doujin", "7654321-No Spider Info", "999999-V1 Book", "not-a-gallery"), result.presentDirnames)
        assertEquals(3, result.records.size)
        assertEquals(1, result.skipped)
        assertEquals(4, progress.last())

        val first = result.records.first { it.dirname == "1234567-Some Doujin" }
        assertEquals(1234567L, first.gid)
        assertEquals("a1b2c3d4e5", first.token)
        assertEquals(20, first.pages)
        assertEquals(FileLibraryScan.SOURCE_EHV, first.source)
        assertEquals(File(a, "0001.jpg").absolutePath, first.cover)

        val fallback = result.records.first { it.dirname == "7654321-No Spider Info" }
        assertEquals(7654321L, fallback.gid)
        assertNull(fallback.token)
        assertEquals(FileLibraryScan.SOURCE_DIRNAME, fallback.source)
        assertEquals(File(b, "0001.png").absolutePath, fallback.cover)

        val v1 = result.records.first { it.dirname == "999999-V1 Book" }
        assertEquals(999999L, v1.gid)
        assertEquals(12, v1.pages)
    }

    @Test
    fun `incremental scan parses only new or mtime changed directories`() {
        val root = temp.newFolder("download2")
        val a = File(root, "1111111-A")
        val b = File(root, "2222222-B")
        writeSpiderV2(a, 1111111, "t1", 5)
        writeSpiderV2(b, 2222222, "t2", 6)
        val mtimeA = a.lastModified()
        val mtimeB = b.lastModified()

        // B 目录内容变了（mtime 也变），A 没变
        writeSpiderV2(b, 2222222, "t2new", 9)
        b.setLastModified(mtimeB + 60_000)

        val progress = ArrayList<Pair<Int, Int>>()
        val result = FileLibraryScan.scan(
            root,
            knownMtimes = mapOf("1111111-A" to mtimeA, "2222222-B" to mtimeB),
        ) { done, total -> progress.add(done to total) }

        assertEquals(listOf("1111111-A", "2222222-B"), result.presentDirnames)
        assertEquals(listOf("2222222-B"), result.records.map { it.dirname })
        assertEquals("t2new", result.records.single().token)
        assertEquals(1, result.unchanged)
        assertEquals(listOf(1 to 1), progress)
    }

    @Test
    fun `incremental scan with nothing changed reads no spider files and reports no progress`() {
        val root = temp.newFolder("download4")
        val a = File(root, "1111111-A")
        val b = File(root, "2222222-B")
        writeSpiderV2(a, 1111111, "t1", 5)
        writeSpiderV2(b, 2222222, "t2", 6)
        var callbacks = 0
        val result = FileLibraryScan.scan(
            root,
            knownMtimes = mapOf("1111111-A" to a.lastModified(), "2222222-B" to b.lastModified()),
        ) { _, _ -> callbacks++ }

        assertEquals(0, result.records.size)
        assertEquals(2, result.unchanged)
        assertEquals(0, callbacks)
        assertEquals(2, result.presentDirnames.size)
    }

    @Test
    fun `v1 rows with unknown mtime get stamped without re-parsing the whole library`() {
        val root = temp.newFolder("download6")
        val a = File(root, "1111111-A")
        writeSpiderV2(a, 1111111, "t1", 5)
        var callbacks = 0

        val result = FileLibraryScan.scan(root, knownMtimes = mapOf("1111111-A" to 0L)) { _, _ -> callbacks++ }

        assertEquals(0, result.records.size)
        assertEquals(1, result.unchanged)
        assertEquals(0, callbacks)
        assertEquals(a.lastModified(), result.stampedMtimes["1111111-A"])
    }

    @Test
    fun `new directory is parsed in incremental mode`() {
        val root = temp.newFolder("download5")
        val a = File(root, "1111111-A")
        writeSpiderV2(a, 1111111, "t1", 5)
        val mtimeA = a.lastModified()
        val fresh = File(root, "2222222-New")
        writeSpiderV2(fresh, 2222222, "t2", 6)

        val result = FileLibraryScan.scan(root, knownMtimes = mapOf("1111111-A" to mtimeA))

        assertEquals(listOf("2222222-New"), result.records.map { it.dirname })
        assertEquals(1, result.unchanged)
        assertEquals(2222222L, result.records.single().gid)
        assertEquals(fresh.lastModified(), result.records.single().dirMtime)
    }

    @Test
    fun `unreadable directory is skipped without aborting`() {
        val root = temp.newFolder("download3")
        val broken = File(root, "Broken Dir")
        broken.mkdirs()
        // 行数不足的 .ehviewer + 无 gid 目录名 → 跳过
        File(broken, ".ehviewer").writeText("VERSION=2\n0\n")
        writeSpiderV2(File(root, "4444444-Good"), 4444444, "t4", 7)

        val result = FileLibraryScan.scan(root)

        assertEquals(1, result.skipped)
        assertEquals(1, result.records.size)
        assertEquals("4444444-Good", result.records[0].dirname)
    }

    @Test
    fun `missing root raises clear error`() {
        val missing = File(temp.root, "nope")
        val error = runCatching { FileLibraryScan.scan(missing) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException || error is IOException)
        assertTrue(error!!.message!!.contains("不是目录"))
    }

    @Test
    fun `scan reads real device spider info whose head is VERSION without equals`() {
        // 真机 .ehviewer 首行是 `VERSION2`（没有等号）——曾经被解析成 null，整库退回目录名、token 全空
        val root = temp.newFolder("real")
        val dir = File(root, "1000533-Real Book")
        dir.mkdirs()
        File(dir, ".ehviewer").writeText(
            "VERSION2\n00000017\n1000533\n5bb16c3617\n1\n2\n20\n24\n0 500f950d69\n1 d77d0589af\n",
            Charsets.US_ASCII,
        )
        File(dir, "0001.jpg").writeBytes(byteArrayOf(1))

        val result = FileLibraryScan.scan(root)
        val rec = result.records.single()

        assertEquals(FileLibraryScan.SOURCE_EHV, rec.source)
        assertEquals(1000533L, rec.gid)
        assertEquals("5bb16c3617", rec.token)
        assertEquals(24, rec.pages)
    }

    @Test
    fun `first image ignores hidden files and sorts by name`() {
        val dir = temp.newFolder("book")
        File(dir, "0010.webp").writeBytes(byteArrayOf(1))
        File(dir, "0009.jpg").writeBytes(byteArrayOf(1))
        File(dir, ".nomedia").writeText("")
        File(dir, "cover.txt").writeText("")
        assertEquals("0009.jpg", FileLibraryScan.firstImage(dir)?.name)
    }

    @Test
    fun `scans a 1713 directory library completely`() {
        val root = temp.newFolder("big-library")
        val count = 1713
        for (i in 1..count) {
            val gid = 1_000_000L + i
            val dir = File(root, "$gid-Book $i")
            writeSpiderV2(dir, gid, "tok$i", 10 + i % 40)
            File(dir, "0001.jpg").writeBytes(byteArrayOf(1, 2, 3))
        }

        val result = FileLibraryScan.scan(root)

        assertEquals(count, result.presentDirnames.size)
        assertEquals(count, result.records.size)
        assertEquals(0, result.skipped)
        assertTrue(result.records.all { it.token != null && it.cover != null })
    }
}
