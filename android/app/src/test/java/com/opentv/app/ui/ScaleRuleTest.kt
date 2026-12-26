package com.opentv.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ScaleRuleTest {
    @Test
    fun valuesStayInsideTheLimitsAndOnFivePercentMarks() {
        assertEquals(1f, ScaleRule.display(1f), 0f)
        assertEquals(1.15f, ScaleRule.display(2f), 0f)
        assertEquals(0.85f, ScaleRule.display(0.1f), 0f)
        assertEquals(1.30f, ScaleRule.text(5f), 0f)
        assertEquals(1.10f, ScaleRule.text(1.112f), 0f)
        assertEquals(1f, ScaleRule.text(Float.NaN), 0f)
    }

    @Test
    fun theSlidersStopEveryFivePercent() {
        assertEquals(5, ScaleRule.stops(ScaleRule.DISPLAY_MIN, ScaleRule.DISPLAY_MAX))
        assertEquals(8, ScaleRule.stops(ScaleRule.TEXT_MIN, ScaleRule.TEXT_MAX))
        assertEquals(115, ScaleRule.percent(ScaleRule.DISPLAY_MAX))
    }
}
