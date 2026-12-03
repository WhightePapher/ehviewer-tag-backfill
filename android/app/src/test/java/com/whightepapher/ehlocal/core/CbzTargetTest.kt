package com.whightepapher.ehlocal.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 导出目标目录的本地实现：建目录 / 覆盖 / 取消时删掉半成品。 */
class CbzTargetTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `ensure dir creates missing directory`() {
        val dir = File(temp.root, "Download/EHLocal")
        assertFalse(dir.exists())
        LocalCbzTarget.ensureDir(dir)
        assertTrue(dir.isDirectory)
    }

    @Test
    fun `abort deletes the half written file and leaves no tmp`() {
        val dir = temp.newFolder("out")
        val sink = LocalCbzTarget.sink(dir, "1000533-Sample.cbz")
        sink.open().use { it.write(ByteArray(128) { 7 }) }
        assertTrue(sink.temp.exists())

        sink.abort()

        assertFalse("取消后不能留下半成品", sink.temp.exists())
        assertFalse("取消后不能留下目标文件", sink.target.exists())
        assertEquals(emptyList<String>(), dir.list().orEmpty().toList())
    }

    @Test
    fun `commit replaces an existing file`() {
        val dir = temp.newFolder("out")
        val first = LocalCbzTarget.sink(dir, "1000533-Sample.cbz")
        first.open().use { it.write(ByteArray(16) { 1 }) }
        first.commit()
        assertEquals(16L, first.target.length())

        val second = LocalCbzTarget.sink(dir, first.target.name)
        second.open().use { it.write(ByteArray(32) { 2 }) }
        second.commit()

        assertEquals(32L, second.target.length())
        assertEquals(listOf("1000533-Sample.cbz"), dir.list().orEmpty().toList())
        assertFalse(second.temp.exists())
    }

    @Test
    fun `existing names are listed so overwrite can be reported`() {
        val dir = temp.newFolder("out")
        File(dir, "1000533-Sample.cbz").writeBytes(ByteArray(4))
        File(dir, "other.cbz").writeBytes(ByteArray(4))
        assertEquals(setOf("1000533-Sample.cbz", "other.cbz"), LocalCbzTarget.existingNames(dir))
    }

    @Test
    fun `commit refuses empty output`() {
        val dir = temp.newFolder("out")
        val sink = LocalCbzTarget.sink(dir, "empty.cbz")
        sink.open().close()
        val thrown = assertThrows(ExportException::class.java) { sink.commit() }
        assertTrue(thrown.message!!.contains("空文件"))
    }

    @Test
    fun `target inside the library is refused`() {
        val library = temp.newFolder("EHViewer", "download")
        ExportPaths.validate(temp.newFolder("Download", "EHLocal"), library)

        for (bad in listOf(library, File(library, "EHLocal"), File(library, "a/b"))) {
            val thrown = assertThrows(ExportException::class.java) {
                ExportPaths.validate(bad, library)
            }
            assertTrue(bad.path, thrown.message!!.contains("下载库"))
        }
    }

    @Test
    fun `relative target path is refused`() {
        val thrown = assertThrows(ExportException::class.java) {
            ExportPaths.validate(File("Download/EHLocal"), File("/sdcard/EHViewer/download"))
        }
        assertTrue(thrown.message!!.contains("绝对路径"))
    }
}
