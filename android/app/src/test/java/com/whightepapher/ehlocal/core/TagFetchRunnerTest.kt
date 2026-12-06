package com.whightepapher.ehlocal.core

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 编排层的两条硬要求：
 *  1. 预检没过 → 一个请求都不发、一行都不写（连 resetFailed 都不该调）；
 *  2. 连接类失败落 `FailKind.RETRY`（tag_state=4），不计入「失败 N」。
 */
class TagFetchRunnerTest {

    private class SpyStore(private val targets: List<FetchTarget>) : TagStore {
        var resetCalls = 0
        var queryCalls = 0
        val applied = LinkedHashMap<Long, MetaResult>()

        override fun resetFailed() {
            resetCalls++
        }

        override fun pendingTargets(includeFailed: Boolean): List<FetchTarget> {
            queryCalls++
            return targets
        }

        override fun applyResults(results: Map<Long, MetaResult>) {
            applied.putAll(results)
        }
    }

    private class CountingTransport(private val handler: (String) -> HttpResponse = { HttpResponse(200, "{}") }) :
        HttpTransport {
        var calls = 0
        override fun post(url: String, body: String, headers: Map<String, String>): HttpResponse {
            calls++
            return handler(body)
        }
    }

    private fun targets(gids: List<Long>) = gids.map { FetchTarget(it, "t$it") }

    private fun batcher(transport: HttpTransport, maxRetriesPerBatch: Int = 0) = GdataBatcher(
        transport = transport,
        delayMillis = 0L,
        jitterMillis = 0L,
        maxRetriesPerBatch = maxRetriesPerBatch,
        sleeper = {},
        jitter = { 0L },
    )

    @Test
    fun `blocked precheck sends nothing and writes nothing`() {
        val store = SpyStore(targets((1L..3L).toList()))
        val transport = CountingTransport()
        // 走真实的闸门：配置了 7890，TCP 连不上
        val gate = ProxyGuard.check(
            raw = "http://127.0.0.1:7890",
            probe = ProxyProbe { _, _ -> throw ConnectException("Connection refused") },
        )

        val outcome = TagFetchRunner.run(
            gate = gate,
            store = store,
            batcher = batcher(transport),
            includeFailed = true,
        )

        assertTrue(outcome is TagRunOutcome.Blocked)
        assertEquals(
            "代理没有启动（127.0.0.1:7890），本次没有发起任何请求",
            (outcome as TagRunOutcome.Blocked).reason,
        )
        assertEquals("预检失败不该复位失败计数", 0, store.resetCalls)
        assertEquals("预检失败不该去查待抓列表", 0, store.queryCalls)
        assertTrue("预检失败不该落库", store.applied.isEmpty())
        assertEquals("预检失败一个请求都不发", 0, transport.calls)
    }

    @Test
    fun `nothing to do still does not touch the transport`() {
        val store = SpyStore(emptyList())
        val transport = CountingTransport()
        val outcome = TagFetchRunner.run(FetchGate.Proceed, store, batcher(transport), includeFailed = true)
        assertEquals(TagRunOutcome.NothingToDo, outcome)
        assertEquals(1, store.resetCalls) // 「重试失败」先复位 2，再取待抓
        assertEquals(0, transport.calls)
    }

    @Test
    fun `connection refused becomes retry kind and is not counted as failed`() {
        val store = SpyStore(targets(listOf(1L, 2L)))
        val transport = CountingTransport { throw ConnectException("Connection refused") }

        val outcome = TagFetchRunner.run(FetchGate.Proceed, store, batcher(transport)) as TagRunOutcome.Done

        assertEquals(0, outcome.run.failed)
        assertEquals(2, outcome.run.retry)
        assertEquals(2, outcome.run.attempted)
        for (result in outcome.run.results.values) {
            assertTrue(result is MetaResult.Failed)
            assertEquals(FailKind.RETRY, (result as MetaResult.Failed).kind)
            assertTrue(result.error.startsWith("连接被拒"))
        }
        // 落库的那份也是 RETRY（LibraryDb 按 TagSql.failedValues 写 tag_state=4）
        assertEquals(2, store.applied.size)
        assertTrue(store.applied.values.all { it is MetaResult.Failed && it.kind == FailKind.RETRY })
    }

    @Test
    fun `socket timeout and unknown host are retry kind too`() {
        for (error in listOf(SocketTimeoutException("timed out"), UnknownHostException("api.e-hentai.org"))) {
            val store = SpyStore(targets(listOf(7L)))
            val transport = CountingTransport { throw error }
            val outcome = TagFetchRunner.run(FetchGate.Proceed, store, batcher(transport)) as TagRunOutcome.Done
            assertEquals(0, outcome.run.failed)
            assertEquals(1, outcome.run.retry)
            assertEquals(FailKind.RETRY, (outcome.run.results[7L] as MetaResult.Failed).kind)
        }
    }

    @Test
    fun `proxy 502 and 504 are retry kind while http 400 and 404 stay permanent failures`() {
        for (code in listOf(502, 504)) {
            val outcome = TagFetchRunner.run(
                FetchGate.Proceed,
                SpyStore(targets(listOf(1L))),
                batcher(CountingTransport { HttpResponse(code, "Bad Gateway") }),
            ) as TagRunOutcome.Done
            assertEquals("HTTP $code 是连接类", 1, outcome.run.retry)
            assertEquals(0, outcome.run.failed)
            assertEquals(FailKind.RETRY, (outcome.run.results[1L] as MetaResult.Failed).kind)
        }
        for (code in listOf(400, 404)) {
            val outcome = TagFetchRunner.run(
                FetchGate.Proceed,
                SpyStore(targets(listOf(1L))),
                batcher(CountingTransport { HttpResponse(code, "nope") }),
            ) as TagRunOutcome.Done
            assertEquals("HTTP $code 是服务端明确错误", 1, outcome.run.failed)
            assertEquals(0, outcome.run.retry)
            assertEquals(FailKind.PERMANENT, (outcome.run.results[1L] as MetaResult.Failed).kind)
        }
    }

    @Test
    fun `per gid api errors stay permanent failures`() {
        val outcome = TagFetchRunner.run(
            FetchGate.Proceed,
            SpyStore(targets(listOf(1L))),
            batcher(CountingTransport { HttpResponse(200, """{"gmetadata":[{"gid":1,"error":"Key missing"}]}""") }),
        ) as TagRunOutcome.Done
        assertEquals(1, outcome.run.failed)
        assertEquals(0, outcome.run.retry)
        assertEquals(FailKind.PERMANENT, (outcome.run.results[1L] as MetaResult.Failed).kind)
    }

    @Test
    fun `banned response writes nothing and records cooldown`() {
        val store = SpyStore(targets((1L..30L).toList()))
        val transport = CountingTransport {
            HttpResponse(200, "<html>temporarily banned. The ban expires in 2 hours</html>")
        }
        val outcome = TagFetchRunner.run(FetchGate.Proceed, store, batcher(transport)) as TagRunOutcome.Done
        assertTrue(outcome.run.aborted)
        assertTrue(outcome.run.cooldownUntil != null)
        assertEquals(0, store.applied.size)
        assertTrue(outcome.run.results.isEmpty())
    }
}
