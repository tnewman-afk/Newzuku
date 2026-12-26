package moe.shizuku.manager.manage

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.start.StopGuard
import moe.shizuku.manager.ui.component.StopConfirmationDialog
import moe.shizuku.manager.ui.theme.ShizukuTheme
import moe.shizuku.manager.utils.AppLocale

/**
 * Moves one [LabSwitch] for a tile or a widget, asking first when that would stop Shizuku.
 *
 * Neither surface can show a dialog, so the tap opens this instead: translucent, with nothing on
 * it but the question. A widget cannot tell in advance whether there is one, because what it drew
 * may be old by the time it is tapped, so the state is read here and a harmless tap goes straight
 * through without anything being shown.
 */
class SwitchConfirmActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val switch = LabSwitch.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_SWITCH) }
        if (switch == null) {
            finish()
            return
        }

        lifecycleScope.launch {
            val (on, warning) = withContext(Dispatchers.IO) {
                val on = LabSwitch.tapTurnsOn(switch.readState())
                on to StopGuard.switchWarningAfterBinder(switch, on)
            }
            if (warning == null) {
                move(switch, on)
                return@launch
            }
            setContent {
                ShizukuTheme {
                    StopConfirmationDialog(
                        message = warning,
                        onDismiss = { finish() },
                        onConfirm = { move(switch, on) }
                    )
                }
            }
        }
    }

    /** A question nobody answered is a no: it must not be waiting in a task for a later tap. */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) finish()
    }

    private fun move(switch: LabSwitch, on: Boolean) {
        val context = applicationContext
        // Not the activity's own scope: it is finishing, and the write has to outlive it.
        work.launch {
            val state = switch.apply(context, on)
            LabSwitch.notifyChanged(context, switch)
            switch.announce(context, state)
        }
        finish()
    }

    companion object {
        private const val EXTRA_SWITCH = "moe.shizuku.manager.extra.CONFIRM_SWITCH"

        private val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** The action names the switch too, so two of these are never one PendingIntent. */
        fun intent(context: Context, switch: LabSwitch): Intent =
            Intent(context, SwitchConfirmActivity::class.java)
                .setAction("moe.shizuku.manager.action.MOVE_SWITCH.${switch.name}")
                .putExtra(EXTRA_SWITCH, switch.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    }
}
