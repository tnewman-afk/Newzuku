package moe.shizuku.manager.ui.component

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.start.StopGuard

/**
 * The one question in front of everything that would stop Shizuku.
 *
 * A screen hands over what it was about to do together with the warning [StopGuard] gave for it,
 * and [StopConfirmationHost], which sits above every screen, does the asking. Null is no warning
 * and runs at once, so a caller has one path rather than a dialog of its own to forget.
 */
object StopConfirmation {

    internal class Request(@StringRes val message: Int, val action: () -> Unit)

    internal var request by mutableStateOf<Request?>(null)

    /** Runs [action], after a confirmation if there is a [warning]. Main thread only. */
    fun ask(@StringRes warning: Int?, action: () -> Unit) {
        if (warning == null) action() else request = Request(warning, action)
    }
}

/** Draws whatever [StopConfirmation] was asked, over whichever screen asked it. */
@Composable
fun StopConfirmationHost() {
    // The action belongs to the screen that asked. Once that is gone there is nothing to confirm.
    DisposableEffect(Unit) { onDispose { StopConfirmation.request = null } }

    StopConfirmation.request?.let { request ->
        StopConfirmationDialog(
            message = request.message,
            onDismiss = { StopConfirmation.request = null },
            onConfirm = {
                StopConfirmation.request = null
                request.action()
            }
        )
    }
}

/** The dialog itself, shared with the activity that asks for a tile or a widget. */
@Composable
fun StopConfirmationDialog(
    @StringRes message: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.power_confirm_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(message))
                // What makes this one different from the others: the phone cannot undo it alone.
                if (ShizukuSettings.getStartMethod() == ShizukuSettings.StartMethod.COMPUTER) {
                    Text(stringResource(R.string.home_computer_stop_body))
                }
            }
        },
        confirmButton = {
            PillButton(onClick = onConfirm) { Text(stringResource(R.string.power_confirm)) }
        },
        dismissButton = {
            PillButtonQuiet(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}
