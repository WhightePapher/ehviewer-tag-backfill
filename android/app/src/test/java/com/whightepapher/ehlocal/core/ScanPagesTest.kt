package com.whightepapher.ehlocal.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 页数 / 下载时间两列：主页排序要用真数据。
 *  - pages：优先 `.ehviewer` 里记的，没有就数目录里的图片文件；
 *  - downloadedAt：目录 mtime（毫秒）。
 */
class ScanPagesTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun gallery(root: File, name: String, images: Int): File {
        val dir = File(root, name)
        dir.mkdirs()
        for (i in 1..images) File(dir, "%04d.jpg".format(i)).writeBytes(byteArrayOf(i.toByte()))
        return dir
    }

    @Test
    fun `pages fall back to image count when there is no spider info`() {
        val root = temp.newFolder("download")
        val dir = gallery(root, "4366502-no-spider", images = 24)
        File(dir, "notes.txt").writeText("not a page")

        val record = FileLibraryScan.readRecord(dir)!!

        assertEquals(24, record.pages)
        assertEquals(dir.lastModified(), record.downloadedAt)
        assertTrue(record.downloadedAt > 0)
        assertEquals("0001.jpg", File(record.cover!!).name)
    }

    @Test
    fun `spider info page count wins over image count`() {
        val root = temp.newFolder("download")
        val dir = gallery(root, "4381705-with-spider", images = 3)
        // VERSION=2 的第 8 行是页数
        File(dir, ".ehviewer").writeText(
            "VERSION=2\n0\n4381705\ntoken123\n0\n0\n0\n196\n0 1111aaaa\n",
            Charsets.US_ASCII,
        )

        val record = FileLibraryScan.readRecord(dir)!!

        assertEquals(196, record.pages)
        assertEquals(dir.lastModified(), record.downloadedAt)
    }

    @Test
    fun `empty page count in spider info falls back to images`() {
        val root = temp.newFolder("download")
        val dir = gallery(root, "4381285-zero-pages", images = 12)
        File(dir, ".ehviewer").writeText(
            "VERSION=2\n0\n4381285\ntoken123\n0\n0\n0\n0\n0 1111aaaa\n",
            Charsets.US_ASCII,
        )

        assertEquals(12, FileLibraryScan.readRecord(dir)!!.pages)
    }

    @Test
    fun `dir without images and without spider pages leaves pages null`() {
        val root = temp.newFolder("download")
        val dir = gallery(root, "3967417-empty", images = 0)

        val record = FileLibraryScan.readRecord(dir)!!

        assertNull(record.pages)
    }

    @Test
    fun `scan writes downloaded at from dir mtime`() {
        val root = temp.newFolder("download")
        val dir = gallery(root, "4366502-new", images = 2)

        val result = FileLibraryScan.scan(root)
        val record = result.records.single()

        assertEquals(dir.lastModified(), record.dirMtime)
        assertEquals(dir.lastModified(), record.downloadedAt)
        // ScanSql 把这两列都写进库里
        val values = ScanSql.updateValues(record)
        assertEquals(dir.lastModified(), values["dir_mtime"])
        assertEquals(dir.lastModified(), values["downloaded_at"])
        assertEquals(2, values["pages"])
    }
}
