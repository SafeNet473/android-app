package org.safenet.relay;

import android.content.Context;
import android.content.SharedPreferences;

/** The app's settings and per-wearable state, in SharedPreferences. */
final class Settings {
    private static final String PREFS = "safenet_relay";
    private final SharedPreferences p;

    Settings(Context ctx) {
        p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    String smsNumbers() { return p.getString("sms", ""); }
    String webhookUrl() { return p.getString("webhook", ""); }
    /** Comma-separated wearable IDs to watch; empty = every SafeNet wearable heard. */
    String watchIds() { return p.getString("watch", ""); }
    /** The customer's company ID (manufacturer ID in the advert); 0xFFFF = unprovisioned SafeNet. */
    int company() { return p.getInt("company", SnAdvert.DEFAULT_COMPANY); }
    boolean running() { return p.getBoolean("running", false); }
    boolean shareLocation() { return p.getBoolean("share_location", true); }

    void save(String sms, String webhook, String watch, int company, boolean shareLocation) {
        p.edit().putString("sms", sms.trim()).putString("webhook", webhook.trim())
                .putString("watch", watch.trim()).putInt("company", company)
                .putBoolean("share_location", shareLocation).apply();
    }

    void setRunning(boolean on) { p.edit().putBoolean("running", on).apply(); }

    boolean watches(int wearableId) {
        String w = watchIds();
        if (w.isEmpty()) return true;
        for (String s : w.split("[,\\s]+")) {
            try {
                if (Integer.parseInt(s) == wearableId) return true;
            } catch (NumberFormatException ignored) {
            }
        }
        return false;
    }

    /** Last event_seq seen from a wearable, or -1 if never seen. */
    int lastSeq(int wearableId) { return p.getInt("seq_" + wearableId, -1); }

    void setLastSeq(int wearableId, int seq) { p.edit().putInt("seq_" + wearableId, seq).apply(); }
}
