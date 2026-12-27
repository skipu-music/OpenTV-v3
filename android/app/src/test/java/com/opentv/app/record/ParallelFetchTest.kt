package com.opentv.app.record

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class ParallelFetchTest {
    private val file = ByteArray(10_050) { (it * 7 % 251).toByte() }

    private fun part(a: Long, b: Long) = file.copyOfRange(a.toInt(), b.toInt())

    @Test
    fun theFileComesOutWholeWhicheverPieceArrivesFirstAndNeverMoreThanFourAtOnce() {
        val out = ByteArrayOutputStream()
        val now = AtomicInteger()
        val most = AtomicInteger()
        val end = ParallelFetch.run(0L, file.size.toLong(), out, { false }, {}, piece = 1000) { a, b, _ ->
            most.accumulateAndGet(now.incrementAndGet(), ::maxOf)
            Thread.sleep(if (a % 4000L == 0L) 30L else 5L) // every fourth piece is slow
            now.decrementAndGet()
            part(a, b)
        }
        assertEquals(file.size.toLong(), end)
        assertArrayEquals(file, out.toByteArray())
        assertTrue("side by side: ${most.get()}", most.get() in 2..4)
    }

    @Test
    fun aPieceThatFailsLeavesEverythingBeforeItWrittenAndIsReported() {
        val out = ByteArrayOutputStream()
        try {
            ParallelFetch.run(0L, file.size.toLong(), out, { false }, {}, piece = 1000) { a, b, _ ->
                if (a == 3000L) throw IOException("lost")
                part(a, b)
            }
            fail("no error")
        } catch (e: IOException) {
            assertEquals("lost", e.message)
        }
        assertArrayEquals(part(0, 3000), out.toByteArray())
    }

    @Test
    fun aRefusalFromTheServerKeepsItsKind() {
        try {
            ParallelFetch.run(0L, 5_000L, ByteArrayOutputStream(), { false }, {}, piece = 1000) { _, _, _ ->
                throw ServerException(404, "not_found", null)
            }
            fail("no error")
        } catch (e: ServerException) {
            assertEquals(404, e.status)
        }
    }

    @Test
    fun callingItOffStopsWithWhatIsThere() {
        val out = ByteArrayOutputStream()
        var reached = 0L
        val end = ParallelFetch.run(0L, file.size.toLong(), out, { reached >= 2000L }, { reached = it }, piece = 1000) { a, b, stop ->
            if (a >= 6000L) while (!stop()) Thread.sleep(5L) // would wait for ever
            part(a, b)
        }
        assertEquals(2000L, end)
        assertArrayEquals(part(0, 2000), out.toByteArray())
    }
}
