package com.whightepapher.ehlocal.core

import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/** 导出失败且原因可以直接给用户看。 */
class ExportException(message: String) : Exception(message)

/**
 * 导出目标目录的本地文件实现（默认 `/sdcard/Download/EHLocal/`）。
 *
 * 写文件先落到 `.<name>.tmp`，全部写完才改名成正式名：
 *  - 中途取消/出错 → [FileSink.abort] 删掉 tmp，目标目录里不留半个 cbz；
 *  - 正式名已存在 → 覆盖（导出本来就可以重复做），调用方据此在结果里说「已覆盖」。
 *
 * 这里只有 `java.io`，JVM 单测可以直接拿临时目录跑。
 */
object LocalCbzTarget {
    /** 目标目录不存在就建；建不出来说明不可写。 */
    fun ensureDir(dir: File) {
        if (dir.isDirectory) return
        if (!dir.mkdirs() && !dir.isDirectory) {
            throw ExportException(
                "目标目录不可写：${dir.absolutePath}" +
                    "（Android 11+ 需要「所有文件访问」权限，或在设置里选一个导出目录）",
            )
        }
    }

    /** 目标目录里已有的文件名（用来判断覆盖 / 重名）。 */
    fun existingNames(dir: File): Set<String> {
        ensureDir(dir)
        return dir.list().orEmpty().toSet()
    }

    fun sink(dir: File, fileName: String): FileSink {
        ensureDir(dir)
        return FileSink(File(dir, fileName), File(dir, ".$fileName.tmp"))
    }

    class FileSink(val target: File, val temp: File) {

        fun open(): OutputStream = try {
            FileOutputStream(temp)
        } catch (e: Exception) {
            throw ExportException("写不了目标文件：${temp.absolutePath}（${e.message ?: "未知错误"}）")
        }

        fun commit() {
            if (temp.length() == 0L) throw ExportException("写出来是空文件：${temp.absolutePath}")
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }

        fun abort() {
            temp.delete()
        }

        fun sizeOr(estimated: Long): Long = target.length().takeIf { it > 0 } ?: estimated
    }
}
