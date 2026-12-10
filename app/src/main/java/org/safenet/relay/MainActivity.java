package org.safenet.relay;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Home screen: is the relay watching, any alert counting down (with the same
 * cancel window as the wearable), and one card per wearer. Sends the user
 * to the setup wizard until that has been done once.
 */
public class MainActivity extends Activity {
    private static final int MENU_SETTINGS = 1, MENU_SETUP = 2;

    private Ui ui;
    private Settings settings;
    private LinearLayout statusBox, alertBox, wearerBox;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            render();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        settings = new Settings(this);
        ui = new Ui(this);
        RelayService.createChannels(this);
        if (!settings.setupDone()) {
            startActivity(new Intent(this, SetupActivity.class));
            finish();
            return;
        }
        LinearLayout page = ui.scrollPage();
        statusBox = ui.column();
        alertBox = ui.column();
        wearerBox = ui.column();
        page.addView(statusBox);
        page.addView(alertBox);
        page.addView(wearerBox);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (statusBox == null) return;
        setTitle(settings.site().isEmpty() ? "SafeNet" : "SafeNet - " + settings.site());
        handler.post(refresh);
        // The wearer list from the hub, now (the service also asks every minute).
        final Settings st = new Settings(this);
        HubSync.start(st, changed -> {
            if (changed && st.running()) runOnUiThread(() -> RelayService.restart(this));
        });
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, MENU_SETTINGS, 0, "Settings");
        menu.add(0, MENU_SETUP, 1, "Set up again");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == MENU_SETTINGS) {
            startActivity(new Intent(this, SettingsActivity.class));
            return true;
        }
        if (item.getItemId() == MENU_SETUP) {
            startActivity(new Intent(this, SetupActivity.class));
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /* Rebuilt every second; the screen has no input fields, so nothing is lost. */
    private void render() {
        renderStatus();
        renderAlerts();
        renderWearers();
    }

    /* ---- service status ---- */

    private void renderStatus() {
        statusBox.removeAllViews();
        String st = RelayService.status();
        boolean ok = RelayService.LISTENING.equals(st);
        LinearLayout card = ui.card(ok ? Ui.GREEN_BG : Ui.AMBER_BG);
        card.addView(ui.text(ok ? RelayService.watchingText(this) : "Not watching", 22,
                ok ? Ui.GREEN : Ui.TEXT, true));
        if (!ok) {
            card.addView(ui.body(st.equals("stopped") ? "The relay is stopped." : capitalise(st) + "."));
            card.addView(ui.bigButton("Start watching", () -> RelayService.restart(this)));
        } else {
            card.addView(ui.label("Alerts go to " + hostOrNone() + (settings.smsNumbers().isEmpty()
                    ? "" : " and by text message")));
        }
        statusBox.addView(card);
    }

    private String hostOrNone() {
        String h = SetupLink.hostOf(settings.webhookUrl());
        return h == null ? "no dashboard (set one in Settings)" : h;
    }

    /* ---- active alert ---- */

    private void renderAlerts() {
        alertBox.removeAllViews();
        long now = SystemClock.elapsedRealtime();
        for (RelayService.Active a : RelayService.active()) {
            alertBox.addView(a.sentAtWall == 0 ? countdownCard(a, now) : sentCard(a));
        }
    }

    private LinearLayout countdownCard(RelayService.Active a, long now) {
        String name = settings.label(a.id);
        long left = Math.max(0, (a.fireAt - now + 999) / 1000);
        LinearLayout c = ui.card(Ui.RED_BG);
        c.addView(ui.text(SnAdvert.kindName(a.kind) + " - " + name, 24, Ui.RED, true));
        c.addView(ui.text(left + " s", 48, Ui.RED, true));
        c.addView(ui.body("The alert goes out in " + left + " seconds unless " + name
                + " presses the green button on the wearable."));
        return c;
    }

    private LinearLayout sentCard(final RelayService.Active a) {
        String name = settings.label(a.id);
        LinearLayout c = ui.card(Ui.RED_BG);
        c.addView(ui.text(SnAdvert.kindName(a.kind) + " - " + name, 24, Ui.RED, true));
        c.addView(ui.body("Alert sent at " + clock(a.sentAtWall) + ". Help has been told."));
        c.addView(ui.plainButton("OK", () -> {
            RelayService.dismiss(a.id);
            render();
        }));
        return c;
    }

    /* ---- wearer cards ---- */

    private void renderWearers() {
        wearerBox.removeAllViews();
        Map<Integer, RelayService.Heard> heard = new LinkedHashMap<>();
        for (RelayService.Heard h : RelayService.heard()) heard.put(h.id, h);

        List<Integer> ids = new ArrayList<>();
        for (SetupLink.Wearer w : settings.wearers()) ids.add(w.id);
        if (ids.isEmpty()) ids.addAll(heard.keySet()); // watching everyone: show who was heard
        if (ids.isEmpty()) {
            wearerBox.addView(ui.body("\nNo SafeNet wearable heard yet. Bring one close to this phone."));
            return;
        }
        for (int id : ids) wearerBox.addView(wearerCard(id, heard.get(id)));
    }

    private LinearLayout wearerCard(int id, RelayService.Heard h) {
        LinearLayout c = ui.card(Ui.CARD_BG);
        c.addView(ui.text(settings.label(id), 22, Ui.TEXT, true));
        c.addView(ui.label("Wearable ID " + id));
        long now = SystemClock.elapsedRealtime();
        c.addView(ui.row("Last heard", h == null ? "not heard yet" : RelayService.ago(now - h.atMs)));
        if (h != null) {
            c.addView(ui.row("Signal", signalWords(h.rssi) + " (" + h.rssi + " dBm)"));
            c.addView(ui.row("Battery", batteryWords(h.battPct, h.battMv)));
            if (h.worn != null) c.addView(ui.row("Worn", h.worn ? "yes" : "NO, not on the wrist"));
        }
        Settings.LastAlert la = settings.lastAlert(id);
        c.addView(ui.row("Last alert", la == null ? "none"
                : SnAdvert.kindName(la.kind) + ", " + dayClock(la.atWallMs) + ", " + la.outcome));
        return c;
    }

    /* ---- formatting ---- */

    static String signalWords(int rssi) {
        if (rssi >= -70) return "strong";
        if (rssi >= -85) return "good";
        return "weak";
    }

    /** "87% (4.00 V)", or whichever half is known. */
    static String batteryWords(int pct, int mv) {
        String v = mv > 0 ? String.format(Locale.US, "%.2f V", mv / 1000.0) : null;
        if (pct == SnAdvert.BATT_UNKNOWN) return v == null ? "unknown" : v;
        return v == null ? pct + "%" : pct + "% (" + v + ")";
    }

    private static String clock(long wallMs) {
        return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(wallMs));
    }

    /** "14:02" today, else "3 Dec 14:02". */
    private static String dayClock(long wallMs) {
        boolean today = new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date(wallMs))
                .equals(new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date()));
        return new SimpleDateFormat(today ? "HH:mm" : "d MMM HH:mm", Locale.getDefault()).format(new Date(wallMs));
    }

    private static String capitalise(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
