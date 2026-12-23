package moe.shizuku.manager.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.manage.UltraBatterySaver
import moe.shizuku.manager.manage.UltraBatterySaver.Step
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.createChannelCompat
import rikka.shizuku.Shizuku

/**
 * Watches the battery for [UltraBatterySaver].
 *
 * A foreground service, because the battery level is only sent to receivers of a running process,
 * and this one has to be running after hours in a pocket. There is no polling: Android sends the
 * level when it changes.
 */
class UltraBatterySaverService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** One reading at a time; the ones that arrive meanwhile are repeats of the same level. */
    private val busy = Mutex()

    /** Found at 5% and kept, so that swiping the notification away does not matter. */
    @Volatile
    private var button: PendingIntent? = null

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onBattery(intent)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val notification = watchingNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        ContextCompat.registerReceiver(
            this,
            batteryReceiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        runCatching { unregisterReceiver(batteryReceiver) }
        scope.cancel()
        super.onDestroy()
    }

    private fun onBattery(intent: Intent) {
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val raw = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val level = if (raw < 0) -1 else raw * 100 / scale
        // The status rather than the plug, as HyperOS does: a phone can be plugged in and still
        // run down.
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        when (val step = UltraBatterySaver.decide(level, charging, ShizukuSettings.getUltraBatterySaverSpent())) {
            Step.WAIT -> Unit
            Step.RESET -> {
                button = null
                if (ShizukuSettings.getUltraBatterySaverSpent()) ShizukuSettings.setUltraBatterySaverSpent(false)
            }
            Step.PREPARE, Step.ENTER -> scope.launch {
                if (!busy.tryLock()) return@launch
                try {
                    awake { if (step == Step.ENTER) enter(level) else prepare() }
                } finally {
                    busy.unlock()
                }
            }
        }
    }

    /** The phone may be asleep in a pocket, and would go back to it between two steps. */
    private suspend fun awake(block: suspend () -> Unit) {
        val lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "newzuku:ultra-battery-saver")
        lock.acquire(WAKE_MS)
        try {
            block()
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    private suspend fun prepare() {
        if (button != null || !Shizuku.pingBinder()) return
        button = BatteryNotificationReader.findButton(this)
        Diag.info(TAG, if (button != null) "the button is there" else "the button is not there yet")
    }

    private suspend fun enter(level: Int) {
        // Without the server there is no way to do this, and nothing to protect either. Not spent:
        // it may be back a percent later.
        if (!Shizuku.pingBinder()) {
            Diag.info(TAG, "at $level%, but the service is not running")
            return
        }
        if (UltraBatterySaver.isOn() == true) {
            ShizukuSettings.setUltraBatterySaverSpent(true)
            return
        }

        prepare()
        // Before the button: this process does not survive it.
        ShizukuSettings.setUltraBatterySaverSpent(true)
        val pressed = button?.let { press(it) } == true
        button = null
        if (pressed) {
            Diag.info(TAG, "Ultra battery saver is on at $level%")
        } else {
            Diag.warn(TAG, "Ultra battery saver could not be turned on at $level%")
            showByHand(level)
        }
    }

    private suspend fun press(button: PendingIntent): Boolean {
        UltraBatterySaver.comeBackAfterwards()
        runCatching { button.send() }.onFailure {
            Diag.warn(TAG, "the button did not work", it)
            return false
        }
        repeat(ENTER_SECONDS) {
            delay(1000)
            if (UltraBatterySaver.isOn() == true) return true
        }
        return false
    }

    private fun watchingNotification(): Notification {
        getSystemService(NotificationManager::class.java).createChannelCompat(
            CHANNEL_ID,
            getString(R.string.ultra_saver_title),
            NotificationManager.IMPORTANCE_LOW,
            showBadge = false
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(getString(R.string.ultra_saver_title))
            .setContentText(getString(R.string.ultra_saver_notification_watching, UltraBatterySaver.LEVEL))
            .setContentIntent(open(Intent(this, MainActivity::class.java)))
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    /** HyperOS did not offer its button, so the user is asked while there is still time. */
    private fun showByHand(level: Int) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createChannelCompat(
            ALERT_CHANNEL_ID,
            getString(R.string.ultra_saver_alert_channel),
            NotificationManager.IMPORTANCE_HIGH
        )
        val text = getString(R.string.ultra_saver_by_hand_text)
        manager.notify(
            ALERT_NOTIFICATION_ID,
            NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentTitle(getString(R.string.ultra_saver_by_hand_title, level))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(open(UltraBatterySaver.settingsIntent()))
                .setAutoCancel(true)
                .build()
        )
    }

    private fun open(intent: Intent): PendingIntent = PendingIntent.getActivity(
        this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    companion object {
        private const val TAG = "UltraBatterySaver"
        private const val CHANNEL_ID = "ultra_battery_saver"
        private const val ALERT_CHANNEL_ID = "ultra_battery_saver_alert"
        private const val NOTIFICATION_ID = 1457
        private const val ALERT_NOTIFICATION_ID = 1458
        private const val ENTER_SECONDS = 15
        private const val WAKE_MS = 60_000L

        /** Starts or stops the watch to match the setting. */
        fun refresh(context: Context) {
            val intent = Intent(context, UltraBatterySaverService::class.java)
            if (!UltraBatterySaver.hasWorkToDo(context)) {
                runCatching { context.stopService(intent) }
                return
            }
            // Not direct-boot aware; UserUnlockedStarter comes back here at the unlock.
            if (!context.isUserUnlockedCompat()) return
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { Diag.warn(TAG, "could not start watching the battery", it) }
        }

        fun startIfEnabled(context: Context, reason: String) {
            if (!ShizukuSettings.getUltraBatterySaver() || !context.isUserUnlockedCompat()) return
            Diag.info(TAG, "watching the battery: $reason")
            refresh(context)
        }
    }
}
