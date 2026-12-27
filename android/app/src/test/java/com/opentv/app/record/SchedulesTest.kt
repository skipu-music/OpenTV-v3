package com.opentv.app.record

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SchedulesTest {
    private fun job(id: String, schedule: String = "s1", owner: String = "me", state: String = ServerJob.RECORDING, bytes: Long = 100L) =
        ServerJob(
            id = id, state = state, reason = null, detail = null, durationMs = 0L, bytes = bytes, awayLimitMs = 0L, awayLeftMs = null,
            extension = "ts", name = "News", createdAtMs = 77L, channelId = "n.bd", scheduleId = schedule, owner = owner,
        )

    @Test
    fun timesAreSaidAsOnAClock() {
        assertEquals("12:00 AM", ScheduleRules.clock(0))
        assertEquals("12:05 PM", ScheduleRules.clock(12 * 60 + 5))
        assertEquals("8:00 PM – 9:30 PM", ScheduleRules.window(20 * 60, 21 * 60 + 30))
    }

    @Test
    fun aRecordingMayRunOverMidnightButNotLongerThanSixHours() {
        assertEquals(120, ScheduleRules.length(23 * 60, 60))
        assertNull(ScheduleRules.problem(23 * 60, 60))
        assertNull(ScheduleRules.problem(60, 7 * 60))
        assertEquals("Start and end are the same", ScheduleRules.problem(60, 60))
        assertEquals("One recording can be 6 hours at most", ScheduleRules.problem(60, 7 * 60 + 1))
    }

    @Test
    fun onlyOwnScheduledRecordingsWithSomethingInThemAreBroughtHome() {
        val jobs = listOf(
            job("running"),
            job("starting", state = ServerJob.STARTING, bytes = 0L),
            job("done", state = ServerJob.DONE),
            job("empty", state = ServerJob.DONE, bytes = 0L),
            job("failed", state = ServerJob.FAILED, bytes = 0L),
            job("byHand", schedule = ""),
            job("otherPhone", owner = "you"),
            job("alreadyHere"),
        )
        assertEquals(listOf("running", "starting", "done"), ScheduleRules.toPickUp(jobs, "me", setOf("alreadyHere")).map { it.id })
    }

    @Test
    fun theEntryInTheListTakesWhatThePhoneKnowsAboutTheChannel() {
        val known = ScheduledChannel("s1", "n.bd", "BD", "Somoy News", "logo.png")
        val entry = ScheduleRules.pending(job("a"), listOf(known))
        assertEquals(PendingJob("a", "n.bd", "BD", "Somoy News", "logo.png", 77L), entry)
        assertEquals(PendingJob("a", "n.bd", "", "News", "", 77L), ScheduleRules.pending(job("a"), emptyList()))
    }

    @Test
    fun theChannelsOfSchedulesAreRememberedAndADamagedNoteIsNoProblem() {
        var list = emptyList<ScheduledChannel>()
        repeat(40) { list = ScheduledChannels.add(list, ScheduledChannel("s$it", "c", "BD", "সময় টিভি", "")) }
        list = ScheduledChannels.add(list, ScheduledChannel("s39", "c2", "IN", "New", ""))
        assertEquals(30, list.size)
        assertEquals("c2", list.last().channelId)
        assertEquals(list, ScheduledChannels.decode(ScheduledChannels.encode(list)))
        assertTrue(ScheduledChannels.decode("{not json").isEmpty())
        assertTrue(ScheduledChannels.decode(null).isEmpty())
    }

    @Test
    fun howOftenItRepeatsAndWhatAServerErrorMeans() {
        fun schedule(days: Int, left: Int?) = ServerSchedule("s", "me", "News", "n", 0, 60, days, left, true, false, null)
        assertEquals("Every day", ScheduleRules.repeats(schedule(0, null)))
        assertEquals("3 days left", ScheduleRules.repeats(schedule(7, 3)))
        assertEquals("1 day left", ScheduleRules.repeats(schedule(7, 1)))
        assertEquals("Finished", ScheduleRules.repeats(schedule(7, 0)))
        assertEquals("The server has to be updated before it can do schedules", ScheduleRules.message(ServerException(404, "not_found", null)))
        assertEquals("no such schedule", ScheduleRules.message(ServerException(404, "not_found", "no such schedule")))
    }
}
