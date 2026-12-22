package com.opentv.app.record

import java.io.IOException

/**
 * A recording that was made (or is still being made) on the server and has not been brought to the phone yet.
 * Kept in a small file, so a closed app finds it again.
 */
data class PendingJob(
    /** The server's id of the job. */
    val id: String,
    val channelId: String,
    val countryCode: String,
    val name: String,
    val logo: String,
    /** When the viewer pressed record (phone's calendar time). */
    val startedAtMs: Long,
    /** The viewer pressed stop, but the server has not been told yet. */
    val stopWanted: Boolean = false,
    /** For that late stop: cut the file to this length. */
    val stopKeepMs: Long? = null,
    /** The recording on the phone that the download is written into (so it can carry on after an interruption). */
    val recId: String? = null,
    /** What the list shows: the last problem, or null. */
    val status: String? = null,
    /** Nothing more can be done automatically (lost, failed); the viewer removes it. */
    val dead: Boolean = false,
    /** [ServerJob.fileRev] of the server file that the part already on the phone came from. */
    val rev: Long = 0L,
)

object PendingJobs {
    fun encode(jobs: List<PendingJob>): String = MiniJson.write(
        jobs.map {
            linkedMapOf<String, Any?>(
                "id" to it.id,
                "channelId" to it.channelId,
                "cc" to it.countryCode,
                "name" to it.name,
                "logo" to it.logo,
                "startedAt" to it.startedAtMs,
                "stopWanted" to it.stopWanted,
                "stopKeepMs" to it.stopKeepMs,
                "recId" to it.recId,
                "status" to it.status,
                "dead" to it.dead,
                "rev" to it.rev,
            )
        },
    )

    /** Never throws: a damaged file simply gives an empty list. */
    fun decode(text: String?): List<PendingJob> {
        if (text.isNullOrBlank()) return emptyList()
        val list = try {
            MiniJson.parse(text) as? List<*>
        } catch (e: MiniJson.ParseException) {
            null
        } ?: return emptyList()
        return list.mapNotNull { item ->
            val m = item as? Map<*, *> ?: return@mapNotNull null
            PendingJob(
                id = m.jsonString("id") ?: return@mapNotNull null,
                channelId = m.jsonString("channelId") ?: "",
                countryCode = m.jsonString("cc") ?: "",
                name = m.jsonString("name") ?: "",
                logo = m.jsonString("logo") ?: "",
                startedAtMs = m.jsonLong("startedAt") ?: 0L,
                stopWanted = m.jsonBool("stopWanted") ?: false,
                stopKeepMs = m.jsonLong("stopKeepMs"),
                recId = m.jsonString("recId"),
                status = m.jsonString("status"),
                dead = m.jsonBool("dead") ?: false,
                rev = m.jsonLong("rev") ?: 0L,
            )
        }
    }
}

/** The result of one [ServerSync.advance] step. */
class SyncResult(
    /** The job as it is now; null = finished and removed (it is a normal recording on the phone now). */
    val job: PendingJob?,
    /** Set when the server is still recording and the viewer has not asked to stop: carry on with it live. */
    val adopt: ServerJob? = null,
    /** A sentence for the viewer (shown once). */
    val notice: String? = null,
)

interface SyncListener {
    /** The job's description changed (for example it now has a [PendingJob.recId]): save it. */
    fun onChange(job: PendingJob)

    fun onProgress(job: PendingJob, bytes: Long, total: Long)
}

/**
 * Brings recordings from the server to the phone, one step at a time; every step can be repeated any number of
 * times, so internet that comes and goes only delays things. A half-finished download is continued where it stopped.
 */
class ServerSync(
    private val api: ServerApi,
    private val store: RecordingStore,
    private val isOnline: () -> Boolean,
    private val isCancelled: (PendingJob) -> Boolean,
    private val listener: SyncListener,
) {
    fun advance(start: PendingJob): SyncResult {
        var p = start
        if (p.dead) return SyncResult(p)
        if (!isOnline()) return SyncResult(p.copy(status = "Waiting for the internet"))

        var sj = try {
            api.get(p.id)
        } catch (e: ServerException) {
            return if (e.status == 404) {
                val kept = salvage(store, p)
                if (kept != null) {
                    SyncResult(null, notice = lostButKept(kept, p.name))
                } else {
                    SyncResult(p.copy(dead = true, status = "The server no longer has this recording (a free server forgets everything when it restarts)"))
                }
            } else {
                SyncResult(p.copy(status = ServerMessages.forError(e)))
            }
        } catch (e: IOException) {
            return SyncResult(p.copy(status = "Waiting for the server"))
        }

        if (p.stopWanted) {
            // The viewer pressed stop while the phone was offline. Also cuts off what the server recorded after that.
            sj = try {
                api.stop(p.id, p.stopKeepMs)
            } catch (e: ServerException) {
                return SyncResult(p.copy(status = ServerMessages.forError(e)))
            } catch (e: IOException) {
                return SyncResult(p.copy(status = "Waiting for the server"))
            }
            p = p.copy(stopWanted = false, stopKeepMs = null)
            listener.onChange(p)
        }

        if (!sj.isFinished) return SyncResult(p, adopt = sj)

        if (sj.state == ServerJob.FAILED || sj.bytes <= 0L) {
            deleteQuietly(p.id)
            val kept = salvage(store, p)
            if (kept != null) return SyncResult(null, notice = lostButKept(kept, p.name))
            return SyncResult(p.copy(dead = true, status = sj.detail ?: "The server could not record this channel"))
        }
        return download(p, sj)
    }

    private fun download(start: PendingJob, sj: ServerJob): SyncResult {
        var p = start
        var rec = p.recId?.let { store.get(it, activeId = it) }
        if (rec != null && p.rev != sj.fileRev) {
            // The server rewrote the file (cut it back) since that part was fetched: it no longer matches. Start again.
            store.delete(rec.id)
            rec = null
        }
        if (rec == null) {
            rec = try {
                store.create(p.channelId, p.countryCode, p.name, p.logo, sj.extension, p.startedAtMs)
            } catch (e: IOException) {
                return SyncResult(p.copy(status = "Could not create the file on the phone: ${e.message}"))
            }
            p = p.copy(recId = rec.id, rev = sj.fileRev)
            listener.onChange(p)
        }
        var offset = store.size(rec)
        if (offset > sj.bytes) offset = 0L // not what the server has: start again
        if (store.freeBytes() < (sj.bytes - offset) + MIN_FREE_BYTES) {
            return SyncResult(p.copy(status = "Not enough space on the phone. Free some space, then tap Download"))
        }
        val result = try {
            store.open(rec, append = offset > 0L).use { out ->
                api.download(p.id, out, offset, { isCancelled(p) }) { done -> listener.onProgress(p, done, sj.bytes) }
            }
        } catch (e: ServerException) {
            return SyncResult(p.copy(status = ServerMessages.forError(e)))
        } catch (e: IOException) {
            return SyncResult(p.copy(status = "The download was interrupted. It continues when the internet is back"))
        }
        if (result.endOffset < sj.bytes) return SyncResult(p.copy(status = "Downloading"))

        store.finish(rec, sj.durationMs, result.endOffset, reasonOf(sj.reason))
        deleteQuietly(p.id)
        return SyncResult(null, notice = "Saved on your phone (Movies/OpenTV): ${p.name}")
    }

    private fun deleteQuietly(id: String) {
        try {
            api.delete(id)
        } catch (e: Exception) {
            // The server removes old recordings by itself.
        }
    }

    companion object {
        private const val MIN_FREE_BYTES = 100L * 1024 * 1024

        /**
         * The server lost the job for good (it restarted, or never had video). What the phone already fetched while the
         * server was recording is a real recording, a valid MPEG-TS from its start: keep it as a normal, finished
         * recording ("Stopped because of an error"). Returns it, or null when nothing was fetched (then the part is removed).
         */
        fun salvage(store: RecordingStore, p: PendingJob): Recording? {
            val id = p.recId ?: return null
            val rec = store.get(id, activeId = id) ?: return null
            val bytes = store.size(rec)
            return store.finish(rec, rec.durationMs, bytes, StopReason.ERROR) // removes it when nothing is in it
        }

        fun lostButKept(rec: Recording, name: String): String =
            "The server lost the rest of $name. The ${RecordingFormat.duration(rec.durationMs)} that was already on your phone was kept (Movies/OpenTV)"

        /** The server's reasons are a little different from the phone's. */
        fun reasonOf(reason: String?): StopReason = when (reason) {
            "USER" -> StopReason.USER
            "PHONE_AWAY" -> StopReason.PHONE_AWAY
            "ENDED" -> StopReason.ENDED
            "NO_DATA" -> StopReason.NO_DATA
            "DISK_FULL" -> StopReason.STORAGE_FULL
            "TIME_LIMIT" -> StopReason.TIME_LIMIT
            "TIMER" -> StopReason.TIMER
            else -> StopReason.ERROR
        }
    }
}
