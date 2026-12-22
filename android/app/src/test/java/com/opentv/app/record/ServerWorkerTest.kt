package com.opentv.app.record

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.OutputStream

fun fakeJob(
    id: String = "job1",
    state: String = ServerJob.RECORDING,
    reason: String? = null,
    detail: String? = null,
    durationMs: Long = 0L,
    bytes: Long = 0L,
    awayLeftMs: Long? = 30 * 60_000L,
    stopAfterMs: Long? = null,
    awayLimitMs: Long = 30 * 60_000L,
    fileRev: Long = 0L,
) = ServerJob(
    id, state, reason, detail, durationMs, bytes, awayLimitMs,
    if (state == ServerJob.DONE || state == ServerJob.FAILED) null else awayLeftMs, "ts",
    stopAfterMs = stopAfterMs, fileRev = fileRev,
)

/** A scripted server: every call goes to a lambda the test can change. */
class FakeApi : ServerApi {
    var onCreate: () -> ServerJob = { fakeJob() }
    var onGet: (Int) -> ServerJob = { fakeJob() }
    var onStop: (Long?) -> ServerJob = { fakeJob(state = ServerJob.DONE, reason = "USER", bytes = 10) }
    var onDownload: (Long, OutputStream) -> DownloadResult = { from, _ -> DownloadResult(from, from) }
    val calls = ArrayList<String>()
    var getCount = 0
    var createCount = 0
    var stopKeep: Long? = null

    override fun info() = ServerInfo(1L, 0, 2)
    override fun create(request: ServerRequest): ServerJob {
        calls += "create"
        createCount++
        return onCreate()
    }
    override fun get(id: String): ServerJob {
        calls += "get"
        return onGet(getCount++)
    }
    override fun stop(id: String, keepMs: Long?): ServerJob {
        calls += "stop"
        stopKeep = keepMs
        return onStop(keepMs)
    }
    override fun delete(id: String) {
        calls += "delete"
    }
    var onSetPaused: (Boolean) -> ServerJob = { p -> fakeJob().let { ServerJob(it.id, it.state, null, null, 0, 0, it.awayLimitMs, it.awayLeftMs, "ts", 0L, 0L, p, false) } }
    val pauseCalls = ArrayList<Boolean>()
    override fun setPaused(id: String, paused: Boolean): ServerJob {
        calls += if (paused) "pause" else "resume"
        pauseCalls += paused
        return onSetPaused(paused)
    }
    override fun download(id: String, out: OutputStream, from: Long, cancelled: () -> Boolean, progress: (Long) -> Unit): DownloadResult {
        calls += "download@$from"
        return onDownload(from, out)
    }
}

class ServerWorkerTest {
    private val request = ServerRequest("https://x/y.m3u8", "SAME", 720, "Zee Bangla", "zee")

    private class Seen {
        val phases = ArrayList<ServerPhase>()
        val awayLeft = ArrayList<Long?>()
        var created: ServerJob? = null
    }

    private class Setup(val api: FakeApi, val clock: FakeClock = FakeClock()) {
        val seen = Seen()
        var online: () -> Boolean = { true }
        var cancelAt = Long.MAX_VALUE
        var wallStart = 1_000_000_000L
        var wantPaused: () -> Boolean = { false }
        var pauseUnsupported = 0
        var tail: LiveFetch? = null

        fun worker() = ServerWorker(
            api, clock, { wallStart + clock.t }, { online() }, { clock.t >= cancelAt },
            object : ServerListener {
                override fun onCreated(job: ServerJob) {
                    seen.created = job
                }
                override fun onUpdate(phase: ServerPhase, job: ServerJob?, awayLeftMs: Long?) {
                    seen.phases += phase
                    seen.awayLeft += awayLeftMs
                }
                override fun onPauseUnsupported() {
                    pauseUnsupported++
                }
            },
            { wantPaused() },
            tail,
        )
    }

    @Test
    fun recordsUntilTheViewerStopsThenStopsTheServer() {
        val s = Setup(FakeApi())
        s.cancelAt = 2 * 60_000L
        val r = s.worker().run(request, s.wallStart)
        assertEquals(LiveResult.How.STOPPED, r.how)
        assertEquals("job1", s.seen.created?.id)
        assertEquals(ServerJob.DONE, r.job?.state)
        assertNull("a stop that arrives at once needs no trimming", s.api.stopKeep)
        assertTrue("it told the server again and again that the phone is there", s.api.getCount >= 6)
        assertTrue(s.api.calls.first() == "create" && s.api.calls.last() == "stop")
        assertEquals(ServerPhase.STARTING, s.seen.phases.first())
        assertTrue(s.seen.phases.drop(1).all { it == ServerPhase.RECORDING })
    }

    @Test
    fun phoneGoingOfflineChangesNothingForTheRecordingAndCountsDown() {
        val api = FakeApi()
        val s = Setup(api)
        // offline from minute 1 to minute 11
        s.online = { s.clock.t !in 60_000L until 11 * 60_000L }
        api.onGet = { _ ->
            if (!s.online()) throw IOException("no route to host")
            fakeJob(awayLeftMs = 30 * 60_000L)
        }
        s.cancelAt = 20 * 60_000L
        val r = s.worker().run(request, s.wallStart)
        assertEquals(LiveResult.How.STOPPED, r.how)
        val offline = s.seen.awayLeft.indices.filter { s.seen.phases[it] == ServerPhase.OFFLINE }
        assertTrue("it noticed being offline", offline.size > 10)
        val lefts = offline.map { s.seen.awayLeft[it]!! }
        assertEquals("countdown never goes up", lefts.sortedDescending(), lefts)
        assertTrue("countdown runs from about 30 minutes", lefts.first() in 25 * 60_000L..30 * 60_000L)
        assertTrue("and down to about 20 minutes after 10 offline minutes", lefts.last() in 18 * 60_000L..21 * 60_000L)
        assertEquals("it is back to normal when the internet returns", ServerPhase.RECORDING, s.seen.phases.last())
    }

    @Test
    fun withAStopTimeTheServerDoesNotGiveUpOnAnAbsentPhoneAndNoCountdownIsShown() {
        val api = FakeApi()
        val s = Setup(api)
        val stopTime = 3_600_000L
        api.onCreate = { fakeJob(stopAfterMs = stopTime, awayLimitMs = 0L, awayLeftMs = null) }
        // offline from minute 1 to minute 45: well past the 30 minutes that applied before a stop time was set
        s.online = { s.clock.t !in 60_000L until 45 * 60_000L }
        api.onGet = { _ ->
            if (!s.online()) throw IOException("offline") else fakeJob(stopAfterMs = stopTime, awayLimitMs = 0L, awayLeftMs = null)
        }
        s.cancelAt = 50 * 60_000L
        val r = s.worker().run(request, s.wallStart)
        assertEquals(LiveResult.How.STOPPED, r.how)
        val offline = s.seen.awayLeft.indices.filter { s.seen.phases[it] == ServerPhase.OFFLINE }
        assertTrue("it noticed being offline", offline.size > 10)
        assertTrue("no countdown: the stop time rules", offline.all { s.seen.awayLeft[it] == null })
        assertEquals("it is back to normal when the internet returns", ServerPhase.RECORDING, s.seen.phases.last())
    }

    @Test
    fun theFileIsFetchedOnEveryRoundWhileTheServerRecordsAndTheViewerStopsItOnTime() {
        val api = FakeApi()
        val s = Setup(api)
        val seenAt = ArrayList<Long>()
        val states = ArrayList<String>()
        s.tail = LiveFetch { job, _ ->
            seenAt += s.clock.t
            states += job.state
            false
        }
        api.onGet = { n -> fakeJob(bytes = 1_000L * n) }
        s.cancelAt = 60_000L
        val r = s.worker().run(request, s.wallStart)
        assertEquals(LiveResult.How.STOPPED, r.how)
        assertTrue("about every 5 seconds, not every 15 (${seenAt.size} rounds)", seenAt.size in 10..13)
        assertTrue(states.all { it == ServerJob.RECORDING })
        assertTrue("the sign of life (get) comes before every fetch", api.getCount >= seenAt.size)
    }

    @Test
    fun whenMoreIsWaitingTheNextRoundStartsAtOnce() {
        val api = FakeApi()
        val s = Setup(api)
        val seenAt = ArrayList<Long>()
        var left = 3
        s.tail = LiveFetch { _, _ ->
            seenAt += s.clock.t
            left-- > 0
        }
        s.cancelAt = 30_000L
        s.worker().run(request, s.wallStart)
        assertTrue("three rounds that found more behind them, then the fourth, all at the same moment", seenAt.size >= 5)
        assertEquals(seenAt[0], seenAt[1])
        assertEquals(seenAt[0], seenAt[2])
        assertEquals(seenAt[0], seenAt[3])
        assertEquals("then it waits again", ServerWorker.TAIL_BEAT_MS, seenAt[4] - seenAt[3])
    }

    @Test
    fun aFetchThatBreaksDoesNotEndTheRecording() {
        val api = FakeApi()
        val s = Setup(api)
        var calls = 0
        s.tail = LiveFetch { _, _ ->
            calls++
            throw IllegalStateException("disk exploded")
        }
        s.cancelAt = 30_000L
        val r = s.worker().run(request, s.wallStart)
        assertEquals(LiveResult.How.STOPPED, r.how)
        assertTrue(calls >= 3)
    }

    @Test
    fun returningWithinThirtyMinutesKeepsRecordingUntilStopped() {
        val api = FakeApi()
        val s = Setup(api)
        s.online = { s.clock.t !in 60_000L until 25 * 60_000L }
        api.onGet = { _ -> if (!s.online()) throw IOException("offline") else fakeJob(durationMs = s.clock.t, bytes = s.clock.t) }
        s.cancelAt = 40 * 60_000L
        val r = s.worker().run(request, s.wallStart)
        assertEquals(LiveResult.How.STOPPED, r.how)
        assertTrue("still recording after the return", api.calls.last() == "stop")
    }

    @Test
    fun serverGivingUpBecausePhoneWasAwayTooLongIsReportedWhenThePhoneReturns() {
        val api = FakeApi()
        val s = Setup(api)
        s.online = { s.clock.t !in 60_000L until 50 * 60_000L }
        api.onGet = { _ ->
            when {
                !s.online() -> throw IOException("offline")
                s.clock.t < 60_000L -> fakeJob()
                else -> fakeJob(state = ServerJob.DONE, reason = "PHONE_AWAY", durationMs = 31 * 60_000L, bytes = 500_000_000L)
            }
        }
        val r = s.worker().run(request, s.wallStart)
        assertEquals(LiveResult.How.ENDED_BY_SERVER, r.how)
        assertEquals("PHONE_AWAY", r.job?.reason)
        assertEquals(500_000_000L, r.job?.bytes)
        assertFalse("no stop call is needed", api.calls.contains("stop"))
    }

    @Test
    fun aSleepingServerIsGivenTimeToWakeUp() {
        val api = FakeApi()
        val s = Setup(api)
        var attempts = 0
        api.onCreate = {
            attempts++
            when (attempts) {
                1 -> throw IOException("read timed out")
                2 -> throw ServerException(503, "http_503", null)
                else -> fakeJob()
            }
        }
        s.cancelAt = 3 * 60_000L
        val r = s.worker().run(request, s.wallStart)
        assertEquals(3, api.createCount)
        assertEquals(LiveResult.How.STOPPED, r.how)
        assertEquals(ServerPhase.STARTING, s.seen.phases.first())
    }

    @Test
    fun givesUpWhenTheServerNeverWakesUp() {
        val api = FakeApi()
        val s = Setup(api)
        api.onCreate = { throw IOException("timeout") }
        val r = s.worker().run(request, s.wallStart)
        assertEquals(LiveResult.How.FAILED, r.how)
        assertNull(r.job)
        assertTrue(r.message!!.contains("Could not reach the server"))
        assertTrue("it tried for a few minutes, not forever", s.clock.t in ServerWorker.CREATE_BUDGET_MS..ServerWorker.CREATE_BUDGET_MS + 10_000L)
    }

    @Test
    fun errorsFromTheServerGiveClearSentences() {
        val cases = listOf(
            ServerException(401, "unauthorized", null) to ServerMessages.UNAUTHORIZED,
            ServerException(429, "busy", null) to "The server is already recording two channels. Try again later",
            ServerException(400, "forbidden_address", null) to "The server cannot record this channel (its address is not allowed)",
            ServerException(507, "disk_full", null) to "The server is out of space",
            ServerException(400, "bad_request", "Bad url") to "Bad url",
            ServerException(418, "teapot", null) to "The server answered with an error (418)",
        )
        for ((error, sentence) in cases) {
            val api = FakeApi()
            api.onCreate = { throw error }
            val r = Setup(api).worker().run(request, 0L)
            assertEquals(LiveResult.How.FAILED, r.how)
            assertEquals(sentence, r.message)
            assertEquals("no pointless retries for ${error.error}", 1, api.createCount)
        }
    }

    @Test
    fun startingWithoutInternetFailsAtOnce() {
        val api = FakeApi()
        val s = Setup(api)
        s.online = { false }
        val r = s.worker().run(request, s.wallStart)
        assertEquals(LiveResult.How.FAILED, r.how)
        assertEquals("No internet connection", r.message)
        assertEquals(0, api.createCount)
    }

    @Test
    fun stoppingBeforeTheServerAnsweredCancelsCleanly() {
        val api = FakeApi()
        val s = Setup(api)
        s.cancelAt = 0L
        val r = s.worker().run(request, s.wallStart)
        assertEquals(LiveResult.How.CANCELLED_EARLY, r.how)
        assertEquals(0, api.createCount)
    }

    @Test
    fun aServerThatForgotTheJobIsReported() {
        val api = FakeApi()
        val s = Setup(api)
        api.onGet = { n -> if (n < 3) fakeJob() else throw ServerException(404, "not_found", null) }
        val r = s.worker().run(request, s.wallStart)
        assertEquals(LiveResult.How.LOST, r.how)
    }

    @Test
    fun aWrongCodeMidRecordingEndsTheLivePartButKeepsTheJob() {
        val api = FakeApi()
        val s = Setup(api)
        api.onGet = { n -> if (n < 2) fakeJob() else throw ServerException(401, "unauthorized", null) }
        val r = s.worker().run(request, s.wallStart)
        assertEquals(LiveResult.How.FAILED, r.how)
        assertEquals("job1", r.job?.id)
        assertEquals(ServerMessages.UNAUTHORIZED, r.message)
    }

    @Test
    fun aStopThatCannotBeDeliveredIsRememberedWithTheLengthToKeep() {
        val api = FakeApi()
        val s = Setup(api)
        api.onStop = { throw IOException("offline") }
        s.cancelAt = 10 * 60_000L
        val r = s.worker().run(request, s.wallStart)
        assertEquals(LiveResult.How.STOP_PENDING, r.how)
        val elapsed = s.clock.t // the wall clock moved with the virtual clock
        assertEquals(elapsed + ServerWorker.SLACK_MS, r.keepMs)
        assertTrue("about ten minutes plus the slack", r.keepMs!! in 10 * 60_000L..11 * 60_000L)
    }

    @Test
    fun aJobThatIsAlreadyRunningIsContinuedWithoutCreatingANewOne() {
        val api = FakeApi()
        val s = Setup(api)
        s.cancelAt = 60_000L
        val r = s.worker().run(request, s.wallStart, existing = fakeJob(id = "old"))
        assertEquals(LiveResult.How.STOPPED, r.how)
        assertEquals(0, api.createCount)
        assertNull(s.seen.created)
        assertNotNull(r.job)
    }

    @Test
    fun theServerEndingOnItsOwnEndsTheLivePart() {
        val api = FakeApi()
        val s = Setup(api)
        api.onGet = { n -> if (n < 4) fakeJob() else fakeJob(state = ServerJob.DONE, reason = "ENDED", bytes = 99, durationMs = 70_000) }
        val r = s.worker().run(request, s.wallStart)
        assertEquals(LiveResult.How.ENDED_BY_SERVER, r.how)
        assertEquals("ENDED", r.job?.reason)
    }

    // ---- the viewer's timer and Pause ------------------------------------------------------------------------
    private fun timerJob(stopAfter: Long?, paused: Boolean = false) =
        ServerJob("job1", ServerJob.RECORDING, null, null, 0, 0, 30 * 60_000L, 30 * 60_000L, "ts", stopAfter, 0L, paused, false)

    @Test
    fun anOlderServerThatIgnoresTheTimerIsStoppedAtOnce() {
        val api = FakeApi()
        api.onCreate = { fakeJob() } // no stopAfterMs in the answer
        val s = Setup(api)
        val plan = RecordPlan.ofMinutes(60, emptyList())
        val r = s.worker().run(ServerRequest("https://x/y.m3u8", "SAME", 0, "Zee", "zee", plan), s.wallStart)
        assertEquals(LiveResult.How.TIMER_UNSUPPORTED, r.how)
        assertEquals(ServerWorker.TIMER_UNSUPPORTED_TEXT, r.message)
        assertEquals(listOf("create", "stop", "delete"), api.calls)
    }

    @Test
    fun aNewServerThatKnowsTheTimerKeepsRecording() {
        val api = FakeApi()
        api.onCreate = { timerJob(3_600_000L) }
        api.onGet = { timerJob(3_600_000L) }
        val s = Setup(api)
        s.cancelAt = 60_000L
        val r = s.worker().run(ServerRequest("https://x/y.m3u8", "SAME", 0, "Zee", "zee", RecordPlan.ofMinutes(60, emptyList())), s.wallStart)
        assertEquals(LiveResult.How.STOPPED, r.how)
    }

    @Test
    fun aPlainRequestNeverChecksForTimerSupport() {
        val s = Setup(FakeApi()) // answers have no stopAfterMs, like an old server
        s.cancelAt = 30_000L
        assertEquals(LiveResult.How.STOPPED, s.worker().run(request, s.wallStart).how)
    }

    @Test
    fun pressingPauseTellsTheServerRightAwayAndResumeToo() {
        val api = FakeApi()
        val s = Setup(api)
        // the viewer pauses at 40 s and resumes at 100 s
        s.wantPaused = { s.clock.t in 40_000L until 100_000L }
        s.cancelAt = 3 * 60_000L
        var pausedAt = -1L
        var resumedAt = -1L
        api.onSetPaused = { p ->
            if (p && pausedAt < 0) pausedAt = s.clock.t
            if (!p && resumedAt < 0) resumedAt = s.clock.t
            timerJob(0L, p)
        }
        s.worker().run(request, s.wallStart)
        assertEquals(listOf(true, false), api.pauseCalls)
        assertTrue("paused within a second or so, not after the next 15 s beat: $pausedAt", pausedAt in 40_000L..42_000L)
        assertTrue("resumed quickly: $resumedAt", resumedAt in 100_000L..102_000L)
    }

    @Test
    fun anOlderServerWithoutPauseIsToldToTheListenerOnceAndRecordingContinues() {
        val api = FakeApi()
        api.onSetPaused = { _ -> throw ServerException(404, "not_found", null) } // the route does not exist
        val s = Setup(api)
        s.wantPaused = { true }
        s.cancelAt = 2 * 60_000L
        val r = s.worker().run(request, s.wallStart)
        assertEquals("a missing route is not a lost recording", LiveResult.How.STOPPED, r.how)
        assertEquals(1, s.pauseUnsupported)
        assertEquals("it did not keep asking", 1, api.pauseCalls.size)
    }

    @Test
    fun aMissingJobWhilePausingIsStillALostRecording() {
        val api = FakeApi()
        api.onSetPaused = { _ -> throw ServerException(404, "not_found", "no such job") }
        val s = Setup(api)
        s.wantPaused = { true }
        s.cancelAt = 2 * 60_000L
        assertEquals(LiveResult.How.LOST, s.worker().run(request, s.wallStart).how)
    }

    @Test
    fun aPauseThatCannotBeDeliveredIsNotRetriedInATightLoop() {
        val api = FakeApi()
        api.onSetPaused = { _ -> throw IOException("offline") }
        val s = Setup(api)
        s.wantPaused = { true }
        s.cancelAt = 60_000L
        s.worker().run(request, s.wallStart)
        // one try per beat (5-15 s), not one per 250 ms
        assertTrue("tried ${api.pauseCalls.size} times", api.pauseCalls.size in 2..15)
    }

    @Test
    fun aJobThatIsAlreadyPausedOnTheServerStartsInStep() {
        val api = FakeApi()
        api.onGet = { _ -> timerJob(0L, paused = true) }
        val s = Setup(api)
        s.wantPaused = { true } // the app adopted it and knows it is paused
        s.cancelAt = 60_000L
        val r = s.worker().run(request, s.wallStart, existing = timerJob(0L, paused = true))
        assertEquals(LiveResult.How.STOPPED, r.how)
        assertTrue("nothing to tell the server", api.pauseCalls.isEmpty())
    }
}
