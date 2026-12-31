package com.opentv.app.record

import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/** What the phone asks the recorder server to record. */
class ServerRequest(
    val url: String,
    /** "SAME", "BEST" or "SAVER" (the phone's quality setting). */
    val quality: String,
    val height: Int,
    val name: String,
    val channelId: String,
    /** The viewer's timer (stop time and breaks); the server carries it out. */
    val plan: RecordPlan = RecordPlan.NONE,
)

/** One recording job on the server, as the server reports it. */
class ServerJob(
    val id: String,
    /** "starting", "recording", "done" or "failed". */
    val state: String,
    val reason: String?,
    val detail: String?,
    val durationMs: Long,
    val bytes: Long,
    val awayLimitMs: Long,
    /** Time left before the server stops by itself because the phone is away; null once finished. */
    val awayLeftMs: Long?,
    val extension: String,
    /**
     * The stop time the server holds for this job; null when the server did not say (an older server that does not
     * know about timers: it would record without any limit).
     */
    val stopAfterMs: Long? = null,
    /** Where the recording is on its own clock (kept parts and left-out parts together). */
    val elapsedMs: Long = 0L,
    /** The viewer pressed Pause (and the server did not get Resume yet). */
    val paused: Boolean = false,
    /** The recording is inside one of its breaks right now: nothing is being kept. */
    val onBreak: Boolean = false,
    /**
     * Grows when the server rewrote the file (it cut the recording back): what was fetched before no longer matches
     * and has to be fetched again from the start.
     */
    val fileRev: Long = 0L,
    /** The channel's name and when the recording was asked for (for the "Server storage" page). */
    val name: String = "",
    val createdAtMs: Long = 0L,
    val channelId: String = "",
    /** Set for a recording a schedule made, with the install of the app it belongs to. */
    val scheduleId: String = "",
    val owner: String = "",
) {
    val isFinished: Boolean get() = state == DONE || state == FAILED

    /**
     * True when the server does not stop this recording because the phone is away: the viewer set a stop time, so it
     * ends exactly then, online or offline. (Without a stop time it stops 30 minutes after the phone went away.)
     */
    val awayIgnored: Boolean get() = (stopAfterMs ?: 0L) > 0L || awayLimitMs <= 0L

    companion object {
        const val STARTING = "starting"
        const val RECORDING = "recording"
        const val DONE = "done"
        const val FAILED = "failed"

        fun fromJson(m: Map<*, *>): ServerJob? {
            val id = m.jsonString("id") ?: return null
            return ServerJob(
                id = id,
                state = m.jsonString("state") ?: RECORDING,
                reason = m.jsonString("reason"),
                detail = m.jsonString("detail"),
                durationMs = m.jsonLong("durationMs") ?: 0L,
                bytes = m.jsonLong("bytes") ?: 0L,
                awayLimitMs = m.jsonLong("awayLimitMs") ?: AWAY_DEFAULT_MS,
                awayLeftMs = m.jsonLong("awayLeftMs"),
                extension = m.jsonString("extension") ?: "ts",
                stopAfterMs = m.jsonLong("stopAfterMs"),
                elapsedMs = m.jsonLong("elapsedMs") ?: 0L,
                paused = m.jsonBool("paused") ?: false,
                onBreak = m.jsonBool("onBreak") ?: false,
                fileRev = m.jsonLong("fileRev") ?: 0L,
                name = m.jsonString("name") ?: "",
                createdAtMs = m.jsonLong("createdAtMs") ?: 0L,
                channelId = m.jsonString("channelId") ?: "",
                scheduleId = m.jsonString("scheduleId") ?: "",
                owner = m.jsonString("owner") ?: "",
            )
        }

        const val AWAY_DEFAULT_MS = 30 * 60_000L
    }
}

class ServerInfo(
    val freeBytes: Long,
    val running: Int,
    val maxRunning: Int,
    /** The size of the server's storage and how much of it is used; 0 and -1 when the server does not say. */
    val totalBytes: Long = 0L,
    val usedBytes: Long = -1L,
)

/** The server answered, but with an error (wrong code, busy, not found ...). A lost connection is an [IOException] instead. */
class ServerException(val status: Int, val error: String, val detail: String?) : Exception("Server answered $status $error")

/** How far a download got ([endOffset]) and how big the file is ([totalBytes], -1 = unknown). */
class DownloadResult(val endOffset: Long, val totalBytes: Long)

/** The server's calls, as an interface so the logic that uses them can be tested without a network. */
interface ServerApi {
    fun info(): ServerInfo

    fun create(request: ServerRequest): ServerJob

    /** The job's state. Asking also tells the server the phone is still there (the "heartbeat"). */
    fun get(id: String): ServerJob

    /** Stops the recording. [keepMs] cuts the file to that length (used when the stop was pressed a while ago). */
    fun stop(id: String, keepMs: Long?): ServerJob

    fun delete(id: String)

    /** Every recording the server holds, newest first. */
    fun list(): List<ServerJob> = throw ServerException(404, "not_found", null)

    /**
     * Pause (true) or resume (false) the recording; nothing is kept while it is paused. An older server answers
     * "not found" (see [ServerWorker]).
     */
    fun setPaused(id: String, paused: Boolean): ServerJob = throw ServerException(404, "not_found", null)

    /** The daily schedules. A server that does not know them answers "not found". */
    fun schedules(): List<ServerSchedule> = throw ServerException(404, "not_found", null)

    fun createSchedule(request: ScheduleRequest): ServerSchedule = throw ServerException(404, "not_found", null)

    fun setScheduleOn(id: String, on: Boolean): ServerSchedule = throw ServerException(404, "not_found", null)

    /** Its recordings are brought to the install named [owner] from now on. */
    fun takeSchedule(id: String, owner: String): ServerSchedule = throw ServerException(404, "not_found", null)

    fun deleteSchedule(id: String) {
        throw ServerException(404, "not_found", null)
    }

    /** Copies the file from byte [from] on into [out]; stops early (without error) when [cancelled] says so. */
    fun download(id: String, out: OutputStream, from: Long, cancelled: () -> Boolean, progress: (Long) -> Unit): DownloadResult
}

/** HTTP implementation of [ServerApi] (see server/README.md for the protocol). */
class ServerClient(baseUrl: String, code: String) : ServerApi {
    private val base = baseUrl.trim().trimEnd('/')
    private val token = code.filter { it.code in 33..126 } // header-safe

    override fun info(): ServerInfo {
        val m = call("GET", "/info", null, WAKE_READ_MS)
        return ServerInfo(
            m.jsonLong("freeBytes") ?: 0L,
            (m.jsonLong("running") ?: 0L).toInt(),
            (m.jsonLong("maxRunning") ?: 1L).toInt(),
            m.jsonLong("totalBytes") ?: 0L,
            m.jsonLong("usedBytes") ?: -1L,
        )
    }

    /** Whether the server answers and takes the code, without waiting long: for looking at a freshly installed one. */
    fun check() {
        call("GET", "/info", null, CHECK_READ_MS, CHECK_CONNECT_MS)
    }

    override fun list(): List<ServerJob> =
        (call("GET", "/jobs", null, QUICK_READ_MS)["jobs"] as? List<*>).orEmpty()
            .mapNotNull { item -> (item as? Map<*, *>)?.let { ServerJob.fromJson(it) } }

    override fun create(request: ServerRequest): ServerJob {
        val fields = linkedMapOf<String, Any?>(
            "url" to request.url,
            "quality" to request.quality,
            "height" to request.height,
            "name" to request.name,
            "channelId" to request.channelId,
        )
        if (!request.plan.isPlain) fields.putAll(request.plan.toWire())
        val body = MiniJson.write(fields)
        return job(call("POST", "/jobs", body, WAKE_READ_MS))
    }

    override fun get(id: String): ServerJob = job(call("GET", "/jobs/${enc(id)}", null, QUICK_READ_MS))

    override fun stop(id: String, keepMs: Long?): ServerJob =
        job(call("POST", "/jobs/${enc(id)}/stop", MiniJson.write(linkedMapOf("keepMs" to keepMs)), STOP_READ_MS))

    override fun delete(id: String) {
        call("DELETE", "/jobs/${enc(id)}", null, QUICK_READ_MS)
    }

    override fun setPaused(id: String, paused: Boolean): ServerJob =
        job(call("POST", "/jobs/${enc(id)}/" + (if (paused) "pause" else "resume"), "{}", QUICK_READ_MS))

    override fun schedules(): List<ServerSchedule> =
        (call("GET", "/schedules", null, QUICK_READ_MS)["schedules"] as? List<*>).orEmpty()
            .mapNotNull { item -> (item as? Map<*, *>)?.let { ServerSchedule.fromJson(it) } }

    override fun createSchedule(request: ScheduleRequest): ServerSchedule =
        schedule(call("POST", "/schedules", request.toJson(), WAKE_READ_MS))

    override fun setScheduleOn(id: String, on: Boolean): ServerSchedule =
        schedule(call("POST", "/schedules/${enc(id)}/" + (if (on) "on" else "off"), "{}", QUICK_READ_MS))

    override fun takeSchedule(id: String, owner: String): ServerSchedule =
        schedule(call("POST", "/schedules/${enc(id)}/take", MiniJson.write(linkedMapOf("owner" to owner)), QUICK_READ_MS))

    override fun deleteSchedule(id: String) {
        call("DELETE", "/schedules/${enc(id)}", null, QUICK_READ_MS)
    }

    private fun schedule(m: Map<*, *>): ServerSchedule =
        ServerSchedule.fromJson(m) ?: throw IOException("The server's answer was not understood")

    override fun download(id: String, out: OutputStream, from: Long, cancelled: () -> Boolean, progress: (Long) -> Unit): DownloadResult {
        var offset = from
        var target = -1L // how big the file was when the first answer came
        while (true) {
            val part = fetchFile(id, out, offset, cancelled, progress)
            if (target < 0L) target = part.totalBytes
            // A server may answer with only the first part of what is left: ask again from where it ended.
            if (cancelled() || part.endOffset <= offset || part.endOffset >= target) return part
            offset = part.endOffset
        }
    }

    /** One request for the file from byte [from] on. */
    private fun fetchFile(id: String, out: OutputStream, from: Long, cancelled: () -> Boolean, progress: (Long) -> Unit): DownloadResult {
        val conn = open("GET", "/jobs/${enc(id)}/file", FILE_READ_MS)
        try {
            if (from > 0L) conn.setRequestProperty("Range", "bytes=$from-")
            val status = conn.responseCode
            if (status == 416) {
                // "Nothing after that byte": the whole file is already on the phone.
                return DownloadResult(from, totalFromRange(conn.getHeaderField("Content-Range")) ?: from)
            }
            if (status != 200 && status != 206) throw failure(conn, status)
            var skip = if (status == 200) from else 0L // the server ignored the range and sent everything: drop what we have
            val length = conn.contentLengthLong
            val total = when {
                status == 206 -> totalFromRange(conn.getHeaderField("Content-Range")) ?: if (length >= 0) from + length else -1L
                length >= 0 -> length
                else -> -1L
            }
            var offset = from
            conn.inputStream.use { input ->
                val buf = ByteArray(CHUNK)
                while (!cancelled()) {
                    val n = input.read(buf)
                    if (n < 0) break
                    var start = 0
                    if (skip > 0L) {
                        val drop = minOf(skip, n.toLong()).toInt()
                        skip -= drop
                        start = drop
                    }
                    if (n > start) {
                        out.write(buf, start, n - start)
                        offset += n - start
                        progress(offset)
                    }
                }
            }
            return DownloadResult(offset, total)
        } finally {
            conn.disconnect()
        }
    }

    // ---- plumbing ------------------------------------------------------------------------------------------
    private fun enc(id: String) = java.net.URLEncoder.encode(id, "UTF-8")

    private fun job(m: Map<*, *>): ServerJob = ServerJob.fromJson(m) ?: throw IOException("The server's answer was not understood")

    private fun open(method: String, path: String, readTimeoutMs: Int, connectTimeoutMs: Int = CONNECT_MS): HttpURLConnection {
        val conn = URL(base + path).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.setRequestProperty("Accept", "application/json")
        return conn
    }

    /** One JSON call. Network trouble -> [IOException]; an error answer -> [ServerException]. */
    private fun call(method: String, path: String, body: String?, readTimeoutMs: Int, connectTimeoutMs: Int = CONNECT_MS): Map<*, *> {
        val conn = open(method, path, readTimeoutMs, connectTimeoutMs)
        try {
            if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
            }
            val status = conn.responseCode
            if (status !in 200..299) throw failure(conn, status)
            val text = conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
            if (text.isBlank()) return emptyMap<String, Any?>()
            return try {
                MiniJson.parse(text) as? Map<*, *> ?: throw IOException("The server's answer was not understood")
            } catch (e: MiniJson.ParseException) {
                throw IOException("The server's answer was not understood")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun failure(conn: HttpURLConnection, status: Int): ServerException {
        val text = try {
            conn.errorStream?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
        } catch (e: IOException) {
            ""
        }
        val m = try {
            MiniJson.parse(text) as? Map<*, *>
        } catch (e: MiniJson.ParseException) {
            null // e.g. the host's "service is waking up" page
        }
        return ServerException(status, m?.jsonString("error") ?: "http_$status", m?.jsonString("detail"))
    }

    private fun totalFromRange(header: String?): Long? = header?.substringAfterLast('/', "")?.trim()?.toLongOrNull()

    private companion object {
        const val CONNECT_MS = 20_000
        const val QUICK_READ_MS = 20_000
        const val CHECK_CONNECT_MS = 6_000
        const val CHECK_READ_MS = 8_000

        /** A server that went to sleep (a free one may) needs about a minute to wake up. */
        const val WAKE_READ_MS = 100_000

        /** Stopping may have to cut the file, which takes a while on a small server. */
        const val STOP_READ_MS = 150_000
        const val FILE_READ_MS = 40_000
        const val CHUNK = 64 * 1024
    }
}
