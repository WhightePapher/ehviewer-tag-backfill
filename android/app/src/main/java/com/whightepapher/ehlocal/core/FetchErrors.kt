package com.whightepapher.ehlocal.core

import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 把「响应不是合法 JSON」这类没用的话，换成能判断病因的文本：
 * HTTP 码 + 响应体前 120 字（去 HTML 标签、压空白）；网络异常按类型翻译。
 */
object ErrorText {

    const val SNIPPET_LIMIT = 120

    fun plain(body: String): String {
        if (body.isBlank()) return ""
        var text = body
            .replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
            .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
            .replace(Regex("(?s)<[^>]*>"), " ")
        text = HtmlText.unescape(text)
        return text.replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()
    }

    fun snippet(body: String, limit: Int = SNIPPET_LIMIT): String {
        val text = plain(body)
        if (text.length <= limit) return text
        return text.take(limit).trimEnd() + "…"
    }

    /** `HTTP 403 This IP address has been temporarily banned...` */
    fun fromHttp(code: Int, body: String): String {
        val text = snippet(body)
        return if (text.isEmpty()) "HTTP $code（空响应）" else "HTTP $code $text"
    }

    /** 网络异常显示异常类型，用户才知道是代理端口、超时还是被墙。 */
    fun fromThrowable(error: Throwable): String = when (error) {
        is SocketTimeoutException -> "连接超时（SocketTimeoutException）"
        is ConnectException -> "连接被拒（ConnectException，代理端口对不对？）"
        is UnknownHostException -> "域名解析失败（UnknownHostException，检查 DNS / 代理）"
        is SSLException -> "TLS 握手失败（${error.javaClass.simpleName}）：${error.message.orEmpty()}"
        is SocketException -> "网络中断（${error.javaClass.simpleName}）：${error.message.orEmpty()}"
        is IOException -> "网络异常（${error.javaClass.simpleName}）：${error.message.orEmpty()}"
        else -> "请求失败（${error.javaClass.simpleName}）：${error.message.orEmpty()}"
    }.trim()
}

/**
 * e-hentai 的限流页（HTTP 200 HTML）里带 `banned` 和
 * `The ban expires in 8 hours and 21 minutes`。解析出剩余冷却时间，
 * 用来在本地记 cooldownUntil —— 冷却期内一个请求都不发。
 */
object BanNotice {

    /** 响应里出现 `banned` 就按封禁处理（大小写不敏感）。 */
    private val BANNED = Regex("\\bbanned\\b", RegexOption.IGNORE_CASE)

    /** `8 hours` / `21 minutes` / `30 seconds`（也认 hrs/mins/secs 简写）。 */
    private val DURATION = Regex(
        "(\\d+)\\s*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** 封禁页没写时长时的保守值：一小时，避免立刻又去打。 */
    const val DEFAULT_COOLDOWN_MS = 60L * 60L * 1000L

    fun isBanned(text: String): Boolean = BANNED.containsMatchIn(text)

    /** 解析 `The ban expires in ...` 的时长，单位毫秒；解析不到返回 null。 */
    fun cooldownMillis(text: String): Long? {
        var total = 0L
        var found = false
        for (match in DURATION.findAll(text)) {
            val value = match.groupValues[1].toLongOrNull() ?: continue
            total += when (match.groupValues[2].lowercase().first()) {
                'h' -> value * 3_600_000L
                'm' -> value * 60_000L
                else -> value * 1_000L
            }
            found = true
        }
        return if (found && total > 0) total else null
    }
}
