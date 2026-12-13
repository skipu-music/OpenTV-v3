package com.opentv.app.record

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

/** Which quality to record. */
enum class RecordQuality {
    /** Same as the picture being watched right now (the default). */
    SAME_AS_PLAYING,

    /** The best quality the channel offers (biggest files). */
    BEST,

    /** At most 480p, to save storage and data. */
    DATA_SAVER,
}

object VariantPicker {
    const val DATA_SAVER_MAX_HEIGHT = 480

    /** Chooses one entry of a master playlist. [playingHeight] is the height of the picture on screen (0 = unknown). */
    fun pick(variants: List<HlsVariant>, quality: RecordQuality, playingHeight: Int): HlsVariant? {
        if (variants.isEmpty()) return null
        // A master playlist can also list audio-only entries; never record those when there is a picture.
        val candidates = variants.filter { it.hasVideo }.ifEmpty { variants }
        val byQuality = compareBy<HlsVariant>({ it.height }, { it.bandwidth })
        return when (quality) {
            RecordQuality.BEST -> candidates.maxWithOrNull(byQuality)
            RecordQuality.DATA_SAVER -> {
                val small = candidates.filter { it.height in 1..DATA_SAVER_MAX_HEIGHT }
                if (small.isNotEmpty()) small.maxWithOrNull(byQuality) else candidates.minWithOrNull(byQuality)
            }
            RecordQuality.SAME_AS_PLAYING ->
                if (playingHeight <= 0 || candidates.none { it.height > 0 }) candidates.maxWithOrNull(byQuality)
                else candidates.filter { it.height > 0 }
                    // Closest height; on a tie the smaller stream.
                    .minWithOrNull(compareBy<HlsVariant>({ Math.abs(it.height - playingHeight) }, { it.bandwidth }))
        }
    }
}

/** Works out the file type from the first bytes (and the address as a hint). Returns a file extension. */
object ContainerSniffer {
    fun sniff(head: ByteArray, length: Int = head.size, urlHint: String = ""): String {
        val n = minOf(length, head.size)
        fun at(i: Int): Int = if (i < n) head[i].toInt() and 0xFF else -1
        fun text(offset: Int, s: String): Boolean = s.indices.all { at(offset + it) == s[it].code }

        val path = urlHint.substringBefore('?').substringBefore('#').lowercase()
        return when {
            at(0) == 0x47 && (n <= 188 || at(188) == 0x47) -> "ts" // MPEG transport stream
            text(4, "ftyp") || text(4, "styp") || text(4, "moof") || text(4, "moov") || text(4, "sidx") -> "mp4"
            text(0, "FLV") -> "flv"
            at(0) == 0x1A && at(1) == 0x45 && at(2) == 0xDF && at(3) == 0xA3 -> if (path.endsWith(".webm")) "webm" else "mkv"
            text(0, "OggS") -> "ogg"
            text(0, "ID3") -> if (path.endsWith(".mp3")) "mp3" else "aac"
            at(0) == 0xFF && (at(1) and 0xF6) == 0xF0 -> "aac" // ADTS
            at(0) == 0xFF && (at(1) and 0xE0) == 0xE0 -> "mp3"
            path.endsWith(".mp4") || path.endsWith(".m4s") || path.endsWith(".m4v") || path.endsWith(".cmfv") -> "mp4"
            path.endsWith(".aac") -> "aac"
            path.endsWith(".mp3") -> "mp3"
            else -> "ts"
        }
    }
}

/** A downloaded text file (a playlist) together with the address it really came from. */
class FetchedText(val text: String, val finalUrl: String)

/** An open download. [finalUrl] is the address after redirects; [contentType] may be null. */
class FetchStream(val stream: InputStream, val finalUrl: String, val contentType: String?, private val onClose: () -> Unit = {}) : java.io.Closeable {
    override fun close() {
        try {
            stream.close()
        } catch (e: IOException) {
            // nothing to do
        }
        onClose()
    }
}

class HttpStatusException(val code: Int, url: String) : IOException("HTTP $code for $url")

/** How the recorder reaches the network. A fake one is used in tests. */
interface Fetcher {
    /** Opens [url]. With [offset]/[length] only that part of the file is wanted (an HLS byte range). */
    fun open(url: String, offset: Long? = null, length: Long? = null): FetchStream

    /** Stops whatever download is in progress (it fails with an IOException). */
    fun abort()
}

/** [Fetcher] on top of HttpURLConnection: follows redirects (also between http and https) and times out. */
class HttpFetcher(
    /** null = the platform's own default, which is also what the video player sends (so channels treat both alike). */
    private val userAgent: String? = null,
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 15_000,
) : Fetcher {
    private val current = AtomicReference<HttpURLConnection?>(null)

    @Volatile
    private var aborted = false

    override fun open(url: String, offset: Long?, length: Long?): FetchStream {
        aborted = false
        var target = url
        var redirects = 0
        while (true) {
            if (aborted) throw IOException("aborted")
            val conn = URL(target).openConnection() as HttpURLConnection
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = false
            if (userAgent != null) conn.setRequestProperty("User-Agent", userAgent)
            conn.setRequestProperty("Accept-Encoding", "identity") // video is already compressed; keeps sizes honest
            if (offset != null) {
                val end = if (length != null && length > 0) (offset + length - 1).toString() else ""
                conn.setRequestProperty("Range", "bytes=$offset-$end")
            }
            current.set(conn)
            try {
                val code = conn.responseCode
                if (code in REDIRECT_CODES) {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (location.isNullOrBlank() || ++redirects > MAX_REDIRECTS) throw IOException("Too many redirects for $url")
                    target = HlsParser.absolute(target, location)
                    continue
                }
                if (code != 200 && code != 206) {
                    conn.disconnect()
                    throw HttpStatusException(code, target)
                }
                var input: InputStream = conn.inputStream
                // The server ignored the range request and sent the whole file: skip to the wanted part.
                if (offset != null && offset > 0 && code == 200) skipFully(input, offset)
                if (offset != null && length != null && length > 0 && code == 200) input = LimitedInputStream(input, length)
                return FetchStream(input, target, conn.contentType) {
                    conn.disconnect()
                    current.compareAndSet(conn, null)
                }
            } catch (e: IOException) {
                conn.disconnect()
                current.compareAndSet(conn, null)
                throw e
            }
        }
    }

    override fun abort() {
        aborted = true
        current.get()?.disconnect()
    }

    private fun skipFully(input: InputStream, count: Long) {
        var left = count
        val buf = ByteArray(8192)
        while (left > 0) {
            val read = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (read < 0) throw IOException("Unexpected end of data")
            left -= read
        }
    }

    private class LimitedInputStream(private val inner: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int {
            if (left <= 0) return -1
            val b = inner.read()
            if (b >= 0) left--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = inner.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }

        override fun close() = inner.close()
    }

    private companion object {
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        const val MAX_REDIRECTS = 8
    }
}
