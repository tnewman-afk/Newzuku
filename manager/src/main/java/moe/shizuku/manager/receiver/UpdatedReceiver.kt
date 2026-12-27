package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import moe.shizuku.manager.utils.UpdateHelper

/**
 * The first thing that runs in a new version.
 *
 * An update ends the app and nothing starts it again, and with it go the watchdog, the alarms and
 * whatever else waits in this process. Being called here is what brings the process back, and
 * ShizukuApplication then starts all of that as it does every time.
 */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) UpdateHelper.updated()
    }
}
