package org.safenet.relay;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** The app's settings and per-wearable state, in SharedPreferences. */
final class Settings {
    private static final String PREFS = "safenet_relay";
    private final SharedPreferences p;

    Settings(Context ctx) {
        p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /* ---- configuration ---- */

    String smsNumbers() { return p.getString("sms", ""); }
    String webhookUrl() { return p.getString("webhook", ""); }
    /** ntfy push, used when the dashboard can't be reached: a full URL or a bare ntfy.sh topic. */
    String ntfy() { return p.getString("ntfy", ""); }
    String ntfyUrl() { return SetupLink.ntfyUrlOf(ntfy()); }
    /** The site's name from the setup QR, e.g. "Sunrise House". "" if none. */
    String site() { return p.getString("site", ""); }
    /** The customer's company ID (manufacturer ID in the advert); 0xFFFF = unprovisioned SafeNet. */
    int company() { return p.getInt("company", SnAdvert.DEFAULT_COMPANY); }
    boolean running() { return p.getBoolean("running", false); }
    boolean shareLocation() { return p.getBoolean("share_location", true); }
    /** The first-run wizard has been completed. */
    boolean setupDone() { return p.getBoolean("setup_done", false); }

    /** Wearables to watch, with names. Empty = every SafeNet wearable heard. */
    List<SetupLink.Wearer> wearers() {
        String w = p.getString("wearers", null);
        if (w == null) w = p.getString("watch", "").replaceAll("\\s+", ","); // before 0.2: bare IDs
        try {
            return SetupLink.parseWearers(w);
        } catch (IllegalArgumentException e) {
            return new ArrayList<>();
        }
    }

    /** Applies a scanned setup link. SMS numbers, the location choice and (when the link has
     * none) the ntfy push stay as they are. */
    void applySetup(SetupLink l) {
        SharedPreferences.Editor e = p.edit();
        if (!l.ntfyUrl.isEmpty()) e.putString("ntfy", l.ntfyUrl);
        e.putString("webhook", l.webhookUrl).putInt("company", l.company)
                .putString("site", l.site).putString("wearers", SetupLink.encodeWearers(l.wearers))
                .remove("watch").apply();
    }

    void save(String sms, String webhook, String ntfy, int company, String site,
              List<SetupLink.Wearer> wearers, boolean shareLocation) {
        p.edit().putString("sms", sms.trim()).putString("webhook", webhook.trim())
                .putString("ntfy", ntfy.trim())
                .putInt("company", company).putString("site", site.trim())
                .putString("wearers", SetupLink.encodeWearers(wearers)).remove("watch")
                .putBoolean("share_location", shareLocation).apply();
    }

    /**
     * The hub's current list (HubSync). An empty list from the hub is ignored:
     * the phone then keeps the list it has. Returns true when the company ID
     * changed, so the scan filter has to be set again.
     */
    boolean applyHub(int company, String site, List<SetupLink.Wearer> ws, long atWallMs) {
        boolean newCompany = company > 0 && company != company();
        SharedPreferences.Editor e = p.edit().putLong("hub_synced", atWallMs);
        if (newCompany) e.putInt("company", company);
        if (site != null && !site.trim().isEmpty()) e.putString("site", site.trim());
        if (!ws.isEmpty()) e.putString("wearers", SetupLink.encodeWearers(ws)).remove("watch");
        e.apply();
        return newCompany;
    }

    /** When the wearer list last came from the hub (wall ms), 0 = never. */
    long hubSynced() { return p.getLong("hub_synced", 0); }

    void setSmsNumbers(String sms) { p.edit().putString("sms", sms.trim()).apply(); }
    void setRunning(boolean on) { p.edit().putBoolean("running", on).apply(); }
    void setSetupDone(boolean on) { p.edit().putBoolean("setup_done", on).apply(); }

    boolean watches(int wearableId) {
        List<SetupLink.Wearer> ws = wearers();
        if (ws.isEmpty()) return true;
        for (SetupLink.Wearer w : ws) {
            if (w.id == wearableId) return true;
        }
        return false;
    }

    /** "Alice", or "Wearable 64" if the setup gave no name. */
    String label(int wearableId) {
        for (SetupLink.Wearer w : wearers()) {
            if (w.id == wearableId) return w.label();
        }
        return "Wearable " + wearableId;
    }

    /** "Alice (wearable 64)", or "wearable 64" without a name: for SMS and notifications. */
    String longLabel(int wearableId) {
        String l = label(wearableId);
        return l.equals("Wearable " + wearableId) ? "wearable " + wearableId
                : l + " (wearable " + wearableId + ")";
    }

    /* ---- per-wearable state ---- */

    /** Last event_seq seen from a wearable, or -1 if never seen. */
    int lastSeq(int wearableId) { return p.getInt("seq_" + wearableId, -1); }

    void setLastSeq(int wearableId, int seq) { p.edit().putInt("seq_" + wearableId, seq).apply(); }

    /** The latest FALL/SOS of a wearable, for the home screen. */
    static final class LastAlert {
        final int kind;
        final long atWallMs;
        final String outcome; // "waiting", "sent", "cancelled by the wearer", ...

        LastAlert(int kind, long atWallMs, String outcome) {
            this.kind = kind;
            this.atWallMs = atWallMs;
            this.outcome = outcome;
        }
    }

    /** null if this phone never saw an alert from the wearable. */
    LastAlert lastAlert(int wearableId) {
        String s = p.getString("alert_" + wearableId, null);
        if (s == null) return null;
        String[] f = s.split("\\|", 3);
        try {
            return new LastAlert(Integer.parseInt(f[0]), Long.parseLong(f[1]), f.length > 2 ? f[2] : "");
        } catch (RuntimeException e) {
            return null;
        }
    }

    void setLastAlert(int wearableId, int kind, long atWallMs, String outcome) {
        p.edit().putString("alert_" + wearableId, kind + "|" + atWallMs + "|" + outcome).apply();
    }
}
