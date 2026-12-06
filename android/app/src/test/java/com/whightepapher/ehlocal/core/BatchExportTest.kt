package com.whightepapher.ehlocal.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 批量导出结果汇总的结构与文案，以及开跑前的空间检查。 */
class BatchExportTest {

    @Test
    fun `summary counts success and failures`() {
        val summary = BatchExportSummary(
            requested = 12,
            succeeded = 11,
            failures = listOf(BatchExportFailure(4289375, "xxx", "这个目录里没有图片")),
        )
        assertEquals(11, summary.succeeded)
        assertEquals(1, summary.failed)
        assertEquals(12, summary.processed)
        assertFalse(summary.cancelled)
    }

    @Test
    fun `report lists every failure with gid title and reason`() {
        val summary = BatchExportSummary(
            requested = 12,
            succeeded = 11,
            failures = listOf(BatchExportFailure(4289375, "xxx", "这个目录里没有图片")),
        )
        assertEquals(
            "已导出 11 本（CBZ 压缩包），失败 1\n" +
                "失败：\n" +
                "  - 4289375-xxx：这个目录里没有图片",
            summary.report(),
        )
    }

    @Test
    fun `report without failures has no failure section`() {
        val text = BatchExportSummary.success(3).report()
        assertEquals("已导出 3 本（CBZ 压缩包）", text)
        assertFalse(text.contains("失败："))
    }

    @Test
    fun `cancelled report keeps counts and says files were kept`() {
        val summary = BatchExportSummary(
            requested = 12,
            succeeded = 5,
            failures = listOf(BatchExportFailure(7, "Book", "写不进去")),
            cancelled = true,
        )
        val text = summary.report()
        assertTrue(text.startsWith("批量导出已取消（CBZ 压缩包）：成功 5 / 失败 1"))
        assertTrue(text.contains("保留"))
        assertTrue(text.contains("  - 7-Book：写不进去"))
        assertEquals(6, summary.processed)
    }

    @Test
    fun `failure label falls back to gid when the title is blank`() {
        val summary = BatchExportSummary(1, 0, listOf(BatchExportFailure(99, "   ", "磁盘满")))
        assertTrue(summary.report().contains("  - 99：磁盘满"))
    }

    @Test
    fun `report names the format that was actually used`() {
        assertEquals(
            "已导出 3 本（CBZ 压缩包）",
            BatchExportSummary(requested = 3, succeeded = 3, format = ExportFormat.CBZ).report(),
        )
        assertEquals(
            "已导出 3 本（纯图片 ZIP）",
            BatchExportSummary(requested = 3, succeeded = 3, format = ExportFormat.ZIP).report(),
        )
    }

    @Test
    fun `report says encrypted when the batch shared a password`() {
        assertEquals(
            "已导出 3 本（纯图片 ZIP，加密）",
            BatchExportSummary.success(3, ExportFormat.ZIP, encrypted = true).report(),
        )
        val cancelled = BatchExportSummary(
            requested = 3,
            succeeded = 1,
            cancelled = true,
            format = ExportFormat.CBZ,
            encrypted = true,
        ).report()
        assertTrue(cancelled.startsWith("批量导出已取消（CBZ 压缩包，加密）：成功 1 / 失败 0"))
    }

    @Test
    fun `encrypted report keeps the failure list unchanged`() {
        val summary = BatchExportSummary(
            requested = 2,
            succeeded = 1,
            failures = listOf(BatchExportFailure(4289375, "xxx", "这个目录里没有图片")),
            format = ExportFormat.ZIP,
            encrypted = true,
        )
        assertEquals(
            "已导出 1 本（纯图片 ZIP，加密），失败 1\n" +
                "失败：\n" +
                "  - 4289375-xxx：这个目录里没有图片",
            summary.report(),
        )
    }

    @Test
    fun `runner carries the chosen format into the summary`() {
        val summary = BatchRunner.run(
            items = listOf(1L),
            gid = { it },
            title = { "book$it" },
            exportOne = { _, _ -> },
            isCancelled = { false },
            format = ExportFormat.ZIP,
        )
        assertEquals(ExportFormat.ZIP, summary.format)
        assertFalse(summary.encrypted)
        assertTrue(summary.report().startsWith("已导出 1 本（纯图片 ZIP）"))
    }

    @Test
    fun `runner carries the encrypted flag into every summary shape`() {
        val success = BatchRunner.run(
            items = listOf(1L),
            gid = { it },
            title = { "book$it" },
            exportOne = { _, _ -> },
            isCancelled = { false },
            format = ExportFormat.ZIP,
            encrypted = true,
        )
        assertTrue(success.encrypted)
        assertEquals("已导出 1 本（纯图片 ZIP，加密）", success.report())

        var cancelled = false
        val stopped = BatchRunner.run(
            items = listOf(1L, 2L),
            gid = { it },
            title = { "book$it" },
            exportOne = { item, _ ->
                if (item == 2L) {
                    cancelled = true
                    throw CbzCancelledException()
                }
            },
            isCancelled = { cancelled },
            encrypted = true,
        )
        assertTrue(stopped.cancelled)
        assertTrue(stopped.encrypted)
        assertEquals("批量导出已取消（CBZ 压缩包，加密）：成功 1 / 失败 0（已完成的 1 本保留，没留下半成品）", stopped.report())
    }

    @Test
    fun `space check only warns when the target is known to be too small`() {
        assertTrue(BatchSpace.needsConfirm(needed = 2_000, available = 1_000))
        assertFalse(BatchSpace.needsConfirm(needed = 1_000, available = 1_000))
        assertFalse(BatchSpace.needsConfirm(needed = 1_000, available = 2_000))
        // 可用空间未知（SAF 目录）不拦
        assertFalse(BatchSpace.needsConfirm(needed = 10_000_000, available = -1))
    }

    @Test
    fun `space message is human readable`() {
        assertEquals(
            "预计需要 1.5 MB，可用 834 KB，仍要继续？",
            BatchSpace.message(needed = 1_572_864, available = 853_504),
        )
        assertEquals("50 B", ExportBytes.format(50))
        assertEquals("2.0 MB", ExportBytes.format(2L * 1024 * 1024))
    }

    // ------------------------------------------------------------ 串行调度

    @Test
    fun `runner exports one book after another and keeps going after a failure`() {
        val order = mutableListOf<Long>()
        val progress = mutableListOf<String>()
        val summary = BatchRunner.run(
            items = listOf(1L, 2L, 3L),
            gid = { it },
            title = { "book$it" },
            exportOne = { item, onProgress ->
                order += item
                onProgress(1, 4, false)
                if (item == 2L) throw ExportException("这个目录里没有图片")
            },
            isCancelled = { false },
            onProgress = { p -> progress += "${p.index}/${p.total}:${p.title}:${p.done}/${p.pages}" },
        )
        // 串行：按顺序一本一本导，第二本失败也不影响第三本
        assertEquals(listOf(1L, 2L, 3L), order)
        assertEquals(2, summary.succeeded)
        assertEquals(listOf(BatchExportFailure(2L, "book2", "这个目录里没有图片")), summary.failures)
        assertFalse(summary.cancelled)
        assertEquals(
            "已导出 2 本（CBZ 压缩包），失败 1\n失败：\n  - 2-book2：这个目录里没有图片",
            summary.report(),
        )
        // 进度按「第几本/共几本」上报，写页数来自当前这本
        assertTrue(progress.contains("1/3:book1:1/4"))
        assertTrue(progress.contains("3/3:book3:1/4"))
    }

    @Test
    fun `runner cancel stops the current book and keeps finished ones`() {
        var cancelled = false
        val done = mutableListOf<Long>()
        val summary = BatchRunner.run(
            items = listOf(1L, 2L, 3L),
            gid = { it },
            title = { "book$it" },
            exportOne = { item, _ ->
                if (item == 2L) {
                    // 第二本写到一半时用户按了取消
                    cancelled = true
                    throw CbzCancelledException()
                }
                done += item
            },
            isCancelled = { cancelled },
        )
        assertEquals(listOf(1L), done)
        assertEquals(1, summary.succeeded)
        assertTrue(summary.cancelled)
        assertEquals(0, summary.failed)
        // 取消后第三本不再开跑
        assertEquals(1, summary.processed)
        assertTrue(summary.report().startsWith("批量导出已取消（CBZ 压缩包）：成功 1 / 失败 0"))
    }

    @Test
    fun `runner cancel before the first book exports nothing`() {
        val summary = BatchRunner.run(
            items = listOf(1L, 2L),
            gid = { it },
            title = { "book$it" },
            exportOne = { _, _ -> throw AssertionError("不该被调用") },
            isCancelled = { true },
        )
        assertEquals(0, summary.succeeded)
        assertTrue(summary.cancelled)
        assertEquals(0, summary.processed)
    }

    @Test
    fun `runner turns unexpected exceptions into readable failure reasons`() {
        val summary = BatchRunner.run(
            items = listOf(1L),
            gid = { it },
            title = { "book$it" },
            exportOne = { _, _ -> throw IllegalStateException("ENOSPC") },
            isCancelled = { false },
        )
        assertEquals("IllegalStateException：ENOSPC", summary.failures.single().reason)
    }
}
