package moe.shizuku.manager.zuku

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Process
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.module.AdbModuleManager
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.ShizukuSystemApis
import moe.shizuku.manager.utils.createChannelCompat
import moe.shizuku.manager.utils.newShellProcess

/**
 * The Zuku Modules on this phone: where they are kept, whether they may run, and running them.
 *
 * Nothing runs that was not approved on this phone. What is approved is the fingerprint of what the
 * module does, so a file changed by anybody - the AI, a restored backup - stops running until its
 * steps have been read again. An AI does not even get that far: what it writes is a draft beside
 * the module, and the one in use stays as it is until the draft is accepted.
 */
object Zuku {

    private const val TAG = "Zuku"
    private const val CHANNEL = "zuku_modules"
    private const val PREFS = "zuku_modules"

    private val context get() = ShizukuApplication.appContext
    private val prefs get() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val root get() = File(context.filesDir, "zuku").apply { mkdirs() }
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** For work that has to outlive the screen or the broadcast that began it. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val revision = MutableStateFlow(0)

    /** Goes up whenever a module, a draft or a state has changed. */
    val changes = revision.asStateFlow()

    val user: Int get() = Process.myUid() / 100_000

    data class Entry(
        val module: ZukuModule,
        val approved: Boolean,
        val on: Boolean,
        /** Whether its triggers may set it off. */
        val armed: Boolean,
        val draft: ZukuModule?,
        /** Only a draft so far: there is no version of it that was ever accepted. */
        val isNew: Boolean,
        val canUndoEdit: Boolean,
        val lastRun: Long,
        val lastOk: Boolean,
        /** What the module put on its widget, or empty. */
        val shown: String
    )

    sealed interface Result {
        data class Done(val report: ZukuReport) : Result
        /** The steps have not been read and accepted on this phone. */
        data object NotApproved : Result
        /** It holds a step that stops Shizuku, and nobody was asked about it. */
        data object WouldStopShizuku : Result
        data object Busy : Result
        data object Missing : Result
    }

    // ---- files

    private fun file(id: String) = File(root, "$id.json")
    private fun draftFile(id: String) = File(root, "$id.draft")
    private fun beforeFile(id: String) = File(root, "$id.before")
    private fun logFile(id: String) = File(root, "$id.log")

    private fun read(file: File): ZukuModule? = file.takeIf { it.isFile }?.let {
        runCatching { ZukuCodec.decode(it.readText()) }
            .onFailure { error -> Diag.warn(TAG, "could not read ${file.name}", error) }
            .getOrNull()
    }

    private fun write(file: File, module: ZukuModule) {
        val next = File(root, "${file.name}.tmp")
        next.writeText(ZukuCodec.encode(module))
        if (!next.renameTo(file)) {
            file.writeText(next.readText())
            next.delete()
        }
    }

    fun list(): List<Entry> {
        val names = root.listFiles().orEmpty().map { it.name }
        return (names.filter { it.endsWith(".json") }.map { it.removeSuffix(".json") } +
            names.filter { it.endsWith(".draft") }.map { it.removeSuffix(".draft") })
            .distinct().mapNotNull(::get).sortedBy { it.module.name.lowercase() }
    }

    fun get(id: String): Entry? {
        val current = read(file(id))
        val draft = read(draftFile(id))
        val module = current ?: draft ?: return null
        return Entry(
            module = module,
            approved = current != null && prefs.getString("approved_$id", null) == ZukuCodec.fingerprint(current),
            on = prefs.getBoolean("on_$id", false),
            armed = prefs.getBoolean("armed_$id", true),
            draft = draft,
            isNew = current == null,
            canUndoEdit = beforeFile(id).isFile,
            lastRun = prefs.getLong("ran_$id", 0),
            lastOk = prefs.getBoolean("ran_ok_$id", true),
            shown = prefs.getString("shown_$id", "").orEmpty()
        )
    }

    fun log(id: String): String = logFile(id).takeIf { it.isFile }?.readText().orEmpty()

    private fun freeId(wanted: String): String =
        generateSequence(1) { it + 1 }.map { if (it == 1) wanted else "$wanted-$it" }
            .first { !file(it).exists() && !draftFile(it).exists() }

    // ---- changing

    /**
     * Keeps what an AI wrote as a draft, and says under which id. Nothing about it runs.
     *
     * [id] names the module being changed; without one this is a new module, and it never takes the
     * id of one that is already here.
     */
    @Synchronized
    fun propose(module: ZukuModule, id: String?): String {
        val target = id?.takeIf { file(it).exists() || draftFile(it).exists() } ?: freeId(module.id)
        write(draftFile(target), module.copy(id = target))
        changed()
        return target
    }

    /** Saves [module] as the person at the screen has just read and accepted it. */
    @Synchronized
    fun accept(module: ZukuModule): ZukuModule {
        val saved = if (module.id.isEmpty()) module.copy(id = freeId(ZukuCodec.slug(module.name))) else module
        val current = file(saved.id)
        if (current.isFile && current.readText() != ZukuCodec.encode(saved)) {
            current.copyTo(beforeFile(saved.id), overwrite = true)
        }
        write(current, saved)
        draftFile(saved.id).delete()
        reviewed(saved.id)
        prefs.edit().putString("approved_${saved.id}", ZukuCodec.fingerprint(saved)).apply()
        changed()
        return saved
    }

    @Synchronized
    fun discardDraft(id: String) {
        draftFile(id).delete()
        reviewed(id)
        changed()
        // A module that was never accepted is gone with its draft, and may have had a tile already.
        if (!file(id).exists()) scope.launch { ZukuTiles.remove(context, id) }
    }

    /** Puts back the version from before the last change, as a draft to read first. */
    @Synchronized
    fun undoEdit(id: String) {
        read(beforeFile(id))?.let { write(draftFile(id), it.copy(id = id)) }
        changed()
    }

    /** Takes its tile out of the shade too, so this may take a moment. */
    suspend fun delete(id: String) {
        ZukuTiles.remove(context, id)
        forget(id)
    }

    @Synchronized
    private fun forget(id: String) {
        listOf(file(id), draftFile(id), beforeFile(id), logFile(id)).forEach { it.delete() }
        reviewed(id)
        prefs.edit().apply {
            listOf("approved_", "on_", "armed_", "ran_", "ran_ok_", "shown_").forEach { remove(it + id) }
            prefs.all.filter { (key, value) -> value == id && (key.startsWith("widget_") || key.startsWith("tile_")) }
                .keys.forEach(::remove)
        }.apply()
        changed()
    }

    fun setArmed(id: String, armed: Boolean) {
        prefs.edit().putBoolean("armed_$id", armed).apply()
        changed()
    }

    // ---- where it is on the phone

    fun widgetModule(widget: Int): String? = prefs.getString("widget_$widget", null)
    fun setWidget(widget: Int, id: String?) {
        prefs.edit().apply { if (id == null) remove("widget_$widget") else putString("widget_$widget", id) }.apply()
        changed()
    }

    fun tileModule(slot: Int): String? = prefs.getString("tile_$slot", null)
    fun setTile(slot: Int, id: String?) {
        prefs.edit().apply { if (id == null) remove("tile_$slot") else putString("tile_$slot", id) }.apply()
        changed()
    }

    internal var serverSeen: String?
        get() = prefs.getString("server", null)
        set(value) = prefs.edit().putString("server", value).apply()

    /** Tells everything that shows or waits for a module. */
    private fun changed() {
        revision.value++
        ZukuWidgetProvider.redraw(context)
        ZukuTileService.refresh(context)
        ZukuTriggers.arm(context)
    }

    // ---- running

    /** Whether a module is in the middle of its steps. */
    val running: Boolean get() = locks.values.any { it.isLocked }

    /**
     * Runs module [id]: its steps, or with [on] false the ones that switch it off.
     *
     * [stopConfirmed] says that somebody was asked about stopping Shizuku and said yes. A trigger
     * never can, because there may be nobody there, so a module that would stop the service only
     * does so by hand.
     */
    suspend fun run(
        id: String,
        on: Boolean,
        by: String,
        event: String = "",
        stopConfirmed: Boolean = false
    ): Result = withContext(Dispatchers.IO) {
        val entry = get(id) ?: return@withContext Result.Missing
        if (!entry.approved) return@withContext Result.NotApproved
        val module = entry.module
        val steps = if (on) module.steps else module.undo
        if (!stopConfirmed && ZukuRunner.stopsShizuku(steps, context.packageName, user)) {
            return@withContext Result.WouldStopShizuku
        }

        val lock = locks.getOrPut(id) { Mutex() }
        if (!lock.tryLock()) return@withContext Result.Busy
        try {
            Diag.info(TAG, "running ${module.id} (${if (on) "on" else "off"}), by $by")
            val report = ZukuRunner(Phone(id), event).run(steps, carryOn = !on)
            prefs.edit().apply {
                putLong("ran_$id", System.currentTimeMillis())
                putBoolean("ran_ok_$id", report.ok)
                // A switch that failed half way on is not on, and one that failed half way off is.
                if (module.kind == ZukuKind.SWITCH) putBoolean("on_$id", if (on) report.ok else !report.ok)
            }.apply()
            logFile(id).writeText("$by, ${java.util.Date()}\n\n${report.text()}\n")
            Result.Done(report)
        } finally {
            lock.unlock()
            revision.value++
            ZukuWidgetProvider.redraw(context)
            ZukuTileService.refresh(context)
        }
    }

    /**
     * The steps somebody or some AI made up, from every module there is, to use again in another.
     * With the ones that stand in a draft left out, because nobody has read those yet.
     */
    fun made(): List<ZukuStep> {
        fun all(steps: List<ZukuStep>): List<ZukuStep> = steps.flatMap { listOf(it) + all(it.then) + all(it.otherwise) }
        return list().filter { it.approved }.flatMap { all(it.module.steps) + all(it.module.undo) }
            .filter { it.type == "script" }.distinctBy { it.values["says"] to it.values["code"] }.map { it.copy(skip = false) }
    }

    /** Runs steps that are still being edited, once, for the person looking at them. */
    suspend fun trial(steps: List<ZukuStep>): ZukuReport =
        withContext(Dispatchers.IO) { ZukuRunner(Phone(null)).run(steps) }

    /** What to do on a tap: a switch goes to the other side, an action runs. */
    fun tapTurnsOn(entry: Entry): Boolean = entry.module.kind == ZukuKind.ACTION || !entry.on

    /** One sentence about how a run went, or null when there is nothing worth saying. */
    fun summary(name: String, result: Result, on: Boolean, kind: ZukuKind): String = when (result) {
        is Result.Done -> when {
            !result.report.ok -> context.getString(R.string.zuku_run_failed, name, result.report.failure?.says.orEmpty())
            kind == ZukuKind.ACTION -> context.getString(R.string.zuku_run_done, name)
            else -> context.getString(if (on) R.string.lab_switch_is_on else R.string.lab_switch_is_off, name)
        }
        Result.NotApproved -> context.getString(R.string.zuku_needs_review, name)
        Result.WouldStopShizuku -> context.getString(R.string.zuku_would_stop, name)
        Result.Busy -> context.getString(R.string.zuku_busy, name)
        Result.Missing -> context.getString(R.string.zuku_missing)
    }

    /**
     * Runs [command] as shell with both streams in one, or null when there is no Shizuku.
     * One that is not finished in time is stopped, and exits 124 as `timeout` has it.
     */
    suspend fun shell(command: String, seconds: Int): ZukuOutcome? = withContext(Dispatchers.IO) {
        val process = newShellProcess("exec 2>&1\n$command") ?: return@withContext null
        val output = StringBuilder()
        // Not a child of this one. A read cannot be cancelled, only ended by ending the process, and
        // whoever stops a command must not wait for the command to be done talking.
        val reader = scope.async { AdbModuleManager.readCapped(process.inputStream, output) }
        try {
            val exit = withTimeoutOrNull(seconds * 1000L) {
                var code: Int? = null
                while (code == null) {
                    code = runCatching { process.exitValue() }.getOrNull()
                    if (code == null) delay(50)
                }
                code
            }
            if (exit == null) runCatching { process.destroy() }
            // Something left running in the background keeps the output open for as long as it lives.
            if (withTimeoutOrNull(1500) { reader.await() } == null) {
                runCatching { process.inputStream.close() }
                withTimeoutOrNull(500) { reader.join() }
            }
            val said = runCatching { output.toString() }.getOrDefault("")
            if (exit == null) ZukuOutcome(124, "$said\nStopped after $seconds seconds.") else ZukuOutcome(exit, said)
        } finally {
            runCatching { process.destroy() }
        }
    }

    private class Phone(private val module: String?) : ZukuHost {
        override val user get() = Zuku.user
        override suspend fun shell(command: String, seconds: Int) = Zuku.shell(command, seconds)
        override suspend fun pause(seconds: Int) = delay(seconds * 1000L)
        override fun notify(title: String, text: String) = Zuku.notify(title, text)
        override fun label(app: String) = ZukuApps.label(app)
        override fun show(text: String) {
            module?.let { prefs.edit().putString("shown_$it", text).apply() }
        }
    }

    /** [review] is the module that waits to be read, whose notification goes once it has been. */
    fun notify(title: String, text: String, open: Intent? = null, review: String? = null) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createChannelCompat(CHANNEL, context.getString(R.string.zuku_title), NotificationManager.IMPORTANCE_DEFAULT)
        val intent = open ?: Intent(context, MainActivity::class.java)
        val id = if (review != null) reviewId(review) else 0x5A000000 or ((title + text).hashCode() and 0xFFFF)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_zuku)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(
                PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            )
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(id, notification) }
    }

    private fun reviewId(module: String) = 0x5B000000 or (module.hashCode() and 0xFFFF)

    private fun reviewed(module: String) {
        context.getSystemService(NotificationManager::class.java)?.cancel(reviewId(module))
    }
}

/** The apps on the phone by the name their owner knows them by. */
object ZukuApps {

    data class App(val id: String, val label: String, val system: Boolean)

    /** Compose state, so that a sentence with a package in it gets the name once that is known. */
    private var known by mutableStateOf<Map<String, App>>(emptyMap())

    /** Asked through Shizuku, because Android shows this app only a few of the others. */
    fun all(refresh: Boolean = false): List<App> {
        if (refresh || known.isEmpty()) {
            val manager = ShizukuApplication.appContext.packageManager
            ShizukuSystemApis.getInstalledPackagesAsShellOrNull(0L, Zuku.user)?.let { installed ->
                known = installed.associate { info ->
                    val app = info.applicationInfo
                    val label = runCatching { app?.loadLabel(manager)?.toString() }.getOrNull()
                    info.packageName to App(
                        id = info.packageName,
                        label = label?.takeIf { it.isNotBlank() } ?: info.packageName,
                        system = app != null && app.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0
                    )
                }
            }
        }
        return known.values.sortedBy { it.label.lowercase() }
    }

    fun label(id: String): String {
        if (known.isEmpty()) runCatching { all() }
        return known[id]?.label ?: id
    }

    /** The label if it is known already, for a screen that must not wait. */
    fun knownLabel(id: String): String = known[id]?.label ?: id

    /** The permissions [app] asks for, and whether it has each of them. */
    fun permissions(app: String): Map<String, Boolean> {
        val info = ShizukuSystemApis.getPackageInfoAsShell(
            app, android.content.pm.PackageManager.GET_PERMISSIONS.toLong(), Zuku.user
        ) ?: return emptyMap()
        val names = info.requestedPermissions ?: return emptyMap()
        return names.indices.associate { index ->
            names[index] to ((info.requestedPermissionsFlags?.getOrNull(index) ?: 0) and
                android.content.pm.PackageInfo.REQUESTED_PERMISSION_GRANTED != 0)
        }
    }
}
