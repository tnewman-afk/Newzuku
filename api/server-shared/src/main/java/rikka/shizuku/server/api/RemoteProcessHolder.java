package rikka.shizuku.server.api;

import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.os.SystemClock;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import moe.shizuku.server.IRemoteProcess;
import rikka.shizuku.server.util.Logger;
import rikka.shizuku.server.util.ParcelFileDescriptorUtil;

/**
 * A process an app has started through this server.
 *
 * These are never collected while the app runs. The client library keeps every process it was ever
 * given, finished or not, so this object stays for as long as the app does, and an app that polls
 * with a shell command makes thousands of them a day. What one costs after its process has ended is
 * therefore what decides how long the server lives. It used to be the whole java.lang.Process, some
 * 24 KB of stream buffers for a command that printed nothing, and the server was out of memory after
 * about eight thousand commands. Now the exit code is kept, and whatever output nobody has asked for.
 */
public class RemoteProcessHolder extends IRemoteProcess.Stub {

    private static final Logger LOGGER = new Logger("RemoteProcessHolder");

    /**
     * How many of these the server may hold before it is told, see [setLimitListener].
     *
     * However little each one keeps, the binder an app holds costs this side a global reference, and
     * the runtime aborts at 51200 of those. Nothing here can make the app let go; what can be done is
     * to not be surprised by it.
     */
    private static final int LIMIT = 40_000;

    private static final AtomicInteger HELD = new AtomicInteger();
    private static volatile Runnable limitListener;

    /** The holders that still have a process to let go of. */
    private static final Set<RemoteProcessHolder> UNSETTLED = ConcurrentHashMap.newKeySet();

    /**
     * How long after its end a process is left alone. The runtime empties the pipes on a thread of
     * its own a moment after it reports the exit, and reading them at the same time would lose some.
     */
    private static final long SETTLE_MS = 2_000;

    private static final byte[] NOTHING = new byte[0];

    private final IBinder owner;
    private DeathRecipient ownerDeath;

    /** Null once it has ended and been let go of; the fields below then say what it left. */
    private volatile Process process;
    private volatile int exitCode;
    private volatile long endedAt;
    private byte[] unreadOutput = NOTHING;
    private byte[] unreadError = NOTHING;

    private ParcelFileDescriptor in;
    private ParcelFileDescriptor out;
    private boolean errorTaken;

    /** Called, once, when more processes are held than the server can live with. */
    public static void setLimitListener(Runnable listener) {
        limitListener = listener;
    }

    public RemoteProcessHolder(Process process, IBinder token) {
        this.process = process;
        this.owner = token;

        settleEnded();
        UNSETTLED.add(this);

        if (HELD.incrementAndGet() > LIMIT) {
            Runnable listener = limitListener;
            if (listener != null) {
                limitListener = null;
                listener.run();
            }
        }

        if (token != null) {
            DeathRecipient deathRecipient = () -> {
                try {
                    if (alive()) {
                        destroy();
                        LOGGER.i("destroy process because the owner is dead");
                    }
                } catch (Throwable e) {
                    LOGGER.w(e, "failed to destroy process");
                }
            };
            try {
                token.linkToDeath(deathRecipient, 0);
                ownerDeath = deathRecipient;
            } catch (Throwable e) {
                LOGGER.w(e, "linkToDeath");
            }
        }
    }

    @Override
    protected void finalize() throws Throwable {
        HELD.decrementAndGet();
        super.finalize();
    }

    /** Goes over the processes that have ended, whenever a new one is started. */
    private static void settleEnded() {
        long now = SystemClock.uptimeMillis();
        for (RemoteProcessHolder holder : UNSETTLED) {
            if (holder.noteEnd() && now - holder.endedAt >= SETTLE_MS) {
                holder.settle();
            }
        }
    }

    /** Whether the process has ended. The first time it has, its owner need not be watched any more. */
    private boolean noteEnd() {
        Process running = process;
        if (running == null) {
            return true;
        }
        try {
            exitCode = running.exitValue();
        } catch (IllegalThreadStateException e) {
            return false;
        }
        synchronized (this) {
            if (endedAt == 0) {
                endedAt = SystemClock.uptimeMillis();
            }
            if (ownerDeath != null) {
                try {
                    owner.unlinkToDeath(ownerDeath, 0);
                } catch (Throwable ignored) {
                    // The owner died first, which unlinks it as well.
                }
                ownerDeath = null;
            }
        }
        return true;
    }

    /** Swaps the process for what is left of it. */
    private synchronized void settle() {
        Process ended = process;
        if (ended != null) {
            if (in == null) unreadOutput = readAvailable(ended.getInputStream());
            if (!errorTaken) unreadError = readAvailable(ended.getErrorStream());
            process = null;
        }
        UNSETTLED.remove(this);
    }

    private static byte[] readAvailable(InputStream stream) {
        try {
            if (stream.available() <= 0) {
                return NOTHING;
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(stream.available());
            byte[] buffer = new byte[4096];
            while (stream.available() > 0) {
                int count = stream.read(buffer);
                if (count <= 0) break;
                bytes.write(buffer, 0, count);
            }
            return bytes.toByteArray();
        } catch (IOException e) {
            return NOTHING;
        }
    }

    @Override
    public synchronized ParcelFileDescriptor getOutputStream() {
        if (out == null) {
            Process running = process;
            OutputStream stream = running != null ? running.getOutputStream() : new ByteArrayOutputStream(0) {
                @Override
                public void write(byte[] b, int off, int len) {
                    // Nobody is left to read it.
                }
            };
            try {
                out = ParcelFileDescriptorUtil.pipeTo(stream);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
        return out;
    }

    @Override
    public synchronized ParcelFileDescriptor getInputStream() {
        if (in == null) {
            Process running = process;
            try {
                in = ParcelFileDescriptorUtil.pipeFrom(running != null
                        ? running.getInputStream() : new ByteArrayInputStream(unreadOutput));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            unreadOutput = NOTHING;
        }
        return in;
    }

    @Override
    public synchronized ParcelFileDescriptor getErrorStream() {
        Process running = process;
        try {
            ParcelFileDescriptor error = ParcelFileDescriptorUtil.pipeFrom(running != null
                    ? running.getErrorStream() : new ByteArrayInputStream(unreadError));
            errorTaken = true;
            unreadError = NOTHING;
            return error;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public int waitFor() {
        Process running = process;
        if (running == null) {
            return exitCode;
        }
        try {
            int code = running.waitFor();
            noteEnd();
            return code;
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public int exitValue() {
        Process running = process;
        if (running == null) {
            return exitCode;
        }
        int code = running.exitValue();
        noteEnd();
        return code;
    }

    @Override
    public void destroy() {
        Process running = process;
        if (running != null) {
            running.destroy();
        }
    }

    @Override
    public boolean alive() throws RemoteException {
        try {
            this.exitValue();
            return false;
        } catch (IllegalThreadStateException e) {
            return true;
        }
    }

    @Override
    public boolean waitForTimeout(long timeout, String unitName) throws RemoteException {
        TimeUnit unit = TimeUnit.valueOf(unitName);
        long startTime = System.nanoTime();
        long rem = unit.toNanos(timeout);

        do {
            try {
                exitValue();
                return true;
            } catch (IllegalThreadStateException ex) {
                if (rem > 0) {
                    try {
                        Thread.sleep(
                                Math.min(TimeUnit.NANOSECONDS.toMillis(rem) + 1, 100));
                    } catch (InterruptedException e) {
                        throw new IllegalStateException();
                    }
                }
            }
            rem = unit.toNanos(timeout) - (System.nanoTime() - startTime);
        } while (rem > 0);
        return false;
    }
}
