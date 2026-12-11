package org.safenet.relay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Foreground service: scans for SafeNet wearable adverts with a hardware
 * filter on the manufacturer ID (Android drops unfiltered scans with the
 * screen off) and raises an alert whenever a wearable's event_seq changes.
 */
public class RelayService extends Service {
    private static final String TAG = "SafeNetRelay";
    private static final String STATUS_CHANNEL = "status";
    private static final int STATUS_ID = 1;
    /* Android silently weakens scans that run for 30 min; restart before that. */
    private static final long RESTART_MS = 20 * 60 * 1000L;
    private static final ParcelUuid BATT_UUID =
            ParcelUuid.fromString("0000180f-0000-1000-8000-00805f9b34fb");

    /** What the screen shows: last advert per wearable. */
    static final class Heard {
        int id, seq, kind, rssi, battPct = SnAdvert.BATT_UNKNOWN, battMv, battState;
        Boolean worn;
        long atMs;
        String hex;
    }

    /** A FALL/SOS the home screen shows: counting down, or sent and not yet dismissed. */
    static final class Active {
        int id, kind;
        long fireAt;     // elapsedRealtime when it goes out
        long sentAtWall; // 0 while still in the cancel window
    }

    /** An alert waiting out the grace period, per wearable. */
    private static final class Pending {
        SnAdvert adv;
        int rssi, batt;
        long fireAt;
        Runnable task;
    }

    private final Map<Integer, Pending> pending = new TreeMap<>();
    /** Wearables whose latest FALL/SOS went out: a CANCEL then sends a follow-up. */
    private final Map<Integer, Integer> sentKind = new TreeMap<>();

    private static final Map<Integer, Heard> HEARD = Collections.synchronizedMap(new TreeMap<Integer, Heard>());
    private static final Map<Integer, Active> ACTIVE = Collections.synchronizedMap(new TreeMap<Integer, Active>());
    /** The status a running, scanning service has. */
    static final String LISTENING = "listening";
    private static volatile String status = "stopped";

    static List<Heard> heard() {
        synchronized (HEARD) {
            return new ArrayList<>(HEARD.values());
        }
    }

    static String status() { return status; }

    static List<Active> active() {
        synchronized (ACTIVE) {
            return new ArrayList<>(ACTIVE.values());
        }
    }

    /** The home screen's "OK" on a sent alert. Alerts still counting down stay. */
    static void dismiss(int id) {
        synchronized (ACTIVE) {
            Active a = ACTIVE.get(id);
            if (a != null && a.sentAtWall != 0) ACTIVE.remove(id);
        }
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Settings settings;
    private BluetoothLeScanner scanner;
    private long lastStatusUpdate;

    private final ScanCallback callback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult r) {
            handle(r);
        }

        @Override
        public void onBatchScanResults(List<ScanResult> results) {
            for (ScanResult r : results) handle(r);
        }

        @Override
        public void onScanFailed(int errorCode) {
            status = "scan failed (" + errorCode + "), retrying";
            Log.w(TAG, status);
            scanner = null;
            handler.postDelayed(restart, 10000);
        }
    };

    private final Runnable restart = new Runnable() {
        @Override
        public void run() {
            stopScan();
            startScan();
            handler.removeCallbacks(this);
            handler.postDelayed(this, RESTART_MS);
        }
    };

    /** Asks the hub for its current wearer list (HubSync), then every EVERY_MS. */
    private final Runnable hubSync = new Runnable() {
        @Override
        public void run() {
            syncHub();
            handler.removeCallbacks(this);
            handler.postDelayed(this, HubSync.EVERY_MS);
        }
    };
    private volatile long lastSync;

    private void syncHub() {
        lastSync = SystemClock.elapsedRealtime();
        HubSync.start(settings, new HubSync.Done() {
            @Override
            public void applied(boolean companyChanged) {
                if (companyChanged) handler.post(restart); // the scan filter holds the company
            }
        });
    }

    private final BroadcastReceiver btState = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            int st = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
            if (st == BluetoothAdapter.STATE_ON) {
                handler.postDelayed(restart, 1000);
            } else if (st == BluetoothAdapter.STATE_OFF) {
                scanner = null;
                status = "Bluetooth is off";
                updateStatus(true);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        settings = new Settings(this);
        createChannels(this);
        Notification n = statusNotification("Starting...");
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                /* Also a location service, when location is allowed: Android only gives
                 * a fresh fix to a background app that runs one (or has "all the time"). */
                int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
                boolean loc = PhoneLocation.permitted(this);
                try {
                    startForeground(STATUS_ID, n, loc ? type | ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : type);
                } catch (SecurityException e) {
                    if (!loc) throw e;
                    /* Started in the background (e.g. at boot): Android 14 refuses the
                     * location type then. Run without it; the next app open restarts us. */
                    Log.w(TAG, "foreground without location: " + e);
                    startForeground(STATUS_ID, n, type);
                }
            } else {
                startForeground(STATUS_ID, n);
            }
        } catch (RuntimeException e) {
            /* Android 14+ refuses a connectedDevice service without the Bluetooth
             * permission, and Android 12+ refuses some background starts. */
            Log.e(TAG, "cannot run in the foreground: " + e);
            status = "stopped: open the app and allow Bluetooth";
            stopSelf();
            return;
        }
        registerReceiver(btState, new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
        handler.post(restart);
        handler.post(hubSync);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY; // restart us if the system kills the process
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        stopScan();
        for (Pending p : pending.values()) {
            ACTIVE.remove(p.adv.wearableId); // its alert will never go out now
        }
        try {
            unregisterReceiver(btState);
        } catch (IllegalArgumentException ignored) { // never registered
        }
        status = "stopped";
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void startScan() {
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
        if (ad == null || !ad.isEnabled()) {
            status = "Bluetooth is off";
            updateStatus(true);
            return;
        }
        try {
            scanner = ad.getBluetoothLeScanner();
            List<ScanFilter> filters = new ArrayList<>();
            filters.add(new ScanFilter.Builder()
                    .setManufacturerData(settings.company(), new byte[0]).build());
            ScanSettings ss = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
                    .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
                    .build();
            scanner.startScan(filters, ss, callback);
            status = LISTENING;
        } catch (SecurityException e) {
            status = "missing Bluetooth permission: open the app";
            scanner = null;
        }
        updateStatus(true);
    }

    private void stopScan() {
        if (scanner == null) return;
        try {
            scanner.stopScan(callback);
        } catch (Exception ignored) {
        }
        scanner = null;
    }

    private void handle(ScanResult r) {
        ScanRecord rec = r.getScanRecord();
        if (rec == null) return;
        byte[] d = rec.getManufacturerSpecificData(settings.company());
        SnAdvert a = SnAdvert.parse(d);
        if (a == null) return;
        if (!settings.watches(a.wearableId)) {
            // This site's wearable, not on the list: set up after the QR was scanned?
            if (SystemClock.elapsedRealtime() - lastSync > HubSync.UNKNOWN_MS) syncHub();
            return;
        }
        byte[] batt = rec.getServiceData(BATT_UUID);

        Heard h = new Heard();
        h.id = a.wearableId;
        h.seq = a.eventSeq;
        h.kind = a.eventKind;
        h.worn = a.worn;
        h.rssi = r.getRssi();
        h.battPct = SnAdvert.batteryPct(batt);
        h.battMv = SnAdvert.batteryMv(batt);
        h.battState = SnAdvert.batteryState(batt);
        h.atMs = SystemClock.elapsedRealtime();
        h.hex = SnAdvert.hex(d);
        Heard prev = HEARD.get(a.wearableId);
        if (h.battPct == SnAdvert.BATT_UNKNOWN && prev != null) { // battery AD not in every packet
            h.battPct = prev.battPct;
            h.battMv = prev.battMv;
            h.battState = prev.battState;
        }
        HEARD.put(a.wearableId, h);

        int last = settings.lastSeq(a.wearableId);
        if (last != a.eventSeq) {
            settings.setLastSeq(a.wearableId, a.eventSeq);
            /* First time we ever hear this wearable: just remember its counter.
             * We cannot tell how old that event is. */
            if (last >= 0) {
                onEvent(a, r.getRssi(), h.battPct);
            }
        }
        updateStatus(false);
    }

    /** A new event_seq. FALL/SOS wait out the wearer's cancel window (as the
     * root does) before going out; CANCEL stops a waiting one, or sends a
     * follow-up if it already went. Runs on the main thread (scan callbacks). */
    private void onEvent(final SnAdvert a, int rssi, int batt) {
        if (a.eventKind == SnAdvert.KIND_CANCEL) {
            onCancel(a, rssi);
        } else if (a.eventKind == SnAdvert.KIND_FALL || a.eventKind == SnAdvert.KIND_SOS) {
            startCountdown(a, rssi, batt);
        }
    }

    private void onCancel(SnAdvert a, int rssi) {
        int id = a.wearableId;
        ACTIVE.remove(id);
        Pending p = pending.remove(id);
        if (p != null) {
            handler.removeCallbacks(p.task);
            settings.setLastAlert(id, p.adv.eventKind, System.currentTimeMillis(), "cancelled in time, nothing sent");
            AlertSender.notifyCancelledInTime(this, id, p.adv.eventKind);
            Log.i(TAG, "wearable " + id + " cancelled its " + SnAdvert.kindName(p.adv.eventKind)
                    + " within the grace period: nothing sent");
            return;
        }
        Integer sent = sentKind.remove(id);
        if (sent != null) {
            settings.setLastAlert(id, sent, System.currentTimeMillis(), "sent, then cancelled");
            AlertSender.sendCancelled(this, a, rssi, sent);
        }
    }

    private void startCountdown(SnAdvert a, int rssi, int batt) {
        final int id = a.wearableId;
        final long grace = SnAdvert.graceMs(a.eventKind);
        Pending old = pending.remove(id);
        if (old != null) handler.removeCallbacks(old.task);
        final Pending p = new Pending();
        p.adv = a;
        p.rssi = rssi;
        p.batt = batt;
        p.fireAt = SystemClock.elapsedRealtime() + grace;
        p.task = new Runnable() {
            @Override
            public void run() {
                if (pending.get(id) != p) return;
                pending.remove(id);
                sentKind.put(id, p.adv.eventKind);
                Active act = ACTIVE.get(id);
                if (act != null) act.sentAtWall = System.currentTimeMillis();
                settings.setLastAlert(id, p.adv.eventKind, System.currentTimeMillis(), "sent");
                AlertSender.send(RelayService.this, p.adv, p.rssi, p.batt, false);
            }
        };
        pending.put(id, p);

        Active act = new Active();
        act.id = id;
        act.kind = a.eventKind;
        act.fireAt = p.fireAt;
        ACTIVE.put(id, act);
        settings.setLastAlert(id, a.eventKind, System.currentTimeMillis(), "waiting for the wearer");
        AlertSender.notifyPending(this, id, a.eventKind, System.currentTimeMillis() + grace);

        if (settings.shareLocation()) PhoneLocation.refresh(this);
        handler.postDelayed(p.task, grace);
        Log.i(TAG, "wearable " + id + ": " + SnAdvert.kindName(a.eventKind) + ", sending in "
                + grace / 1000 + " s unless cancelled");
    }

    private void updateStatus(boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastStatusUpdate < 15000) return;
        lastStatusUpdate = now;
        StringBuilder sb = new StringBuilder(LISTENING.equals(status) ? "" : status);
        for (Heard h : heard()) {
            if (sb.length() > 0) sb.append(" - ");
            sb.append(settings.label(h.id)).append(" heard ").append(ago(now - h.atMs));
        }
        if (sb.length() == 0) sb.append("No wearer heard yet");
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(STATUS_ID, statusNotification(sb.toString().trim()));
    }

    private Notification statusNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, STATUS_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(watchingText(this))
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
    }

    /** "Watching Alice and Bob", "Watching 3 wearers" or "Watching all SafeNet wearers". */
    static String watchingText(Context ctx) {
        List<SetupLink.Wearer> ws = new Settings(ctx).wearers();
        if (ws.isEmpty()) return "Watching all SafeNet wearers";
        if (ws.size() == 1) return "Watching " + ws.get(0).label();
        if (ws.size() == 2) return "Watching " + ws.get(0).label() + " and " + ws.get(1).label();
        return "Watching " + ws.size() + " wearers";
    }

    /** "just now", "40 s ago", "5 min ago", "2 h ago". */
    static String ago(long ms) {
        long s = ms / 1000;
        if (s < 5) return "just now";
        if (s < 120) return s + " s ago";
        if (s < 7200) return s / 60 + " min ago";
        return s / 3600 + " h ago";
    }

    static void createChannels(Context ctx) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(STATUS_CHANNEL, "Relay status",
                NotificationManager.IMPORTANCE_LOW));
        NotificationChannel alerts = new NotificationChannel(AlertSender.ALERT_CHANNEL,
                "Fall and SOS alerts", NotificationManager.IMPORTANCE_HIGH);
        alerts.enableVibration(true);
        alerts.setBypassDnd(true);
        nm.createNotificationChannel(alerts);
    }

    static void start(Context ctx) {
        new Settings(ctx).setRunning(true);
        ctx.startForegroundService(new Intent(ctx, RelayService.class));
    }

    /** (Re)starts the service, e.g. after the company ID changed: the scan filter holds it. */
    static void restart(Context ctx) {
        ctx.stopService(new Intent(ctx, RelayService.class));
        start(ctx);
    }

    static void stop(Context ctx) {
        new Settings(ctx).setRunning(false);
        ctx.stopService(new Intent(ctx, RelayService.class));
    }
}
