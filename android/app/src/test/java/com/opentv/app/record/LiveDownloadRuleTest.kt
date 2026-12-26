package com.opentv.app.record

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveDownloadRuleTest {
    @Test
    fun theViewersPauseComesFirst() {
        assertEquals(DownloadBlock.PAUSED, LiveDownloadRule.block(paused = true, wifiOnly = true) { false })
        assertEquals(DownloadBlock.PAUSED, LiveDownloadRule.block(paused = true, wifiOnly = false) { true })
    }

    @Test
    fun wifiOnlyWaitsUntilThereIsWifi() {
        assertEquals(DownloadBlock.WAITING_FOR_WIFI, LiveDownloadRule.block(paused = false, wifiOnly = true) { false })
        assertEquals(null, LiveDownloadRule.block(paused = false, wifiOnly = true) { true })
    }

    @Test
    fun withoutTheSettingAnyNetworkWillDoAndItIsNotEvenLookedUp() {
        assertEquals(null, LiveDownloadRule.block(paused = false, wifiOnly = false) { throw AssertionError("not asked") })
    }
}
