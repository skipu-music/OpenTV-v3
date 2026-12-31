package com.opentv.app.cloud

import com.opentv.app.record.ServerException
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class ReadyWatchTest {
    @Test fun `a server at an old address is asked at once`() {
        val watch = ReadyWatch(newAddress = false)
        assertEquals(0L, watch.pauseMs())
        assertEquals(ReadyWatch.Next.READY, watch.looked(null))
    }

    @Test fun `a new address gets a head start and is then asked often`() {
        val watch = ReadyWatch(newAddress = true)
        assertEquals(ReadyWatch.HEAD_START_MS, watch.pauseMs())
        assertEquals(ReadyWatch.Next.AGAIN, watch.looked(IOException("handshake")))
        assertEquals(ReadyWatch.OFTEN_MS, watch.pauseMs())
        assertEquals(ReadyWatch.Next.AGAIN, watch.looked(ServerException(404, "http_404", null)))
        assertEquals(ReadyWatch.Next.READY, watch.looked(null))
    }

    @Test fun `it looks less often later and stops after half an hour`() {
        val watch = ReadyWatch(newAddress = true)
        var waited = 0L
        var looks = 0
        var next = ReadyWatch.Next.AGAIN
        var last = 0L
        while (next == ReadyWatch.Next.AGAIN) {
            last = watch.pauseMs()
            waited += last
            looks++
            next = watch.looked(IOException("silent"))
        }
        assertEquals(ReadyWatch.Next.GIVE_UP, next)
        assertEquals(ReadyWatch.SELDOM_MS, last)
        assertEquals(true, waited >= ReadyWatch.GIVE_UP_MS && waited < ReadyWatch.GIVE_UP_MS + ReadyWatch.SELDOM_MS)
        assertEquals(true, looks in 100..200)
    }

    @Test fun `only refusals in a row are an error`() {
        val watch = ReadyWatch(newAddress = false)
        val refused = ServerException(401, "unauthorized", null)
        repeat(ReadyWatch.REFUSALS - 1) { assertEquals(ReadyWatch.Next.AGAIN, watch.looked(refused)) }
        assertEquals(ReadyWatch.Next.AGAIN, watch.looked(IOException("lost"))) // starts counting anew
        repeat(ReadyWatch.REFUSALS - 1) { assertEquals(ReadyWatch.Next.AGAIN, watch.looked(refused)) }
        assertEquals(ReadyWatch.Next.REFUSED, watch.looked(ServerException(500, "not_configured", null)))
    }
}
