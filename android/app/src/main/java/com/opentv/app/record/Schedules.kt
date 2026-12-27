package com.opentv.app.record

/** A recording the server makes by itself at the same time every day (see cloudflare/src/hub.js). */
data class ServerSchedule(
    val id: String,
    /** The install of the app that brings its recordings home (see Prefs.deviceKey). */
    val owner: String,
    val name: String,
    val channelId: String,
    /** Minutes of the day (0..1439) on the clocks of the phone that made it. */
    val startMinute: Int,
    val endMinute: Int,
    /** 0 = every day until turned off; otherwise for how many days. */
    val days: Int,
    val runsLeft: Int?,
    val enabled: Boolean,
    /** It is being recorded right now. */
    val recording: Boolean,
    /** Why the last time did not work, or null. */
    val lastNote: String?,
) {
    companion object {
        fun fromJson(m: Map<*, *>): ServerSchedule? {
            val id = m.jsonString("id") ?: return null
            return ServerSchedule(
                id = id,
                owner = m.jsonString("owner") ?: "",
                name = m.jsonString("name") ?: "",
                channelId = m.jsonString("channelId") ?: "",
                startMinute = (m.jsonLong("startMinute") ?: return null).toInt(),
                endMinute = (m.jsonLong("endMinute") ?: return null).toInt(),
                days = (m.jsonLong("days") ?: 0L).toInt(),
                runsLeft = m.jsonLong("runsLeft")?.toInt(),
                enabled = m.jsonBool("enabled") ?: false,
                recording = m.jsonBool("recording") ?: false,
                lastNote = m.jsonString("lastNote"),
            )
        }
    }
}

/** What the phone sends to make a schedule. */
class ScheduleRequest(
    val owner: String,
    /** The channel's addresses, best first (at most four are sent). */
    val urls: List<String>,
    /** "SAME", "BEST" or "SAVER". */
    val quality: String,
    val height: Int,
    val name: String,
    val channelId: String,
    val startMinute: Int,
    val endMinute: Int,
    /** The phone's time zone, for example "Asia/Dhaka". */
    val timeZone: String,
    val days: Int,
) {
    fun toJson(): String = MiniJson.write(
        linkedMapOf<String, Any?>(
            "owner" to owner,
            "url" to urls.first(),
            "altUrls" to urls.drop(1).take(3),
            "quality" to quality,
            "height" to height,
            "name" to name,
            "channelId" to channelId,
            "startMinute" to startMinute,
            "endMinute" to endMinute,
            "tz" to timeZone,
            "days" to days,
        ),
    )
}

/** What the phone remembers about the channel of a schedule it made (the server does not know the logo or country). */
data class ScheduledChannel(val scheduleId: String, val channelId: String, val countryCode: String, val name: String, val logo: String)

object ScheduledChannels {
    private const val KEEP = 30

    /** [list] with [channel] added (or put in place of the one with the same schedule). */
    fun add(list: List<ScheduledChannel>, channel: ScheduledChannel): List<ScheduledChannel> =
        (list.filter { it.scheduleId != channel.scheduleId } + channel).takeLast(KEEP)

    fun encode(list: List<ScheduledChannel>): String = MiniJson.write(
        list.map {
            linkedMapOf<String, Any?>(
                "schedule" to it.scheduleId,
                "channelId" to it.channelId,
                "cc" to it.countryCode,
                "name" to it.name,
                "logo" to it.logo,
            )
        },
    )

    /** Never throws: a damaged text simply gives an empty list. */
    fun decode(text: String?): List<ScheduledChannel> {
        if (text.isNullOrBlank()) return emptyList()
        val list = try {
            MiniJson.parse(text) as? List<*>
        } catch (e: MiniJson.ParseException) {
            null
        } ?: return emptyList()
        return list.mapNotNull { item ->
            val m = item as? Map<*, *> ?: return@mapNotNull null
            ScheduledChannel(
                scheduleId = m.jsonString("schedule") ?: return@mapNotNull null,
                channelId = m.jsonString("channelId") ?: "",
                countryCode = m.jsonString("cc") ?: "",
                name = m.jsonString("name") ?: "",
                logo = m.jsonString("logo") ?: "",
            )
        }
    }
}

object ScheduleRules {
    /** The longest one scheduled recording may be (the server has the same limit). */
    const val MAX_MINUTES = 6 * 60

    /** Minutes from [start] to [end]; an end before the start is on the next day. */
    fun length(start: Int, end: Int): Int = (end - start + 24 * 60) % (24 * 60)

    /** Why these times cannot be used, or null. */
    fun problem(start: Int, end: Int): String? = when {
        start == end -> "Start and end are the same"
        length(start, end) > MAX_MINUTES -> "One recording can be 6 hours at most"
        else -> null
    }

    /** 1200 -> "8:00 PM". */
    fun clock(minute: Int): String {
        val hour = minute / 60 % 24
        val twelve = if (hour % 12 == 0) 12 else hour % 12
        return "$twelve:${(minute % 60).toString().padStart(2, '0')} ${if (hour < 12) "AM" else "PM"}"
    }

    fun window(start: Int, end: Int): String = "${clock(start)} – ${clock(end)}"

    fun repeats(s: ServerSchedule): String {
        val left = s.runsLeft
        return when {
            s.days == 0 || left == null -> "Every day"
            left == 0 -> "Finished"
            left == 1 -> "1 day left"
            else -> "$left days left"
        }
    }

    /**
     * The server's recordings this phone should bring home: made by a schedule of this install, not in its list yet,
     * and with something in them (a try that gave nothing is told on the schedule itself).
     */
    fun toPickUp(jobs: List<ServerJob>, owner: String, known: Set<String>): List<ServerJob> = jobs.filter {
        it.scheduleId.isNotEmpty() && it.owner == owner && it.id !in known &&
            it.state != ServerJob.FAILED && !(it.isFinished && it.bytes <= 0L)
    }

    /** The entry of the phone's list for such a recording. */
    fun pending(job: ServerJob, channels: List<ScheduledChannel>): PendingJob {
        val known = channels.firstOrNull { it.scheduleId == job.scheduleId }
        return PendingJob(
            id = job.id,
            channelId = known?.channelId ?: job.channelId,
            countryCode = known?.countryCode ?: "",
            name = known?.name ?: job.name,
            logo = known?.logo ?: "",
            startedAtMs = job.createdAtMs,
        )
    }

    fun message(e: ServerException): String = when {
        e.error == "too_many_schedules" -> "There can be 10 schedules at most. Delete one first"
        e.status == 404 && e.detail == null -> "The server has to be updated before it can do schedules"
        else -> ServerMessages.forError(e)
    }
}
