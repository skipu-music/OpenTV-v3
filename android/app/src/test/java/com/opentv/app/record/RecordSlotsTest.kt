package com.opentv.app.record

import org.junit.Assert.assertEquals
import org.junit.Test

class RecordSlotsTest {
    private fun running(vararg ids: String) = ids.map { Slot(it, stopping = false) }

    @Test
    fun firstAndSecondChannelStart() {
        assertEquals(StartResult.STARTED, RecordSlots.decide(emptyList(), "a"))
        assertEquals(StartResult.STARTED, RecordSlots.decide(running("a"), "b"))
    }

    @Test
    fun thirdChannelIsRefusedWhileTwoRun() {
        assertEquals(StartResult.FULL, RecordSlots.decide(running("a", "b"), "c"))
    }

    @Test
    fun thirdChannelWaitsWhenOneIsBeingStopped() {
        val slots = listOf(Slot("a", stopping = true), Slot("b", stopping = false))
        assertEquals(StartResult.QUEUED, RecordSlots.decide(slots, "c"))
    }

    @Test
    fun bothStoppingAlsoQueues() {
        val slots = listOf(Slot("a", stopping = true), Slot("b", stopping = true))
        assertEquals(StartResult.QUEUED, RecordSlots.decide(slots, "c"))
    }

    @Test
    fun sameChannelTwiceIsIgnored() {
        assertEquals(StartResult.ALREADY, RecordSlots.decide(running("a"), "a"))
        assertEquals(StartResult.ALREADY, RecordSlots.decide(running("a", "b"), "b"))
    }

    @Test
    fun sameChannelWaitsForItsOwnLastRecordingToBeSaved() {
        val slots = listOf(Slot("a", stopping = true))
        assertEquals(StartResult.QUEUED, RecordSlots.decide(slots, "a"))
    }

    @Test
    fun aFreeSlotIsUsedEvenWhenTheOtherOneIsStopping() {
        val slots = listOf(Slot("a", stopping = true))
        assertEquals(StartResult.STARTED, RecordSlots.decide(slots, "b"))
    }

    @Test
    fun limitIsTwo() {
        assertEquals(2, RecordSlots.MAX)
    }

    private fun line(name: String, server: Boolean, ms: Long, bytes: Long, status: String? = null) =
        RecordingSummary.Line(name, server, ms, bytes, status)

    private val format = { ms: Long, b: Long -> "${ms / 1000}s/${b}B" }

    @Test
    fun summaryForOneRecording() {
        val one = listOf(line("Star Gold", false, 5000, 100))
        assertEquals("Recording Star Gold", RecordingSummary.title(one))
        assertEquals("5s/100B", RecordingSummary.text(one, format))
        val server = listOf(line("Star Gold", true, 5000, 100, "Recording on the server"))
        assertEquals("Recording Star Gold on the server", RecordingSummary.title(server))
        assertEquals("5s/100B\nRecording on the server", RecordingSummary.text(server, format))
    }

    @Test
    fun summaryForTwoRecordingsNamesBoth() {
        val two = listOf(line("A", false, 1000, 1), line("B", true, 2000, 2, "Phone offline"))
        assertEquals("Recording 2 channels", RecordingSummary.title(two))
        assertEquals("A: 1s/1B\nB (server): 2s/2B · Phone offline", RecordingSummary.text(two, format))
    }

    @Test
    fun summaryWithoutAName() {
        assertEquals("Recording", RecordingSummary.title(listOf(line("", false, 0, 0))))
        assertEquals("Recording", RecordingSummary.title(emptyList()))
    }
}
