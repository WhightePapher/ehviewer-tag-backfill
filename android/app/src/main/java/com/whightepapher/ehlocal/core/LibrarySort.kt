package com.whightepapher.ehlocal.core

/**
 * 主页排序键。存在 SharedPreferences `sortOrder`（名字，不是序号），重启保持。
 *
 * 默认「下载时间 新→旧」：刚下完的书要能立刻出现在首屏 —— 之前就是因为
 * 新书排在后面，看起来像没扫上。
 */
enum class SortOrder(val label: String, val short: String) {
    NEWEST("下载时间 新→旧", "新→旧"),
    OLDEST("下载时间 旧→新", "旧→新"),
    PAGES_DESC("页数 多→少", "页数↓"),
    PAGES_ASC("页数 少→多", "页数↑"),
    TITLE_ASC("标题 A→Z", "标题 A-Z"),
    GID_DESC("gid 新→旧", "gid 新→旧"),
    ;

    companion object {
        val DEFAULT = NEWEST

        val options: List<SortOrder> get() = entries

        fun parse(raw: String?): SortOrder =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

/**
 * 排序比较器。四件事必须同时成立：
 *  - 排序前先筛选（[LibraryQuery]），这里只重排筛选结果，不动命中集合；
 *  - 同值时以 dirname 兜底（忽略大小写优先，再按原串），顺序可复现；
 *  - 缺页数的书固定排在最后（两个方向都是），不会在「页数 多→少」里冲到最前；
 *  - 缺下载时间的旧行同理（排在最后），迁移会把 dir_mtime 回填上去。
 */
object LibrarySort {

    fun apply(items: List<LibraryItem>, order: SortOrder = SortOrder.DEFAULT): List<LibraryItem> =
        if (items.isEmpty()) items else items.sortedWith(comparator(order))

    fun comparator(order: SortOrder): Comparator<LibraryItem> {
        val primary: Comparator<LibraryItem> = when (order) {
            // 下载时间新→旧：downloadedAt 大的在前
            SortOrder.NEWEST -> compareBy<LibraryItem> { it.downloadedAt }.reversed()
            // 旧→新：没记过 mtime 的（0）当无穷大排在最后，不冒充「最老」
            SortOrder.OLDEST -> compareBy<LibraryItem> { it.downloadedAt.takeIf { at -> at > 0 } ?: Long.MAX_VALUE }
            // 页数多→少：没有页数的当 -1，永远垫底
            SortOrder.PAGES_DESC -> compareBy<LibraryItem> { it.pages ?: -1 }.reversed()
            // 页数少→多：没有页数的当无穷大，同样垫底
            SortOrder.PAGES_ASC -> compareBy<LibraryItem> { it.pages ?: Int.MAX_VALUE }
            SortOrder.TITLE_ASC -> compareBy<LibraryItem> { titleKey(it.displayTitle) }
            SortOrder.GID_DESC -> compareBy<LibraryItem> { it.gid }.reversed()
        }
        return primary
            .thenComparator { a, b -> a.dirname.compareTo(b.dirname, ignoreCase = true) }
            .thenComparator { a, b -> a.dirname.compareTo(b.dirname) }
    }

    /**
     * 标题排序键：去掉大小写与标点/空白差异。
     * `The 100 Girlfriends!` 和 `the_100_girlfriends` 视为同值，再由 dirname 兜底。
     */
    fun titleKey(text: String): String =
        buildString(text.length) {
            for (c in text) if (c.isLetterOrDigit()) append(c.lowercaseChar())
        }
}
