package com.whightepapher.ehlocal.core

/**
 * 「更新标签」一轮需要的落库动作。生产实现是 `LibraryDb`，
 * JVM 单测里换成计数器，就能断言「预检失败一行都没写」。
 */
interface TagStore {
    /** 「重试失败」按钮：把永久失败的（tag_state=2）复位成待抓（0）。 */
    fun resetFailed()

    /** 待抓目标（含 token 的 `tag_state IN (0, 4)`，includeFailed 时连 2 一起）。 */
    fun pendingTargets(includeFailed: Boolean): List<FetchTarget>

    /** 每批抓完立即落库（断点续传）。 */
    fun applyResults(results: Map<Long, MetaResult>)
}

sealed interface TagRunOutcome {
    /** 预检没过：一个请求都没发，一行都没写。 */
    data class Blocked(val reason: String) : TagRunOutcome

    /** 没有待抓的书（或者都已有标签）。 */
    data object NothingToDo : TagRunOutcome

    data class Done(val run: GdataRunResult) : TagRunOutcome
}

/**
 * 抓取编排：预检闸门 → 复位失败 → 取待抓 → 温和批抓（每批落库）。
 *
 * 放在 core 而不是仓库层，是为了让「预检失败不写库」能用假 store 直接跑单测：
 * 闸门是第一道判断，[TagStore] 的三个方法在 Blocked 时一次都不会被调用。
 */
object TagFetchRunner {

    fun run(
        gate: FetchGate,
        store: TagStore,
        batcher: GdataBatcher,
        includeFailed: Boolean = false,
        onProgress: (BatchProgress) -> Unit = {},
        shouldContinue: () -> Boolean = { true },
    ): TagRunOutcome {
        if (gate is FetchGate.Blocked) return TagRunOutcome.Blocked(gate.reason)
        if (includeFailed) store.resetFailed()
        val plan = store.pendingTargets(includeFailed = false)
        if (plan.isEmpty()) return TagRunOutcome.NothingToDo
        val run = batcher.run(
            targets = plan,
            onProgress = onProgress,
            onBatch = { batch -> store.applyResults(batch) },
            shouldContinue = shouldContinue,
        )
        return TagRunOutcome.Done(run)
    }
}
