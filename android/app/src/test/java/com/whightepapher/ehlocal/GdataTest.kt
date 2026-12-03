package com.whightepapher.ehlocal

import com.whightepapher.ehlocal.core.FetchTarget
import com.whightepapher.ehlocal.core.GdataBatcher
import com.whightepapher.ehlocal.core.GdataProtocol
import com.whightepapher.ehlocal.core.HttpResponse
import com.whightepapher.ehlocal.core.HttpTransport
import com.whightepapher.ehlocal.core.HttpUrlConnectionTransport
import com.whightepapher.ehlocal.core.MetaResult
import com.whightepapher.ehlocal.core.TagRef
import java.net.ConnectException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GdataProtocolTest {

    @Test
    fun `builds gdata request body`() {
        val body = GdataProtocol.buildBody(listOf(FetchTarget(123, "abc"), FetchTarget(456, "def")))
        assertEquals(
            """{"method":"gdata","gidlist":[[123,"abc"],[456,"def"]],"namespace":1}""",
            body,
        )
    }

    @Test
    fun `escapes tokens`() {
        val body = GdataProtocol.buildBody(listOf(FetchTarget(1, "a\"b\\c")))
        assertTrue(body.contains("""[[1,"a\"b\\c"]]"""))
    }

    @Test
    fun `parses metadata with html escapes`() {
        val body = """
            {"gmetadata":[
              {"gid":"123","token":"tok","title":"Artist&#039;s Book","title_jpn":"サンプル",
               "category":"Doujinshi","filecount":"20","rating":"4.5","posted":"1700000000",
               "uploader":"someone","thumb":"https://x/y.jpg",
               "tags":["female:big breasts","language:chinese","parody:touhou project"]}
            ]}
        """.trimIndent()
        val response = GdataProtocol.parseResponse(body)
        assertTrue(response.error == null)
        val meta = response.metas.getValue(123L)
        assertEquals("Artist's Book", meta.title)
        assertEquals("サンプル", meta.titleJpn)
        assertEquals("Doujinshi", meta.category)
        assertEquals(20, meta.fileCount)
        assertEquals(4.5, meta.rating!!, 0.001)
        assertEquals(
            listOf(
                TagRef("female", "big breasts"),
                TagRef("language", "chinese"),
                TagRef("parody", "touhou project"),
            ),
            meta.tags,
        )
    }

    @Test
    fun `collects per gid errors`() {
        val body = """{"gmetadata":[{"gid":1,"error":"Key missing, or incorrect key provided."}]}"""
        val response = GdataProtocol.parseResponse(body)
        assertEquals("Key missing, or incorrect key provided.", response.failures[1L])
        assertTrue(response.metas.isEmpty())
    }

    @Test
    fun `reports top level errors`() {
        val response = GdataProtocol.parseResponse("""{"error":"Exceeded API request limit"}""")
        assertEquals("Exceeded API request limit", response.error)
    }

    @Test
    fun `non json body keeps http status and readable snippet`() {
        val response = GdataProtocol.parseResponse(
            "<html><body><h1>Forbidden</h1><p>nope</p></body></html>",
            httpCode = 403,
        )
        assertEquals("HTTP 403 Forbidden nope", response.error)
    }

    @Test
    fun `proxy url parsing`() {
        assertEquals("127.0.0.1", HttpUrlConnectionTransport.parseProxy("http://127.0.0.1:7897")?.address()?.let { (it as java.net.InetSocketAddress).hostString })
        assertEquals(7897, (HttpUrlConnectionTransport.parseProxy("127.0.0.1:7897")?.address() as java.net.InetSocketAddress).port)
        assertEquals(7890, (HttpUrlConnectionTransport.parseProxy("127.0.0.1")?.address() as java.net.InetSocketAddress).port)
        assertEquals(null, HttpUrlConnectionTransport.parseProxy(""))
        assertEquals(null, HttpUrlConnectionTransport.parseProxy("   "))
    }
}

class GdataBatcherTest {

    private val delays = ArrayList<Long>()

    private fun batcher(
        transport: HttpTransport,
        batchSize: Int = 25,
        delayMillis: Long = 2_000L,
        jitterMillis: Long = 0L,
        jitter: () -> Long = { 0L },
        maxRetriesPerBatch: Int = 2,
        clock: () -> Long = { 0L },
    ) = GdataBatcher(
        transport = transport,
        batchSize = batchSize,
        delayMillis = delayMillis,
        jitterMillis = jitterMillis,
        maxRetriesPerBatch = maxRetriesPerBatch,
        sleeper = { delays.add(it) },
        jitter = jitter,
        clock = clock,
    )

    private fun metaBody(gids: List<Long>): String =
        """{"gmetadata":[""" + gids.joinToString(",") { gid ->
            """{"gid":$gid,"token":"t$gid","title":"Title $gid","category":"Doujinshi","tags":["female:big breasts"]}"""
        } + "]}"

    private fun targets(gids: List<Long>) = gids.map { FetchTarget(it, "t$it") }

    @Test
    fun `skips already fetched targets`() {
        val all = targets((1L..5L).toList())
        val pending = batcher(RecordingTransport()).pending(all, alreadyFetched = setOf(2L, 4L))
        assertEquals(listOf(1L, 3L, 5L), pending.map { it.gid })
    }

    @Test
    fun `drops targets without token`() {
        val all = listOf(FetchTarget(1, "t1"), FetchTarget(2, "  "))
        assertEquals(listOf(1L), batcher(RecordingTransport()).pending(all, emptySet()).map { it.gid })
    }

    @Test
    fun `splits into batches of 25 with 2s delay between batches`() {
        val gids = (1L..30L).toList()
        val transport = RecordingTransport { body ->
            HttpResponse(200, metaBody(gids.filter { body.contains("[$it,") }))
        }
        val outcome = batcher(transport).run(targets(gids))

        assertEquals(2, transport.bodies.size)
        assertTrue(transport.bodies[0].contains("[25,"))
        assertFalse(transport.bodies[0].contains("[26,"))
        assertTrue(transport.bodies[1].contains("[26,"))
        assertEquals(listOf(2_000L), delays)
        assertEquals(30, outcome.results.size)
        assertTrue(outcome.results.values.all { it is MetaResult.Ok })
        assertFalse(outcome.aborted)
    }

    @Test
    fun `batch delay includes 0-300ms jitter`() {
        val gids = (1L..30L).toList()
        val transport = RecordingTransport { body ->
            HttpResponse(200, metaBody(gids.filter { body.contains("[$it,") }))
        }
        batcher(transport, jitterMillis = 300L, jitter = { 137L }).run(targets(gids))
        assertEquals(listOf(2_137L), delays)
    }

    @Test
    fun `marks entries missing from response as not found`() {
        val transport = RecordingTransport { HttpResponse(200, metaBody(listOf(1L))) }
        val outcome = batcher(transport).run(targets(listOf(1L, 2L)))
        assertTrue(outcome.results[1L] is MetaResult.Ok)
        assertEquals("not found", (outcome.results[2L] as MetaResult.Failed).error)
    }

    @Test
    fun `http error carries status and body snippet instead of json complaint`() {
        val transport = RecordingTransport {
            HttpResponse(403, "<html><body><h1>Forbidden</h1><b>nope</b></body></html>")
        }
        val outcome = batcher(transport).run(targets(listOf(1L, 2L)))
        assertEquals(1, transport.bodies.size)
        assertEquals("HTTP 403 Forbidden nope", (outcome.results[1L] as MetaResult.Failed).error)
        assertEquals("HTTP 403 Forbidden nope", (outcome.results[2L] as MetaResult.Failed).error)
    }

    @Test
    fun `network exception is translated to a readable reason`() {
        val transport = RecordingTransport { throw ConnectException("Connection refused") }
        val outcome = batcher(transport, maxRetriesPerBatch = 0).run(targets(listOf(1L)))
        val error = (outcome.results[1L] as MetaResult.Failed).error
        assertTrue(error.startsWith("连接被拒（ConnectException"))
    }

    @Test
    fun `retries server errors then succeeds`() {
        var calls = 0
        val transport = RecordingTransport {
            calls++
            if (calls < 3) HttpResponse(503, "busy") else HttpResponse(200, metaBody(listOf(1L)))
        }
        val outcome = batcher(transport).run(targets(listOf(1L)))
        assertEquals(3, calls)
        assertTrue(outcome.results[1L] is MetaResult.Ok)
        assertEquals(listOf(4_000L, 4_000L), delays)
    }

    @Test
    fun `per gid api error is recorded as failure`() {
        val transport = RecordingTransport {
            HttpResponse(200, """{"gmetadata":[{"gid":1,"error":"Key missing"}]}""")
        }
        val outcome = batcher(transport).run(targets(listOf(1L)))
        assertEquals("Key missing", (outcome.results[1L] as MetaResult.Failed).error)
    }

    @Test
    fun `persists each batch through callback`() {
        val gids = (1L..26L).toList()
        val transport = RecordingTransport { body ->
            HttpResponse(200, metaBody(gids.filter { body.contains("[$it,") }))
        }
        val persisted = ArrayList<Int>()
        batcher(transport).run(
            targets = targets(gids),
            onBatch = { batch -> persisted.add(batch.size) },
        )
        assertEquals(listOf(25, 1), persisted)
    }

    @Test
    fun `stops when cancelled`() {
        val gids = (1L..60L).toList()
        val transport = RecordingTransport { body ->
            HttpResponse(200, metaBody(gids.filter { body.contains("[$it,") }))
        }
        var batches = 0
        val outcome = batcher(transport).run(
            targets = targets(gids),
            onBatch = { batches++ },
            shouldContinue = { batches < 1 },
        )
        assertEquals(1, batches)
        assertEquals(25, outcome.results.size)
        assertTrue(outcome.aborted)
    }

    @Test
    fun `one run is capped at 200 targets`() {
        val gids = (1L..300L).toList()
        val transport = RecordingTransport { body ->
            HttpResponse(200, metaBody(gids.filter { body.contains("[$it,") }))
        }
        val outcome = batcher(transport).run(targets(gids))

        assertEquals(GdataBatcher.MAX_PER_RUN, outcome.attempted)
        assertEquals(200, outcome.results.size)
        assertEquals(100, outcome.remaining)
        assertEquals(8, transport.bodies.size)
        // 进度条显示的是「本次 x/200」，不是整库 300
        assertTrue(transport.bodies.size * 25 == outcome.attempted)
    }

    @Test
    fun `aborts after three consecutive failed batches`() {
        val gids = (1L..100L).toList()
        val transport = RecordingTransport { HttpResponse(503, "busy") }
        val progress = ArrayList<Pair<Int, Int>>()
        val outcome = batcher(transport, maxRetriesPerBatch = 0).run(
            targets = targets(gids),
            onProgress = { progress.add(it.done to it.total) },
        )

        assertEquals(3, transport.bodies.size)
        assertTrue(outcome.aborted)
        assertTrue(outcome.abortMessage!!.contains("连续 3 批失败"))
        assertEquals(75, outcome.attempted)
        assertEquals(75, outcome.results.size)
        assertEquals(25, outcome.remaining)
        assertEquals(75, progress.last().first)
    }

    @Test
    fun `successful batch resets the consecutive failure counter`() {
        var calls = 0
        val transport = RecordingTransport { body ->
            calls++
            if (calls == 3) {
                val gids = Regex("\\[(\\d+),").findAll(body).map { it.groupValues[1].toLong() }.toList()
                HttpResponse(200, metaBody(gids))
            } else {
                HttpResponse(503, "busy")
            }
        }
        val outcome = batcher(transport, batchSize = 5, maxRetriesPerBatch = 0).run(targets((1L..25L).toList()))

        assertEquals(5, calls)
        assertFalse(outcome.aborted)
        assertEquals(5, outcome.ok)
        assertEquals(20, outcome.failed)
    }

    @Test
    fun `banned response stops immediately and records cooldown`() {
        val banPage = "<html><body>This IP address has been temporarily banned due to an " +
            "excessive request rate. The ban expires in 8 hours and 21 minutes.</body></html>"
        val transport = RecordingTransport { HttpResponse(200, banPage) }
        val now = 1_700_000_000_000L
        val outcome = batcher(transport, clock = { now }).run(targets((1L..50L).toList()))

        assertEquals(1, transport.bodies.size)
        assertTrue(outcome.aborted)
        assertTrue(outcome.abortMessage!!.contains("banned"))
        assertEquals(now + (8 * 3_600_000L + 21 * 60_000L), outcome.cooldownUntil)
        // 被限流不是这些书的错：一条都不标失败，冷却结束后还能续跑
        assertEquals(0, outcome.results.size)
        assertEquals(0, outcome.attempted)
        assertEquals(50, outcome.remaining)
    }
}

private class RecordingTransport(
    private val handler: (String) -> HttpResponse = { HttpResponse(500, "no handler") },
) : HttpTransport {
    val bodies = ArrayList<String>()
    override fun post(url: String, body: String, headers: Map<String, String>): HttpResponse {
        bodies.add(body)
        return handler(body)
    }
}

class FetchErrorsTest {

    @Test
    fun `ban page parses hours and minutes`() {
        val text = "This IP address has been temporarily banned. The ban expires in 8 hours and 21 minutes"
        assertTrue(com.whightepapher.ehlocal.core.BanNotice.isBanned(text))
        assertEquals(
            (8 * 60 + 21) * 60_000L,
            com.whightepapher.ehlocal.core.BanNotice.cooldownMillis(text),
        )
    }

    @Test
    fun `ban page parses minutes and seconds`() {
        assertEquals(15 * 60_000L, com.whightepapher.ehlocal.core.BanNotice.cooldownMillis("ban expires in 15 minutes"))
        assertEquals(42_000L, com.whightepapher.ehlocal.core.BanNotice.cooldownMillis("ban expires in 42 seconds"))
        assertNull(com.whightepapher.ehlocal.core.BanNotice.cooldownMillis("no duration here"))
    }

    @Test
    fun `error text strips html and collapses whitespace`() {
        val text = com.whightepapher.ehlocal.core.ErrorText.fromHttp(
            429,
            "<html>\n  <body><b>Too   many</b>&nbsp;requests</body>\n</html>",
        )
        assertEquals("HTTP 429 Too many requests", text)
    }

    @Test
    fun `error text truncates long bodies to 120 chars`() {
        val snippet = com.whightepapher.ehlocal.core.ErrorText.snippet("x".repeat(500))
        assertEquals(121, snippet.length) // 120 + 省略号
        assertTrue(snippet.endsWith("…"))
    }

    @Test
    fun `network exceptions map to plain reasons`() {
        assertTrue(com.whightepapher.ehlocal.core.ErrorText.fromThrowable(SocketTimeoutException()).startsWith("连接超时"))
        assertTrue(com.whightepapher.ehlocal.core.ErrorText.fromThrowable(ConnectException()).startsWith("连接被拒"))
    }
}
