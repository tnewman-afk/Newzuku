package app.newzuku.compat;

import android.util.Log;

final class Check {
    interface Body { Object run() throws Throwable; }

    static int passed, failed;

    static void log(String name, String result) { Log.i("COMPAT", BuildConfig.FLAVOR + " " + name + " " + result); }

    /** Passes when the body returns true or anything that is not false, which is logged as detail. */
    static void run(String name, Body body) {
        try {
            Object r = body.run();
            boolean ok = !Boolean.FALSE.equals(r);
            if (ok) passed++; else failed++;
            log(name, (ok ? "PASS" : "FAIL") + (r instanceof Boolean || r == null ? "" : " " + r));
        } catch (Throwable t) {
            Throwable c = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null ? t.getCause() : t;
            failed++;
            log(name, "FAIL " + c);
        }
    }

    static void require(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
}
