package com.opentv.app.record

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RecordingStoreTest {
    private lateinit var dir: File
    private lateinit var store: RecordingStore

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("rec-test").toFile()
        store = RecordingStore(File(dir, "recordings"))
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun make(name: String = "Zee Bangla", at: Long = 1_800_000_000_000L, ext: String = "ts", bytes: Int = 1000): Recording {
        val rec = store.create("ZeeBangla.in", "IN", name, "https://logo/z.png", ext, at)
        rec.file.writeBytes(ByteArray(bytes))
        return rec
    }

    @Test
    fun createsAFileAndListsItWhileRecording() {
        val rec = make()
        assertTrue(rec.file.isFile)
        assertTrue(rec.file.name.endsWith("-Zee_Bangla.ts"))
        val listed = store.list(activeId = rec.id).single()
        assertEquals(RecordingState.RECORDING, listed.state)
        assertEquals("Zee Bangla", listed.channelName)
        assertEquals("ZeeBangla.in", listed.channelId)
        assertEquals("IN", listed.countryCode)
        assertEquals("https://logo/z.png", listed.logo)
        assertEquals("size comes from the file itself", 1000L, listed.bytes)
        assertEquals(1_800_000_000_000L, listed.startedAtMs)
    }

    @Test
    fun finishingMarksItDoneAndKeepsTheNumbers() {
        val rec = make(bytes = 5000)
        val done = store.finish(rec, 65_000L, 5000L, StopReason.USER)!!
        assertEquals(RecordingState.DONE, done.state)
        val listed = store.list().single()
        assertEquals(RecordingState.DONE, listed.state)
        assertEquals(65_000L, listed.durationMs)
        assertEquals("USER", listed.reason)
        assertTrue(listed.isPlayable)
    }

    @Test
    fun aRecordingThatWasCutOffIsShownAsInterruptedButStaysPlayable() {
        val rec = make(bytes = 4000)
        store.update(rec, 30_000L, 4000L)
        val listed = store.list(activeId = null).single() // the app was restarted: nothing is recording any more
        assertEquals(RecordingState.INTERRUPTED, listed.state)
        assertEquals(30_000L, listed.durationMs)
        assertTrue(listed.isPlayable)
        assertEquals(RecordingState.RECORDING, store.list(activeId = rec.id).single().state)
    }

    @Test
    fun aRecordingWithoutVideoIsRemoved() {
        val rec = store.create("c", "IN", "Empty", "", "ts", 1L)
        assertNull(store.finish(rec, 0, 0, StopReason.NO_DATA))
        assertTrue(store.list().isEmpty())
        assertEquals(0, File(dir, "recordings").listFiles()!!.size)
    }

    @Test
    fun newestFirst() {
        make("A", at = 1_000_000_000_000L)
        make("B", at = 1_900_000_000_000L)
        make("C", at = 1_500_000_000_000L)
        assertEquals(listOf("B", "C", "A"), store.list().map { it.channelName })
    }

    @Test
    fun twoRecordingsOfTheSameChannelInTheSameSecondGetDifferentFiles() {
        val a = make("Same", at = 5_000_000_000L)
        val b = make("Same", at = 5_000_000_000L)
        assertTrue(a.id != b.id)
        assertTrue(a.file != b.file)
        assertEquals(2, store.list().size)
    }

    @Test
    fun deleteRemovesTheVideoAndItsDescription() {
        val a = make("A")
        val b = make("B")
        assertTrue(store.delete(a.id))
        assertFalse(a.file.exists())
        assertEquals(listOf("B"), store.list().map { it.channelName })
        assertTrue(b.file.exists())
        assertNull(store.get(a.id))
        assertNotNull(store.get(b.id))
    }

    @Test
    fun deletingOneDoesNotTouchARecordingWhoseNameStartsTheSame() {
        val a = make("Sky", at = 7_000_000_000L)
        val b = make("Sky", at = 7_000_000_000L) // id = <a.id>-2
        assertTrue(b.id.startsWith(a.id))
        store.delete(a.id)
        assertTrue(b.file.exists())
        assertEquals(1, store.list().size)
    }

    @Test
    fun descriptionsWithoutVideoAreCleanedUp() {
        val rec = make("Gone")
        rec.file.delete() // the user deleted the file with a file manager
        assertTrue(store.list().isEmpty())
        assertFalse(File(dir, "recordings/${rec.id}.properties").exists())
    }

    @Test
    fun namesInAnyLanguageSurvive() {
        val name = "এটিএন বাংলা, \"News\" = 24/7 #1"
        val rec = make(name)
        val listed = store.list().single()
        assertEquals(name, listed.channelName)
        // The name of the file is built by baseName (checked directly: what a test machine's file system makes of
        // non-ASCII names depends on its locale, an Android phone always handles them).
        val base = RecordingStore.baseName(name, 1_800_000_000_000L)
        assertTrue(base, base.contains("এটিএন"))
        assertTrue("vowel signs are kept: $base", base.contains("এটিএন_বাংলা"))
        assertFalse(base.any { it in "/\\\":*?<>|" })
        assertTrue(rec.file.isFile)
    }

    @Test
    fun fileNamesAreSafe() {
        assertEquals("channel", RecordingStore.baseName("///???", 0L).substringAfter("-").substringAfter("-"))
        val long = RecordingStore.baseName("x".repeat(200), 0L)
        assertTrue(long.length < 70)
        assertTrue(RecordingStore.baseName("A  B--C", 0L).endsWith("-A_B_C"))
    }

    @Test
    fun brokenDescriptionsAreIgnored() {
        make("Fine")
        val rec = make("Broken")
        File(dir, "recordings/${rec.id}.properties").writeText("file=\\uZZZZ\n")
        assertEquals(listOf("Fine"), store.list().map { it.channelName })
    }

    @Test
    fun totalSizeAndFreeSpace() {
        make("A", bytes = 1000)
        make("B", at = 1_900_000_000_000L, bytes = 2500)
        assertEquals(3500L, store.totalBytes())
        assertTrue(store.freeBytes() > 0)
    }

    @Test
    fun otherExtensions() {
        val rec = make("Movie", ext = "mp4")
        assertTrue(rec.file.name.endsWith(".mp4"))
        assertEquals("mp4", store.list().single().file.extension)
    }

    @Test
    fun dateText() {
        val saved = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Dhaka"))
            // 2026-12-12 02:15:00 UTC = 08:15 in Dhaka; digits and month names stay Latin whatever the phone's language.
            assertEquals("12 Dec 2026, 08:15", RecordingFormat.dateTime(1_797_041_700_000L))
        } finally {
            java.util.TimeZone.setDefault(saved)
        }
    }

    @Test
    fun notesExplainShortRecordings() {
        val rec = make("A", bytes = 100)
        val done = { reason: StopReason -> store.finish(make("B"), 1000, 100, reason)!! }
        assertNull(RecordingFormat.note(done(StopReason.USER)))
        assertNull(RecordingFormat.note(done(StopReason.ENDED)))
        assertEquals("The channel stopped sending video", RecordingFormat.note(done(StopReason.NO_DATA)))
        assertEquals("Stopped: storage almost full", RecordingFormat.note(done(StopReason.STORAGE_FULL)))
        assertEquals("Cut short when the app closed", RecordingFormat.note(store.list(null).first { it.id == rec.id }))
    }

    @Test
    fun durationText() {
        assertEquals("0:00", RecordingFormat.duration(0))
        assertEquals("0:09", RecordingFormat.duration(9_999))
        assertEquals("1:15", RecordingFormat.duration(75_000))
        assertEquals("1:02:05", RecordingFormat.duration(3_725_000))
        assertEquals("0:00", RecordingFormat.duration(-5))
    }
}
