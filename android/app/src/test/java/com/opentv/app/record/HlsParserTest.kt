package com.opentv.app.record

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsParserTest {
    private val base = "https://cdn.example.com/live/chan/index.m3u8"

    private fun media(text: String) = HlsParser.parse(text, base) as HlsMedia
    private fun master(text: String) = HlsParser.parse(text, base) as HlsMaster

    @Test
    fun notAPlaylist() {
        assertNull(HlsParser.parse("<html>nope</html>", base))
        assertFalse(HlsParser.isPlaylist(""))
        assertTrue(HlsParser.isPlaylist("﻿\n  #EXTM3U\n"))
    }

    @Test
    fun masterPlaylistWithQuotedCommasAndRelativeUrls() {
        val m = master(
            """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS="avc1.4d401e,mp4a.40.2"
            low/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,AVERAGE-BANDWIDTH=2000000,RESOLUTION=1280x720,CODECS="avc1.64001f,mp4a.40.2"
            /abs/hd.m3u8?token=a,b
            #EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS="mp4a.40.2"
            https://other.example.net/audio.m3u8
            """.trimIndent()
        )
        assertEquals(3, m.variants.size)
        assertEquals("https://cdn.example.com/live/chan/low/index.m3u8", m.variants[0].url)
        assertEquals(360, m.variants[0].height)
        assertEquals(640, m.variants[0].width)
        assertEquals("avc1.4d401e,mp4a.40.2", m.variants[0].codecs)
        assertEquals("https://cdn.example.com/abs/hd.m3u8?token=a,b", m.variants[1].url)
        assertEquals(2500000L, m.variants[1].bandwidth)
        assertEquals("https://other.example.net/audio.m3u8", m.variants[2].url)
        assertTrue(m.variants[0].hasVideo)
        assertFalse("audio only entry", m.variants[2].hasVideo)
    }

    @Test
    fun masterWithSeparateAudioIsFlagged() {
        val m = master(
            """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="English",URI="audio/en.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="muxed",NAME="Main"
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,AUDIO="aud"
            v1.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=640x360,AUDIO="muxed"
            v2.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=950000,RESOLUTION=640x360
            v3.m3u8
            """.trimIndent()
        )
        assertTrue(m.variants[0].separateAudio)
        assertFalse("a group without an address is muxed audio", m.variants[1].separateAudio)
        assertFalse(m.variants[2].separateAudio)
    }

    @Test
    fun mediaPlaylistBasics() {
        val m = media(
            """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:100
            #EXTINF:5.5,Title
            a.ts
            #EXTINF:6,
            b.ts?x=1
            """.trimIndent()
        )
        assertEquals(6, m.targetDurationSec)
        assertEquals(100L, m.mediaSequence)
        assertFalse(m.ended)
        assertEquals(2, m.segments.size)
        assertEquals(100L, m.segments[0].sequence)
        assertEquals(101L, m.segments[1].sequence)
        assertEquals(5.5, m.segments[0].durationSec, 0.0001)
        assertEquals("https://cdn.example.com/live/chan/b.ts?x=1", m.segments[1].url)
        assertEquals(11.5, m.totalDurationSec, 0.0001)
    }

    @Test
    fun endListAndMissingTargetDuration() {
        val m = media("#EXTM3U\n#EXTINF:3.2,\na.ts\n#EXTINF:4.1,\nb.ts\n#EXT-X-ENDLIST\n")
        assertTrue(m.ended)
        assertEquals("target defaults to the longest segment, rounded up", 5, m.targetDurationSec)
        assertEquals(0L, m.mediaSequence)
    }

    @Test
    fun relativeUrlsUseTheAddressAfterRedirects() {
        val m = HlsParser.parse("#EXTM3U\n#EXTINF:2,\nseg1.ts\n", "https://edge7.example.org/path/p.m3u8") as HlsMedia
        assertEquals("https://edge7.example.org/path/seg1.ts", m.segments[0].url)
    }

    @Test
    fun keysApplyToFollowingSegmentsAndCanBeSwitchedOff() {
        val m = media(
            """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXTINF:4,
            clear.ts
            #EXT-X-KEY:METHOD=AES-128,URI="keys/k1.bin",IV=0x000102030405060708090A0B0C0D0E0F
            #EXTINF:4,
            enc1.ts
            #EXT-X-KEY:METHOD=AES-128,URI="keys/k2.bin"
            #EXTINF:4,
            enc2.ts
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:4,
            clear2.ts
            """.trimIndent()
        )
        assertNull(m.segments[0].key)
        val k1 = m.segments[1].key!!
        assertEquals(HlsEncryption.AES_128, k1.encryption)
        assertEquals("https://cdn.example.com/live/chan/keys/k1.bin", k1.uri)
        assertArrayEquals(ByteArray(16) { it.toByte() }, k1.iv)
        val k2 = m.segments[2].key!!
        assertNull("no IV: derived from the sequence number", k2.iv)
        assertEquals(HlsEncryption.NONE, m.segments[3].key!!.encryption)
    }

    @Test
    fun sampleAesAndOtherMethodsAreUnsupported() {
        val m = media("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\"\n#EXTINF:4,\na.ts\n")
        assertEquals(HlsEncryption.UNSUPPORTED, m.segments[0].key!!.encryption)
        val n = media("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128\n#EXTINF:4,\na.ts\n")
        assertEquals("AES-128 without an address cannot be used", HlsEncryption.UNSUPPORTED, n.segments[0].key!!.encryption)
    }

    @Test
    fun byteRangesContinueFromThePreviousOne() {
        val m = media(
            """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXT-X-BYTERANGE:1000@0
            #EXTINF:4,
            big.ts
            #EXT-X-BYTERANGE:500
            #EXTINF:4,
            big.ts
            #EXT-X-BYTERANGE:300@5000
            #EXTINF:4,
            big.ts
            #EXT-X-BYTERANGE:100
            #EXTINF:4,
            other.ts
            #EXTINF:4,
            whole.ts
            """.trimIndent()
        )
        assertEquals(0L, m.segments[0].offset); assertEquals(1000L, m.segments[0].length)
        assertEquals(1000L, m.segments[1].offset); assertEquals(500L, m.segments[1].length)
        assertEquals(5000L, m.segments[2].offset); assertEquals(300L, m.segments[2].length)
        assertEquals("a new file starts at 0", 0L, m.segments[3].offset); assertEquals(100L, m.segments[3].length)
        assertNull(m.segments[4].offset); assertNull(m.segments[4].length)
    }

    @Test
    fun mapIsAttachedToFollowingSegments() {
        val m = media(
            """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXT-X-MAP:URI="init.mp4",BYTERANGE="720@0"
            #EXTINF:4,
            s1.m4s
            #EXTINF:4,
            s2.m4s
            """.trimIndent()
        )
        val map = m.segments[0].map
        assertNotNull(map)
        assertEquals("https://cdn.example.com/live/chan/init.mp4", map!!.url)
        assertEquals(720L, map.length)
        assertEquals(0L, map.offset)
        assertEquals(map, m.segments[1].map)
    }

    @Test
    fun attributeParsing() {
        val a = HlsParser.attributes("""BANDWIDTH=1000,codecs="a,b",NAME="x=y",EMPTY=,LAST=z""")
        assertEquals("1000", a["BANDWIDTH"])
        assertEquals("a,b", a["CODECS"])
        assertEquals("x=y", a["NAME"])
        assertEquals("", a["EMPTY"])
        assertEquals("z", a["LAST"])
    }

    @Test
    fun hexIv() {
        assertNull(HlsParser.hexIv("0xZZ"))
        assertNull(HlsParser.hexIv(""))
        assertNull(HlsParser.hexIv("0x" + "11".repeat(17)))
        val short = HlsParser.hexIv("0x1")!!
        assertEquals(16, short.size)
        assertEquals(1, short[15].toInt())
        assertEquals(0, short[0].toInt())
    }

    // ---- choosing a quality ----------------------------------------------------------------------------
    private fun v(h: Int, bw: Long, codecs: String? = "avc1.4d401f,mp4a.40.2") =
        HlsVariant("u$h", bw, h * 16 / 9, h, codecs, false)

    private val ladder = listOf(v(240, 400_000), v(360, 800_000), v(480, 1_400_000), v(720, 2_800_000), v(1080, 5_000_000))

    @Test
    fun pickSameAsPlayingTakesTheClosestHeight() {
        assertEquals(720, VariantPicker.pick(ladder, RecordQuality.SAME_AS_PLAYING, 720)!!.height)
        assertEquals(480, VariantPicker.pick(ladder, RecordQuality.SAME_AS_PLAYING, 500)!!.height)
        assertEquals(1080, VariantPicker.pick(ladder, RecordQuality.SAME_AS_PLAYING, 4000)!!.height)
        assertEquals(240, VariantPicker.pick(ladder, RecordQuality.SAME_AS_PLAYING, 100)!!.height)
        assertEquals("height unknown -> best", 1080, VariantPicker.pick(ladder, RecordQuality.SAME_AS_PLAYING, 0)!!.height)
    }

    @Test
    fun pickTieGoesToTheSmallerStream() {
        val tie = listOf(v(600, 3_000_000), v(400, 1_000_000))
        assertEquals(400, VariantPicker.pick(tie, RecordQuality.SAME_AS_PLAYING, 500)!!.height)
    }

    @Test
    fun pickBestAndDataSaver() {
        assertEquals(1080, VariantPicker.pick(ladder, RecordQuality.BEST, 360)!!.height)
        assertEquals(480, VariantPicker.pick(ladder, RecordQuality.DATA_SAVER, 1080)!!.height)
        val onlyBig = listOf(v(720, 2_000_000), v(1080, 4_000_000))
        assertEquals("nothing small enough: the smallest there is", 720, VariantPicker.pick(onlyBig, RecordQuality.DATA_SAVER, 1080)!!.height)
    }

    @Test
    fun pickIgnoresAudioOnlyEntriesAndUnknownHeights() {
        val withAudio = listOf(HlsVariant("audio", 64_000, 0, 0, "mp4a.40.2", false), v(360, 800_000))
        assertEquals("u360", VariantPicker.pick(withAudio, RecordQuality.BEST, 0)!!.url)
        // No resolutions at all: the highest bandwidth for BEST, the lowest for DATA_SAVER.
        val bare = listOf(HlsVariant("a", 1_000, 0, 0, null, false), HlsVariant("b", 5_000, 0, 0, null, false))
        assertEquals("b", VariantPicker.pick(bare, RecordQuality.BEST, 0)!!.url)
        assertEquals("a", VariantPicker.pick(bare, RecordQuality.DATA_SAVER, 0)!!.url)
        assertNull(VariantPicker.pick(emptyList(), RecordQuality.BEST, 0))
    }

    // ---- file type -----------------------------------------------------------------------------------------
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun sniffsContainers() {
        val ts = ByteArray(376).also { it[0] = 0x47; it[188] = 0x47 }
        assertEquals("ts", ContainerSniffer.sniff(ts))
        val mp4 = bytes(0, 0, 0, 0x18) + "ftypiso5".toByteArray()
        assertEquals("mp4", ContainerSniffer.sniff(mp4))
        assertEquals("mp4", ContainerSniffer.sniff(bytes(0, 0, 0, 0x10) + "moof".toByteArray()))
        assertEquals("aac", ContainerSniffer.sniff(bytes(0xFF, 0xF1, 0x50, 0x80)))
        assertEquals("mp3", ContainerSniffer.sniff(bytes(0xFF, 0xFB, 0x90, 0x00)))
        assertEquals("aac", ContainerSniffer.sniff("ID3....".toByteArray(), urlHint = "https://x/a.aac"))
        assertEquals("mp3", ContainerSniffer.sniff("ID3....".toByteArray(), urlHint = "https://x/a.mp3?x=1"))
        assertEquals("flv", ContainerSniffer.sniff("FLV\u0001".toByteArray()))
        assertEquals("mkv", ContainerSniffer.sniff(bytes(0x1A, 0x45, 0xDF, 0xA3)))
        assertEquals("ogg", ContainerSniffer.sniff("OggS".toByteArray()))
        // Unknown bytes: the address decides, else transport stream.
        assertEquals("mp4", ContainerSniffer.sniff(bytes(1, 2, 3), urlHint = "https://x/video.m4s"))
        assertEquals("ts", ContainerSniffer.sniff(bytes(1, 2, 3), urlHint = "https://x/whatever"))
        assertEquals("ts", ContainerSniffer.sniff(ByteArray(0)))
    }

    @Test
    fun aSyncByteAloneIsNotEnoughForTransportStream() {
        val notTs = ByteArray(400).also { it[0] = 0x47 } // byte 188 is not a sync byte
        assertEquals("mp4", ContainerSniffer.sniff(notTs, urlHint = "x.mp4"))
    }
}
