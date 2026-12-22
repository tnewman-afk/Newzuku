package app.newzuku.compat;

import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuProvider;

public class App extends Application {
    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        if (Build.VERSION.SDK_INT >= 28) HiddenApiBypass.addHiddenApiExemptions("");
        boolean provider = Application.getProcessName() == null || !Application.getProcessName().contains(":");
        ShizukuProvider.enableMultiProcessSupport(provider);
    }

    @Override public void onCreate() {
        super.onCreate();
        // What an app with a background feature does: it waits for the server and starts work.
        Shizuku.addBinderReceivedListenerSticky(() ->
                Log.i("COMPAT", BuildConfig.FLAVOR + " EVENT binder_received process=" + Application.getProcessName()));
        Shizuku.addBinderDeadListener(() ->
                Log.i("COMPAT", BuildConfig.FLAVOR + " EVENT binder_dead process=" + Application.getProcessName()));
    }
}
