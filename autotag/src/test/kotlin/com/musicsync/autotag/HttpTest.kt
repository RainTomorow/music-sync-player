package com.musicsync.autotag

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HttpTest {
    /** A local server answering each request with the next status (the last one repeats). */
    private fun serve(vararg statuses: Int, block: (url: String, hits: () -> Int) -> Unit) {
        var hits = 0
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val status = statuses[minOf(hits++, statuses.size - 1)]
            val body = "ok".toByteArray()
            ex.sendResponseHeaders(status, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}/ws", { hits })
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun busyServerIsTriedAgainLikeThePiTagger() {
        val slept = ArrayList<Long>()
        val http = UrlConnectionHttp(sleep = { slept.add(it) })
        serve(503, 503, 200) { url, hits ->
            assertEquals("ok", http.get(url)?.text)
            assertEquals(3, hits())
        }
        assertEquals(listOf(2000L, 2000L), slept)

        slept.clear()
        serve(503) { url, hits ->
            assertNull(http.get(url))
            assertEquals(3, hits())
        }
        serve(404) { url, hits ->
            assertNull(http.get(url))
            assertEquals(1, hits())
        }
        assertEquals(listOf(2000L, 2000L), slept)
    }
}
