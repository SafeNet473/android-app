package org.safenet.relay;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.telephony.SmsManager;
import android.util.Log;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** Sends one alert: a notification on this phone, SMS, and a webhook POST. */
final class AlertSender {
    private static final String TAG = "SafeNetRelay";
    static final String ALERT_CHANNEL = "alerts";

    private AlertSender() {
    }

    static void send(final Context ctx, final SnAdvert a, final int rssi, final int battPct,
                     final boolean test) {
        final Settings s = new Settings(ctx);
        final Location loc = s.shareLocation() ? lastLocation(ctx) : null;
        final String when = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        final String what = (test ? "TEST " : "") + SnAdvert.kindName(a.eventKind);
        final String who = s.longLabel(a.wearableId);

        StringBuilder msg = new StringBuilder();
        msg.append("SafeNet ALERT: ").append(what).append(" - ").append(who).append(" at ").append(when);
        if (!s.site().isEmpty()) msg.append(", ").append(s.site());
        msg.append(". Heard by phone, signal ").append(rssi).append(" dBm");
        if (battPct != SnAdvert.BATT_UNKNOWN) msg.append(", battery ").append(battPct).append("%");
        msg.append(".");
        if (loc != null) {
            msg.append(String.format(Locale.US, " Phone location: https://maps.google.com/?q=%.6f,%.6f (+-%d m)",
                    loc.getLatitude(), loc.getLongitude(), Math.round(loc.getAccuracy())));
        }
        final String text = msg.toString();

        notifyHere(ctx, a.wearableId, "SafeNet: " + what + " - " + s.label(a.wearableId), text, 0);
        sendSms(ctx, s.smsNumbers(), text);
        post(s.webhookUrl(), json(test ? "test" : "alert", a.wearableId, a.eventKind, a.eventSeq,
                s.company(), rssi, battPct, loc));
        Log.i(TAG, text);
    }

    /** A FALL/SOS just started: ring this phone with a countdown to when it goes out. */
    static void notifyPending(Context ctx, int wearableId, int kind, long fireAtWallMs) {
        Settings s = new Settings(ctx);
        String name = s.label(wearableId);
        String text = SnAdvert.kindName(kind) + " from " + s.longLabel(wearableId)
                + ". The alert goes out unless " + name + " presses the green button.";
        notifyHere(ctx, wearableId, "SafeNet: " + SnAdvert.kindName(kind) + " - " + name, text, fireAtWallMs);
    }

    /** The wearer pressed green inside the cancel window: nothing was sent. */
    static void notifyCancelledInTime(Context ctx, int wearableId, int kind) {
        Settings s = new Settings(ctx);
        String text = s.label(wearableId) + " pressed green: the " + SnAdvert.kindName(kind)
                + " was cancelled and no alert was sent.";
        notifyHere(ctx, wearableId, "SafeNet: cancelled - " + s.label(wearableId), text, 0);
    }

    /** The wearer pressed green after we had already sent the alert. */
    static void sendCancelled(Context ctx, SnAdvert a, int rssi, int cancelledKind) {
        Settings s = new Settings(ctx);
        String when = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        String text = "SafeNet: " + s.longLabel(a.wearableId) + " CANCELLED the "
                + SnAdvert.kindName(cancelledKind) + " alert at " + when + " (pressed the green button).";
        notifyHere(ctx, a.wearableId, "SafeNet: alert cancelled - " + s.label(a.wearableId), text, 0);
        sendSms(ctx, s.smsNumbers(), text);
        post(s.webhookUrl(), json("cancel", a.wearableId, cancelledKind, a.eventSeq, s.company(),
                rssi, SnAdvert.BATT_UNKNOWN, null));
        Log.i(TAG, text);
    }

    private static void post(final String url, final String json) {
        if (!url.isEmpty()) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    postWithRetry(url, json);
                }
            }, "webhook").start();
        }
    }

    /** countdownToWallMs > 0 shows a running countdown to that time. */
    private static void notifyHere(Context ctx, int wearableId, String title, String text,
                                   long countdownToWallMs) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        Intent open = new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(ctx, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(ctx, ALERT_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_ALARM)
                .setContentIntent(pi)
                .setAutoCancel(true);
        if (countdownToWallMs > 0) {
            b.setWhen(countdownToWallMs).setShowWhen(true).setUsesChronometer(true)
                    .setChronometerCountDown(true).setTimeoutAfter(countdownToWallMs - System.currentTimeMillis() + 2000);
        }
        if (nm != null) nm.notify(1000 + wearableId, b.build());
    }

    private static void sendSms(Context ctx, String numbers, String text) {
        if (numbers.isEmpty()) return;
        if (ctx.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "SMS permission not granted");
            return;
        }
        SmsManager sms = ctx.getSystemService(SmsManager.class);
        if (sms == null) sms = SmsManager.getDefault();
        ArrayList<String> parts = sms.divideMessage(text);
        for (String n : numbers.split("[,;\\s]+")) {
            if (n.isEmpty()) continue;
            try {
                sms.sendMultipartTextMessage(n, null, parts, null, null);
            } catch (Exception e) {
                Log.e(TAG, "SMS to " + n + " failed", e);
            }
        }
    }

    private static Location lastLocation(Context ctx) {
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        LocationManager lm = ctx.getSystemService(LocationManager.class);
        if (lm == null) return null;
        Location best = null;
        try {
            for (String prov : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(prov);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
        } catch (SecurityException e) {
            return null; // no background location access right now
        }
        return best;
    }

    static String json(String type, int wearable, int kind, int seq, int company, int rssi,
                       int battPct, Location loc) {
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        StringBuilder j = new StringBuilder("{");
        j.append("\"type\":\"").append(type).append('"');
        j.append(",\"source\":\"phone\"");
        j.append(",\"wearable\":").append(wearable);
        j.append(",\"kind\":\"").append(SnAdvert.kindName(kind)).append('"');
        j.append(",\"event_seq\":").append(seq);
        j.append(",\"company\":\"").append(String.format("0x%04X", company)).append('"');
        j.append(",\"rssi\":").append(rssi);
        if (battPct != SnAdvert.BATT_UNKNOWN) j.append(",\"battery_pct\":").append(battPct);
        j.append(",\"time\":\"").append(iso.format(new Date())).append('"');
        if (loc != null) {
            j.append(String.format(Locale.US, ",\"lat\":%.6f,\"lon\":%.6f,\"accuracy_m\":%d",
                    loc.getLatitude(), loc.getLongitude(), Math.round(loc.getAccuracy())));
        }
        return j.append('}').toString();
    }

    private static void postWithRetry(String url, String json) {
        for (int attempt = 1; attempt <= 5; attempt++) {
            String err = postOnce(url, json);
            if (err == null) return;
            Log.w(TAG, "webhook attempt " + attempt + " failed: " + err);
            try {
                Thread.sleep(5000L * attempt);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** One POST. Returns null on HTTP 2xx, else what went wrong, in words. Blocks. */
    static String postOnce(String url, String json) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            OutputStream os = c.getOutputStream();
            os.write(json.getBytes(StandardCharsets.UTF_8));
            os.close();
            int code = c.getResponseCode();
            c.disconnect();
            return code >= 200 && code < 300 ? null : "the server answered HTTP " + code;
        } catch (Exception e) {
            return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
        }
    }

    /**
     * The setup wizard's test: one POST of type "test" for the first watched
     * wearable (or 64), no SMS. Blocks; run it off the main thread.
     * Returns null on success, else the reason.
     */
    static String postTest(Context ctx) {
        Settings s = new Settings(ctx);
        if (s.webhookUrl().isEmpty()) return "no web address is set";
        int id = s.wearers().isEmpty() ? SnAdvert.WEAR_MIN : s.wearers().get(0).id;
        return postOnce(s.webhookUrl(), json("test", id, SnAdvert.KIND_SOS, 0, s.company(), 0,
                SnAdvert.BATT_UNKNOWN, null));
    }
}
