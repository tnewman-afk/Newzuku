package rikka.shizuku.server.api;

import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import moe.shizuku.server.IRemoteProcess;
import rikka.shizuku.server.util.Logger;
import rikka.shizuku.server.util.ParcelFileDescriptorUtil;

public class RemoteProcessHolder extends IRemoteProcess.Stub {

    private static final Logger LOGGER = new Logger("RemoteProcessHolder");

    /**
     * How many of these the server may hold before it is told, see [setLimitListener].
     *
     * The client library keeps every process it was ever given, finished or not, for as long as
     * its app runs, and a binder somebody holds costs this side a global reference. The runtime
     * aborts at 51200 of those. An app that runs a command every other second gets there in about
     * a day, and nothing on this side can make it let go: what can be done is to not be surprised.
     */
    private static final int LIMIT = 40_000;

    private static final AtomicInteger HELD = new AtomicInteger();
    private static volatile Runnable limitListener;

    /** Called, once, when more finished processes are held than the server can live with. */
    public static void setLimitListener(Runnable listener) {
        limitListener = listener;
    }

    /**
     * The holders whose owner is still being watched. A holder is let go when its process has
     * ended - noticed by the calls below, or by the next process being started - so that the
     * owner's death does not have to be told to every command it ever ran.
     */
    private static final Set<RemoteProcessHolder> WATCHED = ConcurrentHashMap.newKeySet();

    private final Process process;
    private volatile IBinder owner;
    private volatile IBinder.DeathRecipient ownerDeath;
    private ParcelFileDescriptor in;
    private ParcelFileDescriptor out;

    public RemoteProcessHolder(Process process, IBinder token) {
        this.process = process;

        releaseEnded();

        if (HELD.incrementAndGet() > LIMIT) {
            Runnable listener = limitListener;
            if (listener != null) {
                limitListener = null;
                listener.run();
            }
        }

        if (token != null) {
            DeathRecipient deathRecipient = () -> {
                WATCHED.remove(this);
                ownerDeath = null;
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
                owner = token;
                ownerDeath = deathRecipient;
                token.linkToDeath(deathRecipient, 0);
                WATCHED.add(this);
            } catch (Throwable e) {
                ownerDeath = null;
                LOGGER.w(e, "linkToDeath");
            }
        }
    }

    /** Lets go of every holder whose process has ended without anybody asking about it. */
    private static void releaseEnded() {
        for (RemoteProcessHolder holder : WATCHED) {
            try {
                holder.process.exitValue();
                holder.release();
            } catch (IllegalThreadStateException ignored) {
                // Still running.
            }
        }
    }

    @Override
    protected void finalize() throws Throwable {
        HELD.decrementAndGet();
        super.finalize();
    }

    /** Stops watching the owner: there is no process left to end on its account. */
    private void release() {
        WATCHED.remove(this);
        IBinder.DeathRecipient death;
        synchronized (this) {
            death = ownerDeath;
            ownerDeath = null;
        }
        if (death != null) {
            try {
                owner.unlinkToDeath(death, 0);
            } catch (Throwable ignored) {
                // The owner died first, which unlinks it as well.
            }
        }
    }

    @Override
    public ParcelFileDescriptor getOutputStream() {
        if (out == null) {
            try {
                out = ParcelFileDescriptorUtil.pipeTo(process.getOutputStream());
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
        return out;
    }

    @Override
    public ParcelFileDescriptor getInputStream() {
        if (in == null) {
            try {
                in = ParcelFileDescriptorUtil.pipeFrom(process.getInputStream());
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
        return in;
    }

    @Override
    public ParcelFileDescriptor getErrorStream() {
        try {
            return ParcelFileDescriptorUtil.pipeFrom(process.getErrorStream());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public int waitFor() {
        try {
            int code = process.waitFor();
            release();
            return code;
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public int exitValue() {
        int code = process.exitValue();
        release();
        return code;
    }

    @Override
    public void destroy() {
        process.destroy();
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
