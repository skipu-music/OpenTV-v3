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

/** A server whose file is still growing: [data] is what it has so far. */
private class GrowingServer(var data: ByteArray) : ServerApi {
    var job: ServerJob = fakeJob(bytes = data.size.toLong())
    val rangeStarts = ArrayList<Long>()
    var breakAfter = -1
    var failWith: Exception? = null

    override fun info() = ServerInfo(1L, 0, 2)
    override fun create(request: ServerRequest): ServerJob = throw UnsupportedOperationException()
    override fun get(id: String): ServerJob = job
    override fun stop(id: String, keepMs: Long?): ServerJob = job
    override fun delete(id: String) {}
    override fun download(id: String, out: OutputStream, from: Long, cancelled: () -> Boolean, progress: (Long) -> Unit): DownloadResult {
        failWith?.let { throw it }
        rangeStarts += from
        var offset = from
        var sentNow = 0
        while (offset < data.size) {
            if (cancelled()) return DownloadResult(offset, data.size.toLong())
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

class ServerTailTest {
    private lateinit var dir: File
    private lateinit var store: RecordingStore
    private var online = true
    private var freeBytes = Long.MAX_VALUE / 2
    private val changes = ArrayList<PendingJob>()
    private val progress = ArrayList<Pair<Long, Long>>()
    private val all = ByteArray(10_000) { (it % 251).toByte() }

    private val pending = PendingJob("job1", "ZeeBangla.in", "IN", "Zee Bangla", "https://logo/z.png", 1_800_000_000_000L)

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("tail-test").toFile()
        val files = FileBackend(File(dir, "Movies/OpenTV"))
        val backend = object : MediaBackend by files {
            override fun freeBytes(): Long = freeBytes
        }
        store = RecordingStore(File(dir, "meta"), backend)
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private var allowed = true

    private fun tail(api: ServerApi, mayFetch: (String) -> Boolean = { allowed }) = ServerTail(
        api, store, { online },
        onChange = { changes += it },
        onProgress = { onPhone, onServer -> progress += onPhone to onServer },
        mayFetch = mayFetch,
    )

    @Test
    fun aPausedDownloadFetchesNothingAndCarriesOnWhenResumed() {
        val api = GrowingServer(all.copyOf(4_000))
        allowed = false
        val held = tail(api).step(pending, api.job, { false })
        assertEquals(null, held.job.recId)
        assertTrue("nothing was asked from the server", api.rangeStarts.isEmpty())
        allowed = true
        val step = tail(api).step(held.job, api.job, { false })
        assertArrayEquals(all.copyOf(4_000), local(step.job))
        allowed = false
        api.data = all
        api.job = fakeJob(bytes = all.size.toLong())
        tail(api).step(step.job, api.job, { false })
        assertArrayEquals("what is there stays, nothing is added", all.copyOf(4_000), local(step.job))
        allowed = true
        tail(api).step(step.job, api.job, { false })
        assertArrayEquals(all, local(step.job))
        assertEquals(listOf(0L, 4_000L), api.rangeStarts)
    }

    @Test
    fun pausingDuringARoundStopsItAtOnce() {
        val api = GrowingServer(all)
        var asked = 0
        // allowed for the check at the start and for the first two pieces, then the viewer presses Pause
        val step = tail(api) { asked++ < 3 }.step(pending, api.job, { false })
        assertFalse(step.more)
        assertArrayEquals(all.copyOf(2_000), local(step.job))
    }

    private fun local(p: PendingJob): ByteArray = File(URI(store.get(p.recId!!, activeId = p.recId)!!.location)).readBytes()

    @Test
    fun theFirstRoundCreatesTheRecordingAndFetchesWhatTheServerHas() {
        val api = GrowingServer(all.copyOf(4_000))
        val step = tail(api).step(pending, api.job, { false })
        val p = step.job
        assertNotNull("the recording got an id", p.recId)
        assertEquals(listOf(p), changes)
        assertFalse(step.more)
        assertArrayEquals(all.copyOf(4_000), local(p))
        assertEquals(4_000L to 4_000L, progress.last())
        assertEquals("it is a recording in progress, not a finished one", RecordingState.RECORDING, store.get(p.recId!!, activeId = p.recId)!!.state)
    }

    @Test
    fun theLengthOfThePartIsNotedSoThatAKeptPartHasADuration() {
        val api = GrowingServer(all.copyOf(4_000))
        api.job = fakeJob(durationMs = 40_000, bytes = 4_000)
        val p = tail(api).step(pending, api.job, { false }).job
        assertEquals(40_000L, store.get(p.recId!!, activeId = p.recId)!!.durationMs)
        // the server has 20 s more (2000 bytes); the connection dies after the first 1000 of them
        api.data = all.copyOf(6_000)
        api.job = fakeJob(durationMs = 60_000, bytes = 6_000)
        api.breakAfter = 1_000
        val q = tail(api).step(p, api.job, { false }).job
        assertEquals("5000 of 6000 bytes = 50 s", 50_000L, store.get(q.recId!!, activeId = q.recId)!!.durationMs)
    }

    @Test
    fun laterRoundsFetchOnlyWhatIsNewAndNothingWhenThereIsNothing() {
        val api = GrowingServer(all.copyOf(3_000))
        val t = tail(api)
        var p = t.step(pending, api.job, { false }).job
        api.data = all.copyOf(7_000)
        api.job = fakeJob(bytes = 7_000)
        p = t.step(p, api.job, { false }).job
        assertEquals(listOf(0L, 3_000L), api.rangeStarts)
        assertArrayEquals(all.copyOf(7_000), local(p))
        // nothing new: no request at all
        val before = api.rangeStarts.size
        val again = t.step(p, api.job, { false })
        assertEquals(before, api.rangeStarts.size)
        assertFalse(again.more)
        assertEquals("the description only changed once (the id)", 1, changes.size)
    }

    @Test
    fun aLongCatchUpComesInSlicesAndSaysThereIsMore() {
        val big = ByteArray(10 * 1024 * 1024) { (it % 249).toByte() }
        val api = GrowingServer(big)
        api.job = fakeJob(bytes = big.size.toLong())
        val t = tail(api)
        var p = pending
        var rounds = 0
        var more = true
        while (more) {
            val step = t.step(p, api.job, { false })
            p = step.job
            more = step.more
            rounds++
            assertTrue(rounds < 10)
        }
        assertTrue("several rounds, each with a limited slice", rounds >= 3)
        assertEquals(big.size.toLong(), store.size(store.get(p.recId!!, activeId = p.recId)!!))
        assertTrue(api.rangeStarts.zipWithNext().all { (a, b) -> b - a <= ServerTail.SLICE_BYTES + 64 * 1024 })
    }

    @Test
    fun withoutInternetNothingHappens() {
        online = false
        val api = GrowingServer(all)
        val step = tail(api).step(pending, api.job, { false })
        assertNull(step.job.recId)
        assertTrue(api.rangeStarts.isEmpty() && changes.isEmpty() && store.list().isEmpty())
    }

    @Test
    fun aBrokenConnectionKeepsWhatArrivedAndTheNextRoundContinuesThere() {
        val api = GrowingServer(all.copyOf(6_000))
        api.breakAfter = 2_000
        val t = tail(api)
        var p = t.step(pending, api.job, { false }).job        // dies after 2000 bytes: not an exception for the caller
        val got = local(p).size
        assertEquals(2_000, got)
        p = t.step(p, api.job, { false }).job
        assertEquals(listOf(0L, 2_000L), api.rangeStarts)
        assertArrayEquals(all.copyOf(6_000), local(p))
    }

    @Test
    fun theServerRewritingItsFileMakesItStartAgainWithTheNewOne() {
        val api = GrowingServer(all.copyOf(5_000))
        val t = tail(api)
        var p = t.step(pending, api.job, { false }).job
        // the server cut the recording back: a different file with a new revision
        val rewritten = ByteArray(3_000) { (255 - it % 200).toByte() }
        api.data = rewritten
        api.job = fakeJob(bytes = 3_000, fileRev = 1)
        p = t.step(p, api.job, { false }).job
        assertEquals(1L, p.rev)
        // (the id is built from the channel and the start time, so the new recording may well carry the same id)
        assertArrayEquals(rewritten, local(p))
        assertEquals(1, store.list().size)
    }

    @Test
    fun noRoomOnThePhoneLeavesItForLaterWithoutTroubleForTheServer() {
        val api = GrowingServer(all)
        val t = tail(api)
        val p = t.step(pending, api.job, { false }).job
        freeBytes = 1_000L
        api.data = all + ByteArray(10_000) // the server has more, but the phone has no room for it
        api.job = fakeJob(bytes = 20_000)
        val before = api.rangeStarts.size
        val step = t.step(p, api.job, { false })
        assertEquals(before, api.rangeStarts.size)
        assertFalse(step.more)
        assertFalse(step.job.dead)
    }

    @Test
    fun cancellingStopsTheFetchSoon() {
        val api = GrowingServer(all)
        val step = tail(api).step(pending, api.job, { true })
        assertFalse(step.more)
        assertTrue(store.size(store.get(step.job.recId!!, activeId = step.job.recId)!!) < all.size)
    }

    @Test
    fun serverTroubleAndFinishedJobsAreNotTheTailsBusiness() {
        val api = GrowingServer(all)
        api.failWith = ServerException(404, "not_found", "no such job")
        assertFalse(tail(api).step(pending, api.job, { false }).more)
        api.failWith = null
        // a finished job is left to ServerSync
        val done = fakeJob(state = ServerJob.DONE, reason = "USER", bytes = all.size.toLong())
        val calls = api.rangeStarts.size
        tail(api).step(pending, done, { false })
        assertEquals(calls, api.rangeStarts.size)
        // a dead job is left alone, too
        tail(api).step(pending.copy(dead = true), api.job, { false })
        assertEquals(calls, api.rangeStarts.size)
    }

    @Test
    fun whatTheTailFetchedIsCompletedByTheSyncAtTheEnd() {
        val api = GrowingServer(all.copyOf(4_000))
        val t = tail(api)
        val p = t.step(pending, api.job, { false }).job
        // the recording ended with the full file on the server
        api.data = all
        val finished = fakeJob(state = ServerJob.DONE, reason = "USER", durationMs = 90_000, bytes = all.size.toLong())
        api.job = finished
        val sync = ServerSync(api, store, { true }, { false }, object : SyncListener {
            override fun onChange(job: PendingJob) {}
            override fun onProgress(job: PendingJob, bytes: Long, total: Long) {}
        })
        val r = sync.advance(p)
        assertNull(r.job)
        val rec = store.list().single()
        assertEquals(RecordingState.DONE, rec.state)
        assertArrayEquals(all, File(URI(rec.location)).readBytes())
        assertEquals("the end continued after the part that was already there", 4_000L, api.rangeStarts.last())
    }

    @Test
    fun theSyncStartsAgainWhenTheServerRewroteTheFileAfterThePartWasFetched() {
        val api = GrowingServer(all.copyOf(4_000))
        val p = tail(api).step(pending, api.job, { false }).job
        val cut = ByteArray(2_500) { (it % 97).toByte() }
        api.data = cut
        api.job = fakeJob(state = ServerJob.DONE, reason = "USER", durationMs = 5_000, bytes = 2_500, fileRev = 1)
        val sync = ServerSync(api, store, { true }, { false }, object : SyncListener {
            override fun onChange(job: PendingJob) {}
            override fun onProgress(job: PendingJob, bytes: Long, total: Long) {}
        })
        assertNull(sync.advance(p).job)
        val rec = store.list().single()
        assertArrayEquals(cut, File(URI(rec.location)).readBytes())
        assertEquals(0L, api.rangeStarts.last())
    }
}
