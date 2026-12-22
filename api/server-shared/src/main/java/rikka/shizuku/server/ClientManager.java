package rikka.shizuku.server;

import android.os.IBinder;
import android.os.RemoteException;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import moe.shizuku.server.IShizukuApplication;
import rikka.shizuku.server.util.Logger;

public class ClientManager<ConfigMgr extends ConfigManager> {

    protected static final Logger LOGGER = new Logger("ClientManager");

    private final ConfigMgr configManager;
    /**
     * Walked on every call an app makes, from many binder threads at once, and changed whenever a
     * process attaches or dies. A synchronized list does not cover iteration, so a process dying
     * at the wrong moment threw ConcurrentModificationException out of whatever unrelated call
     * another app was making. A walk of this list is over a snapshot.
     */
    private final List<ClientRecord> clientRecords = new CopyOnWriteArrayList<>();

    public ClientManager(ConfigMgr configManager) {
        this.configManager = configManager;
    }

    public ConfigMgr getConfigManager() {
        return configManager;
    }

    public List<ClientRecord> findClients(int uid) {
        List<ClientRecord> res = new ArrayList<>();
        for (ClientRecord clientRecord : clientRecords) {
            if (clientRecord.uid == uid) {
                res.add(clientRecord);
            }
        }
        return res;
    }

    public ClientRecord findClient(int uid, int pid) {
        for (ClientRecord clientRecord : clientRecords) {
            if (clientRecord.pid == pid && clientRecord.uid == uid) {
                return clientRecord;
            }
        }
        return null;
    }

    public ClientRecord requireClient(int callingUid, int callingPid) {
        return requireClient(callingUid, callingPid, false);
    }

    public ClientRecord requireClient(int callingUid, int callingPid, boolean requiresPermission) {
        ClientRecord clientRecord = findClient(callingUid, callingPid);
        if (clientRecord == null) {
            LOGGER.w("Caller (uid %d, pid %d) is not an attached client", callingUid, callingPid);
            throw new IllegalStateException("Not an attached client");
        }
        if (requiresPermission && !clientRecord.allowed) {
            throw new SecurityException("Caller has no permission");
        }
        return clientRecord;
    }

    public ClientRecord addClient(int uid, int pid, IShizukuApplication client, String packageName, int apiVersion) {
        ClientRecord clientRecord = new ClientRecord(uid, pid, client, packageName, apiVersion);

        ConfigPackageEntry entry = configManager.find(uid);
        if (entry != null && entry.isAllowed()) {
            clientRecord.allowed = true;
        }

        IBinder binder = client.asBinder();
        IBinder.DeathRecipient deathRecipient = () -> clientRecords.remove(clientRecord);

        // Listed before the link, not after: a client that dies in between would otherwise be
        // removed first and added second, and stay in the list for as long as the server runs.
        clientRecords.add(clientRecord);
        try {
            binder.linkToDeath(deathRecipient, 0);
        } catch (RemoteException e) {
            LOGGER.w(e, "addClient: linkToDeath failed");
            clientRecords.remove(clientRecord);
            return null;
        }
        return clientRecord;
    }
}


