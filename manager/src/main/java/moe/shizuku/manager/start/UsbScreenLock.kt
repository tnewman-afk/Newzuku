package moe.shizuku.manager.start

import android.os.Build
import android.os.IBinder
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.runShellCommand
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

/**
 * The device setting that ends an adb-started server when the screen is locked.
 *
 * A server started over adb lives in adbd's own process group, and the shell is not allowed to move
 * it out, so whatever restarts adbd takes the server with it. The usual restart is not anybody
 * turning debugging off: it is "Default USB configuration" in Developer options being anything but
 * "No data transfer". Android then drops the USB functions when the screen locks and puts them back
 * when it is unlocked, and each change restarts adbd - which is Shizuku "stopping by itself" on
 * Xiaomi, Samsung and others, and a watchdog starting it over and over.
 *
 * It is the user's setting, so it is only read here, and changed when they ask for it.
 */
object UsbScreenLock {

    private const val TAG = "UsbScreenLock"
    private const val SHELL_UID = 2000
    private const val MARK = "usb-done"

    /** Whether locking the screen will stop the server that is running now. Not for the main thread. */
    fun stopsServer(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !ShizukuStateMachine.isRunning()) return false
        return runCatching {
            // A root server moves itself out of that group and does not mind.
            Shizuku.getUid() == SHELL_UID && screenUnlockedFunctions() != 0L
        }.getOrElse {
            Diag.warn(TAG, "could not read the default USB configuration", it)
            false
        }
    }

    /**
     * Sets the default USB configuration to "No data transfer".
     *
     * Android applies it at once, which can restart adbd one last time.
     */
    fun fix(): Boolean =
        runShellCommand("svc usb setScreenUnlockedFunctions; echo $MARK")?.contains(MARK) == true

    private fun screenUnlockedFunctions(): Long {
        val service = SystemServiceHelper.getSystemService("usb") ?: return 0L
        val usb = Class.forName("android.hardware.usb.IUsbManager\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, ShizukuBinderWrapper(service))
        return Class.forName("android.hardware.usb.IUsbManager")
            .getMethod("getScreenUnlockedFunctions")
            .invoke(usb) as Long
    }
}
