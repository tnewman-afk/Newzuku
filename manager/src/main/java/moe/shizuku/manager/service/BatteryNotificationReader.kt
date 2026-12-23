package moe.shizuku.manager.service

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.os.Process
import android.service.notification.NotificationListenerService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.manage.UltraBatterySaver
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.runShellCommand

/**
 * Reads one notification, HyperOS's own about the battery, for [UltraBatterySaver].
 *
 * Notification access covers everybody's notifications, so it is not held. The shell gives it for
 * the seconds [findButton] needs and takes it back, only Xiaomi's are looked at, and nothing is kept
 * but the button.
 */
class BatteryNotificationReader : NotificationListenerService() {

    override fun onListenerConnected() {
        connected.value = this
    }

    override fun onListenerDisconnected() {
        connected.value = null
    }

    override fun onDestroy() {
        connected.value = null
        super.onDestroy()
    }

    private fun button(): PendingIntent? = runCatching {
        activeNotifications.orEmpty()
            .filter { it.packageName == UltraBatterySaver.SECURITY_CENTER }
            .firstNotNullOfOrNull { UltraBatterySaver.buttonIn(it.notification) }
    }.getOrElse {
        Diag.warn(TAG, "could not read the battery notification", it)
        null
    }

    companion object {
        private const val TAG = "UltraBatterySaver"
        private const val CONNECT_MS = 10_000L

        /** The notification is posted for the same reading that brings us here, so it may be late. */
        private const val POSTED_MS = 8_000L
        private const val POLL_MS = 500L

        private val connected = MutableStateFlow<BatteryNotificationReader?>(null)

        /** The button that turns the saver on, or null when HyperOS is not showing it. */
        suspend fun findButton(context: Context): PendingIntent? {
            val me = ComponentName(context, BatteryNotificationReader::class.java).flattenToString()
            val user = Process.myUid() / 100_000
            runShellCommand("cmd notification allow_listener $me $user")
            try {
                val reader = withTimeoutOrNull(CONNECT_MS) { connected.filterNotNull().first() }
                if (reader == null) {
                    Diag.warn(TAG, "the battery notification could not be read: no access")
                    return null
                }
                return withTimeoutOrNull(POSTED_MS) {
                    var button = reader.button()
                    while (button == null) {
                        delay(POLL_MS)
                        button = reader.button()
                    }
                    button
                }
            } finally {
                runShellCommand("cmd notification disallow_listener $me $user")
            }
        }
    }
}
