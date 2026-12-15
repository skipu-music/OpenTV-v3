package com.opentv.app.record

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Why a recording ended. */
enum class StopReason {
    /** The viewer pressed stop. */
    USER,

    /** The stream itself finished (a programme that has an end). */
    ENDED,

    /** The channel stopped sending video (or never started). */
    NO_DATA,

    /** The phone is nearly out of storage (or the file could not be written). */
    STORAGE_FULL,

    /** The longest recording time the app allows was reached. */
    TIME_LIMIT,

    /** This kind of stream cannot be recorded (protected, separate audio, DASH ...). */
    UNSUPPORTED,

    /** Anything else. */
    ERROR,

    /** A recording made by the server ended because the phone stayed offline for too long. */
    PHONE_AWAY,
}

class RecordOptions(
    val quality: RecordQuality = RecordQuality.SAME_AS_PLAYING,
    /** Height of the picture on screen, to choose the same quality (0 = unknown). */
    val playingHeight: Int = 0,
    /** How far behind live the viewer is, so the recording starts at the picture they see. */
    val behindLiveMs: Long = 0L,
    /** Stop when less than this much storage would be left. */
    val minFreeBytes: Long = 300L * 1024 * 1024,
    /** 0 = no limit. */
    val maxDurationMs: Long = 0L,
    /** No new video for this long ends the recording (the channel went off air). */
    val stallLimitMs: Long = 90_000L,
    /** If nothing could be recorded for this long after starting, give up. */
    val startTimeoutMs: Long = 25_000L,
)

class RecordOutcome(
    val reason: StopReason,
    val bytes: Long,
    val durationMs: Long,
    val detail: String?,
    /** File type of what was written, or null if nothing was recorded (the file was never created). */
    val extension: String?,
)

/** Creates the output file once the first data is ready and its type is known. */
fun interface RecordingSink {
    fun open(extension: String): OutputStream
}

fun interface RecordListener {
    fun onProgress(bytes: Long, durationMs: Long)
}

interface Clock {
    fun now(): Long
    fun sleep(ms: Long)
}

object RealClock : Clock {
    override fun now(): Long = System.nanoTime() / 1_000_000L
    override fun sleep(ms: Long) = Thread.sleep(ms)
}

/**
 * Records a stream by downloading it: the stream's own segments are saved one after another, so the result is the
 * clean picture, not a screen capture, and it does not depend on how (or whether) the video is shown on screen.
 *
 * - HLS (live or finished) is followed segment by segment, including AES-128 encrypted streams.
 * - A direct video stream (".ts", ".mp4" ...) is copied as it arrives.
 * - Not supported: DASH, HLS with a separate audio playlist, and DRM / SAMPLE-AES protected streams.
 *
 * [record] blocks until the recording is over; run it on a background thread. [isCancelled] is polled all the
 * time, and the caller should also call [Fetcher.abort] so a running download stops at once.
 */
class StreamRecorder(
    private val fetcher: Fetcher,
    private val clock: Clock = RealClock,
    private val freeSpace: () -> Long = { Long.MAX_VALUE },
    private val isCancelled: () -> Boolean = { false },
) {
    /** Thrown inside to end the recording with a reason; never escapes [record]. */
    private class Stop(val reason: StopReason, val detail: String? = null) : RuntimeException(detail)

    private inner class Session(val options: RecordOptions, val sink: RecordingSink, val listener: RecordListener) {
        var out: OutputStream? = null
        var extension: String? = null
        var bytes = 0L
        var durationMs = 0L

        val isOpen: Boolean get() = out != null

        fun open(ext: String) {
            try {
                out = sink.open(ext)
            } catch (e: IOException) {
                throw Stop(StopReason.STORAGE_FULL, "The recording file could not be created (${e.message})")
            }
            extension = ext
        }

        fun write(data: ByteArray, length: Int = data.size) {
            val o = out ?: return
            if (freeSpace() < options.minFreeBytes + length) {
                throw Stop(StopReason.STORAGE_FULL, "The phone is almost out of storage")
            }
            try {
                o.write(data, 0, length)
            } catch (e: IOException) {
                throw Stop(StopReason.STORAGE_FULL, "The recording could not be written (${e.message})")
            }
            bytes += length
        }

        fun report() {
            if (isOpen) listener.onProgress(bytes, durationMs)
        }

        fun close() {
            val o = out ?: return
            out = null
            try {
                o.flush()
                o.close()
            } catch (e: IOException) {
                // the data written so far stays
            }
        }

        fun outcome(reason: StopReason, detail: String?) = RecordOutcome(reason, bytes, durationMs, detail, extension)
    }

    fun record(url: String, options: RecordOptions, sink: RecordingSink, listener: RecordListener): RecordOutcome {
        val s = Session(options, sink, listener)
        try {
            checkCancel()
            run(url, s)
            return s.outcome(StopReason.ENDED, null)
        } catch (e: Stop) {
            return s.outcome(e.reason, e.detail)
        } catch (e: IOException) {
            return if (isCancelled()) s.outcome(StopReason.USER, null)
            else s.outcome(StopReason.ERROR, e.message ?: "Network error")
        } finally {
            s.report()
            s.close()
        }
    }

    // ---- first contact: what kind of address is this? -----------------------------------------------
    private fun run(url: String, s: Session) {
        val opened = fetcher.open(url)
        var handedOver = false
        try {
            val head = ByteArray(HEAD_BYTES)
            val headLen = readFully(opened.stream, head)
            val headText = String(head, 0, minOf(headLen, 600), Charsets.ISO_8859_1).trimStart('﻿', ' ', '\t', '\r', '\n')
            val path = opened.finalUrl.substringBefore('?').lowercase()

            if (HlsParser.isPlaylist(headText)) {
                val rest = readAllCapped(opened.stream, MAX_PLAYLIST_BYTES - headLen)
                val text = String(head, 0, headLen, Charsets.UTF_8) + String(rest, Charsets.UTF_8)
                opened.close()
                recordHls(text, opened.finalUrl, s)
                return
            }
            if ((opened.contentType ?: "").contains("dash+xml", ignoreCase = true) || path.endsWith(".mpd") ||
                headText.startsWith("<MPD", ignoreCase = true) ||
                (headText.startsWith("<?xml") && headText.contains("<MPD"))
            ) {
                throw Stop(StopReason.UNSUPPORTED, "DASH (.mpd) streams cannot be recorded yet")
            }
            if (headText.startsWith("<!DOCTYPE", ignoreCase = true) || headText.startsWith("<html", ignoreCase = true)) {
                throw Stop(StopReason.ERROR, "The channel address returned a web page, not a video")
            }
            if (headLen == 0) throw Stop(StopReason.NO_DATA, "The channel sent no data")
            handedOver = true
            recordProgressive(opened, head, headLen, url, s)
        } finally {
            if (!handedOver) opened.close()
        }
    }

    // ---- HLS ----------------------------------------------------------------------------------------
    private fun recordHls(text: String, finalUrl: String, s: Session) {
        var parsed = HlsParser.parse(text, finalUrl) ?: throw Stop(StopReason.ERROR, "Not a valid playlist")
        var mediaUrl = finalUrl
        if (parsed is HlsMaster) {
            val variant = VariantPicker.pick(parsed.variants, s.options.quality, s.options.playingHeight)
                ?: throw Stop(StopReason.ERROR, "The channel lists no video")
            if (variant.separateAudio) {
                throw Stop(StopReason.UNSUPPORTED, "This channel keeps its sound in a separate stream, which cannot be recorded yet")
            }
            val fetched = fetchPlaylistWithRetry(variant.url, s, clock.now())
            mediaUrl = fetched.finalUrl
            parsed = HlsParser.parse(fetched.text, mediaUrl) ?: throw Stop(StopReason.ERROR, "Not a valid playlist")
        }
        val media = parsed as? HlsMedia ?: throw Stop(StopReason.UNSUPPORTED, "Unexpected playlist layout")
        followMedia(media, mediaUrl, s)
    }

    private fun followMedia(first: HlsMedia, mediaUrl: String, s: Session) {
        var media = first
        var nextSeq = -1L
        var lastProgressAt = clock.now()
        val keys = HashMap<String, ByteArray>()
        val inits = HashMap<String, ByteArray>()

        while (true) {
            val loopStart = clock.now()
            checkCancel()
            if (media.segments.any { it.key?.encryption == HlsEncryption.UNSUPPORTED }) {
                throw Stop(StopReason.UNSUPPORTED, "This channel is copy-protected and cannot be recorded")
            }
            if (media.segments.isNotEmpty()) {
                if (nextSeq < 0) nextSeq = startSequence(media, s.options)
                // The server started its numbering again: follow the new list from its start.
                else if (media.segments.last().sequence + 1 < nextSeq) nextSeq = media.segments.first().sequence
            }
            for (seg in media.segments.filter { it.sequence >= nextSeq }) {
                checkCancel()
                nextSeq = seg.sequence + 1 // a segment is tried once; one that cannot be loaded is skipped
                val data = loadSegment(seg, keys, s) ?: continue
                var init: ByteArray? = null
                if (!s.isOpen) {
                    val map = seg.map
                    if (map != null) init = loadInit(map, inits, s) ?: continue // without it the file would be useless
                    s.open(ContainerSniffer.sniff(init ?: data, (init ?: data).size, seg.url))
                    init?.let { s.write(it) }
                }
                s.write(data)
                s.durationMs += (seg.durationSec * 1000.0).toLong()
                lastProgressAt = clock.now()
                s.report()
                if (s.options.maxDurationMs > 0 && s.durationMs >= s.options.maxDurationMs) {
                    throw Stop(StopReason.TIME_LIMIT, "Reached the longest recording time")
                }
            }
            if (media.ended) return

            val limit = if (s.isOpen) s.options.stallLimitMs else s.options.startTimeoutMs
            if (clock.now() - lastProgressAt > limit) {
                throw Stop(StopReason.NO_DATA, if (s.isOpen) "The channel stopped sending video" else "The channel did not start")
            }
            // Reload the playlist about twice per segment length, counting the time this round took.
            val pace = maxOf(1_000L, media.targetDurationSec * 500L)
            sleepSlices(maxOf(300L, pace - (clock.now() - loopStart)))
            val fetched = fetchPlaylistWithRetry(mediaUrl, s, lastProgressAt)
            media = (HlsParser.parse(fetched.text, fetched.finalUrl) as? HlsMedia) ?: media
        }
    }

    /** Where to begin: the picture the viewer sees now (they may be a while behind live), not "from the live edge". */
    private fun startSequence(media: HlsMedia, options: RecordOptions): Long {
        val segs = media.segments
        if (media.ended) return segs.first().sequence
        val wantMs = (options.behindLiveMs.coerceIn(0L, MAX_LOOKBACK_MS) + HOLD_BACK_SEGMENTS * media.targetDurationSec * 1000L)
        var sum = 0.0
        var i = segs.size
        while (i > 0 && sum * 1000.0 < wantMs) {
            i--
            sum += segs[i].durationSec
        }
        return segs[minOf(i, segs.size - 1)].sequence
    }

    /** Reloads a playlist; short network failures are waited out until the stall limit is reached. */
    private fun fetchPlaylistWithRetry(url: String, s: Session, since: Long): FetchedText {
        while (true) {
            checkCancel()
            try {
                return fetcher.open(url).use { FetchedText(String(readAllCapped(it.stream, MAX_PLAYLIST_BYTES), Charsets.UTF_8), it.finalUrl) }
            } catch (e: IOException) {
                checkCancel()
                val limit = if (s.isOpen) s.options.stallLimitMs else s.options.startTimeoutMs
                if (clock.now() - since > limit) {
                    throw Stop(if (s.isOpen) StopReason.NO_DATA else StopReason.ERROR, e.message ?: "Could not load the stream")
                }
                sleepSlices(RETRY_WAIT_MS)
            }
        }
    }

    /** One segment, decrypted; null when it cannot be loaded (it is skipped, the recording goes on). */
    private fun loadSegment(seg: HlsSegment, keys: MutableMap<String, ByteArray>, s: Session): ByteArray? {
        var attempt = 0
        while (true) {
            checkCancel()
            try {
                var data = download(seg.url, seg.offset, seg.length)
                val key = seg.key
                if (key != null && key.encryption == HlsEncryption.AES_128) data = decrypt(data, key, seg.sequence, keys)
                return data
            } catch (e: HttpStatusException) {
                checkCancel()
                if (e.code in 400..499 && e.code != 408 && e.code != 429) return null // gone for good
            } catch (e: GeneralSecurityException) {
                return null
            } catch (e: IOException) {
                checkCancel()
            }
            if (++attempt >= SEGMENT_TRIES) return null
            sleepSlices(500L * attempt)
        }
    }

    private fun loadInit(map: HlsMap, cache: MutableMap<String, ByteArray>, s: Session): ByteArray? {
        cache[map.url]?.let { return it }
        var attempt = 0
        while (true) {
            checkCancel()
            try {
                return download(map.url, map.offset, map.length).also { cache[map.url] = it }
            } catch (e: HttpStatusException) {
                checkCancel()
                if (e.code in 400..499 && e.code != 408 && e.code != 429) return null
            } catch (e: IOException) {
                checkCancel()
            }
            if (++attempt >= SEGMENT_TRIES) return null
            sleepSlices(500L * attempt)
        }
    }

    private fun download(url: String, offset: Long?, length: Long?): ByteArray =
        fetcher.open(url, offset, length).use { readAllCapped(it.stream, MAX_SEGMENT_BYTES) }

    private fun decrypt(data: ByteArray, key: HlsKey, sequence: Long, keys: MutableMap<String, ByteArray>): ByteArray {
        val uri = key.uri ?: throw InvalidKeyException("No key address")
        val keyBytes = keys[uri] ?: download(uri, null, null).also { keys[uri] = it }
        if (keyBytes.size != 16) throw InvalidKeyException("Unexpected key length ${keyBytes.size}")
        val iv = key.iv ?: ByteArray(16).also { b ->
            // Without an explicit IV it is the segment's sequence number as a 128-bit big-endian value.
            var v = sequence
            for (i in 15 downTo 8) {
                b[i] = (v and 0xFF).toByte()
                v = v ushr 8
            }
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    // ---- a direct video stream ---------------------------------------------------------------------
    private fun recordProgressive(first: FetchStream, head: ByteArray, headLen: Int, url: String, s: Session) {
        val ext = ContainerSniffer.sniff(head, headLen, first.finalUrl)
        var current = first
        try {
            s.open(ext)
            val startedAt = clock.now()
            var lastReport = startedAt
            var reconnects = 0
            s.write(head, headLen)
            val buf = ByteArray(CHUNK_BYTES)
            while (true) {
                checkCancel()
                val n = try {
                    current.stream.read(buf)
                } catch (e: IOException) {
                    checkCancel()
                    // Only formats that can simply be joined together can carry on after a dropped connection.
                    if (ext !in JOINABLE || ++reconnects > MAX_RECONNECTS) throw Stop(StopReason.NO_DATA, "The connection dropped")
                    current.close()
                    sleepSlices(RETRY_WAIT_MS)
                    current = try {
                        fetcher.open(url)
                    } catch (e2: IOException) {
                        checkCancel()
                        throw Stop(StopReason.NO_DATA, "The connection dropped")
                    }
                    continue
                }
                if (n < 0) return // the stream ended
                s.write(buf, n)
                val now = clock.now()
                s.durationMs = now - startedAt
                if (now - lastReport >= 1_000L) {
                    lastReport = now
                    s.report()
                }
                if (s.options.maxDurationMs > 0 && s.durationMs >= s.options.maxDurationMs) {
                    throw Stop(StopReason.TIME_LIMIT, "Reached the longest recording time")
                }
            }
        } finally {
            current.close()
        }
    }

    // ---- small helpers ------------------------------------------------------------------------------
    private fun checkCancel() {
        if (isCancelled()) throw Stop(StopReason.USER)
    }

    /** Sleeps in short slices so that stopping never has to wait long. */
    private fun sleepSlices(ms: Long) {
        var left = ms
        while (left > 0) {
            checkCancel()
            val slice = minOf(SLICE_MS, left)
            try {
                clock.sleep(slice)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw Stop(StopReason.USER)
            }
            left -= slice
        }
    }

    /** Reads until [buf] is full or the stream ends; returns how many bytes were read. */
    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = try {
                input.read(buf, total, buf.size - total)
            } catch (e: IOException) {
                // A drop after some data: keep what arrived, the caller's next read reports the problem again.
                if (total > 0) break else throw e
            }
            if (n < 0) break
            total += n
        }
        return total
    }

    private fun readAllCapped(input: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > max) throw IOException("The download is larger than expected")
        }
        return out.toByteArray()
    }

    private companion object {
        const val HEAD_BYTES = 4096
        const val CHUNK_BYTES = 64 * 1024
        const val MAX_PLAYLIST_BYTES = 4 * 1024 * 1024
        const val MAX_SEGMENT_BYTES = 64 * 1024 * 1024
        const val SEGMENT_TRIES = 3
        const val SLICE_MS = 250L
        const val RETRY_WAIT_MS = 2_000L
        const val MAX_RECONNECTS = 3
        const val MAX_LOOKBACK_MS = 10 * 60_000L

        /** Players sit about this many segment lengths behind the end of a live playlist. */
        const val HOLD_BACK_SEGMENTS = 3L
        val JOINABLE = setOf("ts", "aac", "mp3")
    }
}
