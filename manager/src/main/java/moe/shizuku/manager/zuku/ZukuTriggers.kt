package moe.shizuku.manager.zuku

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Calendar
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.createChannelCompat
import moe.shizuku.manager.utils.newShellProcess
import rikka.shizuku.Shizuku

/** What sets a module off without anybody touching it. */
object ZukuTriggers {

    private const val TAG = "ZukuTriggers"
    private const val REQUEST = 9101
    internal const val EXTRA_AT = "at"
    private val started = AtomicBoolean()
    private val starting = Mutex()

    /** Called once per process: whatever was waiting before it died is waiting again. */
    fun start(context: Context) {
        // The process, the unlock and the boot each call this, and only the first that can counts.
        if (!context.isUserUnlockedCompat() || !started.compareAndSet(false, true)) return
        Zuku.scope.launch {
            arm(context)
            ZukuTiles.sync(context)
            if (ZukuAccess.linkOn) ZukuLink.open(context, "link")
            Shizuku.addBinderReceivedListenerSticky { Zuku.scope.launch { shizukuStarted() } }
        }
    }

    private fun waiting(type: String): List<Pair<Zuku.Entry, ZukuTrigger>> = Zuku.list()
        .filter { it.approved && it.armed }
        .flatMap { entry -> entry.module.triggers.filter { it.type == type }.map { entry to it } }

    /** Sets the alarm for the next module with a time, and starts or stops the script watcher. */
    fun arm(context: Context) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val now = System.currentTimeMillis()
        val next = waiting("time").mapNotNull { (_, trigger) -> next(trigger, now) }.minOrNull()
        val pending = PendingIntent.getBroadcast(
            context, REQUEST,
            Intent(context, ZukuAlarmReceiver::class.java).putExtra(EXTRA_AT, next ?: 0L),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        runCatching {
            when {
                next == null -> manager.cancel(pending)
                // To the minute where Android allows it, and a few minutes late where it does not.
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !manager.canScheduleExactAlarms() ->
                    manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending)
                else -> manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending)
            }
        }.onFailure { Diag.warn(TAG, "could not set the alarm", it) }

        ZukuWatchService.refresh(context, waiting("watch").isNotEmpty())
    }

    /** The next time after [now] that [trigger] is due, or null when it never is. */
    internal fun next(trigger: ZukuTrigger, now: Long): Long? {
        val at = trigger.values["at"]?.takeIf(ZukuField.TIME::matches) ?: return null
        val days = trigger.values["days"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val time = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, at.substringBefore(':').toInt())
            set(Calendar.MINUTE, at.substringAfter(':').toInt())
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        repeat(8) {
            // Calendar counts from Sunday and the list from Monday.
            val day = ZukuCatalog.DAYS[(time.get(Calendar.DAY_OF_WEEK) + 5) % 7]
            if (time.timeInMillis > now && (days.isEmpty() || day in days)) return time.timeInMillis
            time.add(Calendar.DAY_OF_YEAR, 1)
        }
        return null
    }

    /** Runs every module that was due at [at]. */
    internal suspend fun timeReached(at: Long) {
        waiting("time").filter { (_, trigger) -> next(trigger, at - 1) == at }
            .forEach { (entry, trigger) -> fire(entry, trigger, trigger.values["at"].orEmpty()) }
    }

    /**
     * Runs the modules that wait for Shizuku, once per start of the service.
     *
     * Every process of this app hears about a service that has been running all along, so which
     * service it is has to be told apart: by the restart of the phone and the server's own pid.
     */
    private suspend fun shizukuStarted() {
        // Noted without a module that waits as well, so that one accepted later waits for the next.
        val server = server() ?: return
        starting.withLock {
            if (server == Zuku.serverSeen) return
            Zuku.serverSeen = server
        }
        waiting("shizuku_start").forEach { (entry, trigger) -> fire(entry, trigger, "shizuku_start") }
    }

    private suspend fun server(): String? {
        val context = moe.shizuku.manager.ShizukuApplication.appContext
        val pid = Zuku.shell("echo \$PPID", 10)?.output?.trim()?.toIntOrNull() ?: return null
        return "${Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)}:$pid"
    }

    internal suspend fun fire(entry: Zuku.Entry, trigger: ZukuTrigger, event: String) {
        val on = entry.module.kind == ZukuKind.ACTION || trigger.values["turn"] != "off"
        val result = Zuku.run(entry.module.id, on, ZukuCatalog.says(trigger), event)
        val failed = result !is Zuku.Result.Done || !result.report.ok
        // Nobody is looking, so a run that went well is quiet and one that did not is not.
        if (failed && result != Zuku.Result.Busy) {
            Zuku.notify(entry.module.name, Zuku.summary(entry.module.name, result, on, entry.module.kind))
        }
    }
}

/** The alarm for [ZukuTriggers], and what Android says when alarms have to be set again. */
class ZukuAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val at = intent.getLongExtra(ZukuTriggers.EXTRA_AT, 0L).takeIf { intent.action == null } ?: 0L
        val pending = goAsync()
        Zuku.scope.launch {
            try {
                if (at > 0) ZukuTriggers.timeReached(at)
                ZukuTriggers.arm(context)
            } finally {
                pending.finish()
            }
        }
    }
}

/**
 * Keeps the scripts of the `watch` triggers running, and runs their module for every line they print.
 *
 * In the foreground, because a watcher that Android stops in the background is one that misses what
 * it was there for, and only while there is a module that needs it.
 */
class ZukuWatchService : Service() {

    companion object {
        private const val TAG = "ZukuWatch"
        private const val CHANNEL = "zuku_watch"
        private const val NOTIFICATION_ID = 1461
        private const val RESTART_MS = 30_000L

        @Volatile
        private var running: ZukuWatchService? = null

        fun refresh(context: Context, needed: Boolean) {
            val intent = Intent(context, ZukuWatchService::class.java)
            when {
                !needed -> if (running != null) context.stopService(intent)
                running != null -> running?.watch()
                else -> runCatching { ContextCompat.startForegroundService(context, intent) }
                    .onFailure { Diag.warn(TAG, "could not start watching", it) }
            }
        }
    }

    private class Watcher(val code: String, val job: Job)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val watchers = mutableMapOf<String, Watcher>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = this
        getSystemService(NotificationManager::class.java).createChannelCompat(
            CHANNEL, getString(R.string.zuku_watch_channel), NotificationManager.IMPORTANCE_MIN, showBadge = false
        )
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else 0
        androidx.core.app.ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
        watch()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running = null
        scope.cancel()
        super.onDestroy()
    }

    /** Starts what is new, stops what is gone, and leaves alone what has not changed. */
    fun watch() {
        scope.launch {
            val wanted = Zuku.list().filter { it.approved && it.armed }.flatMap { entry ->
                entry.module.triggers.withIndex().filter { it.value.type == "watch" }
                    .map { (index, trigger) -> "${entry.module.id}#$index" to (entry to trigger) }
            }.toMap()
            synchronized(watchers) {
                watchers.entries.removeAll { (key, watcher) ->
                    val keep = wanted[key]?.second?.let(ZukuCatalog::watched) == watcher.code && watcher.job.isActive
                    if (!keep) watcher.job.cancel()
                    !keep
                }
                wanted.filterKeys { it !in watchers }.forEach { (key, value) ->
                    val (entry, trigger) = value
                    val code = ZukuCatalog.watched(trigger)
                    watchers[key] = Watcher(code, scope.launch { follow(entry.module.id, trigger, code) })
                }
            }
            if (wanted.isEmpty()) stopSelf()
        }
    }

    private suspend fun follow(id: String, trigger: ZukuTrigger, code: String) {
        while (scope.isActive) {
            val process = newShellProcess(code)
            if (process != null) {
                // Cancelling a coroutine does not wake a read, and closing the process under it does.
                // When Shizuku stops, the process is gone already and says so by throwing.
                val watch = scope.launch { try { kotlinx.coroutines.awaitCancellation() } finally { runCatching { process.destroy() } } }
                val parent = kotlinx.coroutines.currentCoroutineContext()[Job]
                val link = parent?.invokeOnCompletion { watch.cancel() }
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        for (line in lines) {
                            if (parent?.isActive == false) break
                            val entry = Zuku.get(id)?.takeIf { it.approved && it.armed } ?: break
                            if (line.isNotBlank()) ZukuTriggers.fire(entry, trigger, line.trim().take(500))
                        }
                    }
                } catch (e: Exception) {
                    Diag.info(TAG, "the watcher of $id ended: ${e.message}")
                } finally {
                    link?.dispose()
                    watch.cancel()
                }
            }
            // It ended, or Shizuku is not there. Either way the next try is not at once.
            delay(RESTART_MS)
        }
    }

    private fun notification(): Notification = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_zuku)
        .setContentTitle(getString(R.string.zuku_watch_title))
        .setContentText(getString(R.string.zuku_watch_text))
        .setContentIntent(
            PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
        .setOngoing(true)
        .setSilent(true)
        .build()
}
