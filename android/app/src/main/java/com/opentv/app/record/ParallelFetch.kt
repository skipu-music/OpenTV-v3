package com.opentv.app.record

import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Brings the bytes [from, until) of a file with several connections at once. One connection to a far-away server is
 * often much slower than the phone's internet; several side by side are not.
 *
 * The range is cut into pieces of [piece] bytes and [ways] of them are fetched at a time. They are written into [out]
 * strictly in order, so what is on the phone is always the unbroken beginning of the file and an interrupted download
 * goes on from its end, exactly as with one connection. At most [ways] pieces are held in memory.
 */
object ParallelFetch {
    const val PIECE = 2 * 1024 * 1024
    const val WAYS = 4

    /**
     * [fetch] returns exactly the bytes [start, end); it must give up (throw) soon after `stop()` turns true.
     * Returns how far the file is written. A failure of any piece is thrown, after everything before it was written.
     */
    fun run(
        from: Long,
        until: Long,
        out: OutputStream,
        cancelled: () -> Boolean,
        progress: (Long) -> Unit,
        piece: Int = PIECE,
        ways: Int = WAYS,
        fetch: (start: Long, end: Long, stop: () -> Boolean) -> ByteArray,
    ): Long {
        val stopped = AtomicBoolean(false)
        val pool = Executors.newFixedThreadPool(ways) { job -> Thread(job, "opentv-download").apply { isDaemon = true } }
        val pending = ArrayDeque<Future<ByteArray>>()
        var next = from
        var written = from
        try {
            while (written < until && !cancelled()) {
                while (pending.size < ways && next < until) {
                    val start = next
                    val end = minOf(start + piece, until)
                    pending.addLast(pool.submit<ByteArray> { fetch(start, end) { stopped.get() } })
                    next = end
                }
                val data = await(pending.first(), cancelled) ?: break
                pending.removeFirst()
                out.write(data)
                written += data.size
                progress(written)
            }
            return written
        } finally {
            stopped.set(true)
            pool.shutdownNow()
        }
    }

    /** The piece, or null if the download was called off while waiting for it. */
    private fun await(piece: Future<ByteArray>, cancelled: () -> Boolean): ByteArray? {
        while (true) {
            try {
                return piece.get(200L, TimeUnit.MILLISECONDS)
            } catch (e: TimeoutException) {
                if (cancelled()) return null
            } catch (e: ExecutionException) {
                val cause = e.cause
                if (cause is IOException) throw cause
                if (cause is ServerException) throw cause
                throw IOException("the download failed", cause)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
        }
    }
}
