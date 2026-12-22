package com.opentv.app.record

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.URI
import java.nio.file.Files

/** A server holding one finished file. [breakAfter] makes the first download die after that many bytes. */
private class FileServer(var data: ByteArray) : ServerApi {
    var job: ServerJob = fakeJob(state = ServerJob.DONE, reason = "USER", durationMs = 90_000, bytes = data.size.toLong())
    var getError: Exception? = null
    var stopError: Exception? = null
    var breakAfter = -1
    var cancelAfter = -1
    val calls = ArrayList<String>()
    val rangeStarts = ArrayList<Long>()
    var stopKeep: Long? = null
    var stoppedJob: ServerJob? = null

    override fun info() = ServerInfo(1L, 0, 2)
    override fun create(request: ServerRequest): ServerJob = throw UnsupportedOperationException()
    override fun get(id: String): ServerJob {
        calls += "get"
        getError?.let { throw it }
        return job
    }
    override fun stop(id: String, keepMs: Long?): ServerJob {
        calls += "stop"
        stopError?.let { throw it }
        stopKeep = keepMs
        job = stoppedJob ?: fakeJob(state = ServerJob.DONE, reason = "USER", durationMs = 90_000, bytes = data.size.toLong())
        return job
    }
    override fun delete(id: String) {
        calls += "delete"
    }
    override fun download(id: String, out: OutputStream, from: Long, cancelled: () -> Boolean, progress: (Long) -> Unit): DownloadResult {
        calls += "download"
        rangeStarts += from
        var offset = from
        var sentNow = 0
        while (offset < data.size) {
            if (cancelAfter >= 0 && sentNow >= cancelAfter) return DownloadResult(offset, data.size.toLong())
            if (breakAfter >= 0 && sentNow >= breakAfter) {
                breakAfter = -1
                throw IOException("connection reset")
            }
            val n = minOf(1000, data.size - offset.toInt())
            out.write(data, offset.toInt(), n)
            offset += n
            sentNow += n
            progress(offset)
        }
        return DownloadResult(offset, data.size.toLong())
    }
}

class ServerSyncTest {
    private lateinit var dir: File
    private lateinit var media: File
    private lateinit var store: RecordingStore
    private var online = true
    private var cancelled = false
    private var freeBytes = Long.MAX_VALUE / 2
    private val changes = ArrayList<PendingJob>()
    private val progress = ArrayList<Long>()
    private val data = ByteArray(10_000) { (it % 253).toByte() }

    private val pending = PendingJob("job1", "ZeeBangla.in", "IN", "Zee Bangla", "https://logo/z.png", 1_800_000_000_000L)

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("sync-test").toFile()
        media = File(dir, "Movies/OpenTV")
        val files = FileBackend(media)
        val backend = object : MediaBackend by files {
            override fun freeBytes(): Long = freeBytes
        }
        store = RecordingStore(File(dir, "meta"), backend)
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun sync(api: ServerApi) = ServerSync(
        api, store, { online }, { cancelled },
        object : SyncListener {
            override fun onChange(job: PendingJob) {
                changes += job
            }
            override fun onProgress(job: PendingJob, bytes: Long, total: Long) {
                progress += bytes
            }
        },
    )

    @Test
    fun bringsAFinishedRecordingToThePhoneAndTidiesTheServer() {
        val api = FileServer(data)
        val r = sync(api).advance(pending)
        assertNull("nothing left to track", r.job)
        assertTrue(r.notice!!.startsWith("Saved on your phone"))
        assertTrue(r.notice!!.contains("Zee Bangla"))
        val rec = store.list().single()
        assertEquals(RecordingState.DONE, rec.state)
        assertEquals(10_000L, rec.bytes)
        assertEquals(90_000L, rec.durationMs)
        assertEquals("USER", rec.reason)
        assertEquals("ZeeBangla.in", rec.channelId)
        assertEquals(pending.startedAtMs, rec.startedAtMs)
        assertArrayEquals(data, File(URI(rec.location)).readBytes())
        assertEquals("the server's copy is removed", "delete", api.calls.last())
        assertTrue(progress.isNotEmpty() && progress.last() == 10_000L)
    }

    @Test
    fun aBrokenConnectionContinuesWhereItStoppedNotFromTheStart() {
        val api = FileServer(data)
        api.breakAfter = 4000
        val first = sync(api).advance(pending)
        val kept = first.job!!
        assertNotNull("remembers the file it is filling", kept.recId)
        assertEquals("The download was interrupted. It continues when the internet is back", kept.status)
        assertFalse(kept.dead)
        assertFalse(api.calls.contains("delete"))
        val partial = File(URI(store.get(kept.recId!!, activeId = kept.recId)!!.location)).length()
        assertEquals(4000L, partial)

        val second = sync(api).advance(kept)
        assertNull(second.job)
        assertEquals(listOf(0L, 4000L), api.rangeStarts)
        val rec = store.list().single()
        assertArrayEquals("the file is whole and in order", data, File(URI(rec.location)).readBytes())
    }

    @Test
    fun aRestartedAppResumesFromTheSavedDescription() {
        val api = FileServer(data)
        api.breakAfter = 3000
        val kept = sync(api).advance(pending).job!!
        val reloaded = PendingJobs.decode(PendingJobs.encode(listOf(kept))).single()
        assertEquals(kept, reloaded)
        sync(api).advance(reloaded)
        assertEquals(1, store.list().size)
        assertEquals(10_000L, store.list().single().bytes)
    }

    @Test
    fun aLocalFileLargerThanTheServersStartsAgain() {
        val api = FileServer(data)
        val rec = store.create(pending.channelId, "IN", "Zee Bangla", "", "ts", pending.startedAtMs)
        store.open(rec).use { it.write(ByteArray(50_000) { 7 }) }
        sync(api).advance(pending.copy(recId = rec.id))
        assertEquals(listOf(0L), api.rangeStarts)
        assertArrayEquals(data, File(URI(store.list().single().location)).readBytes())
    }

    @Test
    fun cancellingLeavesThePartDownloadForLater() {
        val api = FileServer(data)
        api.cancelAfter = 2000
        cancelled = true
        val r = sync(api).advance(pending)
        assertEquals("Downloading", r.job!!.status)
        assertFalse(api.calls.contains("delete"))
        assertNotNull(r.job!!.recId)
    }

    @Test
    fun nothingHappensWithoutInternet() {
        val api = FileServer(data)
        online = false
        val r = sync(api).advance(pending)
        assertEquals("Waiting for the internet", r.job!!.status)
        assertTrue(api.calls.isEmpty())
        assertFalse(r.job!!.dead)
    }

    @Test
    fun aServerThatForgotTheJobMakesItDead() {
        val api = FileServer(data)
        api.getError = ServerException(404, "not_found", null)
        val r = sync(api).advance(pending)
        assertTrue(r.job!!.dead)
        assertTrue(r.job!!.status!!.contains("no longer has"))
        // and a dead job is left alone afterwards
        api.calls.clear()
        assertTrue(sync(api).advance(r.job!!).job!!.dead)
        assertTrue(api.calls.isEmpty())
    }

    /** A recording that the phone has already fetched part of (while the server was still recording). */
    private fun partOnThePhone(bytes: Int, durationMs: Long): PendingJob {
        val rec = store.create(pending.channelId, pending.countryCode, pending.name, pending.logo, "ts", pending.startedAtMs)
        store.open(rec, append = false).use { it.write(data, 0, bytes) }
        store.update(rec, durationMs, bytes.toLong())
        return pending.copy(recId = rec.id)
    }

    @Test
    fun aServerThatForgotTheJobDoesNotTakeWhatWasAlreadyFetchedAway() {
        val api = FileServer(data)
        api.getError = ServerException(404, "not_found", null)
        val p = partOnThePhone(4_000, 40_000L)
        val r = sync(api).advance(p)
        assertNull("nothing is left to do for this job", r.job)
        assertTrue(r.notice!!.contains("was already on your phone was kept"))
        val kept = store.list().single()
        assertEquals(RecordingState.DONE, kept.state)
        assertEquals(4_000L, kept.bytes)
        assertEquals(40_000L, kept.durationMs)
        assertEquals(StopReason.ERROR.name, kept.reason)
        assertArrayEquals(data.copyOf(4_000), File(URI(kept.location)).readBytes())
    }

    @Test
    fun aForgottenJobWhoseFetchedPartIsEmptyIsStillDead() {
        val api = FileServer(data)
        api.getError = ServerException(404, "not_found", null)
        val p = partOnThePhone(0, 0L)
        val r = sync(api).advance(p)
        assertTrue(r.job!!.dead)
        assertTrue("an empty part is not kept", store.list().isEmpty())
    }

    @Test
    fun troubleReachingTheServerIsOnlyWaiting() {
        val api = FileServer(data)
        api.getError = IOException("timeout")
        assertEquals("Waiting for the server", sync(api).advance(pending).job!!.status)
        api.getError = ServerException(503, "http_503", null)
        val r = sync(api).advance(pending)
        assertFalse(r.job!!.dead)
        assertEquals("The server answered with an error (503)", r.job!!.status)
        api.getError = ServerException(401, "unauthorized", null)
        assertEquals(ServerMessages.UNAUTHORIZED, sync(api).advance(pending).job!!.status)
    }

    @Test
    fun aStillRunningJobIsHandedBackToBeContinuedLive() {
        val api = FileServer(data)
        api.job = fakeJob(durationMs = 5000, bytes = 1000)
        val r = sync(api).advance(pending)
        assertNotNull(r.adopt)
        assertEquals("job1", r.adopt!!.id)
        assertNotNull(r.job)
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun aStopThatWaitedForTheInternetIsDeliveredFirstThenDownloaded() {
        val api = FileServer(data)
        api.job = fakeJob(durationMs = 5000, bytes = 1000) // still running
        api.stoppedJob = fakeJob(state = ServerJob.DONE, reason = "USER", durationMs = 61_000, bytes = 10_000)
        val r = sync(api).advance(pending.copy(stopWanted = true, stopKeepMs = 61_000))
        assertEquals(61_000L, api.stopKeep)
        assertNull(r.job)
        assertEquals(listOf("get", "stop", "download", "delete"), api.calls)
        assertTrue("the saved description no longer asks for a stop", changes.any { !it.stopWanted && it.stopKeepMs == null })
    }

    @Test
    fun aFailedOrEmptyJobIsDeadAndRemovedFromTheServer() {
        val failed = FileServer(data)
        failed.job = fakeJob(state = ServerJob.FAILED, reason = "NO_DATA", detail = "The channel sent no video", bytes = 0)
        val r = sync(failed).advance(pending)
        assertTrue(r.job!!.dead)
        assertEquals("The channel sent no video", r.job!!.status)
        assertTrue(failed.calls.contains("delete"))

        val empty = FileServer(ByteArray(0))
        empty.job = fakeJob(state = ServerJob.DONE, reason = "USER", bytes = 0)
        val r2 = sync(empty).advance(pending)
        assertTrue(r2.job!!.dead)
        assertEquals("The server could not record this channel", r2.job!!.status)
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun notEnoughSpaceIsSaidAndNothingIsDeletedOnTheServer() {
        val api = FileServer(data)
        freeBytes = 1000L
        val r = sync(api).advance(pending)
        assertTrue(r.job!!.status!!.startsWith("Not enough space"))
        assertFalse(r.job!!.dead)
        assertFalse(api.calls.contains("download"))
        assertFalse(api.calls.contains("delete"))
        // later, with room, the same job completes
        freeBytes = Long.MAX_VALUE / 2
        assertNull(sync(api).advance(r.job!!).job)
    }

    @Test
    fun theServersReasonShowsUpOnTheSavedRecording() {
        val api = FileServer(data)
        api.job = fakeJob(state = ServerJob.DONE, reason = "PHONE_AWAY", durationMs = 31 * 60_000L, bytes = 10_000)
        sync(api).advance(pending)
        val rec = store.list().single()
        assertEquals("PHONE_AWAY", rec.reason)
        assertEquals("The phone was offline for more than 30 minutes", RecordingFormat.note(rec))
        assertEquals(StopReason.USER, ServerSync.reasonOf("USER"))
        assertEquals(StopReason.ENDED, ServerSync.reasonOf("ENDED"))
        assertEquals(StopReason.NO_DATA, ServerSync.reasonOf("NO_DATA"))
        assertEquals(StopReason.STORAGE_FULL, ServerSync.reasonOf("DISK_FULL"))
        assertEquals(StopReason.TIME_LIMIT, ServerSync.reasonOf("TIME_LIMIT"))
        assertEquals(StopReason.ERROR, ServerSync.reasonOf("RESTART"))
        assertEquals(StopReason.ERROR, ServerSync.reasonOf(null))
    }

    @Test
    fun pendingJobsSurviveTheSavedFile() {
        val jobs = listOf(
            pending,
            PendingJob("j2", "atn.bd", "BD", "এটিএন বাংলা \"লাইভ\"", "", 5L, true, 61_000L, "rec-2", "Waiting", true, 3L),
        )
        assertEquals(jobs, PendingJobs.decode(PendingJobs.encode(jobs)))
        assertTrue(PendingJobs.decode(null).isEmpty())
        assertTrue(PendingJobs.decode("").isEmpty())
        assertTrue(PendingJobs.decode("not json {").isEmpty())
        assertTrue(PendingJobs.decode("{\"a\":1}").isEmpty())
        // entries without an id are skipped, the rest is kept
        assertEquals(listOf("ok"), PendingJobs.decode("[{\"name\":\"x\"},3,{\"id\":\"ok\"}]").map { it.id })
    }
}
