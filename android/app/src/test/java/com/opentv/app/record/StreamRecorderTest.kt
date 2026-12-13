package com.opentv.app.record

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Time that only moves when the recorder sleeps, so "minutes" of live TV run in milliseconds. */
class FakeClock : Clock {
    var t = 0L
    override fun now() = t
    override fun sleep(ms: Long) {
        t += ms
    }
}

class FakeFetcher : Fetcher {
    /** url -> body. May throw (IOException / HttpStatusException) to simulate failures. */
    val files = HashMap<String, () -> ByteArray>()
    val contentTypes = HashMap<String, String>()
    val requests = ArrayList<String>()

    fun text(url: String, body: String) {
        files[url] = { body.toByteArray() }
    }

    override fun open(url: String, offset: Long?, length: Long?): FetchStream {
        requests += url
        val body = (files[url] ?: throw HttpStatusException(404, url))()
        val slice = if (offset == null) body else body.copyOfRange(offset.toInt(), (offset + (length ?: (body.size - offset))).toInt())
        return FetchStream(ByteArrayInputStream(slice), url, contentTypes[url])
    }

    override fun abort() = Unit
}

class StreamRecorderTest {
    private val clock = FakeClock()
    private val fetcher = FakeFetcher()
    private val out = ByteArrayOutputStream()
    private var openedAs: String? = null
    private var opens = 0
    private val sink = RecordingSink { ext ->
        openedAs = ext
        opens++
        out
    }
    private val progress = ArrayList<Pair<Long, Long>>()
    private val listener = RecordListener { b, d -> progress += b to d }

    private fun recorder(
        cancelAt: Long = Long.MAX_VALUE,
        free: () -> Long = { Long.MAX_VALUE },
        cancelWhen: () -> Boolean = { false },
    ) = StreamRecorder(fetcher, clock, free) { clock.t >= cancelAt || cancelWhen() }

    /** 5 transport-stream packets; the second byte tells which segment it is. */
    private fun ts(marker: Int) = ByteArray(188 * 5) { if (it % 188 == 0) 0x47.toByte() else 0 }.also { it[1] = marker.toByte() }

    private fun markersIn(data: ByteArray): List<Int> = (0 until data.size / (188 * 5)).map { data[it * 188 * 5 + 1].toInt() and 0xFF }

    private fun playlist(first: Int, count: Int, dur: Int = 4, ext: String = "ts", extra: String = "", ended: Boolean = false): String {
        val sb = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:$dur\n#EXT-X-MEDIA-SEQUENCE:$first\n$extra")
        for (i in first until first + count) sb.append("#EXTINF:$dur.0,\nseg$i.$ext\n")
        if (ended) sb.append("#EXT-X-ENDLIST\n")
        return sb.toString()
    }

    private val live = "http://x/live.m3u8"

    /** A live stream: a new 4 s segment every 4 s of fake time, a window of the last 5. */
    private fun publishLive(untilSegment: Int = Int.MAX_VALUE) {
        fetcher.files[live] = {
            val n = minOf((clock.t / 4000).toInt(), untilSegment)
            val first = maxOf(0, n - 5)
            playlist(first, n - first).toByteArray()
        }
        for (i in 0..400) fetcher.files["http://x/seg$i.ts"] = { ts(i) }
    }

    // ---- live HLS ---------------------------------------------------------------------------------------
    @Test
    fun followsALiveStreamWithoutGapsOrDuplicates() {
        publishLive()
        clock.t = 40_000 // segments 0..9 exist
        val result = recorder(cancelAt = 100_000).record(live, RecordOptions(), sink, listener)
        assertEquals(StopReason.USER, result.reason)
        assertEquals("ts", result.extension)
        val markers = markersIn(out.toByteArray())
        assertEquals("starts three segments back, like a player does", 7, markers.first())
        assertTrue("got ${markers.size} segments", markers.size >= 15)
        assertEquals((markers.first()..markers.last()).toList(), markers)
        assertEquals(out.size().toLong(), result.bytes)
        assertEquals(markers.size * 4000L, result.durationMs)
        assertEquals("progress was reported", result.bytes, progress.last().first)
        assertEquals(1, opens)
    }

    @Test
    fun startsAtThePictureTheViewerSeesWhenTheyAreBehindLive() {
        publishLive()
        clock.t = 40_000 // playlist holds segments 5..9
        recorder(cancelAt = 46_000).record(live, RecordOptions(behindLiveMs = 20_000), sink, listener)
        assertEquals("20 s behind live reaches the start of the playlist", 5, markersIn(out.toByteArray()).first())

        out.reset()
        clock.t = 40_000
        recorder(cancelAt = 46_000).record(live, RecordOptions(behindLiveMs = 4_000), sink, listener)
        assertEquals("4 s behind live: 3 segments hold-back + 1", 6, markersIn(out.toByteArray()).first())

        out.reset()
        clock.t = 40_000
        recorder(cancelAt = 46_000).record(live, RecordOptions(behindLiveMs = 0), sink, listener)
        assertEquals("at live: three segments back, like a player", 7, markersIn(out.toByteArray()).first())
    }

    @Test
    fun aFinishedStreamIsRecordedCompletelyAndEnds() {
        fetcher.text("http://x/vod.m3u8", playlist(0, 4, ended = true))
        for (i in 0..3) fetcher.files["http://x/seg$i.ts"] = { ts(i) }
        val result = recorder().record("http://x/vod.m3u8", RecordOptions(), sink, listener)
        assertEquals(StopReason.ENDED, result.reason)
        assertEquals(listOf(0, 1, 2, 3), markersIn(out.toByteArray()))
        assertEquals(16_000L, result.durationMs)
    }

    @Test
    fun catchesUpAfterAGapInTheNumbering() {
        // The phone was away so long that segments 11 and 12 dropped out of the playlist.
        var step = 0
        fetcher.files[live] = {
            val s = step++
            when {
                s == 0 -> playlist(8, 3).toByteArray() // 8, 9, 10
                s <= 2 -> playlist(8, 3).toByteArray()
                s == 3 -> playlist(13, 3).toByteArray() // 13, 14, 15
                else -> playlist(13, 3, ended = true).toByteArray()
            }
        }
        for (i in 0..20) fetcher.files["http://x/seg$i.ts"] = { ts(i) }
        val result = recorder().record(live, RecordOptions(), sink, listener)
        assertEquals(StopReason.ENDED, result.reason)
        assertEquals(listOf(8, 9, 10, 13, 14, 15), markersIn(out.toByteArray()))
    }

    @Test
    fun followsAServerThatStartsNumberingAgain() {
        var step = 0
        fetcher.files[live] = {
            when (step++) {
                0, 1 -> playlist(500, 3).toByteArray()
                else -> playlist(2, 3, ended = true).toByteArray()
            }
        }
        for (i in intArrayOf(500, 501, 502, 2, 3, 4)) fetcher.files["http://x/seg$i.ts"] = { ts(i % 200) }
        val result = recorder().record(live, RecordOptions(), sink, listener)
        assertEquals(StopReason.ENDED, result.reason)
        assertEquals(listOf(500 % 200, 501 % 200, 502 % 200, 2, 3, 4), markersIn(out.toByteArray()))
    }

    // ---- ending a recording ---------------------------------------------------------------------------------
    @Test
    fun stopsWhenTheViewerStops() {
        publishLive()
        clock.t = 40_000
        val result = recorder(cancelWhen = { out.size() >= 188 * 5 * 3 }).record(live, RecordOptions(), sink, listener)
        assertEquals(StopReason.USER, result.reason)
        assertEquals(3, markersIn(out.toByteArray()).size)
        assertEquals("what was saved is kept", result.bytes, out.size().toLong())
    }

    @Test
    fun givesUpWhenTheChannelStopsSendingVideo() {
        publishLive(untilSegment = 12) // nothing new after segment 11
        clock.t = 40_000
        val result = recorder().record(live, RecordOptions(stallLimitMs = 60_000), sink, listener)
        assertEquals(StopReason.NO_DATA, result.reason)
        assertEquals("what was recorded is kept", listOf(7, 8, 9, 10, 11), markersIn(out.toByteArray()))
        assertTrue("waited about the limit, not forever: ${clock.t}", clock.t in 100_000..125_000)
    }

    @Test
    fun noFileIsCreatedWhenNothingEverArrives() {
        fetcher.text(live, playlist(0, 3))
        // every segment fails
        for (i in 0..2) fetcher.files["http://x/seg$i.ts"] = { throw IOException("reset") }
        val result = recorder().record(live, RecordOptions(startTimeoutMs = 20_000), sink, listener)
        assertEquals(StopReason.NO_DATA, result.reason)
        assertNull(result.extension)
        assertEquals(0, opens)
        assertEquals(0L, result.bytes)
    }

    @Test
    fun stopsWhenStorageIsNearlyFull() {
        publishLive()
        clock.t = 40_000
        var free = 10_000_000L
        // every recorded byte "costs" 1000 bytes of storage in this fake
        val result = StreamRecorder(fetcher, clock, { free }) { false }.record(
            live, RecordOptions(minFreeBytes = 5_000_000L), sink, { b, _ -> free = 10_000_000L - b * 1000 },
        )
        assertEquals(StopReason.STORAGE_FULL, result.reason)
        assertEquals("kept what fitted", 6, markersIn(out.toByteArray()).size)
        assertEquals(out.size().toLong(), result.bytes)
        assertEquals("ts", result.extension)
    }

    @Test
    fun stopsAtTheTimeLimit() {
        publishLive()
        clock.t = 40_000
        val result = recorder().record(live, RecordOptions(maxDurationMs = 20_000), sink, listener)
        assertEquals(StopReason.TIME_LIMIT, result.reason)
        assertEquals(20_000L, result.durationMs)
    }

    @Test
    fun aFileThatCannotBeCreatedEndsTheRecording() {
        publishLive()
        clock.t = 40_000
        val result = recorder().record(live, RecordOptions(), { throw IOException("read-only") }, listener)
        assertEquals(StopReason.STORAGE_FULL, result.reason)
        assertNull(result.extension)
    }

    @Test
    fun aWriteErrorEndsTheRecordingAndKeepsWhatWasWritten() {
        publishLive()
        clock.t = 40_000
        var writes = 0
        val flaky = object : OutputStream() {
            override fun write(b: Int) = throw IOException("disk")
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (++writes > 2) throw IOException("disk full")
                out.write(b, off, len)
            }
        }
        val result = recorder().record(live, RecordOptions(), { flaky }, listener)
        assertEquals(StopReason.STORAGE_FULL, result.reason)
        assertEquals(2, markersIn(out.toByteArray()).size)
        assertEquals(out.size().toLong(), result.bytes)
    }

    // ---- bad segments ----------------------------------------------------------------------------------------
    @Test
    fun aMissingSegmentIsSkipped() {
        fetcher.text("http://x/vod.m3u8", playlist(0, 4, ended = true))
        for (i in 0..3) fetcher.files["http://x/seg$i.ts"] = { ts(i) }
        fetcher.files["http://x/seg1.ts"] = { throw HttpStatusException(404, "seg1") }
        val result = recorder().record("http://x/vod.m3u8", RecordOptions(), sink, listener)
        assertEquals(StopReason.ENDED, result.reason)
        assertEquals(listOf(0, 2, 3), markersIn(out.toByteArray()))
        assertEquals(12_000L, result.durationMs)
        assertEquals("404 is not retried", 1, fetcher.requests.count { it.endsWith("seg1.ts") })
    }

    @Test
    fun aShortNetworkFailureIsRetried() {
        fetcher.text("http://x/vod.m3u8", playlist(0, 3, ended = true))
        for (i in 0..2) fetcher.files["http://x/seg$i.ts"] = { ts(i) }
        var failures = 0
        fetcher.files["http://x/seg1.ts"] = { if (failures++ < 2) throw IOException("reset") else ts(1) }
        val result = recorder().record("http://x/vod.m3u8", RecordOptions(), sink, listener)
        assertEquals(listOf(0, 1, 2), markersIn(out.toByteArray()))
        assertEquals(StopReason.ENDED, result.reason)
    }

    @Test
    fun aServerErrorIsRetriedButNotForever() {
        fetcher.text("http://x/vod.m3u8", playlist(0, 2, ended = true))
        fetcher.files["http://x/seg0.ts"] = { throw HttpStatusException(503, "seg0") }
        fetcher.files["http://x/seg1.ts"] = { ts(1) }
        val result = recorder().record("http://x/vod.m3u8", RecordOptions(), sink, listener)
        assertEquals(listOf(1), markersIn(out.toByteArray()))
        assertEquals(3, fetcher.requests.count { it.endsWith("seg0.ts") })
        assertEquals(StopReason.ENDED, result.reason)
    }

    @Test
    fun theFirstPlaylistReloadSurvivesANetworkBlip() {
        var calls = 0
        fetcher.files[live] = {
            when (calls++) {
                0 -> playlist(0, 2).toByteArray()
                1, 2 -> throw IOException("offline")
                else -> playlist(0, 4, ended = true).toByteArray()
            }
        }
        for (i in 0..3) fetcher.files["http://x/seg$i.ts"] = { ts(i) }
        val result = recorder().record(live, RecordOptions(), sink, listener)
        assertEquals(StopReason.ENDED, result.reason)
        assertEquals("no gap and no duplicate around the outage", listOf(0, 1, 2, 3), markersIn(out.toByteArray()))
        assertEquals("first load + two failures + the load that worked", 4, calls)
    }

    // ---- quality ---------------------------------------------------------------------------------------------
    private fun publishMaster() {
        fetcher.text(
            "http://x/master.m3u8",
            """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            360/p.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1280x720
            720/p.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080
            1080/p.m3u8
            """.trimIndent()
        )
        for (h in listOf(360, 720, 1080)) {
            fetcher.text("http://x/$h/p.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\ns.ts\n#EXT-X-ENDLIST\n")
            fetcher.files["http://x/$h/s.ts"] = { ts(h / 10) }
        }
    }

    @Test
    fun recordsTheQualityBeingWatched() {
        publishMaster()
        recorder().record("http://x/master.m3u8", RecordOptions(playingHeight = 720), sink, listener)
        assertEquals(listOf(72), markersIn(out.toByteArray()))
        assertTrue(fetcher.requests.none { it.contains("1080") || it.contains("360") })
    }

    @Test
    fun bestAndDataSaverQuality() {
        publishMaster()
        recorder().record("http://x/master.m3u8", RecordOptions(quality = RecordQuality.BEST, playingHeight = 360), sink, listener)
        assertEquals(listOf(108), markersIn(out.toByteArray()))
        out.reset()
        recorder().record("http://x/master.m3u8", RecordOptions(quality = RecordQuality.DATA_SAVER, playingHeight = 1080), sink, listener)
        assertEquals(listOf(36), markersIn(out.toByteArray()))
    }

    @Test
    fun relativeAddressesFollowRedirects() {
        // master.m3u8 redirects to a CDN host; everything inside is relative to that host.
        val redirecting = object : Fetcher {
            override fun open(url: String, offset: Long?, length: Long?): FetchStream {
                val real = if (url == "http://short/m.m3u8") "http://cdn.example/a/m.m3u8" else url
                val body = when (real) {
                    "http://cdn.example/a/m.m3u8" -> "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,RESOLUTION=640x360\nv/p.m3u8\n".toByteArray()
                    "http://cdn.example/a/v/p.m3u8" -> "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nseg.ts\n#EXT-X-ENDLIST\n".toByteArray()
                    "http://cdn.example/a/v/seg.ts" -> ts(9)
                    else -> throw HttpStatusException(404, url)
                }
                return FetchStream(ByteArrayInputStream(body), real, null)
            }

            override fun abort() = Unit
        }
        val result = StreamRecorder(redirecting, clock).record("http://short/m.m3u8", RecordOptions(), sink, listener)
        assertEquals(StopReason.ENDED, result.reason)
        assertEquals(listOf(9), markersIn(out.toByteArray()))
    }

    // ---- encryption ----------------------------------------------------------------------------------------
    private fun encrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return c.doFinal(data)
    }

    private val aesKey = ByteArray(16) { (it * 7 + 3).toByte() }

    @Test
    fun decryptsAes128WithAnExplicitIv() {
        val iv = ByteArray(16) { (it + 1).toByte() }
        fetcher.text("http://x/e.m3u8", playlist(0, 2, extra = "#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\",IV=0x0102030405060708090a0b0c0d0e0f10\n", ended = true))
        for (i in 0..1) fetcher.files["http://x/seg$i.ts"] = { encrypt(ts(i), aesKey, iv) }
        fetcher.files["http://x/k.bin"] = { aesKey }
        val result = recorder().record("http://x/e.m3u8", RecordOptions(), sink, listener)
        assertEquals(StopReason.ENDED, result.reason)
        assertEquals(listOf(0, 1), markersIn(out.toByteArray()))
        assertArrayEquals(ts(0) + ts(1), out.toByteArray())
        assertEquals("the key is fetched once", 1, fetcher.requests.count { it.endsWith("k.bin") })
    }

    @Test
    fun decryptsAes128WithTheSequenceNumberAsIv() {
        fetcher.text("http://x/e.m3u8", playlist(260, 2, extra = "#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\"\n", ended = true))
        fun ivFor(seq: Long) = ByteArray(16).also { it[14] = (seq shr 8).toByte(); it[15] = seq.toByte() }
        for (i in 260..261) fetcher.files["http://x/seg$i.ts"] = { encrypt(ts(i % 200), aesKey, ivFor(i.toLong())) }
        fetcher.files["http://x/k.bin"] = { aesKey }
        recorder().record("http://x/e.m3u8", RecordOptions(), sink, listener)
        assertArrayEquals(ts(60) + ts(61), out.toByteArray())
    }

    @Test
    fun aWrongKeySkipsTheSegmentsInsteadOfWritingGarbage() {
        val iv = ByteArray(16)
        fetcher.text("http://x/e.m3u8", playlist(0, 2, extra = "#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\",IV=0x0\n", ended = true))
        for (i in 0..1) fetcher.files["http://x/seg$i.ts"] = { encrypt(ts(i), aesKey, iv) }
        fetcher.files["http://x/k.bin"] = { ByteArray(10) } // not a valid key
        val result = recorder().record("http://x/e.m3u8", RecordOptions(), sink, listener)
        assertEquals(0L, result.bytes)
        assertNull(result.extension)
    }

    // ---- fragmented MP4 -----------------------------------------------------------------------------------------
    @Test
    fun fragmentedMp4GetsItsInitialisationSectionOnce() {
        val init = byteArrayOf(0, 0, 0, 0x18) + "ftypiso5".toByteArray() + ByteArray(8)
        fun frag(i: Int) = byteArrayOf(0, 0, 0, 0x10) + "moof".toByteArray() + byteArrayOf(i.toByte(), 0, 0, 0)
        fetcher.text("http://x/f.m3u8", playlist(0, 3, ext = "m4s", extra = "#EXT-X-MAP:URI=\"init.mp4\"\n", ended = true))
        fetcher.files["http://x/init.mp4"] = { init }
        for (i in 0..2) fetcher.files["http://x/seg$i.m4s"] = { frag(i) }
        val result = recorder().record("http://x/f.m3u8", RecordOptions(), sink, listener)
        assertEquals("mp4", result.extension)
        assertEquals("mp4", openedAs)
        assertArrayEquals(init + frag(0) + frag(1) + frag(2), out.toByteArray())
        assertEquals(1, fetcher.requests.count { it.endsWith("init.mp4") })
    }

    @Test
    fun byteRangeSegmentsAreRequestedAsRanges() {
        val file = ByteArray(3000) { if (it % 188 == 0) 0x47.toByte() else (it % 251).toByte() }
        fetcher.text(
            "http://x/r.m3u8",
            "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-BYTERANGE:1000@0\n#EXTINF:4,\nbig.ts\n#EXT-X-BYTERANGE:500\n#EXTINF:4,\nbig.ts\n#EXT-X-ENDLIST\n",
        )
        fetcher.files["http://x/big.ts"] = { file }
        recorder().record("http://x/r.m3u8", RecordOptions(), sink, listener)
        assertArrayEquals(file.copyOfRange(0, 1500), out.toByteArray())
    }

    // ---- things that cannot be recorded -------------------------------------------------------------------------------
    @Test
    fun protectedStreamsAreRefusedWithoutCreatingAFile() {
        fetcher.text(live, playlist(0, 3, extra = "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://k\"\n"))
        val result = recorder().record(live, RecordOptions(), sink, listener)
        assertEquals(StopReason.UNSUPPORTED, result.reason)
        assertNull(result.extension)
        assertEquals(0, opens)
        assertTrue(result.detail!!.contains("protected"))
    }

    @Test
    fun separateAudioStreamsAreRefused() {
        fetcher.text(
            "http://x/m.m3u8",
            "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"en\",URI=\"a.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1,RESOLUTION=640x360,AUDIO=\"a\"\nv.m3u8\n",
        )
        val result = recorder().record("http://x/m.m3u8", RecordOptions(), sink, listener)
        assertEquals(StopReason.UNSUPPORTED, result.reason)
        assertEquals(0, opens)
    }

    @Test
    fun dashAndWebPagesAreRefused() {
        fetcher.text("http://x/s.mpd", "<?xml version=\"1.0\"?><MPD></MPD>")
        assertEquals(StopReason.UNSUPPORTED, recorder().record("http://x/s.mpd", RecordOptions(), sink, listener).reason)
        fetcher.text("http://x/page", "<!DOCTYPE html><html>login</html>")
        assertEquals(StopReason.ERROR, recorder().record("http://x/page", RecordOptions(), sink, listener).reason)
        assertEquals(0, opens)
    }

    @Test
    fun aDeadAddressIsAnError() {
        val result = recorder().record("http://x/missing.m3u8", RecordOptions(), sink, listener)
        assertEquals(StopReason.ERROR, result.reason)
        assertNull(result.extension)
    }

    // ---- direct streams -------------------------------------------------------------------------------------------------
    @Test
    fun copiesADirectStream() {
        val data = ByteArray(188 * 2000) { if (it % 188 == 0) 0x47.toByte() else (it % 97).toByte() }
        fetcher.files["http://x/direct"] = { data }
        val result = recorder().record("http://x/direct", RecordOptions(), sink, listener)
        assertEquals(StopReason.ENDED, result.reason)
        assertEquals("ts", result.extension)
        assertArrayEquals(data, out.toByteArray())
        assertEquals(data.size.toLong(), result.bytes)
    }

    @Test
    fun aDirectStreamCarriesOnAfterADroppedConnection() {
        val data = ByteArray(188 * 1000) { if (it % 188 == 0) 0x47.toByte() else (it % 89).toByte() }
        var opensSoFar = 0
        val flaky = object : Fetcher {
            override fun open(url: String, offset: Long?, length: Long?): FetchStream {
                val n = opensSoFar++
                val stream: InputStream = if (n == 0) object : InputStream() {
                    var pos = 0
                    override fun read(): Int = throw IOException("unused")
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (pos >= 120_000) throw IOException("connection reset")
                        val k = minOf(len, 120_000 - pos)
                        System.arraycopy(data, pos, b, off, k)
                        pos += k
                        return k
                    }
                } else ByteArrayInputStream(data, 120_000, data.size - 120_000)
                return FetchStream(stream, url, "video/mp2t")
            }

            override fun abort() = Unit
        }
        val result = StreamRecorder(flaky, clock).record("http://x/direct", RecordOptions(), sink, listener)
        assertEquals(StopReason.ENDED, result.reason)
        assertArrayEquals(data, out.toByteArray())
        assertEquals(2, opensSoFar)
    }

    @Test
    fun aDirectMp4StreamIsNotRestartedAfterAnError() {
        // Joining two MP4 downloads would not give a playable file, so the recording just ends.
        val head = byteArrayOf(0, 0, 0, 0x18) + "ftypiso5".toByteArray() + ByteArray(8)
        var opensSoFar = 0
        val f = object : Fetcher {
            override fun open(url: String, offset: Long?, length: Long?): FetchStream {
                opensSoFar++
                val s = object : InputStream() {
                    var sent = false
                    override fun read(): Int = throw IOException("x")
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (sent) throw IOException("reset")
                        sent = true
                        System.arraycopy(head, 0, b, off, head.size)
                        return head.size
                    }
                }
                return FetchStream(s, url, "video/mp4")
            }

            override fun abort() = Unit
        }
        val result = StreamRecorder(f, clock).record("http://x/v.mp4", RecordOptions(), sink, listener)
        assertEquals(StopReason.NO_DATA, result.reason)
        assertEquals("mp4", result.extension)
        assertEquals(1, opensSoFar)
        assertEquals(head.size.toLong(), result.bytes)
    }

    @Test
    fun cancellingBeforeStartDoesNothing() {
        publishLive()
        clock.t = 40_000
        val result = recorder(cancelWhen = { true }).record(live, RecordOptions(), sink, listener)
        assertEquals(StopReason.USER, result.reason)
        assertEquals(0, opens)
        assertTrue(fetcher.requests.isEmpty())
        assertTrue(progress.isEmpty())
    }
}
