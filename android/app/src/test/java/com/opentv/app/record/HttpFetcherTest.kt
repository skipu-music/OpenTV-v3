package com.opentv.app.record

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** HttpFetcher and the recorder against a real (local) web server. */
class HttpFetcherTest {
    private lateinit var server: MockWebServer
    private lateinit var base: String
    private val body = ByteArray(5000) { (it % 251).toByte() }
    private val rangeHeaders = ArrayList<String?>()
    private val userAgents = ArrayList<String?>()

    private fun response(code: Int, data: ByteArray, type: String = "application/octet-stream") =
        MockResponse().setResponseCode(code).addHeader("Content-Type", type).setBody(Buffer().write(data))

    @Before
    fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                userAgents += request.getHeader("User-Agent")
                return when (request.requestUrl?.encodedPath) {
                "/hop1" -> MockResponse().setResponseCode(302).addHeader("Location", "/hop2").addHeader("Content-Type", "application/octet-stream")
                "/hop2" -> MockResponse().setResponseCode(301).addHeader("Location", "$base/final/video.bin").addHeader("Content-Type", "application/octet-stream")
                "/final/video.bin" -> response(200, body, "video/mp2t")
                "/loop" -> MockResponse().setResponseCode(302).addHeader("Location", "/loop").addHeader("Content-Type", "application/octet-stream")
                "/gone" -> response(404, "no".toByteArray())
                "/range" -> {
                    val h = request.getHeader("Range")
                    rangeHeaders += h
                    val m = Regex("bytes=(\\d+)-(\\d*)").find(h ?: "")
                    if (m == null) response(200, body) else {
                        val from = m.groupValues[1].toInt()
                        val to = m.groupValues[2].ifEmpty { "${body.size - 1}" }.toInt()
                        response(206, body.copyOfRange(from, to + 1)).addHeader("Content-Range", "bytes $from-$to/${body.size}")
                    }
                }
                "/norange" -> response(200, body) // ignores the Range header
                "/slow" -> {
                    val slowBody = Buffer().write(ByteArray(10_000) { 1 })
                    MockResponse().setResponseCode(200).setChunkedBody(slowBody, 1).throttleBody(1, 8, TimeUnit.SECONDS)
                }
                "/vod/master.m3u8" -> response(200, "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000,RESOLUTION=640x360\nlow/p.m3u8\n".toByteArray(), "application/vnd.apple.mpegurl")
                "/vod/low/p.m3u8" -> response(200, "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\ns0.ts\n#EXTINF:4,\ns1.ts\n#EXT-X-ENDLIST\n".toByteArray(), "application/vnd.apple.mpegurl")
                "/vod/low/s0.ts" -> response(200, ByteArray(188 * 3) { if (it % 188 == 0) 0x47.toByte() else 1 })
                "/vod/low/s1.ts" -> response(200, ByteArray(188 * 3) { if (it % 188 == 0) 0x47.toByte() else 2 })
                else -> response(404, ByteArray(0))
                }
            }
        }
        server.start()
        base = server.url("/").toString().removeSuffix("/")
    }

    @After
    fun stop() = server.shutdown()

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
        assertTrue(userAgents.all { it == "TestAgent/1.0" })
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
        assertEquals("bytes=1000-1499", rangeHeaders.last())
    }

    @Test
    fun copesWithAServerThatIgnoresRanges() {
        val (data, _) = readAll("$base/norange", offset = 1000, length = 500)
        assertArrayEquals(body.copyOfRange(1000, 1500), data)
    }

    @Test
    fun abortEndsAStalledDownloadWithAnIoException() {
        // Android's HttpURLConnection cancels a blocked read at once on abort(); the desktop JDK used for these
        // tests only gives up when the read timeout (3 s here) expires. Either way the result is an IOException.
        val f = fetcher()
        val finished = CountDownLatch(1)
        var error: Throwable? = null
        val t = thread {
            try {
                f.open("$base/slow").use { s ->
                    val buf = ByteArray(100)
                    while (s.stream.read(buf) >= 0) { /* the server never finishes */ }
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
        // open() starts a new attempt: the abort belongs to the download that was running, not to later ones.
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
        assertEquals("video/mp2t content has no extension of its own: sniffed from bytes", "ts", result.extension)
    }
}
