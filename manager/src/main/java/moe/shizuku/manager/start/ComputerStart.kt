package moe.shizuku.manager.start

import android.content.Context
import java.io.File
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.runShellCommand

/**
 * ADB mode: started once from a computer, and running from then on until the phone restarts.
 *
 * The command for it is a script in this app's folder on shared storage, where it was in earlier
 * versions of Shizuku and where most guides still say it is. Later versions dropped it and showed
 * the path of the starter instead, which has a random part in it that is different after every
 * update; the script looks the path up, so the command can be written down once and kept.
 */
object ComputerStart {

    private const val SCRIPT_NAME = "start.sh"
    private const val MARK = "restart-sent"

    /** What is typed on the computer. */
    fun command(context: Context): String =
        if (script(context)?.isFile == true) {
            "adb shell sh /sdcard/Android/data/${context.packageName}/$SCRIPT_NAME"
        } else {
            Starter.adbCommand
        }

    /** Puts the script where the command expects it. Not for the main thread. */
    fun writeScript(context: Context) {
        val file = script(context) ?: return
        val text = """
            #!/system/bin/sh
            # Starts Newzuku. On a computer: adb shell sh /sdcard/Android/data/${context.packageName}/$SCRIPT_NAME
            APK=${'$'}(pm path ${context.packageName} | head -n 1)
            APK=${'$'}{APK#package:}
            for STARTER in "${'$'}{APK%/*}"/lib/*/libshizuku.so; do
              [ -f "${'$'}STARTER" ] && exec "${'$'}STARTER" --apk="${'$'}APK"
            done
            echo "Newzuku is not installed" 1>&2
            exit 1
        """.trimIndent() + "\n"

        runCatching {
            if (!file.isFile || file.readText() != text) file.writeText(text)
        }.onFailure { Diag.warn(AppConstants.TAG, "Could not write $file", it) }
    }

    /**
     * Has the running server start its replacement.
     *
     * A server started from a computer can do what the computer did: it is the same shell, and
     * what is started from it is as much adb's as it is. So a restart, or moving on to the version
     * of an update, does not need the cable a second time. The starter is let go of first, since
     * it ends the server it was started by.
     */
    fun restartFromRunning(): Boolean = runShellCommand(
        "setsid sh -c 'sleep 0.3; exec ${Starter.internalCommand}' </dev/null >/dev/null 2>&1 & echo $MARK"
    )?.contains(MARK) == true

    private fun script(context: Context): File? =
        context.getExternalFilesDir(null)?.parentFile?.let { File(it, SCRIPT_NAME) }
}
