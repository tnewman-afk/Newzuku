package moe.shizuku.manager.zuku

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.StopConfirmationDialog
import moe.shizuku.manager.ui.theme.ShizukuTheme
import moe.shizuku.manager.utils.AppLocale
import moe.shizuku.manager.widget.LabWidgetProvider

/**
 * One home screen widget for every Zuku Module: which module it is belongs to the instance, so a
 * module made a minute ago can be on the home screen without an update of the app.
 */
class ZukuWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        ids.forEach { draw(context, manager, it) }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        draw(context, manager, id)

    override fun onDeleted(context: Context, ids: IntArray) = ids.forEach { Zuku.setWidget(it, null) }

    override fun onReceive(context: Context, intent: Intent) {
        // The launcher has placed the widget that was asked for from the module's own page.
        if (intent.action == ACTION_PINNED) {
            val widget = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)
            val module = intent.getStringExtra(ZukuRunActivity.EXTRA_ID)
            if (widget != 0 && module != null) Zuku.setWidget(widget, module)
            return
        }
        super.onReceive(context, intent)
    }

    companion object {
        private const val ACTION_PINNED = "moe.shizuku.manager.action.ZUKU_WIDGET_PINNED"

        fun redraw(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            manager.getAppWidgetIds(ComponentName(context, ZukuWidgetProvider::class.java))
                ?.forEach { draw(context, manager, it) }
        }

        private const val XIAOMI_SHORTCUTS = "10017"

        /**
         * Whether Xiaomi keeps this app from adding to the home screen. Its launcher turns such a
         * request down without a word, so it has to be found out before.
         */
        suspend fun blocked(context: Context): Boolean =
            Zuku.shell("cmd appops get --user ${Zuku.user} ${context.packageName} $XIAOMI_SHORTCUTS", 10)
                ?.output.orEmpty().contains(Regex("MIUIOP\\($XIAOMI_SHORTCUTS\\): (ignore|deny|ask)"))

        /** Switches on what Xiaomi calls "Home screen shortcuts", for the person who just said so. */
        suspend fun unblock(context: Context) {
            Zuku.shell("cmd appops set --user ${Zuku.user} ${context.packageName} $XIAOMI_SHORTCUTS allow", 10)
        }

        /** Asks the launcher to put a widget for [module] on the home screen. False when it cannot. */
        fun pin(context: Context, module: String): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
            val manager = AppWidgetManager.getInstance(context) ?: return false
            if (!manager.isRequestPinAppWidgetSupported) return false
            // Mutable: the launcher writes the new widget's id into it.
            val done = PendingIntent.getBroadcast(
                context, module.hashCode(),
                Intent(context, ZukuWidgetProvider::class.java).setAction(ACTION_PINNED)
                    .putExtra(ZukuRunActivity.EXTRA_ID, module),
                PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            )
            val preview = Bundle().apply {
                putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW, look(context, Zuku.get(module), compact = false))
            }
            return manager.requestPinAppWidget(ComponentName(context, ZukuWidgetProvider::class.java), preview, done)
        }

        private fun draw(context: Context, manager: AppWidgetManager, widget: Int) {
            val entry = Zuku.widgetModule(widget)?.let(Zuku::get)
            val width = manager.getAppWidgetOptions(widget)?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) ?: 0
            val views = look(context, entry, LabWidgetProvider.isCompact(width))
            val tap = if (entry == null) {
                Intent(context, ZukuWidgetConfigActivity::class.java)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget)
            } else {
                ZukuRunActivity.intent(context, entry.module.id)
            }
            views.setOnClickPendingIntent(
                R.id.widget_root,
                PendingIntent.getActivity(
                    context, widget, tap, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            manager.updateAppWidget(widget, views)
        }

        private fun look(context: Context, entry: Zuku.Entry?, compact: Boolean): RemoteViews {
            val views = RemoteViews(
                context.packageName,
                if (compact) R.layout.widget_lab_switch_compact else R.layout.widget_lab_switch
            )
            if (!compact) {
                views.setTextViewText(R.id.widget_title, entry?.module?.name ?: context.getString(R.string.zuku_title))
                views.setTextViewText(R.id.widget_state, stateText(context, entry))
            }
            views.setImageViewResource(R.id.widget_icon, R.drawable.ic_zuku)
            val lit = entry != null && (entry.on || entry.module.kind == ZukuKind.ACTION)
            views.setFloat(R.id.widget_icon, "setAlpha", if (lit) 1f else 0.42f)
            return views
        }

        /** What the module found out, and otherwise whether it is on. */
        internal fun stateText(context: Context, entry: Zuku.Entry?): String =
            entry?.shown?.takeIf { it.isNotEmpty() && entry.approved } ?: context.getString(state(entry))

        private fun state(entry: Zuku.Entry?): Int = when {
            entry == null -> R.string.zuku_widget_choose
            !entry.approved -> R.string.zuku_state_review
            entry.module.kind == ZukuKind.ACTION -> R.string.zuku_state_run
            entry.on -> R.string.state_on
            else -> R.string.state_off
        }
    }
}

/** Chooses which module a widget placed from the launcher's own list is for. */
class ZukuWidgetConfigActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widget = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)
        val answer = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget)
        setResult(RESULT_CANCELED, answer)
        if (widget == 0) return finish()

        val modules = Zuku.list().filterNot { it.isNew }
        setContent {
            ShizukuTheme {
                AppAlertDialog(
                    onDismissRequest = { finish() },
                    title = { Text(stringResource(R.string.zuku_widget_choose)) },
                    text = {
                        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                            if (modules.isEmpty()) Text(stringResource(R.string.zuku_widget_none))
                            modules.forEach { entry ->
                                Text(
                                    text = entry.module.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        Zuku.setWidget(widget, entry.module.id)
                                        setResult(RESULT_OK, answer)
                                        finish()
                                    }.padding(vertical = 14.dp)
                                )
                            }
                        }
                    },
                    confirmButton = {},
                    dismissButton = {
                        PillButtonQuiet(onClick = { finish() }) { Text(stringResource(android.R.string.cancel)) }
                    }
                )
            }
        }
    }
}

/**
 * Runs a module for a tap on a widget or a tile.
 *
 * An activity rather than a broadcast, because the tap is what allows one to open, and there are
 * two answers that need one: the question before Shizuku is stopped, and a module whose steps
 * nobody has read yet. Every other time it is gone before it is seen.
 */
class ZukuRunActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_ID) ?: return finish()
        lifecycleScope.launch {
            val entry = withContext(Dispatchers.IO) { Zuku.get(id) }
            if (entry == null || !entry.approved) {
                Toast.makeText(
                    applicationContext,
                    if (entry == null) getString(R.string.zuku_missing) else getString(R.string.zuku_needs_review, entry.module.name),
                    Toast.LENGTH_LONG
                ).show()
                if (entry != null) startActivity(ZukuNavigation.intent(this@ZukuRunActivity, id))
                return@launch finish()
            }
            val on = Zuku.tapTurnsOn(entry)
            val steps = if (on) entry.module.steps else entry.module.undo
            if (!ZukuRunner.stopsShizuku(steps, packageName, Zuku.user)) {
                go(entry, on, confirmed = false)
                return@launch
            }
            setContent {
                ShizukuTheme {
                    StopConfirmationDialog(
                        message = R.string.confirm_stop_message,
                        onDismiss = { finish() },
                        onConfirm = { go(entry, on, confirmed = true) }
                    )
                }
            }
        }
    }

    private fun go(entry: Zuku.Entry, on: Boolean, confirmed: Boolean) {
        runAndSay(applicationContext, entry, on, confirmed)
        finish()
    }

    companion object {
        const val EXTRA_ID = "moe.shizuku.manager.extra.ZUKU_ID"

        fun intent(context: Context, id: String): Intent = Intent(context, ZukuRunActivity::class.java)
            // Two modules are two pending intents only when something other than an extra differs.
            .setAction("moe.shizuku.manager.action.ZUKU_RUN.$id")
            .putExtra(EXTRA_ID, id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)

        fun runAndSay(context: Context, entry: Zuku.Entry, on: Boolean, confirmed: Boolean) {
            Zuku.scope.launch {
                val result = Zuku.run(entry.module.id, on, context.getString(R.string.zuku_by_you), stopConfirmed = confirmed)
                val text = Zuku.summary(entry.module.name, result, on, entry.module.kind)
                withContext(Dispatchers.Main) { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
            }
        }
    }
}

/** How something outside the app opens a module inside it. */
object ZukuNavigation {
    /** The module to open, taken by the screen that opens it. */
    val target = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    fun intent(context: Context, id: String): Intent = Intent(context, MainActivity::class.java)
        .setAction("moe.shizuku.manager.action.ZUKU_OPEN.$id")
        .putExtra(ZukuRunActivity.EXTRA_ID, id)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    fun read(intent: Intent?) {
        intent?.getStringExtra(ZukuRunActivity.EXTRA_ID)?.let { target.value = it }
    }
}

/**
 * A Quick Settings tile for a module. A tile is a component and cannot be told which module it is
 * for, so there are three, and a module is put on one of them.
 */
abstract class ZukuTileService(private val slot: Int) : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartListening() {
        super.onStartListening()
        scope.launch { show() }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        if (ShizukuSettings.getSecureQuickTiles() && isLocked) {
            Toast.makeText(this, R.string.lab_switch_locked, Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            val entry = Zuku.tileModule(slot)?.let(Zuku::get)
            val steps = entry?.let { if (Zuku.tapTurnsOn(it)) it.module.steps else it.module.undo }.orEmpty()
            when {
                entry == null -> open(Intent(this@ZukuTileService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                !entry.approved || ZukuRunner.stopsShizuku(steps, packageName, Zuku.user) ->
                    open(ZukuRunActivity.intent(this@ZukuTileService, entry.module.id))
                else -> ZukuRunActivity.runAndSay(applicationContext, entry, Zuku.tapTurnsOn(entry), confirmed = false)
            }
        }
    }

    private suspend fun show() {
        val entry = Zuku.tileModule(slot)?.let(Zuku::get)
        withContext(Dispatchers.Main) {
            val tile = qsTile ?: return@withContext
            tile.label = entry?.module?.name ?: getString(R.string.zuku_tile, slot)
            tile.icon = Icon.createWithResource(this@ZukuTileService, R.drawable.ic_zuku)
            tile.state = if (entry?.on == true) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = if (entry == null) getString(R.string.zuku_tile_empty) else ZukuWidgetProvider.stateText(this@ZukuTileService, entry)
            }
            tile.updateTile()
        }
    }

    private suspend fun open(intent: Intent) = withContext(Dispatchers.Main) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(
                PendingIntent.getActivity(
                    this@ZukuTileService, slot, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        val SLOTS: List<Class<out ZukuTileService>> =
            listOf(ZukuTile1Service::class.java, ZukuTile2Service::class.java, ZukuTile3Service::class.java)

        fun refresh(context: Context) = SLOTS.forEach { slot ->
            // Refused for a tile that is not in the shade, which has nothing to redraw.
            runCatching { requestListeningState(context, ComponentName(context, slot)) }
        }
    }
}

class ZukuTile1Service : ZukuTileService(1)
class ZukuTile2Service : ZukuTileService(2)
class ZukuTile3Service : ZukuTileService(3)
