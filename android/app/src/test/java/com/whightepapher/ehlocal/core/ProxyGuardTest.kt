package com.whightepapher.ehlocal.core

import java.net.ConnectException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 预检的核心承诺：**配置了代理但连不上，就整批拦下**。
 * 手机上的 Clash Meta 没跑时以前会把整库逐本写成失败，看起来像扫不上标签。
 */
class ProxyGuardTest {

    private fun recorder(throwing: Exception? = null): Pair<MutableList<Pair<String, Int>>, ProxyProbe> {
        val calls = ArrayList<Pair<String, Int>>()
        val probe = ProxyProbe { endpoint, timeout ->
            calls.add(endpoint.label to timeout)
            throwing?.let { throw it }
        }
        return calls to probe
    }

    private fun probeThatFails(e: Exception = ConnectException("Connection refused")): ProxyProbe =
        ProxyProbe { _, _ -> throw e }

    @Test
    fun `proxy endpoint parsing accepts the written forms`() {
        assertEquals(ProxyEndpoint("127.0.0.1", 7890), ProxyEndpoint.parse("http://127.0.0.1:7890"))
        assertEquals(ProxyEndpoint("127.0.0.1", 7897), ProxyEndpoint.parse("127.0.0.1:7897"))
        assertEquals(ProxyEndpoint("127.0.0.1", 7890), ProxyEndpoint.parse("127.0.0.1"))
        assertEquals(ProxyEndpoint("10.0.0.2", 1080), ProxyEndpoint.parse("  http://10.0.0.2:1080/  "))
        assertNull(ProxyEndpoint.parse(""))
        assertNull(ProxyEndpoint.parse("   "))
    }

    @Test
    fun `empty config means direct connection and probe is skipped`() {
        val (calls, probe) = recorder()
        assertEquals(FetchGate.Proceed, ProxyGuard.check("", probe))
        assertEquals(FetchGate.Proceed, ProxyGuard.check(null, probe))
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `reachable proxy proceeds and uses the 1_5s timeout`() {
        val (calls, probe) = recorder()
        assertEquals(FetchGate.Proceed, ProxyGuard.check("http://127.0.0.1:7890", probe))
        assertEquals(listOf("127.0.0.1:7890" to ProxyGuard.TIMEOUT_MS), calls)
    }

    @Test
    fun `unreachable proxy blocks with the exact wording the user sees`() {
        val gate = ProxyGuard.check("http://127.0.0.1:7890", probeThatFails())
        assertTrue(gate is FetchGate.Blocked)
        assertEquals(
            "代理没有启动（127.0.0.1:7890），本次没有发起任何请求",
            (gate as FetchGate.Blocked).reason,
        )
    }

    @Test
    fun `timeouts and dns failures are blocked too`() {
        assertTrue(ProxyGuard.check("127.0.0.1:7897", probeThatFails(SocketTimeoutException())) is FetchGate.Blocked)
        assertTrue(
            ProxyGuard.check("127.0.0.1:7890", probeThatFails(java.net.UnknownHostException("proxy")))
                is FetchGate.Blocked,
        )
    }

    @Test
    fun `fail kind maps the listed connection exceptions to retry`() {
        assertEquals(FailKind.RETRY, FailKind.ofException(ConnectException("refused")))
        assertEquals(FailKind.RETRY, FailKind.ofException(SocketTimeoutException("timed out")))
        assertEquals(FailKind.RETRY, FailKind.ofException(java.net.UnknownHostException("eh")))
        assertEquals(FailKind.PERMANENT, FailKind.ofException(java.io.IOException("other")))
        // 502/504 是代理/网关没通；400/404/403 是服务端明确答复
        assertEquals(FailKind.RETRY, FailKind.ofHttp(502))
        assertEquals(FailKind.RETRY, FailKind.ofHttp(504))
        assertEquals(FailKind.PERMANENT, FailKind.ofHttp(400))
        assertEquals(FailKind.PERMANENT, FailKind.ofHttp(404))
        assertEquals(FailKind.PERMANENT, FailKind.ofHttp(403))
    }
}
