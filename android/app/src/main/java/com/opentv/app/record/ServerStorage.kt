package com.opentv.app.record

import java.io.IOException

/** What the recorder server holds right now: for the "Server storage" page. */
class ServerStorage(
    /** Every recording on the server, newest first. */
    val files: List<ServerJob>,
    val usedBytes: Long,
    val totalBytes: Long,
) {
    val freeBytes: Long get() = (totalBytes - usedBytes).coerceAtLeast(0L)

    /** How full the server is, from 0 to 1. */
    val usedFraction: Float get() = if (totalBytes > 0L) (usedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f

    /** What "Delete all" removes: the finished recordings. A recording that is still running is left alone. */
    fun deletable(recordingHere: Set<String>): List<ServerJob> = files.filter { it.isFinished && it.id !in recordingHere }

    companion object {
        fun load(api: ServerApi): ServerStorage {
            val info = api.info()
            val files = api.list()
            // An older server only says how much is free.
            val used = if (info.usedBytes >= 0L) info.usedBytes else files.sumOf { it.bytes }
            val total = if (info.totalBytes > 0L) info.totalBytes else used + info.freeBytes
            return ServerStorage(files, used, total)
        }

        /** Deletes [ids] one by one. A recording the server no longer has counts as deleted. */
        fun delete(api: ServerApi, ids: List<String>): DeleteResult {
            val gone = LinkedHashSet<String>()
            var problem: String? = null
            for (id in ids) {
                try {
                    api.delete(id)
                    gone.add(id)
                } catch (e: ServerException) {
                    if (e.status == 404) gone.add(id) else problem = ServerMessages.forError(e)
                } catch (e: IOException) {
                    problem = "Could not reach the server. Try again when the internet is back"
                    break
                }
            }
            return DeleteResult(gone, problem)
        }
    }
}

class DeleteResult(
    /** The ids that are no longer on the server. */
    val deleted: Set<String>,
    /** What did not work, as a sentence for the viewer; null when everything did. */
    val problem: String?,
)

/** The page's content, or why it could not be read. */
class StorageAnswer(val storage: ServerStorage?, val problem: String?)
