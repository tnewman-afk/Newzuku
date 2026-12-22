package app.newzuku.compat;

import android.content.Context;
import android.os.Process;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/** The user service. With a Context constructor, as API 13 allows and older servers ignore. */
public class Probe extends IProbe.Stub {
    private final Context context;

    public Probe() { this(null); }

    public Probe(Context context) { this.context = context; }

    @Override public void destroy() { System.exit(0); }
    @Override public int uid() { return Process.myUid(); }
    @Override public int pid() { return Process.myPid(); }
    @Override public boolean hasContext() { return context != null; }
    @Override public String packageName() { return context == null ? null : context.getPackageName(); }

    @Override public String run(String cmd) {
        try {
            java.lang.Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            StringBuilder sb = new StringBuilder();
            for (String l; (l = r.readLine()) != null; ) sb.append(l).append('\n');
            p.waitFor();
            return sb.toString().trim();
        } catch (Exception e) {
            return "error: " + e;
        }
    }

    /** Prints a lot, the way a service left with a debugging println in it does. */
    @Override public int spam(int bytes) {
        byte[] line = new byte[1024];
        java.util.Arrays.fill(line, (byte) 'x');
        int written = 0;
        while (written < bytes) {
            System.out.write(line, 0, line.length);
            written += line.length;
        }
        System.out.flush();
        return written;
    }
}
