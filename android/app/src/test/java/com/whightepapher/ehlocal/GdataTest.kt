package com.whightepapher.ehlocal

import com.whightepapher.ehlocal.core.FetchTarget
import com.whightepapher.ehlocal.core.GdataBatcher
import com.whightepapher.ehlocal.core.GdataProtocol
import com.whightepapher.ehlocal.core.HttpResponse
import com.whightepapher.ehlocal.core.HttpTransport
import com.whightepapher.ehlocal.core.HttpUrlConnectionTransport
import com.whightepapher.ehlocal.core.MetaResult
import com.whightepapher.ehlocal.core.TagRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `proxy url parsing`() {
        assertEquals("127.0.0.1", HttpUrlConnectionTransport.parseProxy("http://127.0.0.1:7897")?.address()?.let { (it as java.net.InetSocketAddress).hostString })
        assertEquals(7897, (HttpUrlConnectionTransport.parseProxy("127.0.0.1:7897")?.address() as java.net.InetSocketAddress).port)
        assertEquals(null, HttpUrlConnectionTransport.parseProxy(""))
        assertEquals(null, HttpUrlConnectionTransport.parseProxy("   "))
    }
}

class GdataBatcherTest {

    private val delays = ArrayList<Long>()

    private fun batcher(transport: HttpTransport, batchSize: Int = 25) = GdataBatcher(
        transport = transport,
        batchSize = batchSize,
        delayMillis = 1_200L,
        maxRetriesPerBatch = 2,
        sleeper = { delays.add(it) },
    )

    private fun metaBody(gids: List<Long>): String =
        """{"gmetadata":[""" + gids.joinToString(",") { gid ->
            """{"gid":$gid,"token":"t$gid","title":"Title $gid","category":"Doujinshi","tags":["female:big breasts"]}"""
        } + "]}"

    @Test
    fun `skips already fetched targets`() {
        val targets = (1L..5L).map { FetchTarget(it, "t$it") }
        val pending = batcher(RecordingTransport()).pending(targets, alreadyFetched = setOf(2L, 4L))
        assertEquals(listOf(1L, 3L, 5L), pending.map { it.gid })
    }

    @Test
    fun `drops targets without token`() {
        val targets = listOf(FetchTarget(1, "t1"), FetchTarget(2, "  "))
        assertEquals(listOf(1L), batcher(RecordingTransport()).pending(targets, emptySet()).map { it.gid })
    }

    @Test
    fun `splits into batches of 25 with delay between batches`() {
        val gids = (1L..30L).toList()
        val transport = RecordingTransport { body ->
            HttpResponse(200, metaBody(gids.filter { body.contains("[$it,") }))
        }
        val results = batcher(transport).run(gids.map { FetchTarget(it, "t$it") })

        assertEquals(2, transport.bodies.size)
        assertTrue(transport.bodies[0].contains("[25,"))
        assertFalse(transport.bodies[0].contains("[26,"))
        assertTrue(transport.bodies[1].contains("[26,"))
        assertEquals(listOf(1_200L), delays)
        assertEquals(30, results.size)
        assertTrue(results.values.all { it is MetaResult.Ok })
    }

    @Test
    fun `marks entries missing from response as not found`() {
        val transport = RecordingTransport { HttpResponse(200, metaBody(listOf(1L))) }
        val results = batcher(transport).run(listOf(FetchTarget(1, "t1"), FetchTarget(2, "t2")))
        assertTrue(results[1L] is MetaResult.Ok)
        assertEquals("not found", (results[2L] as MetaResult.Failed).error)
    }

    @Test
    fun `http error fails the whole batch without retry on 4xx`() {
        val transport = RecordingTransport { HttpResponse(403, "forbidden") }
        val results = batcher(transport).run(listOf(FetchTarget(1, "t1"), FetchTarget(2, "t2")))
        assertEquals(1, transport.bodies.size)
        assertEquals("HTTP 403", (results[1L] as MetaResult.Failed).error)
        assertEquals("HTTP 403", (results[2L] as MetaResult.Failed).error)
    }

    @Test
    fun `retries server errors then succeeds`() {
        var calls = 0
        val transport = RecordingTransport {
            calls++
            if (calls < 3) HttpResponse(503, "busy") else HttpResponse(200, metaBody(listOf(1L)))
        }
        val results = batcher(transport).run(listOf(FetchTarget(1, "t1")))
        assertEquals(3, calls)
        assertTrue(results[1L] is MetaResult.Ok)
        assertEquals(listOf(2_400L, 2_400L), delays)
    }

    @Test
    fun `per gid api error is recorded as failure`() {
        val transport = RecordingTransport {
            HttpResponse(200, """{"gmetadata":[{"gid":1,"error":"Key missing"}]}""")
        }
        val results = batcher(transport).run(listOf(FetchTarget(1, "t1")))
        assertEquals("Key missing", (results[1L] as MetaResult.Failed).error)
    }

    @Test
    fun `persists each batch through callback`() {
        val gids = (1L..26L).toList()
        val transport = RecordingTransport { body ->
            HttpResponse(200, metaBody(gids.filter { body.contains("[$it,") }))
        }
        val persisted = ArrayList<Int>()
        batcher(transport).run(
            targets = gids.map { FetchTarget(it, "t$it") },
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
        val results = batcher(transport).run(
            targets = gids.map { FetchTarget(it, "t$it") },
            onBatch = { batches++ },
            shouldContinue = { batches < 1 },
        )
        assertEquals(1, batches)
        assertEquals(25, results.size)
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
