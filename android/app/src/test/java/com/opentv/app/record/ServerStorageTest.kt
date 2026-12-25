package com.opentv.app.record

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException
import java.io.OutputStream

private fun job(id: String, state: String = ServerJob.DONE, bytes: Long = 100L) =
    ServerJob(id, state, null, null, 1000L, bytes, 0L, null, "ts", name = "Channel $id", createdAtMs = 5L)

private class Shelf(private val info: ServerInfo, private val jobs: List<ServerJob>) : ServerApi {
    val deleted = ArrayList<String>()
    var failures: Map<String, Exception> = emptyMap()

    override fun info() = info
    override fun list() = jobs
    override fun delete(id: String) {
        failures[id]?.let { throw it }
        deleted += id
    }

    override fun create(request: ServerRequest): ServerJob = throw UnsupportedOperationException()
    override fun get(id: String): ServerJob = throw UnsupportedOperationException()
    override fun stop(id: String, keepMs: Long?): ServerJob = throw UnsupportedOperationException()
    override fun download(id: String, out: OutputStream, from: Long, cancelled: () -> Boolean, progress: (Long) -> Unit): DownloadResult =
        throw UnsupportedOperationException()
}

class ServerStorageTest {
    @Test fun usedAndTotalComeFromTheServer() {
        val s = ServerStorage.load(Shelf(ServerInfo(700L, 0, 2, totalBytes = 1000L, usedBytes = 300L), listOf(job("a"))))
        assertEquals(300L, s.usedBytes)
        assertEquals(1000L, s.totalBytes)
        assertEquals(700L, s.freeBytes)
        assertEquals(0.3f, s.usedFraction, 0.001f)
    }

    @Test fun forAnOlderServerTheFilesAreAddedUp() {
        val s = ServerStorage.load(Shelf(ServerInfo(900L, 0, 2), listOf(job("a", bytes = 40L), job("b", bytes = 60L))))
        assertEquals(100L, s.usedBytes)
        assertEquals(1000L, s.totalBytes)
    }

    @Test fun anEmptyServerWithoutNumbersDoesNotDivideByZero() {
        assertEquals(0f, ServerStorage.load(Shelf(ServerInfo(0L, 0, 2), emptyList())).usedFraction, 0f)
    }

    @Test fun deleteAllLeavesRunningRecordingsAlone() {
        val s = ServerStorage(listOf(job("a"), job("b", ServerJob.RECORDING), job("c", ServerJob.FAILED), job("d", ServerJob.STARTING), job("e")), 0L, 1L)
        assertEquals(listOf("a", "c"), s.deletable(setOf("e")).map { it.id })
    }

    @Test fun deletingGoesOnPastOneThatFails() {
        val shelf = Shelf(ServerInfo(0L, 0, 2), emptyList())
        shelf.failures = mapOf("b" to ServerException(404, "not_found", null), "c" to ServerException(500, "internal", null))
        val result = ServerStorage.delete(shelf, listOf("a", "b", "c", "d"))
        assertEquals(setOf("a", "b", "d"), result.deleted) // "b" was already gone
        assertEquals(listOf("a", "d"), shelf.deleted)
        assertEquals(ServerMessages.forError(ServerException(500, "internal", null)), result.problem)
    }

    @Test fun deletingStopsWhenTheInternetIsGone() {
        val shelf = Shelf(ServerInfo(0L, 0, 2), emptyList())
        shelf.failures = mapOf("b" to IOException("offline"))
        val result = ServerStorage.delete(shelf, listOf("a", "b", "c"))
        assertEquals(setOf("a"), result.deleted)
        assertEquals(listOf("a"), shelf.deleted)
        assertEquals("Could not reach the server. Try again when the internet is back", result.problem)
    }

    @Test fun allGoneMeansNoProblem() {
        assertNull(ServerStorage.delete(Shelf(ServerInfo(0L, 0, 2), emptyList()), listOf("a")).problem)
    }
}
