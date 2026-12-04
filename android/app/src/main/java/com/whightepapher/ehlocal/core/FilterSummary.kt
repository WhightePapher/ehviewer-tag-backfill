package com.whightepapher.ehlocal.core

/**
 * 折叠态筛选栏里那一行摘要：`Doujinshi · 3 个标签 · 全部匹配`。
 *
 * 单独放在 core 里（不依赖 Compose）是为了能 JVM 单测：
 * 摘要行是「面板收起来时唯一能看出筛了什么」的地方，文案错了就等于筛了看不见。
 */
data class FilterSummary(
    /** 生效的筛选条件个数：每个类型 1、每个标签 1、切到「任一匹配」再 +1。 */
    val activeCount: Int,
    /** 一行摘要（已按 ` · ` 拼好，交给 UI 单行省略）。 */
    val text: String,
) {
    val isEmpty: Boolean get() = activeCount == 0
}

object FilterSummaryText {

    /** 没有筛选时摘要行显示的字，不能是空串（否则看着像 UI 坏了）。 */
    const val NONE = "未筛选"

    fun of(
        categories: Collection<String>,
        tags: Collection<String>,
        mode: TagMatchMode,
    ): FilterSummary {
        val cats = categories.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
        val tagKeys = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val base = cats.size + tagKeys.size
        if (base == 0) return FilterSummary(0, NONE)

        val parts = mutableListOf<String>()
        when (cats.size) {
            0 -> Unit
            1 -> parts += cats.first()
            else -> parts += "${cats.first()} 等 ${cats.size} 类"
        }
        if (tagKeys.isNotEmpty()) parts += "${tagKeys.size} 个标签"
        parts += if (mode == TagMatchMode.ANY) "任一匹配" else "全部匹配"

        return FilterSummary(
            activeCount = base + if (mode == TagMatchMode.ANY) 1 else 0,
            text = parts.joinToString(" · "),
        )
    }
}
