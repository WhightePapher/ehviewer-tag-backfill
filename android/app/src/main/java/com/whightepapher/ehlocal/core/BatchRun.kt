package com.whightepapher.ehlocal.core

/**
 * 串行批量导出的调度骨架（纯逻辑，不碰 Android / 不碰磁盘）。
 *
 * 约定：
 *  - **串行**：一本导完才动下一本（并发写会让机械硬盘/闪存乱序，也会把进度搅乱）；
 *  - 单本失败（目录没图 / 写不进去 / 磁盘满）只记一行原因，**继续下一本**；
 *  - 取消只中断**当前这本**，已经导出完的文件保留。
 *
 * 真正的读图/写 zip 由调用方通过 [exportOne] 注入（`CbzExporter.export`），
 * 这样「串行 / 失败继续 / 取消 / 汇总」这几条规则可以在 JVM 单测里直接跑。
 */
object BatchRunner {

    /** 进度：第 [index] 本 / 共 [total] 本，当前这本写了 [done]/[pages] 页。 */
    data class Progress(
        val index: Int,
        val total: Int,
        val title: String,
        val done: Int,
        val pages: Int,
        /** true = 还在预扫（算 CRC），false = 正在写。 */
        val preparing: Boolean,
        val succeeded: Int,
        val failed: Int,
    )

    /**
     * @param exportOne 导一本；失败请抛 [ExportException]（带用户能看懂的原因），
     *   取消请抛 [CbzCancelledException]。`onProgress` 用于上报当前这本的页进度。
     * @param format 这一轮用的导出格式，只写进汇总（决定结果文案里的「CBZ 压缩包 / 纯图片 ZIP」）。
     * @param encrypted 这一轮是否整批共用同一个密码（只写进汇总，决定文案里的「，加密」）。
     */
    fun <T> run(
        items: List<T>,
        gid: (T) -> Long,
        title: (T) -> String,
        exportOne: (item: T, onProgress: (done: Int, pages: Int, preparing: Boolean) -> Unit) -> Unit,
        isCancelled: () -> Boolean,
        onProgress: (Progress) -> Unit = {},
        format: ExportFormat = ExportFormat.DEFAULT,
        encrypted: Boolean = false,
    ): BatchExportSummary {
        val failures = ArrayList<BatchExportFailure>()
        var succeeded = 0
        val total = items.size
        var index = 0
        for (item in items) {
            index++
            if (isCancelled()) {
                return BatchExportSummary(total, succeeded, failures, cancelled = true, format = format, encrypted = encrypted)
            }
            onProgress(Progress(index, total, title(item), 0, 0, preparing = true, succeeded = succeeded, failed = failures.size))
            try {
                exportOne(item) { done, pages, preparing ->
                    onProgress(
                        Progress(index, total, title(item), done, pages, preparing, succeeded, failures.size),
                    )
                }
                succeeded++
            } catch (e: CbzCancelledException) {
                // 当前这本的半成品由导出实现自己删掉
                return BatchExportSummary(total, succeeded, failures, cancelled = true, format = format, encrypted = encrypted)
            } catch (e: java.util.concurrent.CancellationException) {
                // 协程被取消（进程退出等）：把已经完成的写进汇总，然后照常往上抛
                throw e
            } catch (e: ExportException) {
                failures += BatchExportFailure(gid(item), title(item), e.message ?: "导出失败")
            } catch (e: Exception) {
                failures += BatchExportFailure(
                    gid(item),
                    title(item),
                    "${e.javaClass.simpleName}：${e.message ?: "未知错误"}",
                )
            }
        }
        return BatchExportSummary(total, succeeded, failures, format = format, encrypted = encrypted)
    }
}
