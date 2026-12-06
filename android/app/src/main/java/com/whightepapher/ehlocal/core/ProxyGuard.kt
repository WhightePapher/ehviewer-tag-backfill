package com.whightepapher.ehlocal.core

import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI

/**
 * 配置里的代理地址（host + port）。留空 = 直连，没有 endpoint。
 *
 * 写法兼容 `http://127.0.0.1:7890`、`127.0.0.1:7890`、`127.0.0.1`（按 7890）；
 * 解析失败也当直连 —— 预检只负责「配置了代理就确认它活着」，不负责纠正用户输入。
 */
data class ProxyEndpoint(val host: String, val port: Int) {

    val label: String get() = "$host:$port"

    companion object {
        const val DEFAULT_PORT = 7890

        fun parse(raw: String?): ProxyEndpoint? {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return null
            val normalized = if (text.contains("://")) text else "http://$text"
            return try {
                val uri = URI(normalized)
                val host = uri.host ?: return null
                ProxyEndpoint(host, if (uri.port > 0) uri.port else DEFAULT_PORT)
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** TCP 连通性探测；单测注入假实现，不真去连端口。 */
fun interface ProxyProbe {
    fun connect(endpoint: ProxyEndpoint, timeoutMillis: Int)
}

object TcpProxyProbe : ProxyProbe {
    override fun connect(endpoint: ProxyEndpoint, timeoutMillis: Int) {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(endpoint.host, endpoint.port), timeoutMillis)
        }
    }
}

/** 一批请求开跑前的闸门。 */
sealed interface FetchGate {
    /** 没配代理（直连），或者代理端口能连上：照常抓。 */
    data object Proceed : FetchGate

    /** 预检没过：整批不发、不落库、不算失败。 */
    data class Blocked(val endpoint: ProxyEndpoint, val cause: Throwable?) : FetchGate {
        val reason: String = "代理没有启动（${endpoint.label}），本次没有发起任何请求"
    }
}

/**
 * 「更新标签」前的代理预检。
 *
 * 手机上的 Clash Meta 没跑时，以前会把整库 1718 本逐批请求、逐批写成失败
 * （`tag_state=2` + 「连接被拒」），看起来像扫不上标签。现在先做一次 1.5s 的
 * TCP 连接：连不上就直接拦下整批，一本书都不动。
 */
object ProxyGuard {

    const val TIMEOUT_MS = 1_500

    fun check(
        raw: String?,
        probe: ProxyProbe = TcpProxyProbe,
        timeoutMillis: Int = TIMEOUT_MS,
    ): FetchGate {
        val endpoint = ProxyEndpoint.parse(raw) ?: return FetchGate.Proceed
        return try {
            probe.connect(endpoint, timeoutMillis)
            FetchGate.Proceed
        } catch (e: Exception) {
            FetchGate.Blocked(endpoint, e)
        }
    }
}
