package app.newzuku.compat;

import static app.newzuku.compat.Check.require;
import static app.newzuku.compat.Check.run;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;
import rikka.shizuku.SystemServiceHelper;

/**
 * am start -n PKG/app.newzuku.compat.MainActivity --es mode all|request|leak|race|daemon|peek|spam
 */
public class MainActivity extends Activity {

    @Override protected void onCreate(Bundle state) { super.onCreate(state); go(getIntent()); }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); go(i); }

    private void go(Intent intent) {
        String mode = intent.getStringExtra("mode");
        int n = intent.getIntExtra("n", 0);
        if (mode == null) return;
        new Thread(() -> {
            Check.passed = Check.failed = 0;
            try {
                switch (mode) {
                    case "request": request(); break;
                    case "leak": leak(n); break;
                    case "race": race(n); break;
                    case "daemon": daemon(); break;
                    case "peek": peek(); break;
                    case "spam": spam(n); break;
                    case "badservice": badService(); break;
                    default: all();
                }
            } catch (Throwable t) { Check.failed++; Check.log(mode, "FAIL " + t); }
            Check.log("DONE", mode + " passed=" + Check.passed + " failed=" + Check.failed);
        }).start();
    }

    // ---------------------------------------------------------------- helpers

    static java.lang.Process newProcess(String[] cmd, String[] env, String dir) throws Exception {
        Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
        m.setAccessible(true);
        return (java.lang.Process) m.invoke(null, cmd, env, dir);
    }

    static String read(InputStream in) throws Exception {
        BufferedReader r = new BufferedReader(new InputStreamReader(in));
        StringBuilder sb = new StringBuilder();
        for (String l; (l = r.readLine()) != null; ) sb.append(l).append('\n');
        return sb.toString().trim();
    }

    private Shizuku.UserServiceArgs args(String tag, int version, boolean daemon) {
        Shizuku.UserServiceArgs args = new Shizuku.UserServiceArgs(new ComponentName(getPackageName(), Probe.class.getName()))
                .processNameSuffix("probe_" + tag).tag(tag).version(version).debuggable(false);
        try {
            Shizuku.UserServiceArgs.class.getMethod("daemon", boolean.class).invoke(args, daemon);
        } catch (ReflectiveOperationException ignored) {
            // Not in version 11 of the library, where every service is a daemon.
        }
        return args;
    }

    static class Conn implements ServiceConnection {
        final CountDownLatch up = new CountDownLatch(1), down = new CountDownLatch(1);
        final AtomicReference<IProbe> probe = new AtomicReference<>();
        @Override public void onServiceConnected(ComponentName n, IBinder b) { probe.set(IProbe.Stub.asInterface(b)); up.countDown(); }
        @Override public void onServiceDisconnected(ComponentName n) { down.countDown(); }
        IProbe await(int seconds) throws Exception { return up.await(seconds, TimeUnit.SECONDS) ? probe.get() : null; }
    }

    private static boolean alive(int pid) throws Exception {
        java.lang.Process p = newProcess(new String[]{"sh", "-c", "[ -d /proc/" + pid + " ] && echo yes || echo no"}, null, null);
        return "yes".equals(read(p.getInputStream()));
    }

    // ---------------------------------------------------------------- the checks

    private void request() {
        run("ping_before_request", Shizuku::pingBinder);
        run("request_permission", () -> {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) return "already granted";
            CountDownLatch l = new CountDownLatch(1);
            AtomicInteger code = new AtomicInteger(-1), result = new AtomicInteger(-99);
            Shizuku.OnRequestPermissionResultListener cb = (c, r) -> { code.set(c); result.set(r); l.countDown(); };
            Shizuku.addRequestPermissionResultListener(cb);
            Shizuku.requestPermission(4242);
            boolean answered = l.await(40, TimeUnit.SECONDS);
            Shizuku.removeRequestPermissionResultListener(cb);
            require(answered, "no answer in 40 s");
            require(code.get() == 4242, "request code " + code.get());
            return "result=" + result.get() + " self=" + Shizuku.checkSelfPermission()
                    + " rationale=" + Shizuku.shouldShowRequestPermissionRationale();
        });
    }

    private void all() {
        run("manager_package_visible", () -> {
            // Many apps ask this first and show "Shizuku is not installed" when it throws.
            return getPackageManager().getPackageInfo("moe.shizuku.privileged.api", 0) != null;
        });
        run("manager_launchable", () -> getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api") != null);
        run("permission_defined", () -> {
            var pi = getPackageManager().getPermissionInfo("moe.shizuku.manager.permission.API_V23", 0);
            return "by=" + pi.packageName + " protection=" + (pi.protectionLevel & 0xf);
        });
        run("ping", Shizuku::pingBinder);
        run("binder_interface", () -> "moe.shizuku.server.IShizukuService".equals(Shizuku.getBinder().getInterfaceDescriptor()));
        run("is_not_pre_v11", () -> !Shizuku.isPreV11());
        run("version", () -> { int v = Shizuku.getVersion(); require(v >= 11, "v" + v); return v; });
        run("uid", () -> { int u = Shizuku.getUid(); require(u == 0 || u == 2000 || u == 1000, "uid " + u); return u; });
        run("selinux_context", () -> { String s = Shizuku.getSELinuxContext(); require(s != null && s.startsWith("u:r:"), s); return s; });
        run("self_permission", () -> Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED);
        run("remote_permission_yes", () -> Shizuku.checkRemotePermission("android.permission.FORCE_STOP_PACKAGES") == 0);
        run("remote_permission_no", () -> Shizuku.getUid() == 0 || Shizuku.checkRemotePermission("android.permission.MASTER_CLEAR") != 0);
        run("rationale_false", () -> !Shizuku.shouldShowRequestPermissionRationale());
        run("request_when_granted", () -> {
            CountDownLatch l = new CountDownLatch(1);
            AtomicInteger r = new AtomicInteger(-9);
            Shizuku.OnRequestPermissionResultListener cb = (c, g) -> { r.set(g); l.countDown(); };
            Shizuku.addRequestPermissionResultListener(cb);
            Shizuku.requestPermission(1);
            boolean ok = l.await(5, TimeUnit.SECONDS) && r.get() == 0;
            Shizuku.removeRequestPermissionResultListener(cb);
            return ok;
        });

        // --- remote processes
        run("process_stdout_exit", () -> {
            java.lang.Process p = newProcess(new String[]{"sh", "-c", "echo hello; exit 7"}, null, null);
            String out = read(p.getInputStream());
            int code = p.waitFor();
            return "hello".equals(out) && code == 7;
        });
        run("process_stderr", () -> "oops".equals(read(newProcess(new String[]{"sh", "-c", "echo oops 1>&2"}, null, null).getErrorStream())));
        run("process_stdin", () -> {
            java.lang.Process p = newProcess(new String[]{"cat"}, null, null);
            try (OutputStream o = p.getOutputStream()) { o.write("ping\n".getBytes()); }
            return "ping".equals(read(p.getInputStream())) && p.waitFor() == 0;
        });
        run("process_env_dir", () -> "bar /system".equals(read(newProcess(
                new String[]{"sh", "-c", "echo $FOO $PWD"}, new String[]{"FOO=bar", "PATH=/system/bin"}, "/system").getInputStream())));
        run("process_read_late", () -> {
            java.lang.Process p = newProcess(new String[]{"sh", "-c", "echo late; echo err 1>&2; exit 3"}, null, null);
            p.waitFor();
            Thread.sleep(2500);
            newProcess(new String[]{"true"}, null, null).waitFor();   // the server tidies up on the next one
            Thread.sleep(200);
            newProcess(new String[]{"true"}, null, null).waitFor();
            return "late".equals(read(p.getInputStream())) && "err".equals(read(p.getErrorStream()))
                    && p.exitValue() == 3 && p.waitFor() == 3;
        });
        run("process_id_is_server", () -> read(newProcess(new String[]{"id", "-u"}, null, null).getInputStream()).equals("" + Shizuku.getUid()));
        run("process_large_output", () -> {
            java.lang.Process p = newProcess(new String[]{"sh", "-c", "head -c 3000000 /dev/zero | tr '\\0' 'a'"}, null, null);
            byte[] b = new byte[65536]; long n = 0; InputStream in = p.getInputStream();
            for (int c; (c = in.read(b)) > 0; ) n += c;
            require(n == 3000000, "read " + n); return true;
        });
        run("process_destroy", () -> {
            java.lang.Process p = newProcess(new String[]{"sleep", "60"}, null, null);
            // alive() rather than isAlive(): the library's process does not override the latter, and
            // the exception it relies on does not survive the trip, on any server.
            Method alive = p.getClass().getMethod("alive");
            boolean wasAlive = (Boolean) alive.invoke(p);
            p.destroy();
            p.waitFor();
            return wasAlive && !(Boolean) alive.invoke(p);
        });
        run("process_wait_timeout", () -> {
            java.lang.Process p = newProcess(new String[]{"sleep", "3"}, null, null);
            return !(Boolean) p.getClass().getMethod("waitForTimeout", long.class, TimeUnit.class).invoke(p, 300L, TimeUnit.MILLISECONDS);
        });
        run("process_not_found_throws", () -> {
            try { newProcess(new String[]{"/no/such/binary"}, null, null); return false; }
            catch (java.lang.reflect.InvocationTargetException e) { return e.getCause().getClass().getSimpleName(); }
        });

        // --- system services through the wrapped binder
        run("system_service_helper", () -> SystemServiceHelper.getSystemService("package").pingBinder());
        run("wrapped_binder_call", () -> {
            Object pm = Class.forName("android.content.pm.IPackageManager$Stub").getMethod("asInterface", IBinder.class)
                    .invoke(null, new ShizukuBinderWrapper(SystemServiceHelper.getSystemService("package")));
            Method m = Class.forName("android.content.pm.IPackageManager").getMethod("isPackageAvailable", String.class, int.class);
            return (Boolean) m.invoke(pm, "com.android.settings", 0);
        });
        run("wrapped_binder_privileged", () -> {
            // Refused for an app, allowed for the shell: it proves whose identity the call carries.
            Object am = Class.forName("android.app.IActivityManager$Stub").getMethod("asInterface", IBinder.class)
                    .invoke(null, new ShizukuBinderWrapper(SystemServiceHelper.getSystemService("activity")));
            Class.forName("android.app.IActivityManager").getMethod("forceStopPackage", String.class, int.class)
                    .invoke(am, "app.newzuku.nonexistent", 0);
            return true;
        });
        run("transact_remote_raw", () -> {
            Parcel d = Parcel.obtain(), r = Parcel.obtain();
            try {
                new ShizukuBinderWrapper(SystemServiceHelper.getSystemService("activity")).transact(IBinder.INTERFACE_TRANSACTION, d, r, 0);
                return "android.app.IActivityManager".equals(r.readString());
            } finally { d.recycle(); r.recycle(); }
        });

        // --- user services
        run("user_service", () -> {
            Conn c = new Conn();
            Shizuku.bindUserService(args("a", 1, false), c);
            IProbe p = c.await(20);
            require(p != null, "not connected in 20 s");
            require(p.uid() == Shizuku.getUid(), "uid " + p.uid());
            require(p.pid() != Process.myPid(), "same process");
            int pid = p.pid();
            boolean ctx = p.hasContext();
            String pkg = p.packageName();
            Shizuku.unbindUserService(args("a", 1, false), c, true);
            require(c.down.await(5, TimeUnit.SECONDS), "onServiceDisconnected never came");
            Thread.sleep(300);
            require(!alive(pid), "service process " + pid + " still running after unbind");
            return "context=" + ctx + " package=" + pkg;
        });
        run("user_service_version_upgrade", () -> {
            Conn c1 = new Conn(), c2 = new Conn();
            Shizuku.bindUserService(args("v", 1, false), c1);
            int p1 = c1.await(20).pid();
            Shizuku.bindUserService(args("v", 2, false), c2);
            IProbe s2 = c2.await(20);
            require(s2 != null, "v2 not connected");
            int p2 = s2.pid();
            Thread.sleep(500);
            boolean oldGone = !alive(p1);
            Shizuku.unbindUserService(args("v", 2, false), c2, true);
            return p1 != p2 && oldGone;
        });
        run("user_service_two_tags", () -> {
            Conn a = new Conn(), b = new Conn();
            Shizuku.bindUserService(args("t1", 1, false), a);
            Shizuku.bindUserService(args("t2", 1, false), b);
            IProbe x = a.await(20), y = b.await(20);
            boolean ok = x != null && y != null && x.pid() != y.pid();
            Shizuku.unbindUserService(args("t1", 1, false), a, true);
            Shizuku.unbindUserService(args("t2", 1, false), b, true);
            return ok;
        });
        run("user_service_prints_1mb", () -> {
            Conn c = new Conn();
            Shizuku.bindUserService(args("s", 1, false), c);
            IProbe p = c.await(20);
            AtomicInteger n = new AtomicInteger();
            Thread t = new Thread(() -> { try { n.set(p.spam(1 << 20)); } catch (Throwable ignored) { } });
            t.start(); t.join(5000);
            boolean ok = n.get() >= 1 << 20;
            Shizuku.unbindUserService(args("s", 1, false), c, true);
            require(ok, "service blocked writing to stdout");
            return true;
        });

        // --- a process that does not host the provider
        run("second_process_started", () -> startService(new Intent(this, OtherProcess.class)) != null);
        run("system_property", () -> {
            Method get = null, set = null;
            for (Method m : Shizuku.class.getDeclaredMethods()) {
                if (m.getName().equals("getSystemProperty")) get = m;
                if (m.getName().equals("setSystemProperty")) set = m;
            }
            if (get == null || set == null) return "not in this library";
            set.invoke(null, "debug.newzuku.compat", "42");
            return "42".equals(get.invoke(null, "debug.newzuku.compat", ""));
        });
    }

    private void daemon() {
        run("daemon_start", () -> { Conn c = new Conn(); Shizuku.bindUserService(args("d", 1, true), c); return "pid=" + c.await(20).pid(); });
    }

    private void peek() {
        run("daemon_peek", () -> {
            Conn c = new Conn();
            Method m = Shizuku.class.getMethod("peekUserService", Shizuku.UserServiceArgs.class, ServiceConnection.class);
            int v = (Integer) m.invoke(null, args("d", 1, true), c);
            IProbe p = c.await(3);
            return "version=" + v + " pid=" + (p == null ? "none" : p.pid());
        });
    }

    /** A user service the server cannot start. It is that app's problem and nobody else's. */
    private void badService() {
        run("unstartable_service", () -> {
            Conn c = new Conn();
            Shizuku.bindUserService(args("bad", 1, false).processNameSuffix("it's"), c);
            c.await(3);
            return Shizuku.pingBinder();
        });
    }

    private void spam(int n) {
        run("spam", () -> { Conn c = new Conn(); Shizuku.bindUserService(args("sp", 1, false), c); return c.await(20).spam(n); });
    }

    /** What an app that polls with shell commands does to the server over a day. */
    private void leak(int n) throws Exception {
        AtomicInteger bad = new AtomicInteger();
        Thread[] ts = new Thread[8];
        for (int t = 0; t < ts.length; t++) {
            (ts[t] = new Thread(() -> {
                for (int i = 0; i < n / 8; i++) {
                    try { newProcess(new String[]{"/system/bin/true"}, null, null).waitFor(); } catch (Throwable e) { bad.incrementAndGet(); }
                }
            })).start();
        }
        for (Thread t : ts) t.join();
        Check.log("leak", "ran=" + n + " errors=" + bad.get());
    }

    /** Ordinary calls from several threads while other processes attach and die. */
    private void race(int seconds) throws Exception {
        AtomicInteger calls = new AtomicInteger(), bad = new AtomicInteger();
        AtomicReference<String> first = new AtomicReference<>();
        long end = System.currentTimeMillis() + seconds * 1000L;
        Thread[] ts = new Thread[8];
        for (int t = 0; t < ts.length; t++) {
            (ts[t] = new Thread(() -> {
                while (System.currentTimeMillis() < end) {
                    try { Shizuku.checkRemotePermission("android.permission.DUMP"); calls.incrementAndGet(); }
                    catch (Throwable e) { bad.incrementAndGet(); first.compareAndSet(null, String.valueOf(e)); }
                }
            })).start();
        }
        for (Thread t : ts) t.join();
        Check.log("race", (bad.get() == 0 ? "PASS" : "FAIL") + " calls=" + calls.get() + " errors=" + bad.get() + " first=" + first.get());
    }
}
