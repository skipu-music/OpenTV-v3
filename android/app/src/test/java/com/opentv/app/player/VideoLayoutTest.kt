package com.opentv.app.player

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoLayoutTest {
    private val eps = 0.01f

    // 16:9 video on a 20:9 phone (2400x1080)
    private fun size(mode: ScaleMode, vw: Int = 1280, vh: Int = 720, par: Float = 1f) =
        VideoLayout.contentSize(mode, 2400f, 1080f, vw, vh, par)

    @Test fun fitKeepsWholePictureWithBars() {
        val s = size(ScaleMode.FIT)
        assertEquals(1920f, s.width, eps); assertEquals(1080f, s.height, eps)
    }

    @Test fun fillCoversContainerAndCrops() {
        val s = size(ScaleMode.FILL)
        assertEquals(2400f, s.width, eps); assertEquals(1350f, s.height, eps)
    }

    @Test fun stretchEqualsContainer() {
        val s = size(ScaleMode.STRETCH)
        assertEquals(2400f, s.width, eps); assertEquals(1080f, s.height, eps)
    }

    @Test fun originalIsNativePixels() {
        val s = size(ScaleMode.ORIGINAL)
        assertEquals(1280f, s.width, eps); assertEquals(720f, s.height, eps)
    }

    @Test fun originalCanExceedContainer() {
        val s = size(ScaleMode.ORIGINAL, 3840, 2160)
        assertEquals(3840f, s.width, eps); assertEquals(2160f, s.height, eps)
    }

    @Test fun nonSquarePixelsWidenDisplay() {
        // 720x576 PAL 16:9 (PAR 1.4222) displays as ~1024x576
        val s = size(ScaleMode.ORIGINAL, 720, 576, 1.4222f)
        assertEquals(1024f, s.width, 0.5f); assertEquals(576f, s.height, eps)
    }

    @Test fun unknownVideoSizeUsesContainer() {
        for (m in ScaleMode.entries) {
            val s = size(m, 0, 0)
            assertEquals(2400f, s.width, eps); assertEquals(1080f, s.height, eps)
        }
    }

    @Test fun cycleOrderAndWrap() {
        assertEquals(
            listOf(ScaleMode.FIT, ScaleMode.FILL, ScaleMode.STRETCH, ScaleMode.ORIGINAL, ScaleMode.FIT),
            generateSequence(ScaleMode.FIT) { it.next() }.take(5).toList()
        )
    }

    @Test fun idRoundTripAndFallback() {
        for (m in ScaleMode.entries) assertEquals(m, ScaleMode.fromId(m.id))
        assertEquals(ScaleMode.FIT, ScaleMode.fromId("bogus"))
        assertEquals(ScaleMode.FIT, ScaleMode.fromId(null))
    }

    @Test fun toastDetailShowsPixelsOnlyForOriginal() {
        assertEquals("1280 × 720 px", VideoLayout.toastDetail(ScaleMode.ORIGINAL, 1280, 720))
        assertEquals(ScaleMode.FILL.hint, VideoLayout.toastDetail(ScaleMode.FILL, 1280, 720))
    }
}
