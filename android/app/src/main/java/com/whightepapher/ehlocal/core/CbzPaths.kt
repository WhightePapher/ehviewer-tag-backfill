package com.whightepapher.ehlocal.core

import java.io.File

/**
 * 目标目录合法性：必须是绝对路径，且**不能落在下载库里面**。
 *
 * 硬约束：`/sdcard/EHViewer/download/` 一个字节都不许写。用户把导出目录填成下载库（或它的子目录）
 * 时直接报错，而不是默默往里写文件。
 */
object ExportPaths {

    fun validate(targetDir: File, libraryRoot: File) {
        if (!targetDir.isAbsolute) {
            throw ExportException("导出目录要写绝对路径：${targetDir.path}")
        }
        val target = runCatching { targetDir.canonicalFile }.getOrElse { targetDir.absoluteFile }
        val root = runCatching { libraryRoot.canonicalFile }.getOrElse { libraryRoot.absoluteFile }
        val rootPath = root.path.trimEnd(File.separatorChar)
        if (target.path == rootPath || target.path.startsWith("$rootPath${File.separator}")) {
            throw ExportException("导出目录不能放在下载库里：${target.path}（下载库只读，只导出到别处）")
        }
    }
}
