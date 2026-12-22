package moe.shizuku.manager.shell

import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Parcel
import moe.shizuku.manager.utils.Logger.LOGGER
import rikka.shizuku.Shizuku

object ShellBinderRequestHandler {

    private const val ACTION = "rikka.shizuku.intent.action.REQUEST_BINDER"

    /**
     * Answers a request for the server's binder, from rish or from an app that asks the same way.
     *
     * Everybody who asks is answered, as the original always did. Shizuku Next answered only
     * callers that already hold a grant, but this is how a caller gets to ask for one: a terminal
     * app declares no Shizuku permission, so it is not in the app list to be granted beforehand,
     * and it was turned away at the only door it has. Nothing is given away here. The binder on its
     * own does nothing: the server checks the caller of every call made on it, and shows the prompt
     * to one it does not know.
     */
    fun handleRequest(context: Context, intent: Intent): Boolean {
        if (intent.action != ACTION) {
            return false
        }

        val binder = intent.getBundleExtra("data")?.getBinder("binder") ?: return false
        val shizukuBinder = Shizuku.getBinder()
        if (shizukuBinder == null) {
            // Sending a null binder and returning success made a stopped server look like a
            // delivered binder. The caller is left to its own timeout and retry instead.
            LOGGER.w("Binder not received or Shizuku service not running")
            return false
        }

        val data = Parcel.obtain()
        return try {
            data.writeStrongBinder(shizukuBinder)
            data.writeString(context.applicationInfo.sourceDir)
            binder.transact(1, data, null, IBinder.FLAG_ONEWAY)
            true
        } catch (e: Throwable) {
            e.printStackTrace()
            false
        } finally {
            data.recycle()
        }
    }
}
