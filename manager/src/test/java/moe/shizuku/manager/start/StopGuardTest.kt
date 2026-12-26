package moe.shizuku.manager.start

import moe.shizuku.manager.R
import moe.shizuku.manager.manage.Hiding
import moe.shizuku.manager.manage.LabSwitch
import moe.shizuku.manager.manage.Signal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is asked about before it stops a running Shizuku, and what is left alone. */
class StopGuardTest {

    private fun warning(
        switch: LabSwitch,
        on: Boolean,
        overAdb: Boolean = true,
        cuts: (Signal) -> Boolean = { true }
    ) = StopGuard.switchWarning(switch, on, overAdb, cuts)

    @Test
    fun `switching the service or debugging off is asked about`() {
        assertEquals(R.string.confirm_stop_message, warning(LabSwitch.SERVICE, on = false))
        assertEquals(R.string.confirm_stop_message, warning(LabSwitch.USB_DEBUGGING, on = false))
        assertEquals(R.string.confirm_stop_message, warning(LabSwitch.WIRELESS_DEBUGGING, on = false))
        assertEquals(
            R.string.confirm_stop_maybe_message,
            warning(LabSwitch.DEVELOPER_OPTIONS, on = false)
        )
    }

    @Test
    fun `switching them on is not`() {
        listOf(
            LabSwitch.SERVICE,
            LabSwitch.USB_DEBUGGING,
            LabSwitch.WIRELESS_DEBUGGING,
            LabSwitch.DEVELOPER_OPTIONS
        ).forEach { assertNull(it.name, warning(it, on = true)) }
    }

    @Test
    fun `a root service is only stopped by stopping it`() {
        LabSwitch.entries.forEach { switch ->
            listOf(true, false).forEach { on ->
                val expected = R.string.confirm_stop_message
                    .takeIf { switch == LabSwitch.SERVICE && !on }
                assertEquals("${switch.name} $on", expected, warning(switch, on, overAdb = false))
            }
        }
    }

    @Test
    fun `hiding is asked about when it is switched on and would cut the connection`() {
        val hiding = R.string.confirm_stop_hiding_message
        val usbOnly = { signal: Signal -> signal == Signal.USB_DEBUGGING }

        assertEquals(hiding, warning(LabSwitch.HIDE_USB_DEBUGGING, on = true, cuts = usbOnly))
        assertNull(warning(LabSwitch.HIDE_WIRELESS_DEBUGGING, on = true, cuts = usbOnly))
        assertEquals(hiding, warning(LabSwitch.HIDING, on = true, cuts = usbOnly))
        assertNull(warning(LabSwitch.HIDING, on = true, cuts = { false }))
        assertNull(warning(LabSwitch.HIDING, on = false))
    }

    @Test
    fun `hiding either debugging toggle can cut the connection unless it is refused`() {
        // Not narrowed by the recorded start: one from a computer records none, and the USB
        // debugging it lives on was hidden without a question.
        Signal.entries.forEach { signal ->
            val debugging = signal == Signal.USB_DEBUGGING || signal == Signal.WIRELESS_DEBUGGING
            assertEquals(signal.name, debugging, Hiding.cutsSession(signal, refused = false))
            assertFalse(signal.name, Hiding.cutsSession(signal, refused = true))
        }
    }

    @Test
    fun `only the switches marked as able to stop the service ever warn`() {
        // The tile and the widget read the mark and nothing else, so a rule without one would be a
        // question that is never asked.
        LabSwitch.entries.forEach { switch ->
            val warns = warning(switch, on = true) != null || warning(switch, on = false) != null
            assertEquals(switch.name, switch.canStopShizuku, warns)
        }
    }

    @Test
    fun `commands that end the service are recognised`() {
        listOf(
            "settings put global adb_enabled 0",
            "settings put --user 0 global adb_wifi_enabled 0",
            "reboot",
            "reboot recovery",
            "sync; reboot",
            "su -c reboot",
            "su -c 'reboot bootloader'",
            "svc power shutdown",
            "stop adbd",
            "setprop ctl.restart adbd",
            "pkill -f shizuku_server",
            "pm uninstall --user 0 $OWN",
            "cmd package uninstall $OWN"
        ).forEach { assertTrue(it, StopGuard.commandStops(it, OWN)) }
    }

    @Test
    fun `ordinary commands are not`() {
        listOf(
            "ls",
            "settings get global adb_enabled",
            "settings put global adb_enabled 1",
            "settings put global window_animation_scale 0",
            "echo reboot",
            "getprop ro.boot.bootreason",
            "dumpsys package $OWN",
            "pidof adbd",
            "pm uninstall --user 0 com.example.app",
            "pm uninstall --user 0 $OWN.other",
            "am force-stop com.example.app"
        ).forEach { assertFalse(it, StopGuard.commandStops(it, OWN)) }
    }

    private companion object {
        const val OWN = "moe.shizuku.privileged.api"
    }
}
