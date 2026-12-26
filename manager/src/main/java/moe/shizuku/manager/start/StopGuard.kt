package moe.shizuku.manager.start

import androidx.annotation.StringRes
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.manage.Hiding
import moe.shizuku.manager.manage.LabSwitch
import moe.shizuku.manager.manage.Signal
import rikka.shizuku.Shizuku

/**
 * What would take a running Shizuku down, and the sentence to ask about it with.
 *
 * On a phone without root the way back can be a computer, so nothing a person can tap by accident
 * may stop the service without a question first. The rule is here, once, because the same switch is
 * on the home screen, on a tile and on a widget, and one of them forgetting to ask is enough.
 *
 * Every answer is the message to confirm with, or null when there is nothing to ask: the service
 * is not running, or the change does not reach it. Automation is not asked: the authenticated STOP
 * intent is a decision somebody already made, and there may be nobody there to answer.
 */
object StopGuard {

    /** How long a process that has just started is given to receive the server's binder. */
    private const val BINDER_WAIT_MS = 1_500L
    private const val BINDER_POLL_MS = 100L

    private fun running(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    /**
     * Whether the service lives on ADB. Root's does not, so no debugging switch can stop it; an
     * uid that cannot be read counts as ADB, because the needless question is the cheaper mistake.
     */
    private fun overAdb(): Boolean = runCatching { Shizuku.getUid() }.getOrDefault(-1) != 0

    /** Stopping the service itself. */
    @StringRes
    fun stopWarning(): Int? = R.string.confirm_stop_message.takeIf { running() }

    /** Moving [switch] to [on]. */
    @StringRes
    fun switchWarning(switch: LabSwitch, on: Boolean): Int? {
        if (!switch.canStopShizuku || !running()) return null
        return switchWarning(switch, on, overAdb()) { signal ->
            Hiding.cutsSession(signal) && Hiding.appsFor(signal).isNotEmpty()
        }
    }

    /**
     * [switchWarning] for a tile or a widget, whose process may have started for this very tap.
     *
     * Such a process has no binder for its first moments, and "not running" there would skip the
     * question exactly when it is needed. Blocks, so never on the main thread.
     */
    @StringRes
    fun switchWarningAfterBinder(switch: LabSwitch, on: Boolean): Int? {
        if (!switch.canStopShizuku) return null
        // Nothing to wait for when the change is harmless whether or not the service is up.
        if (switchWarning(switch, on, overAdb = true) { true } == null) return null

        var waited = 0L
        while (!running() && waited < BINDER_WAIT_MS) {
            Thread.sleep(BINDER_POLL_MS)
            waited += BINDER_POLL_MS
        }
        return switchWarning(switch, on)
    }

    /** The rule behind [switchWarning], for a running service, decided without a device. */
    @StringRes
    internal fun switchWarning(
        switch: LabSwitch,
        on: Boolean,
        overAdb: Boolean,
        hidingCuts: (Signal) -> Boolean
    ): Int? = when (switch) {
        LabSwitch.SERVICE -> R.string.confirm_stop_message.takeIf { !on }

        LabSwitch.USB_DEBUGGING,
        LabSwitch.WIRELESS_DEBUGGING -> R.string.confirm_stop_message.takeIf { !on && overAdb }

        // The flag alone leaves ADB up on stock Android, and some systems turn ADB off with it.
        LabSwitch.DEVELOPER_OPTIONS -> R.string.confirm_stop_maybe_message.takeIf { !on && overAdb }

        // Hiding is the other way round: it is switching it on that turns debugging off.
        LabSwitch.HIDING -> hidingMessage(
            on && overAdb && (hidingCuts(Signal.USB_DEBUGGING) || hidingCuts(Signal.WIRELESS_DEBUGGING))
        )
        LabSwitch.HIDE_USB_DEBUGGING ->
            hidingMessage(on && overAdb && hidingCuts(Signal.USB_DEBUGGING))
        LabSwitch.HIDE_WIRELESS_DEBUGGING ->
            hidingMessage(on && overAdb && hidingCuts(Signal.WIRELESS_DEBUGGING))

        else -> null
    }

    /** Hiding [signal] from an app, which turns the real setting off while that app is open. */
    @StringRes
    fun hidingWarning(signal: Signal): Int? =
        hidingMessage(running() && overAdb() && Hiding.cutsSession(signal))

    private fun hidingMessage(cuts: Boolean): Int? = R.string.confirm_stop_hiding_message.takeIf { cuts }

    /**
     * Having debugging switched off after every start. Asked whether or not the service is up:
     * what it changes is the next start.
     */
    @StringRes
    fun afterStartWarning(): Int? = R.string.confirm_stop_after_start_message.takeIf {
        ShizukuSettings.getStartMethod() != ShizukuSettings.StartMethod.ROOT
    }

    /** Running [command] in the app's shell. [ownPackage] is this app, which the server needs. */
    @StringRes
    fun commandWarning(command: String, ownPackage: String): Int? =
        if (commandStops(command, ownPackage)) stopWarning() else null

    /**
     * Whether a shell command is one of the known ways to end the service.
     *
     * The chips, the history and the bookmarks all run on one tap, so a `reboot` is as easy to hit
     * by accident as a switch. It recognises the plain spellings and is not a shell parser: a
     * script that does the same thing by another route is not something this can see.
     */
    internal fun commandStops(command: String, ownPackage: String): Boolean =
        STOPPING_COMMANDS.any { it.containsMatchIn(command) } ||
            Regex("""\b(pm|cmd\s+package)\s+uninstall\b.*\s${Regex.escape(ownPackage)}(\s|["';&|]|$)""")
                .containsMatchIn(command)

    /** Where a command can begin: the line, after a separator, or inside `su -c`. */
    private const val AT_COMMAND = """(?:^|[;&|(]|\bsu\s+(?:\S+\s+)?-c)\s*["']?\s*"""

    private val STOPPING_COMMANDS = listOf(
        Regex("""\bsettings\s+(--user\s+\S+\s+)?put\s+(--user\s+\S+\s+)?global\s+(adb_enabled|adb_wifi_enabled)\s+["']?0\b"""),
        Regex("""${AT_COMMAND}reboot\b"""),
        Regex("""${AT_COMMAND}svc\s+power\s+(reboot|shutdown)\b"""),
        Regex("""${AT_COMMAND}(stop|restart)\s+adbd\b"""),
        Regex("""\bsetprop\s+ctl\.(stop|restart)\s+(adbd|zygote)\b"""),
        Regex("""\bsetprop\s+sys\.powerctl\b"""),
        Regex("""${AT_COMMAND}(kill|killall|pkill)\b.*(shizuku|adbd)""")
    )
}
