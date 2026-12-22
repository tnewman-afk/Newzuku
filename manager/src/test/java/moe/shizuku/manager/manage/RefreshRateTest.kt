package moe.shizuku.manager.manage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The dumps are cut from a Xiaomi 17 Pro Max on HyperOS 4, Android 17. */
class RefreshRateTest {

    private fun specs(min: String, max: String) =
        "    mDesiredDisplayModeSpecs={baseModeId=1 allowGroupSwitching=false " +
            "primary=physical: (0.0 Infinity) render:  ($min $max) " +
            "appRequest=physical: (0.0 Infinity) render:  (0.0 120.0) idleScreenRefreshRateConfig=null}\n"

    private val xiaomi = specs("0.0", "60.0") +
        // A second screen, with limits of its own.
        specs("0.0", "120.0") +
        "    mDefaultRefreshRate: 0.0\n    mDefaultPeakRefreshRate: 120.0\n" +
        "      PRIORITY_MIUI_REFRESH_RATE -> RenderVote{ RefreshRateVote{  mMinRefreshRate=0.0, mMaxRefreshRate=60.0 } }\n"

    @Test
    fun `a phone is Xiaomi's by the rule it uses`() {
        assertTrue(RefreshRate.isXiaomi(xiaomi))
        assertFalse(RefreshRate.isXiaomi(specs("0.0", "120.0")))
        assertFalse(RefreshRate.isXiaomi(null))
    }

    @Test
    fun `HyperOS needs both of its settings, the choice first`() {
        assertEquals(
            "settings put secure user_refresh_rate 90 && settings put secure miui_refresh_rate 90",
            RefreshRate.setMax(90, true)
        )
        assertEquals("settings put system peak_refresh_rate 90", RefreshRate.setMax(90, false))
    }

    @Test
    fun `reset writes the default on HyperOS and deletes the setting elsewhere`() {
        assertEquals(RefreshRate.setMax(120, true), RefreshRate.resetMax(true, 120))
        assertNull(RefreshRate.resetMax(true, null))
        assertEquals("settings delete system peak_refresh_rate", RefreshRate.resetMax(false, null))
    }

    @Test
    fun `the default is the phone's own, or the fastest it can do`() {
        assertEquals(120, RefreshRate.defaultMax(xiaomi, listOf(60, 90, 144)))
        assertEquals(144, RefreshRate.defaultMax("mDefaultPeakRefreshRate: 0.0", listOf(60, 90, 144)))
        assertNull(RefreshRate.defaultMax(null, emptyList()))
    }

    @Test
    fun `the limits are the built-in screen's`() {
        assertEquals(RefreshRate.Limits(0f, 60f), RefreshRate.limits(xiaomi))
        assertEquals(
            RefreshRate.Limits(0f, Float.POSITIVE_INFINITY),
            RefreshRate.limits(specs("0.0", "Infinity"))
        )
        assertNull(RefreshRate.limits("primaryRefreshRateRange=(0.0 60.0)"))
    }

    @Test
    fun `a limit counts once the display has it`() {
        assertEquals(true, RefreshRate.maxInForce(xiaomi, 60))
        assertEquals(true, RefreshRate.maxInForce(specs("0.0", "60.000004"), 60))
        assertEquals(false, RefreshRate.maxInForce(specs("0.0", "120.0"), 60))
        assertEquals(false, RefreshRate.minInForce(specs("0.0", "120.0"), 120))
        assertEquals(true, RefreshRate.minInForce(specs("119.99", "120.0"), 120))
        assertNull(RefreshRate.maxInForce("", 60))
    }
}
