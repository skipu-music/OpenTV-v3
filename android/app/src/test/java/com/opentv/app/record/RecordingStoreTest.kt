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
import java.net.URI
import java.nio.file.Files

class RecordingStoreTest {
    private lateinit var dir: File
    private lateinit var meta: File
    private lateinit var media: File
    private lateinit var backend: SpyBackend
    private lateinit var store: RecordingStore

    /** A [FileBackend] that remembers which items were published. */
    private class SpyBackend(private val inner: MediaBackend) : MediaBackend by inner {
        val published = ArrayList<String>()
        override fun publish(location: String) {
            published += location
            inner.publish(location)
        }
    }

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("rec-test").toFile()
        meta = File(dir, "meta")
        media = File(dir, "Movies/OpenTV")
        backend = SpyBackend(FileBackend(media))
        store = RecordingStore(meta, backend)
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun fileOf(rec: Recording) = File(URI(rec.location))

    private fun make(name: String = "Zee Bangla", at: Long = 1_800_000_000_000L, ext: String = "ts", bytes: Int = 1000): Recording {
        val rec = store.create("ZeeBangla.in", "IN", name, "https://logo/z.png", ext, at)
        store.open(rec).use { it.write(ByteArray(bytes)) }
        return rec
    }

    @Test
    fun createsAFileAndListsItWhileRecording() {
        val rec = make()
        assertTrue(fileOf(rec).isFile)
        assertTrue(fileOf(rec).name.endsWith("-Zee_Bangla.ts"))
        assertEquals("the video is in the media folder, not beside the descriptions", media, fileOf(rec).parentFile)
        val listed = store.list(activeId = rec.id).single()
        assertEquals(RecordingState.RECORDING, listed.state)
        assertEquals("Zee Bangla", listed.channelName)
        assertEquals("ZeeBangla.in", listed.channelId)
        assertEquals("IN", listed.countryCode)
        assertEquals("https://logo/z.png", listed.logo)
        assertEquals("ts", listed.extension)
        assertEquals("size comes from the stored video itself", 1000L, listed.bytes)
        assertEquals(1_800_000_000_000L, listed.startedAtMs)
        assertEquals(rec.location, listed.location)
    }

    @Test
    fun twoRecordingsAtOnceAreBothShownAsRecording() {
        val a = make(name = "Star Gold", at = 1_800_000_000_000L)
        val b = make(name = "Zee Bangla", at = 1_800_000_001_000L)
        val c = make(name = "Old cut-off one", at = 1_700_000_000_000L)
        val listed = store.list(setOf(a.id, b.id)).associateBy { it.id }
        assertEquals(RecordingState.RECORDING, listed.getValue(a.id).state)
        assertEquals(RecordingState.RECORDING, listed.getValue(b.id).state)
        assertEquals("not being recorded any more: it was cut off", RecordingState.INTERRUPTED, listed.getValue(c.id).state)
        // one of them finishes: only the other one is still "recording"
        store.finish(a, 1000L, 1000L, StopReason.USER)
        val after = store.list(setOf(b.id)).associateBy { it.id }
        assertEquals(RecordingState.DONE, after.getValue(a.id).state)
        assertEquals(RecordingState.RECORDING, after.getValue(b.id).state)
    }

    @Test
    fun finishingMarksItDoneAndKeepsTheNumbers() {
        val rec = make(bytes = 5000)
        val done = store.finish(rec, 65_000L, 5000L, StopReason.USER)!!
        assertEquals(RecordingState.DONE, done.state)
        assertTrue("finished recordings become visible to other apps", backend.published.contains(rec.location))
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
        assertTrue("nothing is published while it is still recording", backend.published.isEmpty())
        val listed = store.list(activeId = null).single() // the app was restarted: nothing is recording any more
        assertEquals(RecordingState.INTERRUPTED, listed.state)
        assertEquals(30_000L, listed.durationMs)
        assertTrue(listed.isPlayable)
        assertTrue("a cut-off recording is complete as it is: make it visible", backend.published.contains(rec.location))
        assertEquals(RecordingState.RECORDING, store.list(activeId = rec.id).single().state)
    }

    @Test
    fun aRecordingWithoutVideoIsRemoved() {
        val rec = store.create("c", "IN", "Empty", "", "ts", 1L)
        assertNull(store.finish(rec, 0, 0, StopReason.NO_DATA))
        assertTrue(store.list().isEmpty())
        assertEquals(0, meta.listFiles()!!.size)
        assertEquals(0, media.listFiles()!!.size)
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
        assertTrue(a.location != b.location)
        assertEquals(2, store.list().size)
    }

    @Test
    fun deleteRemovesTheVideoAndItsDescription() {
        val a = make("A")
        val b = make("B")
        assertTrue(store.delete(a.id))
        assertFalse(fileOf(a).exists())
        assertEquals(listOf("B"), store.list().map { it.channelName })
        assertTrue(fileOf(b).exists())
        assertNull(store.get(a.id))
        assertNotNull(store.get(b.id))
    }

    @Test
    fun deletingOneDoesNotTouchARecordingWhoseNameStartsTheSame() {
        val a = make("Sky", at = 7_000_000_000L)
        val b = make("Sky", at = 7_000_000_000L) // id = <a.id>-2
        assertTrue(b.id.startsWith(a.id))
        store.delete(a.id)
        assertTrue(fileOf(b).exists())
        assertEquals(1, store.list().size)
    }

    @Test
    fun descriptionsWithoutVideoAreCleanedUp() {
        val rec = make("Gone")
        fileOf(rec).delete() // the user deleted the file with a file manager
        assertTrue(store.list().isEmpty())
        assertFalse(File(meta, "${rec.id}.properties").exists())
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
        assertTrue(fileOf(rec).isFile)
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
        File(meta, "${rec.id}.properties").writeText("location=\\uZZZZ\n")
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
        assertTrue(fileOf(rec).name.endsWith(".mp4"))
        assertEquals("mp4", store.list().single().extension)
    }

    @Test
    fun aDownloadCanBeContinuedWhereItStopped() {
        val rec = store.create("c", "IN", "Part", "", "ts", 1L)
        store.open(rec).use { it.write(ByteArray(300) { 1 }) }
        assertEquals(300L, store.size(rec))
        store.open(rec, append = true).use { it.write(ByteArray(200) { 2 }) }
        assertEquals(500L, store.size(rec))
        val bytes = fileOf(rec).readBytes()
        assertEquals(1, bytes[299].toInt())
        assertEquals(2, bytes[300].toInt())
        // opening again without append starts over
        store.open(rec).use { it.write(ByteArray(10)) }
        assertEquals(10L, store.size(rec))
    }

    @Test
    fun recordingsMadeByVersion8AreStillListedAndDeletable() {
        // Version 8 kept the video next to its description and named it by "file".
        meta.mkdirs()
        val video = File(meta, "20261212-081530-Old.ts")
        video.writeBytes(ByteArray(777))
        File(meta, "20261212-081530-Old.properties").writeText(
            "channelId=old\ncc=IN\nname=Old\nlogo=\nfile=20261212-081530-Old.ts\nstartedAt=5\ndurationMs=9000\nbytes=1\nstate=done\nreason=USER\n",
        )
        val legacy = RecordingStore(meta, RoutingBackend(SpyBackend(FileBackend(media)), listOf(FileBackend(meta))))
        val listed = legacy.list().single()
        assertEquals("Old", listed.channelName)
        assertEquals(777L, listed.bytes)
        assertEquals("ts", listed.extension)
        assertTrue(legacy.delete(listed.id))
        assertFalse(video.exists())
        assertTrue(legacy.list().isEmpty())
    }

    @Test
    fun routingSendsEachAddressToTheBackendThatOwnsIt() {
        val calls = ArrayList<String>()
        val other = object : MediaBackend {
            override fun create(baseName: String, extension: String) = "content://x/1"
            override fun openOutput(location: String, append: Boolean) = throw java.io.IOException("not used")
            override fun size(location: String): Long {
                calls += "size $location"
                return 42L
            }
            override fun delete(location: String): Boolean {
                calls += "delete $location"
                return true
            }
            override fun publish(location: String) {
                calls += "publish $location"
            }
            override fun freeBytes() = 1L
            override fun owns(location: String) = location.startsWith("content:")
        }
        val routing = RoutingBackend(FileBackend(media), listOf(other))
        assertEquals(42L, routing.size("content://x/1"))
        routing.publish("content://x/1")
        assertTrue(routing.delete("content://x/1"))
        assertEquals(listOf("size content://x/1", "publish content://x/1", "delete content://x/1"), calls)
        val made = routing.create("n", "ts")
        assertTrue("new items go to the primary backend: $made", made.startsWith("file:"))
        assertEquals(-1L, routing.size(File(media, "missing.ts").toURI().toString()))
    }

    @Test
    fun fileBackendNeverOverwritesAndHandlesBadAddresses() {
        val b = FileBackend(media)
        val one = b.create("same", "ts")
        val two = b.create("same", "ts")
        assertTrue(one != two)
        assertEquals(0L, b.size(one))
        assertEquals(-1L, b.size("not a uri at all"))
        assertTrue(b.delete("not a uri at all"))
        assertTrue(b.delete(one))
        assertEquals(-1L, b.size(one))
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
        assertEquals("The phone was offline for more than 30 minutes", RecordingFormat.note(done(StopReason.PHONE_AWAY)))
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
