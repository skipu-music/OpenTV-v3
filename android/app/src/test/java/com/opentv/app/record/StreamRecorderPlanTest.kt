package com.opentv.app.record

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** The viewer's timer (stop time, breaks) and the Pause button, as the recorder carries them out. */
class StreamRecorderPlanTest {
    private val clock = FakeClock()
    private val fetcher = FakeFetcher()
    private val out = ByteArrayOutputStream()
    private var opens = 0
    private val sink = RecordingSink {
        opens++
        out
    }
    private val listener = RecordListener { _, _ -> }
    private val timelineCalls = ArrayList<Triple<Long, Boolean, Boolean>>()

    private fun recorder(isPaused: () -> Boolean = { false }) =
        StreamRecorder(fetcher, clock, { Long.MAX_VALUE }, isPaused, { t, skipping, can -> timelineCalls += Triple(t, skipping, can) }, { false })

    private fun ts(marker: Int) = ByteArray(188 * 5) { if (it % 188 == 0) 0x47.toByte() else 0 }.also { it[1] = marker.toByte() }

    private fun markersIn(data: ByteArray): List<Int> = (0 until data.size / (188 * 5)).map { data[it * 188 * 5 + 1].toInt() and 0xFF }

    private fun playlist(first: Int, count: Int, dur: Int = 4, ended: Boolean = false): String {
        val sb = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:$dur\n#EXT-X-MEDIA-SEQUENCE:$first\n")
        for (i in first until first + count) sb.append("#EXTINF:$dur.0,\nseg$i.ts\n")
        if (ended) sb.append("#EXT-X-ENDLIST\n")
        return sb.toString()
    }

    private val live = "http://x/live.m3u8"

    /** A live stream: a new 4 s segment every 4 s of fake time, a window of the last 5. */
    private fun publishLive() {
        fetcher.files[live] = {
            val n = (clock.t / 4000).toInt()
            val first = maxOf(0, n - 5)
            playlist(first, n - first).toByteArray()
        }
        for (i in 0..400) fetcher.files["http://x/seg$i.ts"] = { ts(i) }
    }

    // ---- stop time ---------------------------------------------------------------------------------------------
    @Test
    fun aLiveRecordingStopsAtTheStopTime() {
        publishLive()
        clock.t = 40_000 // segments 0..9 exist; the recording starts at 7
        val result = recorder().record(live, RecordOptions(plan = RecordPlan(stopAfterMs = 20_000)), sink, listener)
        assertEquals(StopReason.TIMER, result.reason)
        assertEquals(listOf(7, 8, 9, 10, 11), markersIn(out.toByteArray()))
        assertEquals(20_000L, result.durationMs)
        assertEquals(out.size().toLong(), result.bytes)
        assertEquals("ts", result.extension)
    }

    @Test
    fun aFinishedProgrammeStopsAtTheStopTimeToo() {
        fetcher.text("http://x/vod.m3u8", playlist(0, 10, ended = true))
        for (i in 0..9) fetcher.files["http://x/seg$i.ts"] = { ts(i) }
        val result = recorder().record("http://x/vod.m3u8", RecordOptions(plan = RecordPlan(stopAfterMs = 16_000)), sink, listener)
        assertEquals(StopReason.TIMER, result.reason)
        assertEquals(listOf(0, 1, 2, 3), markersIn(out.toByteArray()))
    }

    // ---- breaks --------------------------------------------------------------------------------------------------
    @Test
    fun aBreakIsLeftOutAndNotEvenDownloaded() {
        publishLive()
        clock.t = 40_000
        // timeline: piece k covers 4k..4k+4 s; the break 8..16 s holds pieces 2 and 3 (markers 9 and 10)
        val plan = RecordPlan(stopAfterMs = 40_000, breaks = listOf(BreakWindow(8_000, 8_000)))
        val result = recorder().record(live, RecordOptions(plan = plan), sink, listener)
        assertEquals(StopReason.TIMER, result.reason)
        assertEquals(listOf(7, 8, 11, 12, 13, 14, 15, 16), markersIn(out.toByteArray()))
        assertEquals("the kept video, not the time that passed", 32_000L, result.durationMs)
        assertFalse(fetcher.requests.contains("http://x/seg9.ts"))
        assertFalse(fetcher.requests.contains("http://x/seg10.ts"))
        assertTrue(fetcher.requests.contains("http://x/seg11.ts"))
        assertTrue("the screen is told about the break", timelineCalls.any { it.second })
        assertTrue(timelineCalls.any { !it.second })
        assertTrue(timelineCalls.all { it.third })
    }

    @Test
    fun severalBreaksWork() {
        publishLive()
        clock.t = 40_000
        val plan = RecordPlan(stopAfterMs = 40_000, breaks = listOf(BreakWindow(4_000, 4_000), BreakWindow(20_000, 4_000)))
        recorder().record(live, RecordOptions(plan = plan), sink, listener)
        // pieces 1 and 5 are left out: markers 8 and 12
        assertEquals(listOf(7, 9, 10, 11, 13, 14, 15, 16), markersIn(out.toByteArray()))
    }

    @Test
    fun aLongBreakAtTheStartDoesNotLookLikeADeadChannel() {
        publishLive()
        clock.t = 40_000
        // nothing is kept for two minutes (longer than the "channel did not start" limit), then the recording begins
        val plan = RecordPlan(stopAfterMs = 140_000, breaks = listOf(BreakWindow(0, 120_000)))
        val result = recorder().record(live, RecordOptions(plan = plan), sink, listener)
        assertEquals(StopReason.TIMER, result.reason)
        assertEquals(5, markersIn(out.toByteArray()).size)
        assertEquals(20_000L, result.durationMs)
    }

    @Test
    fun aPlanThatKeepsNothingCreatesNoFile() {
        publishLive()
        clock.t = 40_000
        val plan = RecordPlan(stopAfterMs = 8_000, breaks = listOf(BreakWindow(0, 8_000)))
        val result = recorder().record(live, RecordOptions(plan = plan), sink, listener)
        assertEquals(StopReason.TIMER, result.reason)
        assertNull(result.extension)
        assertEquals(0, opens)
        assertEquals(0L, result.bytes)
    }

    @Test
    fun aBreakInAFinishedProgrammeSkipsThatPartOfTheProgramme() {
        fetcher.text("http://x/vod.m3u8", playlist(0, 6, ended = true))
        for (i in 0..5) fetcher.files["http://x/seg$i.ts"] = { ts(i) }
        val plan = RecordPlan(breaks = listOf(BreakWindow(8_000, 8_000))) // pieces 2 and 3
        val result = recorder().record("http://x/vod.m3u8", RecordOptions(plan = plan), sink, listener)
        assertEquals(StopReason.ENDED, result.reason)
        assertEquals(listOf(0, 1, 4, 5), markersIn(out.toByteArray()))
    }

    // ---- pause -------------------------------------------------------------------------------------------------------
    @Test
    fun pausingLeavesOutWhatPassesWhilePaused() {
        publishLive()
        clock.t = 40_000
        val result = recorder(isPaused = { clock.t in 50_000L until 62_000L }).record(
            live, RecordOptions(plan = RecordPlan(stopAfterMs = 80_000)), sink, listener,
        )
        assertEquals(StopReason.TIMER, result.reason)
        val markers = markersIn(out.toByteArray())
        // piece k appears at 4 * (k + 1) s, so the ones that appear at 52, 56 and 60 s (markers 12, 13, 14) pass while paused
        assertTrue(markers.contains(11))
        assertFalse(markers.contains(12))
        assertFalse(markers.contains(13))
        assertFalse(markers.contains(14))
        assertTrue(markers.contains(15))
        assertEquals(markers.size * 4000L, result.durationMs)
    }

    @Test
    fun aFinishedProgrammeWaitsWhilePausedInsteadOfLosingParts() {
        fetcher.text("http://x/vod.m3u8", playlist(0, 4, ended = true))
        for (i in 0..3) fetcher.files["http://x/seg$i.ts"] = { ts(i) }
        // paused until 10 s of waiting have passed
        val result = recorder(isPaused = { clock.t < 10_000L }).record("http://x/vod.m3u8", RecordOptions(), sink, listener)
        assertEquals(StopReason.ENDED, result.reason)
        assertEquals(listOf(0, 1, 2, 3), markersIn(out.toByteArray()))
        assertTrue(clock.t >= 10_000L)
    }

    @Test
    fun aPausedRecordingIsNotEndedAsAStalledChannel() {
        publishLive()
        clock.t = 40_000
        // paused for the next two minutes: longer than the 90 s "stopped sending video" limit
        val result = recorder(isPaused = { clock.t < 160_000L }).record(
            live, RecordOptions(plan = RecordPlan(stopAfterMs = 190_000)), sink, listener,
        )
        assertEquals(StopReason.TIMER, result.reason)
        assertTrue(markersIn(out.toByteArray()).size >= 5)
    }

    // ---- a direct stream -------------------------------------------------------------------------------------------
    /** A stream that delivers one byte per millisecond of fake time, up to 1000 bytes per read. */
    private fun timedStream(data: ByteArray): InputStream = object : InputStream() {
        var pos = 0
        override fun read(): Int = throw IOException("unused")
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= data.size) return -1
            val k = minOf(len, 1000, data.size - pos)
            System.arraycopy(data, pos, b, off, k)
            pos += k
            clock.t += k
            return k
        }
    }

    private fun direct(data: ByteArray, type: String): Fetcher = object : Fetcher {
        override fun open(url: String, offset: Long?, length: Long?) = FetchStream(timedStream(data), url, type)

        override fun abort() = Unit
    }

    @Test
    fun aDirectTransportStreamResumesAtAWholePacketAfterABreak() {
        val data = ByteArray(4096 + 60_000) { if (it % 188 == 0) 0x47.toByte() else ((it % 89) + 1).toByte() }
        val plan = RecordPlan(breaks = listOf(BreakWindow(10_000, 10_000)))
        val result = StreamRecorder(direct(data, "video/mp2t"), clock, { Long.MAX_VALUE }, { false }, { _, _, _ -> }, { false })
            .record("http://x/direct", RecordOptions(plan = plan), sink, listener)
        assertEquals(StopReason.ENDED, result.reason)
        val saved = out.toByteArray()
        // the first 4096 + 9000 bytes, then (after the break) everything from the next whole packet on
        val firstPart = 4096 + 9_000
        val resumeAt = (4096 + 19_000 + 188 - ((4096 + 19_000) % 188)) % (1 shl 30)
        val expectedResume = if ((4096 + 19_000) % 188 == 0) 4096 + 19_000 else resumeAt
        assertEquals(firstPart + (data.size - expectedResume), saved.size)
        assertEquals("what comes after the break begins with a packet header", 0x47, saved[firstPart].toInt() and 0xFF)
        assertArrayEquals(data.copyOfRange(0, firstPart), saved.copyOfRange(0, firstPart))
        assertArrayEquals(data.copyOfRange(expectedResume, data.size), saved.copyOfRange(firstPart, saved.size))
        assertEquals("60 s of stream, 10 s left out", 50_000L, result.durationMs)
    }

    @Test
    fun aDirectStreamStopsAtTheStopTime() {
        val data = ByteArray(4096 + 60_000) { if (it % 188 == 0) 0x47.toByte() else 1 }
        val result = StreamRecorder(direct(data, "video/mp2t"), clock, { Long.MAX_VALUE }, { false }, { _, _, _ -> }, { false })
            .record("http://x/direct", RecordOptions(plan = RecordPlan(stopAfterMs = 30_000)), sink, listener)
        assertEquals(StopReason.TIMER, result.reason)
        assertEquals(30_000L, result.durationMs)
        assertEquals(4096 + 30_000, out.size())
    }

    @Test
    fun aStreamThatCannotHaveGapsIsRecordedWholeAndTheScreenIsTold() {
        val head = byteArrayOf(0, 0, 0, 0x18) + "ftypiso5".toByteArray() + ByteArray(8)
        val data = head + ByteArray(20_000) { 7 }
        val calls = ArrayList<Triple<Long, Boolean, Boolean>>()
        val plan = RecordPlan(breaks = listOf(BreakWindow(5_000, 5_000)))
        val result = StreamRecorder(direct(data, "video/mp4"), clock, { Long.MAX_VALUE }, { true }, { t, s, c -> calls += Triple(t, s, c) }, { false })
            .record("http://x/v.mp4", RecordOptions(plan = plan), sink, listener)
        assertEquals(StopReason.ENDED, result.reason)
        assertEquals("mp4", result.extension)
        assertArrayEquals(data, out.toByteArray())
        assertTrue(calls.isNotEmpty())
        assertTrue("it says breaks and pauses cannot be done", calls.all { !it.second && !it.third })
    }
}
