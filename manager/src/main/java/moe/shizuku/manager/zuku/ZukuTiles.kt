package moe.shizuku.manager.zuku

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings

/**
 * A Quick Settings tile for each module that wants one, with the module's own name and icon.
 *
 * Android only knows tiles that were in the app when it was installed, so there are [SLOTS] of them
 * waiting, switched off and nowhere to be seen. A module that gets a tile gets one of these to
 * itself, and only then does the phone learn that it exists.
 */
object ZukuTiles {

    internal val SLOTS: List<Class<out ZukuTileService>> = listOf(
        ZukuTile1Service::class.java, ZukuTile2Service::class.java, ZukuTile3Service::class.java,
        ZukuTile4Service::class.java, ZukuTile5Service::class.java, ZukuTile6Service::class.java,
        ZukuTile7Service::class.java, ZukuTile8Service::class.java, ZukuTile9Service::class.java,
        ZukuTile10Service::class.java, ZukuTile11Service::class.java, ZukuTile12Service::class.java,
        ZukuTile13Service::class.java, ZukuTile14Service::class.java, ZukuTile15Service::class.java,
        ZukuTile16Service::class.java, ZukuTile17Service::class.java, ZukuTile18Service::class.java,
        ZukuTile19Service::class.java, ZukuTile20Service::class.java
    )

    enum class Placed { YES, NONE_LEFT, NOT_SHOWN }

    fun component(context: Context, slot: Int) = ComponentName(context, SLOTS[slot - 1])

    /** The tile [module] has, or null. */
    fun of(module: String): Int? = SLOTS.indices.map { it + 1 }.firstOrNull { Zuku.tileModule(it) == module }

    /** Which of the slots goes to [module]: the one it has, or the first that nobody uses. */
    internal fun choose(module: String, used: List<String?>): Int? =
        (used.indexOf(module).takeIf { it >= 0 } ?: used.indexOfFirst { it == null }.takeIf { it >= 0 })?.plus(1)

    @Synchronized
    private fun reserve(context: Context, module: String): Int? {
        val slot = choose(module, SLOTS.indices.map { index -> Zuku.tileModule(index + 1)?.takeIf { Zuku.get(it) != null } }) ?: return null
        if (Zuku.tileModule(slot) != module) Zuku.setTile(slot, module)
        enable(context, slot, true)
        return slot
    }

    /**
     * Gives [module] its tile and puts that in the shade. [Placed.NOT_SHOWN] is a tile that exists
     * and that this phone would not let anybody but its owner put there.
     */
    suspend fun place(context: Context, module: String): Placed = withContext(Dispatchers.IO) {
        val slot = reserve(context, module) ?: return@withContext Placed.NONE_LEFT
        val outcome = Zuku.shell(placing(component(context, slot).flattenToString(), Zuku.user), 30)
        ZukuTileService.refresh(context)
        if (outcome?.exitCode == 0) Placed.YES else Placed.NOT_SHOWN
    }

    /**
     * Adds the tile the way Android has for it, and looks whether it is there. A maker's own shade
     * may not listen to that, and still reads the list every shade reads. That list is only ever
     * added to: one that comes back empty stands for the phone's own tiles, and is left alone.
     */
    internal fun placing(component: String, user: Int): String = """
        c='$component'
        list() { settings --user $user get secure sysui_qs_tiles; }
        has() { list | grep -qF "(${'$'}c)"; }
        stays() { has && sleep 1 && has; }
        stays && exit 0
        sleep 1
        cmd statusbar add-tile "${'$'}c" >/dev/null 2>&1
        for i in 1 2 3 4 5 6; do stays && exit 0; sleep 0.5; done
        old=${'$'}(list)
        case "${'$'}old" in ''|null) exit 3;; esac
        settings --user $user put secure sysui_qs_tiles "custom(${'$'}c),${'$'}old"
        sleep 1
        stays
    """.trimIndent()

    /** Takes the tile of [module] out of the shade and gives its slot back. */
    suspend fun remove(context: Context, module: String) = withContext(Dispatchers.IO) {
        SLOTS.indices.map { it + 1 }.filter { Zuku.tileModule(it) == module }.forEach { slot ->
            Zuku.shell("cmd statusbar remove-tile '${component(context, slot).flattenToString()}'", 10)
            Zuku.setTile(slot, null)
            enable(context, slot, false)
        }
    }

    /** Shows the phone the tiles that are used and hides the rest, which an update would bring back. */
    fun sync(context: Context) = SLOTS.indices.forEach { index -> enable(context, index + 1, Zuku.tileModule(index + 1) != null) }

    private fun enable(context: Context, slot: Int, on: Boolean) {
        val state = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val manager = context.packageManager
        if (manager.getComponentEnabledSetting(component(context, slot)) != state) {
            manager.setComponentEnabledSetting(component(context, slot), state, PackageManager.DONT_KILL_APP)
        }
    }

    /** The module's own icon, or the one of Zuku Modules. */
    fun icon(context: Context, module: ZukuModule?): Icon =
        module?.icon?.let { ZukuIcon.bitmap(it) }?.let { Icon.createWithBitmap(it) } ?: Icon.createWithResource(context, R.drawable.ic_zuku)
}

/** The tile itself. It cannot be told which module it is for, so it looks that up by its [slot]. */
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
        val picture = ZukuTiles.icon(this, entry?.module)
        withContext(Dispatchers.Main) {
            val tile = qsTile ?: return@withContext
            tile.label = entry?.module?.name ?: getString(R.string.zuku_title)
            tile.icon = picture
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
        fun refresh(context: Context) = ZukuTiles.SLOTS.indices.filter { Zuku.tileModule(it + 1) != null }.forEach { index ->
            // Refused for a tile that is not in the shade, which has nothing to redraw.
            runCatching { requestListeningState(context, ZukuTiles.component(context, index + 1)) }
        }
    }
}

class ZukuTile1Service : ZukuTileService(1)
class ZukuTile2Service : ZukuTileService(2)
class ZukuTile3Service : ZukuTileService(3)
class ZukuTile4Service : ZukuTileService(4)
class ZukuTile5Service : ZukuTileService(5)
class ZukuTile6Service : ZukuTileService(6)
class ZukuTile7Service : ZukuTileService(7)
class ZukuTile8Service : ZukuTileService(8)
class ZukuTile9Service : ZukuTileService(9)
class ZukuTile10Service : ZukuTileService(10)
class ZukuTile11Service : ZukuTileService(11)
class ZukuTile12Service : ZukuTileService(12)
class ZukuTile13Service : ZukuTileService(13)
class ZukuTile14Service : ZukuTileService(14)
class ZukuTile15Service : ZukuTileService(15)
class ZukuTile16Service : ZukuTileService(16)
class ZukuTile17Service : ZukuTileService(17)
class ZukuTile18Service : ZukuTileService(18)
class ZukuTile19Service : ZukuTileService(19)
class ZukuTile20Service : ZukuTileService(20)
