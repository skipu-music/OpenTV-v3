package com.opentv.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClapDetectorTest {
    private val frameMs = 20L

    /** Plays a made-up room: [background] dB everywhere except short loud bursts. Returns every action with its time. */
    private class Room(val detector: ClapDetector, val background: Double = -60.0) {
        var now = 0L
        val actions = ArrayList<Pair<Long, ClapAction>>()

        fun frame(db: Double) {
            detector.onLevel(db, now)?.let { actions.add(now to it) }
            now += 20L
        }

        fun quiet(ms: Long) = repeat((ms / 20L).toInt()) { frame(background) }

        /** A clap: one loud frame that dies away over three more. */
        fun clap(peak: Double = -12.0) {
            frame(peak)
            frame(peak - 14)
            frame(peak - 28)
            frame(background)
        }

        fun sound(db: Double, ms: Long) = repeat((ms / 20L).toInt()) { frame(db) }
    }

    private fun room(bg: Double = -60.0) = Room(ClapDetector(), bg)

    @Test fun twoClapsMeanNextChannel() {
        val r = room()
        r.quiet(1000)
        r.clap(); r.quiet(300); r.clap()
        r.quiet(1500)
        assertEquals(1, r.actions.size)
        assertEquals(ClapAction.NEXT_CHANNEL, r.actions[0].second)
        // decided shortly after the second clap's quiet period, not before
        assertTrue(r.actions[0].first >= 1000 + 300 + 650)
    }

    @Test fun threeClapsMeanPreviousChannel() {
        val r = room()
        r.quiet(1000)
        r.clap(); r.quiet(250); r.clap(); r.quiet(250); r.clap()
        r.quiet(1500)
        assertEquals(listOf(ClapAction.PREVIOUS_CHANNEL), r.actions.map { it.second })
    }

    @Test fun aSingleClapDoesNothing() {
        val r = room()
        r.quiet(1000); r.clap(); r.quiet(3000)
        assertEquals(0, r.actions.size)
    }

    @Test fun fourOrMoreClapsDoNothing() {
        val r = room()
        r.quiet(1000)
        repeat(5) { r.clap(); r.quiet(250) }
        r.quiet(2000)
        assertEquals(0, r.actions.size)
    }

    @Test fun twoBurstsTooCloseCountAsOneClap() {
        val r = room()
        r.quiet(1000)
        r.clap(); r.quiet(60); r.clap() // an echo, not a second clap
        r.quiet(2000)
        assertEquals(0, r.actions.size)
    }

    @Test fun clapsFarApartAreSeparateSingles() {
        val r = room()
        r.quiet(1000)
        r.clap(); r.quiet(1200); r.clap()
        r.quiet(2000)
        assertEquals(0, r.actions.size)
    }

    @Test fun aLongLoudSoundIsNotAClap() {
        val r = room()
        r.quiet(1000)
        r.sound(-15.0, 400) // speech or a loud scene: two bursts that would count as claps if they were short
        r.quiet(200)
        r.sound(-15.0, 400)
        r.quiet(2000)
        assertEquals(0, r.actions.size)
    }

    @Test fun aSteadyLoudTvDoesNotTrigger() {
        val r = room(bg = -22.0)
        r.quiet(5000)
        assertEquals(0, r.actions.size)
    }

    @Test fun clapsOverALoudBackgroundStillWork() {
        val r = room(bg = -30.0)
        r.quiet(1500)
        r.clap(peak = -8.0); r.quiet(300); r.clap(peak = -8.0)
        r.quiet(1500)
        assertEquals(listOf(ClapAction.NEXT_CHANNEL), r.actions.map { it.second })
    }

    @Test fun tooQuietASpikeIsIgnored() {
        val r = room(bg = -75.0)
        r.quiet(1000)
        r.clap(peak = -52.0); r.quiet(300); r.clap(peak = -52.0) // 23 dB rise, but a whisper
        r.quiet(2000)
        assertEquals(0, r.actions.size)
    }

    @Test fun afterAChangeTheNextClapsWaitForTheCooldown() {
        val r = room()
        r.quiet(1000)
        r.clap(); r.quiet(300); r.clap()
        r.quiet(700)                       // decided here
        assertEquals(1, r.actions.size)
        r.clap(); r.quiet(300); r.clap()   // inside the cooldown: ignored
        r.quiet(1500)
        assertEquals(1, r.actions.size)
        r.clap(); r.quiet(300); r.clap()   // after it: works again
        r.quiet(1500)
        assertEquals(2, r.actions.size)
    }

    @Test fun resetForgetsAHalfFinishedRun() {
        val d = ClapDetector()
        val r = Room(d)
        r.quiet(1000)
        r.clap()
        d.reset()
        r.quiet(300); r.clap(); r.quiet(2000)
        assertEquals(0, r.actions.size)
    }

    @Test fun measuresLoudnessInDecibels() {
        assertEquals(-90.3, ClapDetector.levelDb(ShortArray(320)), 0.1)
        val full = ShortArray(320) { if (it % 2 == 0) 32767 else (-32767).toShort() }
        assertEquals(0.0, ClapDetector.levelDb(full), 0.1)
        val half = ShortArray(320) { if (it % 2 == 0) 16384 else (-16384).toShort() }
        assertEquals(-6.0, ClapDetector.levelDb(half), 0.1)
        assertEquals(-90.0, ClapDetector.levelDb(ShortArray(0)), 0.0)
    }

    @Test fun sensitivityChoicesDiffer() {
        // a soft clap (30 dB over a quiet room, but only -42 dB absolute) is heard on high and missed on low
        fun hears(level: Int): Boolean {
            val r = Room(ClapDetector.forSensitivity(level), background = -75.0)
            r.quiet(1000); r.clap(peak = -42.0); r.quiet(300); r.clap(peak = -42.0); r.quiet(1500)
            return r.actions.isNotEmpty()
        }
        assertEquals(false, hears(0))
        assertEquals(false, hears(1))
        assertEquals(true, hears(2))
        assertNull(ClapDetector().onLevel(-60.0, 0L))
    }
}
