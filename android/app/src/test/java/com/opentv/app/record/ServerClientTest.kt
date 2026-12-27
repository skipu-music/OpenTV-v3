package com.opentv.app.record

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

/** The HTTP client against a local server that speaks the recorder server's protocol (server/README.md). */
class ServerClientTest {
    private lateinit var server: LoopbackWebServer
    private lateinit var base: String
    private val file = ByteArray(5000) { (it % 251).toByte() }
    private val seen = ArrayList<String>()
    private val auth = ArrayList<String?>()
    private val bodies = ArrayList<String>()
    private val ranges = ArrayList<String?>()
    private var honourRange = true
    private var fileStatus = 200
    private var cap = Int.MAX_VALUE

    private fun send(ex: LoopbackExchange, code: Int, text: String) = sendBytes(ex, code, text.toByteArray(Charsets.UTF_8), "application/json")

    private fun sendBytes(ex: LoopbackExchange, code: Int, data: ByteArray, type: String) {
        ex.responseHeaders.add("Content-Type", type)
        ex.sendResponseHeaders(code, if (data.isEmpty()) -1 else data.size.toLong())
        if (data.isNotEmpty()) ex.responseBody.use { it.write(data) } else ex.close()
    }

    private val jobJson = """{"id":"abc123","state":"recording","reason":null,"detail":null,"name":"Zee Bangla","channelId":"z.in","createdAtMs":1,"startedAtMs":2,"endedAtMs":null,"durationMs":15000,"bytes":4096,"awayLimitMs":1800000,"awayLeftMs":1790000,"extension":"ts"}"""

    private val scheduleJson = """{"id":"sch1","owner":"phone-0001","name":"News","channelId":"n.bd","startMinute":1200,"endMinute":1260,"tz":"Asia/Dhaka","days":3,"runsLeft":2,"enabled":true,"recording":false,"nextStartMs":5,"lastStartMs":null,"lastNote":null}"""

    @Before
    fun start() {
        server = LoopbackWebServer()
        base = "http://127.0.0.1:${server.port}"
        server.handle { ex ->
            val path = ex.requestURI.path
            seen += "${ex.requestMethod} $path"
            auth += ex.requestHeaders.getFirst("Authorization")
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            if (body.isNotEmpty()) bodies += body
            if (ex.requestHeaders.getFirst("Authorization") != "Bearer secretcode") {
                send(ex, 401, """{"error":"unauthorized"}""")
                return@handle
            }
            when {
                path == "/info" -> send(ex, 200, """{"freeBytes":123456789,"running":1,"maxRunning":2,"jobs":1}""")
                path == "/jobs" && ex.requestMethod == "GET" ->
                    send(ex, 200, """{"jobs":[$jobJson,${jobJson.replace("abc123", "def456").replace("Zee Bangla", "সময় টিভি")}]}""")
                path == "/jobs" && ex.requestMethod == "POST" -> when {
                    body.contains("\"busy\"") -> send(ex, 429, """{"error":"busy","detail":"Two jobs are already running"}""")
                    body.contains("\"nonsense\"") -> sendBytes(ex, 502, "<html>Bad gateway</html>".toByteArray(), "text/html")
                    else -> send(ex, 201, jobJson)
                }
                path == "/jobs/abc123" && ex.requestMethod == "GET" -> send(ex, 200, jobJson)
                path == "/schedules" && ex.requestMethod == "GET" -> send(ex, 200, """{"schedules":[$scheduleJson]}""")
                path == "/schedules" && ex.requestMethod == "POST" -> send(ex, 201, scheduleJson)
                path == "/schedules/sch1/off" || path == "/schedules/sch1/take" -> send(ex, 200, scheduleJson)
                path == "/schedules/sch1" && ex.requestMethod == "DELETE" -> sendBytes(ex, 204, ByteArray(0), "application/json")
                path == "/jobs/abc123/stop" -> send(ex, 200, jobJson.replace("\"recording\"", "\"done\"").replace("\"reason\":null", "\"reason\":\"USER\"").replace("\"awayLeftMs\":1790000", "\"awayLeftMs\":null"))
                path == "/jobs/abc123" && ex.requestMethod == "DELETE" -> send(ex, 200, "{}")
                path == "/jobs/abc123/pause" -> send(ex, 200, jobJson.replace("\"extension\":\"ts\"", "\"extension\":\"ts\",\"stopAfterMs\":0,\"elapsedMs\":9000,\"paused\":true,\"onBreak\":false"))
                path == "/jobs/abc123/resume" -> send(ex, 200, jobJson.replace("\"extension\":\"ts\"", "\"extension\":\"ts\",\"stopAfterMs\":0,\"elapsedMs\":9500,\"paused\":false,\"onBreak\":true"))
                path == "/jobs/abc123/file" -> {
                    val h = ex.requestHeaders.getFirst("Range")
                    ranges += h
                    val m = Regex("bytes=(\\d+)-").find(h ?: "")
                    when {
                        fileStatus != 200 -> send(ex, fileStatus, """{"error":"still_recording"}""")
                        m != null && honourRange -> {
                            val from = m.groupValues[1].toInt()
                            if (from >= file.size) {
                                ex.responseHeaders.add("Content-Range", "bytes */${file.size}")
                                send(ex, 416, """{"error":"range_not_satisfiable"}""")
                            } else {
                                val to = minOf(file.size.toLong(), from.toLong() + cap).toInt()
                                ex.responseHeaders.add("Content-Range", "bytes $from-${to - 1}/${file.size}")
                                sendBytes(ex, 206, file.copyOfRange(from, to), "video/mp2t")
                            }
                        }
                        cap < file.size -> {
                            // no Range asked for, but the server still sends only the first part (and says so)
                            ex.responseHeaders.add("Content-Range", "bytes 0-${cap - 1}/${file.size}")
                            sendBytes(ex, 206, file.copyOfRange(0, cap), "video/mp2t")
                        }
                        else -> sendBytes(ex, 200, file, "video/mp2t")
                    }
                }
                path == "/jobs/missing" -> send(ex, 404, """{"error":"not_found"}""")
                else -> send(ex, 404, """{"error":"not_found"}""")
            }
        }
        server.start()
    }

    @After
    fun stop() {
        server.stop()
    }

    private fun client(code: String = "secretcode") = ServerClient("$base/", code)
    private val request = ServerRequest("https://example.com/live.m3u8", "SAVER", 480, "Zee Bangla \"লাইভ\"", "z.in")

    @Test
    fun infoSendsTheCodeAndReadsTheNumbers() {
        val info = client().info()
        assertEquals(123456789L, info.freeBytes)
        assertEquals(1, info.running)
        assertEquals(2, info.maxRunning)
        assertEquals("Bearer secretcode", auth.single())
    }

    @Test
    fun theCodeIsMadeHeaderSafe() {
        // spaces and line breaks (a pasted code) must not break the header or leak into it
        assertEquals(123456789L, client(" secret\ncode \n").info().freeBytes)
    }

    @Test
    fun aWrongCodeIsAnErrorWithTheServersWord() {
        try {
            client("wrong").info()
            fail("should be refused")
        } catch (e: ServerException) {
            assertEquals(401, e.status)
            assertEquals("unauthorized", e.error)
            assertEquals(ServerMessages.UNAUTHORIZED, ServerMessages.forError(e))
        }
    }

    @Test
    fun createSendsTheRequestAndReadsTheJob() {
        val job = client().create(request)
        assertEquals("abc123", job.id)
        assertEquals(ServerJob.RECORDING, job.state)
        assertEquals(15_000L, job.durationMs)
        assertEquals(4096L, job.bytes)
        assertEquals(1_790_000L, job.awayLeftMs)
        assertEquals(1_800_000L, job.awayLimitMs)
        assertNull(job.reason)
        assertEquals("ts", job.extension)
        val sent = MiniJson.parse(bodies.single()) as Map<*, *>
        assertEquals("https://example.com/live.m3u8", sent.jsonString("url"))
        assertEquals("SAVER", sent.jsonString("quality"))
        assertEquals(480L, sent.jsonLong("height"))
        assertEquals("Zee Bangla \"লাইভ\"", sent.jsonString("name"))
        assertEquals("z.in", sent.jsonString("channelId"))
    }

    @Test
    fun aPlainRequestSendsNoTimer() {
        client().create(request)
        val sent = MiniJson.parse(bodies.single()) as Map<*, *>
        assertNull(sent["stopAfterMs"])
        assertNull(sent["breaks"])
    }

    @Test
    fun theTimerIsSentAsPlainNumbers() {
        val plan = RecordPlan.ofMinutes(60, listOf(12L to 3L, 40L to 5L))
        client().create(ServerRequest("https://example.com/live.m3u8", "SAME", 0, "Zee", "z.in", plan))
        val sent = MiniJson.parse(bodies.single()) as Map<*, *>
        assertEquals(3_600_000L, sent.jsonLong("stopAfterMs"))
        val breaks = sent["breaks"] as List<*>
        assertEquals(2, breaks.size)
        assertEquals(720_000L, (breaks[0] as Map<*, *>).jsonLong("startMs"))
        assertEquals(180_000L, (breaks[0] as Map<*, *>).jsonLong("lengthMs"))
        assertEquals(2_400_000L, (breaks[1] as Map<*, *>).jsonLong("startMs"))
        assertEquals(300_000L, (breaks[1] as Map<*, *>).jsonLong("lengthMs"))
    }

    @Test
    fun aJobWithoutTimerFieldsIsAnOldServersJob() {
        val job = client().get("abc123")
        assertNull("an older server does not say", job.stopAfterMs)
        assertEquals(false, job.paused)
        assertEquals(false, job.onBreak)
        assertEquals(0L, job.elapsedMs)
    }

    @Test
    fun pauseAndResumeUseTheirOwnCallsAndReadTheNewFields() {
        val c = client()
        val paused = c.setPaused("abc123", true)
        assertTrue(paused.paused)
        assertEquals(0L, paused.stopAfterMs)
        assertEquals(9000L, paused.elapsedMs)
        val resumed = c.setPaused("abc123", false)
        assertEquals(false, resumed.paused)
        assertTrue(resumed.onBreak)
        assertEquals(listOf("POST /jobs/abc123/pause", "POST /jobs/abc123/resume"), seen)
    }

    @Test
    fun heartbeatAndStopAndDeleteUseTheRightCalls() {
        val c = client()
        assertEquals("abc123", c.get("abc123").id)
        val stopped = c.stop("abc123", 61_000L)
        assertEquals(ServerJob.DONE, stopped.state)
        assertEquals("USER", stopped.reason)
        assertNull(stopped.awayLeftMs)
        assertTrue(stopped.isFinished)
        assertEquals("""{"keepMs":61000}""", bodies.last())
        c.stop("abc123", null)
        assertEquals("""{"keepMs":null}""", bodies.last())
        c.delete("abc123")
        assertEquals(listOf("GET /jobs/abc123", "POST /jobs/abc123/stop", "POST /jobs/abc123/stop", "DELETE /jobs/abc123"), seen)
    }

    @Test
    fun errorsKeepTheirCodeAndDetailEvenWhenTheBodyIsNotJson() {
        try {
            client().create(ServerRequest("u", "SAME", 0, "busy", "x"))
            fail()
        } catch (e: ServerException) {
            assertEquals(429, e.status)
            assertEquals("busy", e.error)
            assertEquals("Two jobs are already running", e.detail)
        }
        try {
            client().create(ServerRequest("u", "SAME", 0, "nonsense", "x"))
            fail()
        } catch (e: ServerException) {
            assertEquals(502, e.status)
            assertEquals("http_502", e.error)
        }
        try {
            client().get("missing")
            fail()
        } catch (e: ServerException) {
            assertEquals(404, e.status)
        }
    }

    @Test
    fun anUnreachableServerIsAnIOExceptionNotAServerError() {
        val dead = LoopbackWebServer()
        val port = dead.port
        dead.stop() // nothing listens there now
        try {
            ServerClient("http://127.0.0.1:$port", "x").get("abc123")
            fail()
        } catch (e: IOException) {
            // offline detection relies on this being an IOException
        }
    }

    @Test
    fun downloadsTheWholeFileWithProgress() {
        val out = ByteArrayOutputStream()
        val marks = ArrayList<Long>()
        val r = client().download("abc123", out, 0L, { false }) { marks += it }
        assertArrayEquals(file, out.toByteArray())
        assertEquals(5000L, r.endOffset)
        assertEquals(5000L, r.totalBytes)
        assertEquals(5000L, marks.last())
        assertTrue(marks.sorted() == marks)
        assertEquals("a fresh download sends no Range", listOf<String?>(null), ranges)
    }

    @Test
    fun resumesFromAnOffsetUsingARange() {
        val out = ByteArrayOutputStream()
        val r = client().download("abc123", out, 3000L, { false }) { }
        assertArrayEquals(file.copyOfRange(3000, 5000), out.toByteArray())
        assertEquals(5000L, r.endOffset)
        assertEquals(5000L, r.totalBytes)
        assertEquals("only the missing part is asked for, not the whole file again", listOf<String?>("bytes=3000-"), ranges)
    }

    @Test
    fun aServerThatIgnoresRangesDoesNotDuplicateBytes() {
        honourRange = false
        val out = ByteArrayOutputStream()
        out.write(file, 0, 3000) // what is already on the phone
        val r = client().download("abc123", out, 3000L, { false }) { }
        assertArrayEquals("the file is exactly the server's file", file, out.toByteArray())
        assertEquals(5000L, r.endOffset)
    }

    @Test
    fun alreadyCompleteFileAnswers416AndIsNotAnError() {
        val out = ByteArrayOutputStream()
        val r = client().download("abc123", out, 5000L, { false }) { }
        assertEquals(0, out.size())
        assertEquals(5000L, r.endOffset)
        assertEquals(5000L, r.totalBytes)
    }

    @Test
    fun cancellingStopsTheDownloadWithoutAnError() {
        val out = ByteArrayOutputStream()
        val r = client().download("abc123", out, 0L, { true }) { }
        assertEquals(0L, r.endOffset)
        assertTrue(out.size() == 0)
    }

    @Test
    fun aFileThatIsNotReadyIsAServerError() {
        fileStatus = 409
        try {
            client().download("abc123", ByteArrayOutputStream(), 0L, { false }) { }
            fail()
        } catch (e: ServerException) {
            assertEquals(409, e.status)
            assertEquals("still_recording", e.error)
        }
    }

    @Test
    fun jobsFromOddJsonGetDefaultsNotCrashes() {
        assertNull(ServerJob.fromJson(mapOf("state" to "done")))
        val j = ServerJob.fromJson(mapOf("id" to "x"))!!
        assertEquals(ServerJob.RECORDING, j.state)
        assertEquals(0L, j.bytes)
        assertEquals(ServerJob.AWAY_DEFAULT_MS, j.awayLimitMs)
        assertEquals("ts", j.extension)
        assertNull(j.awayLeftMs)
    }

    @Test
    fun aStopTimeMeansTheServerDoesNotGiveUpOnAnAbsentPhone() {
        val timed = ServerJob.fromJson(mapOf("id" to "a", "state" to "recording", "stopAfterMs" to 3_600_000L, "awayLimitMs" to 0L, "fileRev" to 2L))!!
        assertTrue(timed.awayIgnored)
        assertEquals(2L, timed.fileRev)
        // the phone does not rely on the server's wording alone: a stop time is enough
        assertTrue(ServerJob.fromJson(mapOf("id" to "b", "stopAfterMs" to 600_000L, "awayLimitMs" to 1_800_000L))!!.awayIgnored)
        // no stop time (or an older server that does not know about timers): the 30 minute rule is in force
        assertFalse(ServerJob.fromJson(mapOf("id" to "c", "stopAfterMs" to 0L, "awayLimitMs" to 1_800_000L))!!.awayIgnored)
        val old = ServerJob.fromJson(mapOf("id" to "d", "awayLimitMs" to 1_800_000L))!!
        assertFalse(old.awayIgnored)
        assertEquals(0L, old.fileRev)
    }

    @Test fun listsWhatTheServerHolds() {
        val jobs = ServerClient(base, "secretcode").list()
        assertEquals(listOf("abc123", "def456"), jobs.map { it.id })
        assertEquals(listOf("Zee Bangla", "সময় টিভি"), jobs.map { it.name })
        assertEquals(1L, jobs[0].createdAtMs)
        assertEquals("GET /jobs", seen.last())
    }

    @Test fun anOlderServerDoesNotSayHowBigItsStorageIs() {
        val info = ServerClient(base, "secretcode").info()
        assertEquals(0L, info.totalBytes)
        assertEquals(-1L, info.usedBytes)
    }

    @Test fun aDownloadThatComesInPartsIsAskedForUntilItIsWhole() {
        cap = 1500
        val out = ByteArrayOutputStream()
        val progress = ArrayList<Long>()
        val result = ServerClient(base, "secretcode").download("abc123", out, 0L, { false }) { progress += it }
        assertArrayEquals(file, out.toByteArray())
        assertEquals(5000L, result.endOffset)
        assertEquals(5000L, result.totalBytes)
        assertEquals(listOf(null, "bytes=1500-", "bytes=3000-", "bytes=4500-"), ranges)
        assertEquals(progress.sorted(), progress)
    }

    @Test fun aCancelledDownloadDoesNotAskForTheNextPart() {
        cap = 1500
        var got = 0L
        val out = ByteArrayOutputStream()
        ServerClient(base, "secretcode").download("abc123", out, 0L, { got >= 1500L }) { got = it }
        assertEquals(1500, out.size())
        assertEquals(1, ranges.size)
    }

    @Test
    fun schedulesAreMadeListedSwitchedTakenAndDeleted() {
        val client = ServerClient(base, "secretcode")
        val made = client.createSchedule(
            ScheduleRequest("phone-0001", listOf("http://tv/a.m3u8", "http://tv/b.m3u8"), "SAME", 720, "News", "n.bd", 1200, 1260, "Asia/Dhaka", 3),
        )
        assertEquals("sch1", made.id)
        assertEquals(2, made.runsLeft)
        assertEquals(null, made.lastNote)
        val sent = MiniJson.parse(bodies.last()) as Map<*, *>
        assertEquals("http://tv/a.m3u8", sent["url"])
        assertEquals(listOf("http://tv/b.m3u8"), sent["altUrls"])
        assertEquals("Asia/Dhaka", sent["tz"])
        assertEquals(1200L, sent.jsonLong("startMinute"))

        assertEquals(listOf("sch1"), client.schedules().map { it.id })
        client.setScheduleOn("sch1", false)
        client.takeSchedule("sch1", "phone-0002")
        assertEquals("""{"owner":"phone-0002"}""", bodies.last())
        client.deleteSchedule("sch1")
        assertEquals(
            listOf("POST /schedules", "GET /schedules", "POST /schedules/sch1/off", "POST /schedules/sch1/take", "DELETE /schedules/sch1"),
            seen.takeLast(5),
        )
    }
}
