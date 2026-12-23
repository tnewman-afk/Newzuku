package moe.shizuku.manager.manage

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.service.UltraBatterySaverService
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.runShellCommand
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

/**
 * Turns Xiaomi's Ultra battery saver on when the battery is nearly empty.
 *
 * A phone that runs out restarts, and a server started over ADB does not come back from that until
 * somebody starts it again. The saver makes the last few percent last for hours, which is usually
 * long enough to reach a charger.
 *
 * Neither the shell nor an app may switch the saver on: the call for it asks for a permission only
 * Xiaomi's own apps hold. What there is, is the button in the notification HyperOS itself posts at
 * 5%. So that button is looked up and pressed. The saver's quick settings tile would do the same, but
 * it refuses while the phone is locked, and only answers while the panel is open.
 */
object UltraBatterySaver {

    private const val TAG = "UltraBatterySaver"

    /** The level the saver is turned on at. */
    const val LEVEL = 4

    /** The level HyperOS posts its notification at, and so the first one it can be found at. */
    const val BUTTON_LEVEL = 5

    const val SECURITY_CENTER = "com.miui.securitycenter"
    private const val TILE = "com.miui.superpower.notification.SuperPowerTileService"
    private const val BUTTON_ACTION = "com.miui.powercenter.action.ENTERSUPERPOWER_FROMNOTIFICATION"
    private const val SETTINGS_ACTION = "com.miui.powercenter.SUPERPOWER_SAVE"
    private const val STATE = "settings get system power_supersave_mode_open"

    enum class Step {
        /** Nothing to do at this level. */
        WAIT,

        /** The battery is out of danger: the next time it runs down counts anew. */
        RESET,

        /** Find the button while its notification is fresh, before anybody swipes it away. */
        PREPARE,

        ENTER
    }

    /**
     * What a battery reading asks for.
     *
     * [spent] is whether the saver was already turned on for this run down. Somebody who leaves it
     * at 3% wants it off, and is not to be put back into it a percent later.
     */
    fun decide(level: Int, charging: Boolean, spent: Boolean): Step = when {
        level < 0 -> Step.WAIT
        charging || level > BUTTON_LEVEL -> Step.RESET
        spent -> Step.WAIT
        level <= LEVEL -> Step.ENTER
        else -> Step.PREPARE
    }

    /**
     * Whether this phone has the saver.
     *
     * The tile ships disabled, and Xiaomi's app enables it once its own check of the phone has
     * passed. That answer is used rather than a guess from the brand or the version: there are
     * Xiaomi phones without the saver, and Xiaomi phones running another ROM.
     */
    fun isSupported(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && runCatching {
            context.packageManager.getComponentEnabledSetting(ComponentName(SECURITY_CENTER, TILE)) ==
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }.getOrDefault(false)

    fun hasWorkToDo(context: Context): Boolean =
        ShizukuSettings.getUltraBatterySaver() && isSupported(context)

    fun setEnabled(context: Context, enabled: Boolean) {
        ShizukuSettings.setUltraBatterySaver(enabled)
        ShizukuSettings.setUltraBatterySaverSpent(false)
        UltraBatterySaverService.refresh(context)
    }

    /** Whether the saver is on. Null when the shell cannot be asked. Not for the main thread. */
    fun isOn(): Boolean? = runShellCommand(STATE)?.let { it.trim() == "1" }

    /** The saver's own screen, for when it has to be turned on by hand. */
    fun settingsIntent(): Intent =
        Intent(SETTINGS_ACTION).setPackage(SECURITY_CENTER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** The button that turns the saver on, or null when [notification] is another one. */
    fun buttonIn(notification: Notification): PendingIntent? =
        notification.actions?.firstNotNullOfOrNull { action ->
            action.actionIntent?.takeIf { it.creatorPackage == SECURITY_CENTER && opens(it) == BUTTON_ACTION }
        }

    /**
     * What a button does, which only the shell may ask.
     *
     * The label is translated and the same notification id is used for others, so neither says
     * which button this is. A button that cannot be read is not pressed.
     */
    private fun opens(button: PendingIntent): String? = runCatching {
        val sender = PendingIntent::class.java.getMethod("getTarget").invoke(button)
        val activity = Class.forName("android.app.IActivityManager\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, ShizukuBinderWrapper(SystemServiceHelper.getSystemService("activity")))
        val intent = Class.forName("android.app.IActivityManager")
            .getMethod("getIntentForIntentSender", Class.forName("android.content.IIntentSender"))
            .invoke(activity, sender) as Intent?
        intent?.action
    }.getOrElse {
        Diag.warn(TAG, "could not read a button of the battery notification", it)
        null
    }

    /**
     * Has the shell bring this app back once the saver is off again.
     *
     * The saver force stops every app it does not know, this one included, and that takes the
     * alarms along with the services. The server is not an app and stays, and it has been seen to
     * start this app again within a second. That is a side effect of handing out its binder though,
     * and without it the battery would go unwatched the next time. The loop runs beside the server,
     * gives up if the saver never comes on, and asks for the same provider the server does.
     */
    fun comeBackAfterwards() {
        val app = BuildConfig.APPLICATION_ID
        val loop = "i=0; while [ \$i -lt 30 ] && [ \"\$($STATE)\" != 1 ]; do sleep 1; i=\$((i+1)); done; " +
            "[ \"\$($STATE)\" = 1 ] || exit; " +
            "while [ \"\$($STATE)\" = 1 ]; do sleep 20; done; " +
            "cmd deviceidle tempwhitelist -d 30000 $app; " +
            "content call --uri content://$app.shizuku --method wake"
        runShellCommand("setsid sh -c '$loop' >/dev/null 2>&1 </dev/null & echo started")
    }
}
