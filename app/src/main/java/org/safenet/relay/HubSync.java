package org.safenet.relay;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Keeps the list of wearables to watch in step with the hub. The setup QR
 * is a snapshot: a wearable set up (or set up again under a new number)
 * after the phone scanned it would be ignored. The hub serves its current
 * list at the alert address + "/wearers" (through the same tunnel route):
 *
 *   {"company": "FFFE", "site": "Maple House",
 *    "wearers": [{"id": 91, "name": "Alice"}, ...]}
 *
 * The service asks when it starts, every EVERY_MS, and when it hears a
 * wearable of this site that is not on its list (at most every UNKNOWN_MS);
 * the home screen asks each time it opens.
 */
final class HubSync {
    private static final String TAG = "SafeNetRelay";
    /* Often enough that a wearable set up or removed on the dashboard shows
     * on the phone within a minute (demos); a GET of under 1 kB each time. */
    static final long EVERY_MS = 60 * 1000L;
    static final long UNKNOWN_MS = 15 * 1000L;

    interface Done {
        /** On the fetch thread. companyChanged: the scan filter must be set again. */
        void applied(boolean companyChanged);
    }

    private static volatile boolean running;

    private HubSync() {}

    /** Fetches and applies the hub's list in the background; false if one is already running or there is no hub address. */
    static boolean start(final Settings settings, final Done done) {
        final String url = SetupLink.wearersUrl(settings.webhookUrl());
        if (url == null || running) return false;
        running = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean changed = fetch(settings, url);
                    if (done != null) done.applied(changed);
                } catch (Exception e) {
                    Log.w(TAG, "wearer list from the hub: " + e);
                } finally {
                    running = false;
                }
            }
        }, "hub-sync").start();
        return true;
    }

    private static boolean fetch(Settings settings, String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(10000);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IllegalStateException("HTTP " + code);
            JSONObject j = new JSONObject(read(c.getInputStream()));
            int company = SetupLink.parseCompany(j.optString("company", ""));
            List<SetupLink.Wearer> ws = new ArrayList<>();
            JSONArray a = j.optJSONArray("wearers");
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONObject w = a.getJSONObject(i);
                int id = w.getInt("id");
                if (id < SnAdvert.WEAR_MIN || id > SnAdvert.WEAR_MAX) continue;
                String name = w.optString("name", "");
                if (name.equals("Wearable " + id)) name = ""; // the hub's placeholder
                ws.add(new SetupLink.Wearer(id, name));
            }
            boolean changed = settings.applyHub(company, j.optString("site", ""), ws,
                    System.currentTimeMillis());
            Log.i(TAG, "wearer list from the hub: " + ws.size() + " wearables");
            return changed;
        } finally {
            c.disconnect();
        }
    }

    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > 65536) throw new IllegalStateException("reply too long");
        }
        in.close();
        return out.toString("UTF-8");
    }
}
