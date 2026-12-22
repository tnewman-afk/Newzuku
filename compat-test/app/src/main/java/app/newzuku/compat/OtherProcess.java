package app.newzuku.compat;

import android.app.Service;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuProvider;

/** A second process, which does not host the provider and has to ask for the binder. */
public class OtherProcess extends Service {
    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        ShizukuProvider.requestBinderForNonProviderProcess(this);
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            String r;
            try {
                r = Shizuku.pingBinder() && Shizuku.checkSelfPermission() == 0 && Shizuku.getUid() >= 0
                        ? "PASS" : "FAIL ping=" + Shizuku.pingBinder();
            } catch (Throwable t) { r = "FAIL " + t; }
            Check.log("second_process", r);
        }, 1500);
        return START_NOT_STICKY;
    }
}
