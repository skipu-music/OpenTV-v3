package com.opentv.app.record

import java.io.IOException

/** What [ServerWorker] calls on every round while the server records: bring over what is new (see [ServerTail]). */
fun interface LiveFetch {
    /**
     * Returns true when more is probably waiting right away (the round stopped at its size limit), so the worker
     * calls again at once instead of waiting. Must not block for long and must stop soon after [cancelled] is true.
     */
    fun fetch(job: ServerJob, cancelled: () -> Boolean): Boolean
}

/**
 * Brings the recording to the phone while the server is still recording it: the file on the phone grows as the file
 * on the server grows, whenever the phone has internet, so that at the end only the last moments are left. After a
 * time without internet it simply carries on from the byte where it stopped. [ServerSync] finishes the job at the end
 * (the last part, tidying the server, marking the recording done).
 *
 * The recording that is written is the one named by [PendingJob.recId]; it is created on the first round.
 */
class ServerTail(
    private val api: ServerApi,
    private val store: RecordingStore,
    private val isOnline: () -> Boolean,
    /** The description of the job changed (it got a [PendingJob.recId]): save it. */
    private val onChange: (PendingJob) -> Unit,
    /** Bytes now on the phone, and what the server has so far. */
    private val onProgress: (Long, Long) -> Unit = { _, _ -> },
    /** False while the viewer does not want this job fetched yet (see [LiveDownloadRule]). Asked again and again. */
    private val mayFetch: (jobId: String) -> Boolean = { true },
) {
    class Step(val job: PendingJob, val more: Boolean)

    /** One round: fetch up to [SLICE_BYTES] of what the server has beyond what the phone has. Never throws on network trouble. */
    fun step(start: PendingJob, sj: ServerJob, cancelled: () -> Boolean): Step {
        var p = start
        if (p.dead || sj.isFinished || sj.bytes <= 0L || !isOnline() || !mayFetch(p.id)) return Step(p, false)

        var rec = p.recId?.let { store.get(it, activeId = it) }
        if (rec != null && p.rev != sj.fileRev) {
            store.delete(rec.id) // the server rewrote its file: what is here no longer matches
            rec = null
        }
        if (rec == null) {
            rec = try {
                store.create(p.channelId, p.countryCode, p.name, p.logo, sj.extension, p.startedAtMs)
            } catch (e: IOException) {
                return Step(p, false)
            }
            p = p.copy(recId = rec.id, rev = sj.fileRev)
            onChange(p)
        }
        val offset = store.size(rec)
        if (offset >= sj.bytes) {
            onProgress(offset, sj.bytes)
            return Step(p, false)
        }
        if (store.freeBytes() < MIN_FREE_BYTES + minOf(SLICE_BYTES, sj.bytes - offset)) {
            return Step(p, false) // no room: the server keeps recording, the rest is fetched at the end (or when there is room)
        }
        var done = offset
        try {
            store.open(rec, append = offset > 0L).use { out ->
                val until = minOf(sj.bytes, offset + SLICE_BYTES)
                api.downloadUpTo(p.id, out, offset, until, { cancelled() || !mayFetch(p.id) || done - offset >= SLICE_BYTES }) { d ->
                    done = d
                    onProgress(d, sj.bytes)
                }
            }
        } catch (e: ServerException) {
            noteLength(rec, sj, done)
            return Step(p, false) // the worker's own contact with the server deals with a lost job or a wrong code
        } catch (e: IOException) {
            noteLength(rec, sj, done)
            return Step(p, false) // the connection died: the next round continues from the bytes that did arrive
        }
        noteLength(rec, sj, done)
        return Step(p, done - offset >= SLICE_BYTES)
    }

    /**
     * Writes down how much video the part on the phone holds (the share of the server's recorded time that has arrived),
     * so that this part still has a length if the server loses the job and the part is kept as it is. Best effort.
     */
    private fun noteLength(rec: Recording, sj: ServerJob, bytesOnPhone: Long) {
        if (sj.bytes <= 0L || bytesOnPhone <= 0L) return
        val ms = (sj.durationMs.toDouble() * minOf(bytesOnPhone, sj.bytes) / sj.bytes).toLong()
        try {
            store.update(rec, ms, bytesOnPhone)
        } catch (e: Exception) {
            // only a note for later
        }
    }

    companion object {
        /** One round fetches at most this much, so a Pause or Stop is noticed quickly even when catching up on a lot. */
        const val SLICE_BYTES = 4L * 1024 * 1024
        private const val MIN_FREE_BYTES = 100L * 1024 * 1024
    }
}
