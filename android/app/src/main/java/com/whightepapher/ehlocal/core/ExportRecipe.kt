package com.whightepapher.ehlocal.core

/**
 * 导出格式 → 包内条目名 + 是否写 `ComicInfo.xml`。
 *
 * 两种格式走的是**同一套 writer**（[CbzWriter]：全 STORED、流式写、64KB 缓冲、空间检查），
 * 差别只有两处：
 *  - 条目名怎么起：CBZ 沿用源文件名；纯图片 ZIP 重排成 `00000001.<ext>`（8 位补零、无空号）；
 *  - 包内多不多一个 `ComicInfo.xml`：CBZ 写（Komga / Mihon 认元数据），ZIP 不写
 *    （EH 按条目数算页数，多一个 xml 就多算一页）。
 *
 * 这段选择单独抽出来，单测就能直接断言「切格式后打包参数确实换了」，
 * 批量导出和单本导出也共用它 —— 不会出现两套打包实现慢慢走偏。
 */
data class ExportRecipe(
    /** 与源图片一一对应的包内条目名（顺序即页序）。 */
    val entryNames: List<String>,
    /** 是否写 ComicInfo.xml。 */
    val writeComicInfo: Boolean,
    /** 目标文件后缀（含点）。 */
    val extension: String,
    /** 结果文案里给用户看的格式名（`CBZ 压缩包` / `纯图片 ZIP`）。 */
    val label: String,
) {
    val entryCount: Int get() = entryNames.size

    companion object {
        /**
         * @param imageNames 已按页序排好的源图片名（[CbzImages.select] 的输出）。
         *   ZIP 要按页序重新编号，传乱序进来会打乱页序，所以这里直接要求有序。
         */
        fun of(format: ExportFormat, imageNames: List<String>): ExportRecipe = when (format) {
            ExportFormat.CBZ -> ExportRecipe(
                entryNames = imageNames,
                writeComicInfo = true,
                extension = ExportFormat.CBZ.extension,
                label = ExportFormat.CBZ.pick,
            )

            ExportFormat.ZIP -> {
                require(imageNames == imageNames.sorted()) { "纯图片 ZIP 需要按页序排好的图片名" }
                ExportRecipe(
                    entryNames = ZipImages.numbered(imageNames).map { it.entryName },
                    writeComicInfo = false,
                    extension = ExportFormat.ZIP.extension,
                    label = ExportFormat.ZIP.pick,
                )
            }
        }
    }
}
