package com.opentv.app.record

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties

enum class RecordingState {
    /** Being recorded (or downloaded) right now. */
    RECORDING,

    /** Finished (stopped by the viewer or the stream ended). */
    DONE,

    /** The app was closed or crashed while recording; what was saved up to then can still be played. */
    INTERRUPTED,
}

/** One saved (or still running) recording. */
class Recording(
    val id: String,
    /** Where the video is (see [MediaBackend]); also the address the player opens. */
    val location: String,
    val extension: String,
    val channelId: String,
    val countryCode: String,
    val channelName: String,
    val logo: String,
    val startedAtMs: Long,
    val durationMs: Long,
    val bytes: Long,
    val state: RecordingState,
    /** Why it ended ([StopReason] name), null while recording. */
    val reason: String?,
) {
    val isPlayable: Boolean get() = bytes > 0L
}

/**
 * Where recordings live. The video itself is kept by a [MediaBackend] (the phone's Movies folder, so it does not
 * count as app data); next to it, in the app's private [dir], each recording has a small ".properties" file with
 * the channel, the start time and so on. The list is built by scanning that folder, so there is no database to
 * get out of step. Pure JVM (no Android classes) so it can be unit-tested.
 */
class RecordingStore(private val dir: File, private val media: MediaBackend) {
    init {
        dir.mkdirs()
    }

    /** Creates an empty recording and its description. The caller then writes the video into [open]. */
    @Synchronized
    fun create(
        channelId: String,
        countryCode: String,
        channelName: String,
        logo: String,
        extension: String,
        startedAtMs: Long,
    ): Recording {
        dir.mkdirs()
        val base = baseName(channelName, startedAtMs)
        var id = base
        var n = 2
        while (sidecar(id).exists()) id = "$base-${n++}"
        val location = media.create(id, extension)
        val rec = Recording(id, location, extension, channelId, countryCode, channelName, logo, startedAtMs, 0L, 0L, RecordingState.RECORDING, null)
        try {
            write(rec)
        } catch (e: IOException) {
            media.delete(location)
            throw e
        }
        return rec
    }

    /** The stream to write the video into ([append] continues a partly written recording). */
    @Throws(IOException::class)
    fun open(rec: Recording, append: Boolean = false): OutputStream = media.openOutput(rec.location, append)

    /** Bytes of video stored so far (0 if the item is gone). */
    fun size(rec: Recording): Long = media.size(rec.location).coerceAtLeast(0L)

    /** Remembers progress (so a crash loses at most a few seconds of the information, never the video). */
    fun update(rec: Recording, durationMs: Long, bytes: Long) {
        write(copy(rec, durationMs, bytes, RecordingState.RECORDING, null))
    }

    /**
     * Marks the recording finished. A recording that holds no video is removed again; returns the final
     * entry, or null when it was removed.
     */
    fun finish(rec: Recording, durationMs: Long, bytes: Long, reason: StopReason): Recording? {
        if (bytes <= 0L) {
            delete(rec.id)
            return null
        }
        media.publish(rec.location)
        val done = copy(rec, durationMs, bytes, RecordingState.DONE, reason.name)
        write(done)
        return done
    }

    /** All recordings, newest first. [activeId] is the one being recorded now (others marked "recording" were cut off). */
    fun list(activeId: String? = null): List<Recording> = list(setOfNotNull(activeId))

    /** The same when several recordings run at once: every id in [activeIds] is being recorded now. */
    fun list(activeIds: Set<String>): List<Recording> {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(META_SUFFIX) } ?: return emptyList()
        val result = ArrayList<Recording>()
        for (meta in files) {
            val id = meta.name.removeSuffix(META_SUFFIX)
            val rec = read(id, meta, activeIds)
            if (rec == null) {
                meta.delete() // its video is gone (or it cannot be read): nothing to show, tidy up
                continue
            }
            result += rec
        }
        return result.sortedByDescending { it.startedAtMs }
    }

    fun get(id: String, activeId: String? = null): Recording? = read(id, sidecar(id), setOfNotNull(activeId))

    /** Removes the video and its description. True when the video is gone (it may stay if another app owns it). */
    fun delete(id: String): Boolean {
        val props = load(sidecar(id))
        val gone = props?.let { media.delete(locationOf(it)) } ?: true
        sidecar(id).delete()
        File(dir, "$id$META_SUFFIX.tmp").delete()
        return gone
    }

    fun totalBytes(): Long = list().sumOf { it.bytes }

    /** Free space on the storage that holds the recordings. */
    fun freeBytes(): Long = media.freeBytes()

    // ---- files ---------------------------------------------------------------------------------------------
    private fun sidecar(id: String) = File(dir, "$id$META_SUFFIX")

    private fun copy(rec: Recording, durationMs: Long, bytes: Long, state: RecordingState, reason: String?) =
        Recording(rec.id, rec.location, rec.extension, rec.channelId, rec.countryCode, rec.channelName, rec.logo, rec.startedAtMs, durationMs, bytes, state, reason)

    private fun write(rec: Recording) {
        val p = Properties()
        p.setProperty("channelId", rec.channelId)
        p.setProperty("cc", rec.countryCode)
        p.setProperty("name", rec.channelName)
        p.setProperty("logo", rec.logo)
        p.setProperty("location", rec.location)
        p.setProperty("ext", rec.extension)
        p.setProperty("startedAt", rec.startedAtMs.toString())
        p.setProperty("durationMs", rec.durationMs.toString())
        p.setProperty("bytes", rec.bytes.toString())
        p.setProperty("state", if (rec.state == RecordingState.DONE) "done" else "recording")
        rec.reason?.let { p.setProperty("reason", it) }
        // Write next to the real file, then rename: a crash never leaves half a description behind.
        val tmp = File(dir, "${rec.id}$META_SUFFIX.tmp")
        tmp.writer(Charsets.UTF_8).use { p.store(it, null) }
        val target = sidecar(rec.id)
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) throw IOException("Could not save ${target.name}")
        }
    }

    private fun load(meta: File): Properties? {
        if (!meta.isFile) return null
        val p = Properties()
        try {
            meta.reader(Charsets.UTF_8).use { p.load(it) }
        } catch (e: IOException) {
            return null
        } catch (e: IllegalArgumentException) {
            return null // malformed escape sequence
        }
        return p
    }

    /** Recordings of version 8 name a file inside [dir] ("file"); newer ones carry the full address. */
    private fun locationOf(p: Properties): String =
        p.getProperty("location") ?: File(dir, p.getProperty("file") ?: "?").toURI().toString()

    private fun read(id: String, meta: File, activeIds: Set<String>): Recording? {
        val p = load(meta) ?: return null
        val location = locationOf(p)
        val size = media.size(location)
        if (size < 0L) return null
        val done = p.getProperty("state") == "done"
        val state = when {
            done -> RecordingState.DONE
            id in activeIds -> RecordingState.RECORDING
            else -> RecordingState.INTERRUPTED
        }
        // A cut-off recording is complete as it is: let the gallery see it too.
        if (state == RecordingState.INTERRUPTED) media.publish(location)
        return Recording(
            id = id,
            location = location,
            extension = p.getProperty("ext") ?: location.substringAfterLast('.', "ts").takeIf { it.length in 2..4 } ?: "ts",
            channelId = p.getProperty("channelId", ""),
            countryCode = p.getProperty("cc", ""),
            channelName = p.getProperty("name", id),
            logo = p.getProperty("logo", ""),
            startedAtMs = p.getProperty("startedAt")?.toLongOrNull() ?: 0L,
            durationMs = p.getProperty("durationMs")?.toLongOrNull() ?: 0L,
            // The stored item is the truth for its size (a recording in progress is bigger than the last note).
            bytes = size,
            state = state,
            reason = p.getProperty("reason"),
        )
    }

    companion object {
        private const val META_SUFFIX = ".properties"

        /** Vowel signs and accents (Bengali "ি", Hindi "ा" ...) are not letters for Kotlin but belong to the word. */
        private fun isMark(c: Char): Boolean = when (Character.getType(c).toByte()) {
            Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
            else -> false
        }

        /** "20261212-081530-Zee_Bangla": date, time and a file-name-safe form of the channel name (any language). */
        fun baseName(channelName: String, startedAtMs: Long): String {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(startedAtMs))
            val slug = channelName.map { if (it.isLetterOrDigit() || isMark(it)) it else '_' }.joinToString("")
                .replace(Regex("_+"), "_").trim('_').take(40).ifEmpty { "channel" }
            return "$stamp-$slug"
        }
    }
}

/** Text helpers for the recordings screens. Digits are always Latin, like the data readout. */
object RecordingFormat {
    /** "12 Dec 2026, 08:15" in the phone's time zone. */
    fun dateTime(ms: Long): String = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.US).format(Date(ms))

    /** Why a recording is shorter than the viewer may expect; null when there is nothing to say. */
    fun note(rec: Recording): String? = when {
        rec.state == RecordingState.INTERRUPTED -> "Cut short when the app closed"
        rec.reason == StopReason.NO_DATA.name -> "The channel stopped sending video"
        rec.reason == StopReason.PHONE_AWAY.name -> "The phone was offline for more than 30 minutes"
        rec.reason == StopReason.STORAGE_FULL.name -> "Stopped: storage almost full"
        rec.reason == StopReason.TIME_LIMIT.name -> "Stopped: longest recording time"
        rec.reason == StopReason.TIMER.name -> "Stopped at the time you set"
        rec.reason == StopReason.ERROR.name -> "Stopped because of an error"
        else -> null
    }

    /** 75_000 -> "1:15", 3_725_000 -> "1:02:05". */
    fun duration(ms: Long): String {
        val total = (ms.coerceAtLeast(0L) / 1000L)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
    }
}
