package com.whightepapher.ehlocal.core

/**
 * 多选导出时「选了哪几本」的纯逻辑（不碰 Compose / Android，JVM 单测直接跑）。
 *
 * 存 `dirname → 书` 而不是只存 dirname：筛选条件一变，已选的书也不会丢字段。
 * 用 LinkedHashMap 保序，导出顺序就是用户勾选的先后顺序（按勾选顺序导出，进度行才对得上）。
 */
data class SelectionState(
    val active: Boolean = false,
    val picked: Map<String, LibraryItem> = emptyMap(),
) {
    val count: Int get() = picked.size

    val isEmpty: Boolean get() = picked.isEmpty()

    /** 要导出的书（按勾选顺序）。 */
    val chosen: List<LibraryItem> get() = picked.values.toList()

    /**
     * 恰好选中 1 本时返回这一本，否则 null。
     * 单本专属动作（复制目录路径 / 复制 e 站链接 / 复制 gid / 用图片查看器打开）只对它可用。
     */
    val only: LibraryItem? get() = picked.values.singleOrNull()

    fun contains(dirname: String): Boolean = dirname in picked

    /** 长按进入选择模式：模式打开，并把长按的那一本勾上。 */
    fun startWith(item: LibraryItem): SelectionState =
        SelectionState(active = true, picked = linkedMapOf(item.dirname to item))

    /** 单击卡片：勾上 / 取消勾选。 */
    fun toggle(item: LibraryItem): SelectionState {
        val next = LinkedHashMap<String, LibraryItem>(picked)
        if (next.remove(item.dirname) == null) next[item.dirname] = item
        return copy(picked = next)
    }

    /** 全选：把当前筛选结果都勾上；已经在里面的保持原来的位置。 */
    fun selectAll(items: Collection<LibraryItem>): SelectionState {
        if (items.isEmpty()) return this
        val next = LinkedHashMap<String, LibraryItem>(picked)
        for (item in items) next[item.dirname] = item
        return copy(picked = next)
    }

    /** 清空勾选但**留在**选择模式里（N=0，导出按钮禁用）。 */
    fun deselectAll(): SelectionState = copy(picked = emptyMap())

    /** 退出选择模式（退出、导出完成、筛选条件变了都用它）。 */
    fun clear(): SelectionState = EMPTY

    companion object {
        val EMPTY = SelectionState()
    }
}

/**
 * 当前筛选条件的指纹：关键词 / 类型 / 标签 / 匹配模式。
 *
 * 只用来判断「筛选有没有变」：关键词去掉首尾空白（多敲一个空格不算变）。
 * **排序不在这里** —— 切排序还是同一批书，选择要保留。
 */
data class FilterFingerprint(
    val query: String = "",
    val categories: Set<String> = emptySet(),
    val tags: Set<String> = emptySet(),
    val matchMode: TagMatchMode = TagMatchMode.ALL,
) {
    companion object {
        fun of(query: String, categories: Set<String>, tags: Set<String>, mode: TagMatchMode): FilterFingerprint =
            FilterFingerprint(query.trim(), categories, tags, mode)
    }
}

/** 进入选择模式那一刻的视图快照：筛选条件 + 排序键（排序只为留档，不参与比较）。 */
data class SelectionSnapshot(
    val filter: FilterFingerprint,
    val sortOrder: SortOrder = SortOrder.DEFAULT,
)

/**
 * 选择状态的生命周期规则：
 *  - 切排序 → **保留**已选集合（同一批书只是顺序变了）；
 *  - 改筛选条件 / 搜索词 → **清空**，避免导出屏幕上看不见的书；
 *  - 退出选择模式、导出完成 → 清空（由界面直接调 [SelectionState.clear]）。
 */
object SelectionGuard {
    /** 返回 true = 该清空选择并提示用户。 */
    fun shouldClear(active: Boolean, snapshot: SelectionSnapshot?, current: SelectionSnapshot): Boolean =
        active && snapshot != null && snapshot.filter != current.filter
}
