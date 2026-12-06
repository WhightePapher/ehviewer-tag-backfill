package com.whightepapher.ehlocal.core

import java.util.Locale

/**
 * 批量导出用到的人类可读字节数（`1.2 MB` / `834 KB` / `512 B`）。
 *
 * 放在 core 是因为「预计需要 X，可用 Y」和结果汇总都要拼这段文本，
 * 又要能被 JVM 单测直接断言，不能依赖 Android。
 */
object ExportBytes {
    fun format(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val mb = bytes / 1024.0 / 1024.0
        if (mb < 1) return String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        return String.format(Locale.US, "%.1f MB", mb)
    }
}

/** 单本导出失败的原因（`4289375-xxx：这个目录里没有图片`）。 */
data class BatchExportFailure(
    val gid: Long,
    val title: String,
    val reason: String,
)

/**
 * 一轮批量导出的结果汇总。串行执行：前一本导完再导下一本，
 * 单本失败只记一行原因、继续下一本，不会整体中断。
 *
 * [cancelled] = 用户中途按了取消（当前这本的半成品已删，已完成的书保留）。
 * [encrypted] = 这一轮整批用了同一个四位数字密码（结果文案必须写出来，
 * 不然用户过几天分不清哪些包要密码）。
 */
data class BatchExportSummary(
    val requested: Int,
    val succeeded: Int,
    val failures: List<BatchExportFailure> = emptyList(),
    val cancelled: Boolean = false,
    /** 这一轮用的导出格式：结果文案里必须说清楚（CBZ 压缩包 / 纯图片 ZIP）。 */
    val format: ExportFormat = ExportFormat.DEFAULT,
    /** 这一轮是否加密（批量共用同一个密码）。 */
    val encrypted: Boolean = false,
) {
    val failed: Int get() = failures.size

    /** 已处理（成功 + 失败）本数；取消时可能小于 [requested]。 */
    val processed: Int get() = succeeded + failures.size

    /** 文案里的格式：`纯图片 ZIP` / `CBZ 压缩包，加密`。 */
    private fun formatText(): String =
        if (encrypted) "${format.pick}，加密" else format.pick

    /**
     * 结果对话框的正文（格式必须写清楚）：
     * ```
     * 已导出 11 本（CBZ 压缩包），失败 1
     * 失败：
     *   - 4289375-xxx：这个目录里没有图片
     * ```
     */
    fun report(): String {
        val sb = StringBuilder()
        if (cancelled) {
            sb.append("批量导出已取消（").append(formatText()).append("）：成功 ")
                .append(succeeded).append(" / 失败 ").append(failures.size)
            sb.append("（已完成的 ").append(succeeded).append(" 本保留，没留下半成品）")
        } else {
            sb.append("已导出 ").append(succeeded).append(" 本（").append(formatText()).append("）")
            if (failures.isNotEmpty()) sb.append("，失败 ").append(failures.size)
        }
        if (failures.isNotEmpty()) {
            sb.append('\n').append("失败：")
            for (failure in failures) {
                sb.append('\n').append("  - ").append(failure.label()).append("：").append(failure.reason)
            }
        }
        return sb.toString()
    }

    companion object {
        fun success(
            requested: Int,
            format: ExportFormat = ExportFormat.DEFAULT,
            encrypted: Boolean = false,
        ) = BatchExportSummary(requested, requested, format = format, encrypted = encrypted)
    }
}

/** 失败行的标识：`<gid>-<标题>`，标题太长就截到 40 字（对话框里别撑爆）。 */
private fun BatchExportFailure.label(): String {
    val name = title.trim()
    return if (name.isEmpty()) gid.toString() else "$gid-${name.take(40)}"
}

/**
 * 开跑前的空间检查：预估总大小（各目录图片大小之和）和可用空间比较。
 * 可用空间未知（SAF 目录拿不到 statvfs）时 [available] 传负数，直接放行。
 */
object BatchSpace {
    fun needsConfirm(needed: Long, available: Long): Boolean = available >= 0 && needed > available

    fun message(needed: Long, available: Long): String =
        "预计需要 ${ExportBytes.format(needed)}，可用 ${ExportBytes.format(available)}，仍要继续？"
}
