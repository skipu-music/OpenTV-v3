package com.opentv.app.record

import java.net.URL

/*
 * A small HLS (".m3u8") reader, just enough to record a stream. Pure Kotlin on purpose (no Android classes)
 * so it can be unit-tested on a normal JVM.
 */

/** One quality level listed in a master playlist. */
data class HlsVariant(
    val url: String,
    val bandwidth: Long,
    val width: Int,
    val height: Int,
    val codecs: String?,
    /** The variant takes its sound from a separate audio playlist (#EXT-X-MEDIA with a URI). */
    val separateAudio: Boolean,
) {
    /** True when this entry carries a picture (audio-only entries in a master playlist are skipped for video). */
    val hasVideo: Boolean
        get() = height > 0 || width > 0 || (codecs?.let { c ->
            VIDEO_CODECS.any { c.contains(it, ignoreCase = true) }
        } ?: false)

    private companion object {
        val VIDEO_CODECS = listOf("avc1", "avc3", "hvc1", "hev1", "vp09", "vp9", "av01", "mp4v")
    }
}

/** How a segment is encrypted. Only [AES_128] can be recorded. */
enum class HlsEncryption { NONE, AES_128, UNSUPPORTED }

class HlsKey(
    val encryption: HlsEncryption,
    val uri: String?,
    /** Explicit IV (16 bytes) or null = derive it from the segment's sequence number. */
    val iv: ByteArray?,
)

/** The "initialisation section" of fragmented MP4 streams (#EXT-X-MAP). */
data class HlsMap(val url: String, val offset: Long?, val length: Long?)

class HlsSegment(
    val url: String,
    val durationSec: Double,
    val sequence: Long,
    val key: HlsKey?,
    val map: HlsMap?,
    /** Part of a larger file: [length] bytes starting at [offset] (null = whole file). */
    val offset: Long?,
    val length: Long?,
)

sealed interface HlsPlaylist

class HlsMaster(val variants: List<HlsVariant>) : HlsPlaylist

class HlsMedia(
    val targetDurationSec: Int,
    val mediaSequence: Long,
    val segments: List<HlsSegment>,
    /** #EXT-X-ENDLIST: the stream is finished (a recording of a finished programme, not live TV). */
    val ended: Boolean,
) : HlsPlaylist {
    val totalDurationSec: Double get() = segments.sumOf { it.durationSec }
}

object HlsParser {
    /** True when [text] looks like an HLS playlist. */
    fun isPlaylist(text: String): Boolean = text.trimStart('﻿', ' ', '\t', '\r', '\n').startsWith("#EXTM3U")

    /**
     * Parses [text]. Addresses inside it are made absolute against [baseUrl] (the address the playlist
     * was really loaded from, after redirects). Returns null when this is not a playlist.
     */
    fun parse(text: String, baseUrl: String): HlsPlaylist? {
        if (!isPlaylist(text)) return null
        val lines = text.lineSequence().map { it.trim().trimStart('﻿') }.filter { it.isNotEmpty() }.toList()
        return if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) parseMaster(lines, baseUrl) else parseMedia(lines, baseUrl)
    }

    // ---- master playlist ---------------------------------------------------------------------
    private fun parseMaster(lines: List<String>, base: String): HlsMaster {
        // Audio groups that live in their own playlist (#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=...,URI=...).
        val separateAudioGroups = lines.filter { it.startsWith("#EXT-X-MEDIA:") }
            .map { attributes(it.substringAfter(':')) }
            .filter { it["TYPE"].equals("AUDIO", ignoreCase = true) && !it["URI"].isNullOrBlank() }
            .mapNotNull { it["GROUP-ID"] }
            .toSet()
        val variants = ArrayList<HlsVariant>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val attrs = attributes(line.substringAfter(':'))
                // The address is the next line that is not a tag/comment.
                var j = i + 1
                while (j < lines.size && lines[j].startsWith("#")) j++
                if (j < lines.size) {
                    val (w, h) = resolution(attrs["RESOLUTION"])
                    variants += HlsVariant(
                        url = absolute(base, lines[j]),
                        bandwidth = attrs["BANDWIDTH"]?.toLongOrNull() ?: attrs["AVERAGE-BANDWIDTH"]?.toLongOrNull() ?: 0L,
                        width = w,
                        height = h,
                        codecs = attrs["CODECS"],
                        separateAudio = attrs["AUDIO"]?.let { it in separateAudioGroups } ?: false,
                    )
                    i = j
                }
            }
            i++
        }
        return HlsMaster(variants)
    }

    private fun resolution(value: String?): Pair<Int, Int> {
        val parts = value?.lowercase()?.split('x') ?: return 0 to 0
        if (parts.size != 2) return 0 to 0
        return (parts[0].trim().toIntOrNull() ?: 0) to (parts[1].trim().toIntOrNull() ?: 0)
    }

    // ---- media playlist ----------------------------------------------------------------------
    private fun parseMedia(lines: List<String>, base: String): HlsMedia {
        var target = 0
        var sequence = 0L
        var ended = false
        var key: HlsKey? = null
        var map: HlsMap? = null
        var pendingDuration: Double? = null
        var pendingLength: Long? = null
        var pendingOffset: Long? = null
        var nextOffset = 0L // where the previous byte range ended (a range without "@offset" continues from it)
        var lastRangeUrl: String? = null
        val segments = ArrayList<HlsSegment>()

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-TARGETDURATION:") ->
                    target = line.substringAfter(':').trim().toDoubleOrNull()?.let { Math.ceil(it).toInt() } ?: target
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") ->
                    sequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                line.startsWith("#EXT-X-ENDLIST") -> ended = true
                line.startsWith("#EXT-X-KEY:") -> key = parseKey(attributes(line.substringAfter(':')), base)
                line.startsWith("#EXT-X-MAP:") -> {
                    val a = attributes(line.substringAfter(':'))
                    val uri = a["URI"]
                    map = if (uri.isNullOrBlank()) null else {
                        val r = a["BYTERANGE"]?.let(::byteRange)
                        HlsMap(absolute(base, uri), r?.second, r?.first)
                    }
                }
                line.startsWith("#EXTINF:") ->
                    pendingDuration = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val r = byteRange(line.substringAfter(':'))
                    pendingLength = r?.first
                    pendingOffset = r?.second
                }
                line.startsWith("#") -> Unit // other tags (and comments) do not matter for recording
                else -> {
                    val duration = pendingDuration
                    if (duration != null) {
                        val url = absolute(base, line)
                        var offset: Long? = null
                        val length = pendingLength
                        if (length != null) {
                            offset = pendingOffset ?: if (url == lastRangeUrl) nextOffset else 0L
                            nextOffset = offset + length
                            lastRangeUrl = url
                        }
                        segments += HlsSegment(
                            url = url,
                            durationSec = duration,
                            sequence = sequence + segments.size,
                            key = key,
                            map = map,
                            offset = offset,
                            length = length,
                        )
                    }
                    pendingDuration = null
                    pendingLength = null
                    pendingOffset = null
                }
            }
        }
        if (target <= 0) target = Math.ceil(segments.maxOfOrNull { it.durationSec } ?: DEFAULT_TARGET_SEC.toDouble()).toInt()
        return HlsMedia(target, sequence, segments, ended)
    }

    private fun parseKey(a: Map<String, String>, base: String): HlsKey {
        val method = a["METHOD"]?.uppercase()
        return when (method) {
            null, "NONE" -> HlsKey(HlsEncryption.NONE, null, null)
            "AES-128" -> {
                val uri = a["URI"]
                if (uri.isNullOrBlank()) HlsKey(HlsEncryption.UNSUPPORTED, null, null)
                else HlsKey(HlsEncryption.AES_128, absolute(base, uri), a["IV"]?.let(::hexIv))
            }
            else -> HlsKey(HlsEncryption.UNSUPPORTED, null, null) // SAMPLE-AES, DRM schemes ...
        }
    }

    /** "0x00112233..." -> 16 bytes (shorter values are padded on the left), null if it is not valid hex. */
    internal fun hexIv(text: String): ByteArray? {
        val hex = text.trim().removePrefix("0x").removePrefix("0X")
        if (hex.isEmpty() || hex.length > 32 || hex.any { Character.digit(it, 16) < 0 }) return null
        val padded = hex.padStart(32, '0')
        return ByteArray(16) { padded.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    /** "length[@offset]" -> (length, offset or null). */
    private fun byteRange(text: String): Pair<Long, Long?>? {
        val t = text.trim().trim('"')
        val length = t.substringBefore('@').toLongOrNull() ?: return null
        val offset = if ('@' in t) t.substringAfter('@').toLongOrNull() else null
        return length to offset
    }

    /** Splits `KEY=value,KEY="quoted, value"` into a map (quotes removed, keys upper-cased). */
    internal fun attributes(text: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        var i = 0
        val n = text.length
        while (i < n) {
            while (i < n && (text[i] == ',' || text[i] == ' ')) i++
            val eq = text.indexOf('=', i)
            if (eq < 0) break
            val name = text.substring(i, eq).trim().uppercase()
            i = eq + 1
            val value: String
            if (i < n && text[i] == '"') {
                val close = text.indexOf('"', i + 1)
                val end = if (close < 0) n else close
                value = text.substring(i + 1, end)
                i = if (close < 0) n else close + 1
            } else {
                val comma = text.indexOf(',', i)
                val end = if (comma < 0) n else comma
                value = text.substring(i, end).trim()
                i = end
            }
            if (name.isNotEmpty()) result[name] = value
        }
        return result
    }

    /** Makes [ref] absolute against [base] (which may itself be the address after redirects). */
    internal fun absolute(base: String, ref: String): String {
        val r = ref.trim()
        return try {
            URL(URL(base), r).toString()
        } catch (e: java.net.MalformedURLException) {
            r
        }
    }

    private const val DEFAULT_TARGET_SEC = 6
}
