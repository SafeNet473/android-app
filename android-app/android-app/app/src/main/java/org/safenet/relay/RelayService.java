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
        int id, seq, kind, rssi, battPct = SnAdvert.BATT_UNKNOWN, battMv;
        Boolean worn;
        long atMs;
        String hex;
        String pending; // "FALL in 9 s" while waiting out the wearer's cancel window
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
    private static volatile String status = "stopped";

    static List<Heard> heard() {
        synchronized (HEARD) {
            return new ArrayList<>(HEARD.values());
        }
    }

    static String status() { return status; }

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
                startForeground(STATUS_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(STATUS_ID, n);
            }
        } catch (RuntimeException e) {
            /* Android 14+ refuses a connectedDevice service without the Bluetooth
             * permission, and Android 12+ refuses some background starts. */
            Log.e(TAG, "cannot run in the foreground: " + e);
            status = "stopped: open the app and press Save & start";
            stopSelf();
            return;
        }
        registerReceiver(btState, new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
        handler.post(restart);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY; // restart us if the system kills the process
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        stopScan();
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
            status = "listening";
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
        if (a == null || !settings.watches(a.wearableId)) return;
        byte[] batt = rec.getServiceData(BATT_UUID);

        Heard h = new Heard();
        h.id = a.wearableId;
        h.seq = a.eventSeq;
        h.kind = a.eventKind;
        h.worn = a.worn;
        h.rssi = r.getRssi();
        h.battPct = SnAdvert.batteryPct(batt);
        h.battMv = SnAdvert.batteryMv(batt);
        h.atMs = SystemClock.elapsedRealtime();
        h.hex = SnAdvert.hex(d);
        Heard prev = HEARD.get(a.wearableId);
        if (h.battPct == SnAdvert.BATT_UNKNOWN && prev != null) { // battery AD not in every packet
            h.battPct = prev.battPct;
            h.battMv = prev.battMv;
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
        Pending p = pending.get(a.wearableId);
        if (p != null) {
            h.pending = SnAdvert.kindName(p.adv.eventKind) + " in "
                    + Math.max(0, (p.fireAt - SystemClock.elapsedRealtime() + 999) / 1000) + " s";
        }
        updateStatus(false);
    }

    /** A new event_seq. FALL/SOS wait out the wearer's cancel window (as the
     * root does) before going out; CANCEL stops a waiting one, or sends a
     * follow-up if it already went. Runs on the main thread (scan callbacks). */
    private void onEvent(final SnAdvert a, int rssi, int batt) {
        final int id = a.wearableId;
        if (a.eventKind == SnAdvert.KIND_CANCEL) {
            Pending p = pending.remove(id);
            if (p != null) {
                handler.removeCallbacks(p.task);
                Log.i(TAG, "wearable " + id + " cancelled its " + SnAdvert.kindName(p.adv.eventKind)
                        + " within the grace period: nothing sent");
                return;
            }
            Integer sent = sentKind.remove(id);
            if (sent != null) {
                AlertSender.sendCancelled(this, a, rssi, sent);
            }
            return;
        }
        if (a.eventKind != SnAdvert.KIND_FALL && a.eventKind != SnAdvert.KIND_SOS) {
            return;
        }
        Pending old = pending.remove(id);
        if (old != null) handler.removeCallbacks(old.task);
        final Pending p = new Pending();
        p.adv = a;
        p.rssi = rssi;
        p.batt = batt;
        p.fireAt = SystemClock.elapsedRealtime() + SnAdvert.graceMs(a.eventKind);
        p.task = new Runnable() {
            @Override
            public void run() {
                if (pending.get(id) != p) return;
                pending.remove(id);
                sentKind.put(id, p.adv.eventKind);
                AlertSender.send(RelayService.this, p.adv, p.rssi, p.batt, false);
            }
        };
        pending.put(id, p);
        handler.postDelayed(p.task, SnAdvert.graceMs(a.eventKind));
        Log.i(TAG, "wearable " + id + ": " + SnAdvert.kindName(a.eventKind) + ", sending in "
                + SnAdvert.graceMs(a.eventKind) / 1000 + " s unless cancelled");
    }

    private void updateStatus(boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastStatusUpdate < 15000) return;
        lastStatusUpdate = now;
        StringBuilder sb = new StringBuilder(status);
        List<Heard> hs = heard();
        if (!hs.isEmpty()) {
            sb.append(" - ");
            for (Heard h : hs) {
                sb.append("W").append(h.id).append(" ").append((now - h.atMs) / 1000).append("s ago  ");
            }
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(STATUS_ID, statusNotification(sb.toString().trim()));
    }

    private Notification statusNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, STATUS_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("SafeNet relay is watching for alerts")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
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

    static void stop(Context ctx) {
        new Settings(ctx).setRunning(false);
        ctx.stopService(new Intent(ctx, RelayService.class));
    }
}
