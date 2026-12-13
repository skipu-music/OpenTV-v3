package com.opentv.app.record

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** HttpFetcher and the recorder against a small local HTTP/1.1 server. */
class HttpFetcherTest {
    private lateinit var server: MiniHttpServer
    private lateinit var base: String
    private val body = ByteArray(5000) { (it % 251).toByte() }

    @Before
    fun start() {
        server = MiniHttpServer(body)
        server.start()
        base = server.baseUrl
    }

    @After
    fun stop() = server.stop()

    private fun fetcher() = HttpFetcher("TestAgent/1.0", connectTimeoutMs = 2000, readTimeoutMs = 3000)

    private fun readAll(url: String, offset: Long? = null, length: Long? = null): Pair<ByteArray, String> =
        fetcher().open(url, offset, length).use { f ->
            val o = ByteArrayOutputStream()
            f.stream.copyTo(o)
            o.toByteArray() to f.finalUrl
        }

    @Test
    fun followsRedirectsAndReportsTheFinalAddress() {
        val (data, finalUrl) = readAll("$base/hop1")
        assertArrayEquals(body, data)
        assertEquals("$base/final/video.bin", finalUrl)
        assertTrue(server.userAgents.all { it == "TestAgent/1.0" })
    }

    @Test
    fun redirectLoopsEndWithAnError() {
        try {
            readAll("$base/loop")
            fail("expected an exception")
        } catch (e: IOException) {
            assertTrue(e.message!!, e.message!!.contains("redirect"))
        }
    }

    @Test
    fun errorStatusesAreReported() {
        try {
            readAll("$base/gone")
            fail("expected an exception")
        } catch (e: HttpStatusException) {
            assertEquals(404, e.code)
        }
    }

    @Test
    fun asksForAByteRange() {
        val (data, _) = readAll("$base/range", offset = 1000, length = 500)
        assertArrayEquals(body.copyOfRange(1000, 1500), data)
        assertEquals("bytes=1000-1499", server.rangeHeaders.last())
    }

    @Test
    fun copesWithAServerThatIgnoresRanges() {
        val (data, _) = readAll("$base/norange", offset = 1000, length = 500)
        assertArrayEquals(body.copyOfRange(1000, 1500), data)
    }

    @Test
    fun abortEndsAStalledDownloadWithAnIoException() {
        val f = fetcher()
        val finished = CountDownLatch(1)
        var error: Throwable? = null
        val t = thread {
            try {
                f.open("$base/slow").use { s ->
                    val buf = ByteArray(100)
                    while (s.stream.read(buf) >= 0) { }
                }
            } catch (e: Throwable) {
                error = e
            } finally {
                finished.countDown()
            }
        }
        Thread.sleep(400)
        f.abort()
        assertTrue("download ended", finished.await(6, TimeUnit.SECONDS))
        assertTrue("an IOException, not a crash: $error", error is IOException)
        t.join()
    }

    @Test
    fun abortBeforeOpenFailsTheNextAttemptOnlyOnce() {
        val f = fetcher()
        f.abort()
        val (data, _) = f.open("$base/final/video.bin").use { it.stream.readBytes() to it.finalUrl }
        assertArrayEquals(body, data)
    }

    @Test
    fun recordsAFinishedHlsStreamFromARealServer() {
        val out = ByteArrayOutputStream()
        var ext: String? = null
        val result = StreamRecorder(fetcher()).record(
            "$base/vod/master.m3u8", RecordOptions(), { e -> ext = e; out }, { _, _ -> },
        )
        assertEquals(StopReason.ENDED, result.reason)
        assertEquals("ts", ext)
        assertEquals(188 * 3 * 2, out.size())
        assertEquals(1, out.toByteArray()[1].toInt())
        assertEquals(2, out.toByteArray()[188 * 3 + 1].toInt())
        assertEquals(8000L, result.durationMs)
    }

    @Test
    fun copiesADirectStreamFromARealServer() {
        val out = ByteArrayOutputStream()
        val result = StreamRecorder(fetcher()).record("$base/hop1", RecordOptions(), { out }, { _, _ -> })
        assertEquals(StopReason.ENDED, result.reason)
        assertEquals(body.size.toLong(), result.bytes)
        assertEquals("ts", result.extension)
    }

    private class MiniHttpServer(private val body: ByteArray) {
        private val socket = ServerSocket(0)
        private var running = false
        private val workers = ArrayList<Thread>()
        val baseUrl = "http://127.0.0.1:${socket.localPort}"
        val rangeHeaders = ArrayList<String?>()
        val userAgents = ArrayList<String?>()

        fun start() {
            running = true
            thread(isDaemon = true, name = "mini-http-accept") {
                while (running) {
                    try {
                        val client = socket.accept()
                        val worker = thread(isDaemon = true, name = "mini-http-client") { serve(client) }
                        synchronized(workers) { workers += worker }
                    } catch (_: IOException) {
                        if (running) throw IllegalStateException("HTTP test server stopped unexpectedly")
                    }
                }
            }
        }

        fun stop() {
            running = false
            socket.close()
            synchronized(workers) { workers.forEach { it.join(1000) } }
        }

        private fun serve(client: Socket) {
            client.use { c ->
                val input = c.getInputStream().bufferedReader()
                val requestLine = input.readLine() ?: return
                val headers = HashMap<String, String>()
                while (true) {
                    val line = input.readLine() ?: return
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) headers[line.substring(0, colon).lowercase()] = line.substring(colon + 1).trim()
                }
                val path = URI(requestLine.substringAfter(' ').substringBeforeLast(' ')).path
                synchronized(userAgents) { userAgents += headers["user-agent"] }
                val range = headers["range"]
                when (path) {
                    "/hop1" -> respond(c, 302, headers = mapOf("Location" to "/hop2"))
                    "/hop2" -> respond(c, 301, headers = mapOf("Location" to "$baseUrl/final/video.bin"))
                    "/final/video.bin" -> respond(c, 200, body = body, contentType = "video/mp2t")
                    "/loop" -> respond(c, 302, headers = mapOf("Location" to "/loop"))
                    "/gone" -> respond(c, 404, body = "no".toByteArray())
                    "/range" -> {
                        synchronized(rangeHeaders) { rangeHeaders += range }
                        val match = Regex("bytes=(\\d+)-(\\d*)").find(range.orEmpty())
                        if (match == null) respond(c, 200, body = body)
                        else {
                            val from = match.groupValues[1].toInt()
                            val to = match.groupValues[2].ifEmpty { "${body.size - 1}" }.toInt()
                            respond(c, 206, body = body.copyOfRange(from, to + 1), headers = mapOf("Content-Range" to "bytes $from-$to/${body.size}"))
                        }
                    }
                    "/norange" -> respond(c, 200, body = body)
                    "/slow" -> {
                        respond(c, 200, body = byteArrayOf(1), closeAfterBody = false)
                        Thread.sleep(8000)
                    }
                    "/vod/master.m3u8" -> respond(c, 200, "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000,RESOLUTION=640x360\nlow/p.m3u8\n".toByteArray(), "application/vnd.apple.mpegurl")
                    "/vod/low/p.m3u8" -> respond(c, 200, "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\ns0.ts\n#EXTINF:4,\ns1.ts\n#EXT-X-ENDLIST\n".toByteArray(), "application/vnd.apple.mpegurl")
                    "/vod/low/s0.ts" -> respond(c, 200, ByteArray(188 * 3) { if (it % 188 == 0) 0x47 else 1 })
                    "/vod/low/s1.ts" -> respond(c, 200, ByteArray(188 * 3) { if (it % 188 == 0) 0x47 else 2 })
                    else -> respond(c, 404)
                }
            }
        }

        private fun respond(
            client: Socket,
            code: Int,
            body: ByteArray = ByteArray(0),
            contentType: String = "application/octet-stream",
            headers: Map<String, String> = emptyMap(),
            closeAfterBody: Boolean = true,
        ) {
            val out = client.getOutputStream()
            val reason = when (code) { 200 -> "OK"; 206 -> "Partial Content"; 301 -> "Moved Permanently"; 302 -> "Found"; 404 -> "Not Found"; else -> "Error" }
            val extra = headers.entries.joinToString("") { "${it.key}: ${it.value}\r\n" }
            val length = if (closeAfterBody) "Content-Length: ${body.size}\r\n" else ""
            out.write("HTTP/1.1 $code $reason\r\n${extra}Content-Type: $contentType\r\n$length\r\n".toByteArray())
            out.write(body)
            out.flush()
        }
    }
}
