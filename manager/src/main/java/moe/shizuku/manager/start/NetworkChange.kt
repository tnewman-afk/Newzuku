package moe.shizuku.manager.start

import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbStarter
import moe.shizuku.manager.manage.Hiding
import moe.shizuku.manager.manage.Signal
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.EnvironmentUtils

/**
 * Keeping a server that was started over wireless debugging when the Wi-Fi changes.
 *
 * Wireless debugging belongs to one network. Leaving it, or moving to another, makes Android switch
 * it off, and when nothing else wants adbd Android stops adbd as well. The server is a process adbd
 * started and the shell may not move it out of adbd's group, so it goes too.
 *
 * USB debugging is the something else. It needs no cable: with the switch on, adbd stays whatever
 * the network does, and the port TCP mode opens on it is there to start the server again without
 * any network. So a wireless start switches it on first. Before the server and not after it, because
 * changing it can restart adbd.
 */
object NetworkChange {

    /**
     * Whether a wireless start should switch USB debugging on.
     *
     * Not for somebody who has it switched off after every start or hidden from an app: those say
     * outright that it is to be off, and this would be undoing it each time.
     */
    internal fun wantsUsbDebugging(keep: Boolean, offAfterStart: Boolean, hiddenFromApps: Boolean): Boolean =
        keep && !offAfterStart && !hiddenFromApps

    /**
     * Makes the start that is about to happen one that outlives its network. True when USB debugging
     * is now known to be on, and false when that was not wanted or not allowed.
     */
    suspend fun prepare(context: Context): Boolean {
        val wanted = wantsUsbDebugging(
            keep = ShizukuSettings.getKeepAcrossNetworks(),
            // The second switch only counts while the first is on.
            offAfterStart = ShizukuSettings.getAutoDisableUsbDebugging() &&
                ShizukuSettings.getAutoDisableUsbDebuggingAfterStart(),
            hiddenFromApps = Hiding.appsFor(Signal.USB_DEBUGGING).isNotEmpty()
        )
        if (!wanted) return false
        // Written without asking first: Android 17 hides the answer, and 1 over 1 changes nothing.
        if (!context.writeGlobalSetting(Settings.Global.ADB_ENABLED, 1)) return false
        // Android forgets a key that has not connected for a week. The one from pairing is what opens
        // the port again later, and a phone that is never restarted would not use it for longer.
        context.writeGlobalLongSetting("adb_allowed_connection_time", 0L)
        Diag.info(AppConstants.TAG, "Wireless start: USB debugging is on, so that a change of Wi-Fi does not end the server")
        // With USB debugging off until now and no network, adbd is only just starting. A port it had open
        // earlier since the restart comes back with it, and is the one way in without a network.
        val port = EnvironmentUtils.getAdbTcpPort()
        if (port > 0) withTimeoutOrNull(PORT_WAIT_MS) { while (!AdbStarter.isPortListening(port)) delay(200) }
        return true
    }

    private const val PORT_WAIT_MS = 3_000L
}
