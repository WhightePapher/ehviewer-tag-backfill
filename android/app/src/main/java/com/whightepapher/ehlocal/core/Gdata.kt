package com.whightepapher.ehlocal.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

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
    data class Failed(val error: String) : MetaResult
}

data class FetchTarget(val gid: Long, val token: String)

data class GdataResponse(
    val metas: Map<Long, GalleryMeta>,
    val failures: Map<Long, String>,
    val error: String?,
)

data class BatchProgress(
    val done: Int,
    val total: Int,
    val ok: Int,
    val failed: Int,
    val batch: Int,
    val batches: Int,
    val message: String?,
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

    fun parseResponse(body: String): GdataResponse {
        val root = Json.parseOrNull(body)
            ?: return GdataResponse(emptyMap(), emptyMap(), "响应不是合法 JSON")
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
 * 按 25 个一批拉 gdata，批次之间 sleep；语义对齐 ehbackfill.py 的 fetch_all：
 *  - 已经拿到的 gid 不重复请求（断点续跑）
 *  - 单批失败只影响这一批，结果按 gid 记 Failed
 *  - HTTP 429/5xx 退避重试
 */
class GdataBatcher(
    private val transport: HttpTransport,
    private val batchSize: Int = GdataProtocol.MAX_BATCH,
    private val delayMillis: Long = 1_200L,
    private val maxRetriesPerBatch: Int = 2,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
) {

    fun pending(targets: List<FetchTarget>, alreadyFetched: Set<Long>): List<FetchTarget> =
        targets.filter { it.token.isNotBlank() && it.gid !in alreadyFetched }

    fun run(
        targets: List<FetchTarget>,
        onProgress: (BatchProgress) -> Unit = {},
        onBatch: (Map<Long, MetaResult>) -> Unit = {},
        shouldContinue: () -> Boolean = { true },
    ): Map<Long, MetaResult> {
        val collected = LinkedHashMap<Long, MetaResult>()
        if (targets.isEmpty()) return collected
        val chunks = targets.chunked(batchSize.coerceAtLeast(1))
        val total = targets.size
        var ok = 0
        var failed = 0

        for ((index, chunk) in chunks.withIndex()) {
            if (!shouldContinue()) break
            var attempt = 0
            var metas: Map<Long, GalleryMeta> = emptyMap()
            var failures: Map<Long, String> = emptyMap()
            var batchError: String? = null
            var status = 0

            while (true) {
                attempt++
                val response = try {
                    transport.post(GdataProtocol.API_URL, GdataProtocol.buildBody(chunk), GdataProtocol.headers())
                } catch (e: Exception) {
                    HttpResponse(0, e.message ?: e.javaClass.simpleName)
                }
                status = response.code
                batchError = if (response.code == 200) null else "HTTP ${response.code}"
                metas = emptyMap()
                failures = emptyMap()
                if (batchError == null) {
                    val parsed = GdataProtocol.parseResponse(response.body)
                    if (parsed.error != null) {
                        batchError = parsed.error
                    } else {
                        metas = parsed.metas
                        failures = parsed.failures
                    }
                }
                val retryable = batchError != null &&
                    (status == 0 || status == 429 || status >= 500) &&
                    attempt <= maxRetriesPerBatch
                if (!retryable) break
                sleeper(if (status == 429) delayMillis * 3 else delayMillis * 2)
            }

            val batchResult = LinkedHashMap<Long, MetaResult>()
            if (batchError != null) {
                for (target in chunk) {
                    batchResult[target.gid] = MetaResult.Failed(batchError)
                    failed++
                }
            } else {
                for (target in chunk) {
                    val meta = metas[target.gid]
                    if (meta != null) {
                        batchResult[target.gid] = MetaResult.Ok(meta)
                        ok++
                    } else {
                        batchResult[target.gid] = MetaResult.Failed(failures[target.gid] ?: "not found")
                        failed++
                    }
                }
            }
            collected.putAll(batchResult)
            onBatch(batchResult)
            onProgress(
                BatchProgress(
                    done = ok + failed,
                    total = total,
                    ok = ok,
                    failed = failed,
                    batch = index + 1,
                    batches = chunks.size,
                    message = batchError,
                )
            )
            if (index < chunks.size - 1 && shouldContinue()) sleeper(delayMillis)
        }
        return collected
    }
}

/** 直连 / 可选 HTTP 代理（默认 `http://127.0.0.1:7897`，即 Clash 的混合端口）。 */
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
                val port = if (uri.port > 0) uri.port else 7897
                Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port))
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** 代理不可用时的明确错误（避免把 IOException 堆栈直接抛给 UI）。 */
class GdataException(message: String) : IOException(message)
