package com.whightepapher.ehlocal.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import kotlin.random.Random

/** gdata 返回的元数据（只保留本 App 用得到的字段）。 */
data class GalleryMeta(
    val gid: Long,
    val token: String?,
    val title: String?,
    val titleJpn: String?,
    val category: String?,
    val tags: List<TagRef>,
    val fileCount: Int?,
    val rating: Double?,
    val posted: String?,
    val uploader: String?,
    val thumb: String?,
)

data class HttpResponse(val code: Int, val body: String)

/** 便于单测替换的 HTTP 抽象。 */
fun interface HttpTransport {
    fun post(url: String, body: String, headers: Map<String, String>): HttpResponse
}

sealed interface MetaResult {
    data class Ok(val meta: GalleryMeta) : MetaResult

    /** [kind] 决定这行落库成 tag_state=4（待重试）还是 2（永久失败）。 */
    data class Failed(val error: String, val kind: FailKind = FailKind.PERMANENT) : MetaResult
}

data class FetchTarget(val gid: Long, val token: String)

data class GdataResponse(
    val metas: Map<Long, GalleryMeta>,
    val failures: Map<Long, String>,
    val error: String?,
)

data class BatchProgress(
    /** 本次已处理的请求数（不是整库数）。 */
    val done: Int,
    /** 本次计划数，最多 [GdataBatcher.MAX_PER_RUN]。 */
    val total: Int,
    val ok: Int,
    /** 服务端明确错误（永久失败）。 */
    val failed: Int,
    val batch: Int,
    val batches: Int,
    val message: String?,
    /** 连接类失败（待重试），不算进 [failed]。 */
    val retry: Int = 0,
)

/** 一次「更新标签」的总结。 */
data class GdataRunResult(
    val results: Map<Long, MetaResult>,
    val ok: Int,
    /** 服务端明确错误数（tag_state=2）。 */
    val failed: Int,
    /** 真正发过请求的条数（含失败的）。 */
    val attempted: Int,
    /** 本轮没轮到的条数（单次上限 200 之外的，或熔断时剩下的）。 */
    val remaining: Int,
    val aborted: Boolean,
    val abortMessage: String?,
    /** 被限流时记下的 cooldownUntil（epoch millis）。 */
    val cooldownUntil: Long?,
    /** 连接类失败数（tag_state=4，下次自动重试）。 */
    val retry: Int = 0,
)

object GdataProtocol {

    const val API_URL = "https://api.e-hentai.org/api.php"
    const val MAX_BATCH = 25
    const val USER_AGENT =
        "Mozilla/5.0 (EHLocal; +https://github.com/WhightePapher/ehviewer-tag-backfill)"

    fun headers(): Map<String, String> = mapOf(
        "Content-Type" to "application/json",
        "Accept" to "application/json",
        "User-Agent" to USER_AGENT,
        "Referer" to "https://e-hentai.org/",
    )

    fun buildBody(targets: List<FetchTarget>): String {
        val sb = StringBuilder("{\"method\":\"gdata\",\"gidlist\":[")
        targets.forEachIndexed { index, target ->
            if (index > 0) sb.append(',')
            sb.append('[').append(target.gid).append(",\"").append(escape(target.token)).append("\"]")
        }
        sb.append("],\"namespace\":1}")
        return sb.toString()
    }

    fun parseResponse(body: String, httpCode: Int = 200): GdataResponse {
        val root = Json.parseOrNull(body)
            ?: return GdataResponse(emptyMap(), emptyMap(), ErrorText.fromHttp(httpCode, body))
        val obj = Json.obj(root)
        val topError = Json.string(obj["error"])
        val metas = LinkedHashMap<Long, GalleryMeta>()
        val failures = LinkedHashMap<Long, String>()
        for (entry in Json.array(obj["gmetadata"])) {
            val item = Json.obj(entry)
            val gid = Json.long(item["gid"]) ?: continue
            val error = Json.string(item["error"])
            if (error != null) {
                failures[gid] = error
                continue
            }
            metas[gid] = toMeta(gid, item)
        }
        return GdataResponse(metas, failures, if (metas.isEmpty() && failures.isEmpty()) topError else null)
    }

    private fun toMeta(gid: Long, item: Map<String, Any?>): GalleryMeta = GalleryMeta(
        gid = gid,
        token = Json.string(item["token"]),
        title = Json.string(item["title"])?.let(HtmlText::unescape)?.trim()?.ifBlank { null },
        titleJpn = Json.string(item["title_jpn"])?.let(HtmlText::unescape)?.trim()?.ifBlank { null },
        category = Json.string(item["category"])?.let(HtmlText::unescape)?.trim()?.ifBlank { null },
        tags = TagRef.parseAll(Json.array(item["tags"]).mapNotNull(Json::string)),
        fileCount = Json.long(item["filecount"])?.toInt(),
        rating = Json.double(item["rating"]),
        posted = Json.long(item["posted"])?.toString(),
        uploader = Json.string(item["uploader"])?.let(HtmlText::unescape),
        thumb = Json.string(item["thumb"]),
    )

    private fun escape(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        return sb.toString()
    }
}

/**
 * 温和模式（上一轮整库重跑被 e-hentai 封了 8 小时，所以策略也一起改了）：
 *  - 25 个一批，批间隔 2.0s + 0~300ms 随机抖动（不是固定 1.2s）
 *  - 连续 3 批失败 → 熔断，不再发请求
 *  - 任意响应体里出现 `banned` → 立刻停，解析 `The ban expires in ...` 记冷却期
 *  - 单次最多 [MAX_PER_RUN] 本；剩下的留给下一次点击
 *  - 只请求调用方给的 targets（断点续传在数据库层做：只取 tag_state=0 且 token 非空）
 */
class GdataBatcher(
    private val transport: HttpTransport,
    private val batchSize: Int = GdataProtocol.MAX_BATCH,
    private val delayMillis: Long = DEFAULT_DELAY_MS,
    private val jitterMillis: Long = DEFAULT_JITTER_MS,
    private val maxRetriesPerBatch: Int = 2,
    private val maxConsecutiveFailedBatches: Int = DEFAULT_MAX_CONSECUTIVE_FAILURES,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
    private val jitter: () -> Long = { Random.nextLong(jitterMillis + 1) },
    private val clock: () -> Long = System::currentTimeMillis,
) {

    fun pending(targets: List<FetchTarget>, alreadyFetched: Set<Long>): List<FetchTarget> =
        targets.filter { it.token.isNotBlank() && it.gid !in alreadyFetched }

    fun run(
        targets: List<FetchTarget>,
        limit: Int = MAX_PER_RUN,
        onProgress: (BatchProgress) -> Unit = {},
        onBatch: (Map<Long, MetaResult>) -> Unit = {},
        shouldContinue: () -> Boolean = { true },
    ): GdataRunResult {
        val capped = if (limit in 1 until targets.size) targets.subList(0, limit).toList() else targets
        val collected = LinkedHashMap<Long, MetaResult>()
        if (capped.isEmpty()) {
            return GdataRunResult(
                results = collected,
                ok = 0,
                failed = 0,
                attempted = 0,
                remaining = 0,
                aborted = false,
                abortMessage = null,
                cooldownUntil = null,
            )
        }

        val chunks = capped.chunked(batchSize.coerceAtLeast(1))
        var ok = 0
        var failed = 0
        var retry = 0
        var attempted = 0
        var consecutiveFailures = 0
        var aborted = false
        var abortMessage: String? = null
        var cooldownUntil: Long? = null

        for ((index, chunk) in chunks.withIndex()) {
            if (!shouldContinue()) {
                aborted = true
                abortMessage = "已取消"
                break
            }

            var attempt = 0
            var batchError: String? = null
            var batchKind = FailKind.PERMANENT
            var metas: Map<Long, GalleryMeta> = emptyMap()
            var failures: Map<Long, String> = emptyMap()
            var status = 0
            var lastBody = ""
            var banned = false

            while (true) {
                attempt++
                var networkError: String? = null
                val response = try {
                    transport.post(GdataProtocol.API_URL, GdataProtocol.buildBody(chunk), GdataProtocol.headers())
                } catch (e: Exception) {
                    networkError = ErrorText.fromThrowable(e)
                    batchKind = FailKind.ofException(e)
                    null
                }
                status = response?.code ?: 0
                lastBody = response?.body.orEmpty()
                batchError = null
                metas = emptyMap()
                failures = emptyMap()

                if (networkError != null) {
                    batchError = networkError
                } else if (status !in 200..299) {
                    batchError = ErrorText.fromHttp(status, lastBody)
                    batchKind = FailKind.ofHttp(status)
                    banned = BanNotice.isBanned(lastBody)
                } else if (BanNotice.isBanned(lastBody)) {
                    // 限流页是 HTTP 200 的 HTML，必须按 banned 处理，不能当普通失败重试。
                    banned = true
                    batchError = ErrorText.fromHttp(status, lastBody)
                } else {
                    val parsed = GdataProtocol.parseResponse(lastBody, status)
                    if (parsed.error != null) {
                        batchError = parsed.error
                    } else {
                        metas = parsed.metas
                        failures = parsed.failures
                    }
                }

                if (banned) break
                val retryable = batchError != null &&
                    (status == 0 || status == 429 || status >= 500) &&
                    attempt <= maxRetriesPerBatch
                if (!retryable) break
                sleeper(if (status == 429) delayMillis * 3 else delayMillis * 2)
            }

            if (banned) {
                // 不是书的错：这一批不标失败，保持 pending，冷却结束/换 IP 后还能续跑。
                cooldownUntil = clock() + (BanNotice.cooldownMillis(lastBody) ?: BanNotice.DEFAULT_COOLDOWN_MS)
                abortMessage = "响应含 banned，已停止：$batchError"
                aborted = true
                break
            }

            val batchResult = LinkedHashMap<Long, MetaResult>()
            if (batchError != null) {
                for (target in chunk) {
                    batchResult[target.gid] = MetaResult.Failed(batchError, batchKind)
                    if (batchKind == FailKind.RETRY) retry++ else failed++
                }
                consecutiveFailures++
            } else {
                consecutiveFailures = 0
                for (target in chunk) {
                    val meta = metas[target.gid]
                    if (meta != null) {
                        batchResult[target.gid] = MetaResult.Ok(meta)
                        ok++
                    } else {
                        // 服务端逐本答复的错误（token 无效 / not found）是明确失败，不是连接类
                        batchResult[target.gid] = MetaResult.Failed(failures[target.gid] ?: "not found")
                        failed++
                    }
                }
            }
            collected.putAll(batchResult)
            attempted += chunk.size
            onBatch(batchResult)
            onProgress(
                BatchProgress(
                    done = attempted,
                    total = capped.size,
                    ok = ok,
                    failed = failed,
                    batch = index + 1,
                    batches = chunks.size,
                    message = batchError,
                    retry = retry,
                )
            )

            if (consecutiveFailures >= maxConsecutiveFailedBatches) {
                aborted = true
                abortMessage = "连续 $consecutiveFailures 批失败，已停止：$batchError"
                break
            }
            if (index < chunks.lastIndex && shouldContinue()) sleeper(nextDelay())
        }

        return GdataRunResult(
            results = collected,
            ok = ok,
            failed = failed,
            attempted = attempted,
            remaining = (targets.size - attempted).coerceAtLeast(0),
            aborted = aborted,
            abortMessage = abortMessage,
            cooldownUntil = cooldownUntil,
            retry = retry,
        )
    }

    private fun nextDelay(): Long {
        if (jitterMillis <= 0) return delayMillis
        return delayMillis + jitter().coerceIn(0L, jitterMillis)
    }

    companion object {
        const val DEFAULT_DELAY_MS = 2_000L
        const val DEFAULT_JITTER_MS = 300L
        const val DEFAULT_MAX_CONSECUTIVE_FAILURES = 3

        /** 一次点击最多抓 200 本：日常增量只有新下的几本，不会触发限流。 */
        const val MAX_PER_RUN = 200
    }
}
/** 直连 / 可选 HTTP 代理（不填端口的写法按 7890 = Clash Meta 混合端口处理）。 */
class HttpUrlConnectionTransport(
    proxyUrl: String? = null,
    private val connectTimeoutMillis: Int = 30_000,
    private val readTimeoutMillis: Int = 45_000,
) : HttpTransport {

    private val proxy: Proxy? = parseProxy(proxyUrl)

    override fun post(url: String, body: String, headers: Map<String, String>): HttpResponse {
        val connection = (URL(url).openConnection(proxy) as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = connectTimeoutMillis
            readTimeout = readTimeoutMillis
            headers.forEach { (name, value) -> setRequestProperty(name, value) }
        }
        try {
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            return HttpResponse(code, text)
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        fun parseProxy(proxyUrl: String?): Proxy? {
            val raw = proxyUrl?.trim().orEmpty()
            if (raw.isEmpty()) return null
            val normalized = if (raw.contains("://")) raw else "http://$raw"
            return try {
                val uri = java.net.URI(normalized)
                val host = uri.host ?: return null
                val port = if (uri.port > 0) uri.port else 7890
                Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port))
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** 代理不可用时的明确错误（避免把 IOException 堆栈直接抛给 UI）。 */
class GdataException(message: String) : IOException(message)
