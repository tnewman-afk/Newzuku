package rikka.shizuku.server.api;

import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import moe.shizuku.server.IRemoteProcess;
import rikka.shizuku.server.util.Logger;
import rikka.shizuku.server.util.ParcelFileDescriptorUtil;

public class RemoteProcessHolder extends IRemoteProcess.Stub {

    private static final Logger LOGGER = new Logger("RemoteProcessHolder");

    /**
     * The holders whose owner is still being watched.
     *
     * Watching an owner costs a global reference on the server's side for as long as the owner
     * lives, and nothing used to give one back: an app that polls with a shell command left one
     * behind per command, together with the finished process and its buffered output, until the
     * runtime ran out of references and took the server down with it. A holder is let go when its
     * process has ended - noticed by the calls below, or by the next process being started.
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
