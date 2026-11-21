package org.safenet.relay;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** One screen: settings, start/stop, test alert, and what the phone hears. */
public class MainActivity extends Activity {
    private static final int REQ_PERMS = 1;

    private Settings settings;
    private EditText sms, webhook, watch, company;
    private CheckBox shareLoc;
    private TextView status, heardView;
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
        RelayService.createChannels(this);

        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("SafeNet phone relay");
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);
        TextView about = new TextView(this);
        about.setText("Listens for SafeNet wearables nearby and forwards their fall/SOS alerts "
                + "by SMS and/or to a web address, for when the wearer is away from the anchors.");
        col.addView(about);

        sms = field(col, "SMS to (numbers, comma separated)", settings.smsNumbers(), InputType.TYPE_CLASS_PHONE);
        webhook = field(col, "Webhook URL (optional, receives JSON)", settings.webhookUrl(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        watch = field(col, "Wearable IDs to watch (empty = all)", settings.watchIds(), InputType.TYPE_CLASS_TEXT);
        company = field(col, "Company ID (hex, from the totem; FFFF = not provisioned)",
                String.format("%04X", settings.company()), InputType.TYPE_CLASS_TEXT);
        shareLoc = new CheckBox(this);
        shareLoc.setText("Include this phone's location in alerts");
        shareLoc.setChecked(settings.shareLocation());
        col.addView(shareLoc);

        LinearLayout row = new LinearLayout(this);
        row.addView(button("Save & start", new View.OnClickListener() {
            @Override
            public void onClick(View v) { saveAndStart(); }
        }));
        row.addView(button("Stop", new View.OnClickListener() {
            @Override
            public void onClick(View v) { RelayService.stop(MainActivity.this); }
        }));
        row.addView(button("Test alert", new View.OnClickListener() {
            @Override
            public void onClick(View v) { testAlert(); }
        }));
        col.addView(row);
        col.addView(button("Let it run in the background (battery settings)", new View.OnClickListener() {
            @Override
            public void onClick(View v) { askBatteryExemption(); }
        }));

        status = new TextView(this);
        status.setPadding(0, pad, 0, 0);
        status.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(status);
        heardView = new TextView(this);
        heardView.setTypeface(Typeface.MONOSPACE);
        col.addView(heardView);

        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refresh);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    private EditText field(LinearLayout col, String label, String value, int type) {
        TextView l = new TextView(this);
        l.setText(label);
        l.setPadding(0, 24, 0, 0);
        col.addView(l);
        EditText e = new EditText(this);
        e.setInputType(type);
        e.setText(value);
        col.addView(e);
        return e;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(l);
        return b;
    }

    private void saveAndStart() {
        int c;
        try {
            c = Integer.parseInt(company.getText().toString().trim().replaceFirst("(?i)^0x", ""), 16);
        } catch (NumberFormatException e) {
            c = -1;
        }
        if (c < 1 || c > 0xFFFF) {
            toast("Company ID: 4 hex digits, e.g. 1A2B");
            return;
        }
        settings.save(sms.getText().toString(), webhook.getText().toString(),
                watch.getText().toString(), c, shareLoc.isChecked());

        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            need.add(Manifest.permission.BLUETOOTH_SCAN);
        } else {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION); // BLE scanning needs it before Android 12
        }
        if (shareLoc.isChecked() && !need.contains(Manifest.permission.ACCESS_FINE_LOCATION)) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= 33) need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!settings.smsNumbers().isEmpty()) need.add(Manifest.permission.SEND_SMS);

        List<String> missing = new ArrayList<>();
        for (String p : need) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        }
        if (missing.isEmpty()) {
            startRelay();
        } else {
            requestPermissions(missing.toArray(new String[0]), REQ_PERMS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        String scanPerm = Build.VERSION.SDK_INT >= 31 ? Manifest.permission.BLUETOOTH_SCAN
                : Manifest.permission.ACCESS_FINE_LOCATION;
        if (checkSelfPermission(scanPerm) == PackageManager.PERMISSION_GRANTED) {
            startRelay();
            for (int i = 0; i < perms.length; i++) {
                if (results[i] != PackageManager.PERMISSION_GRANTED) {
                    toast("Without " + shortName(perms[i]) + " that feature is off");
                }
            }
        } else {
            toast("The relay needs the Bluetooth scan permission to work");
        }
    }

    private void startRelay() {
        RelayService.stop(this); /* restart: the scan filter holds the company ID */
        RelayService.start(this);
        if (Build.VERSION.SDK_INT >= 29 && Build.VERSION.SDK_INT <= 30) {
            toast("On Android 10/11 set Location to \"Allow all the time\" so scanning works with the screen off");
        }
    }

    private void testAlert() {
        int id = 64;
        List<RelayService.Heard> hs = RelayService.heard();
        if (!hs.isEmpty()) id = hs.get(0).id;
        AlertSender.send(this, SnAdvert.forTest(id), 0, SnAdvert.BATT_UNKNOWN, true);
        toast("Test alert sent for wearable " + id);
    }

    private void askBatteryExemption() {
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
            toast("Already allowed to run in the background");
            return;
        }
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private void render() {
        status.setText("Relay: " + RelayService.status());
        StringBuilder sb = new StringBuilder();
        long now = SystemClock.elapsedRealtime();
        List<RelayService.Heard> hs = RelayService.heard();
        if (hs.isEmpty()) {
            sb.append("No SafeNet wearable heard yet.");
        } else {
            sb.append("ID   age   rssi  seq   last   worn  batt\n");
            for (RelayService.Heard h : hs) {
                String worn = h.worn == null ? "-" : (h.worn ? "yes" : "NO");
                String batt = h.battPct == SnAdvert.BATT_UNKNOWN ? "-"
                        : h.battPct + "%" + (h.battMv > 0 ? " " + h.battMv + "mV" : "");
                sb.append(String.format("%-4d %4ds %5d %5d  %-6s %-5s %s\n", h.id,
                        (now - h.atMs) / 1000, h.rssi, h.seq, SnAdvert.kindName(h.kind), worn, batt));
                if (h.pending != null) sb.append("     alert pending: ").append(h.pending).append('\n');
                sb.append("     raw ").append(h.hex).append('\n');
            }
        }
        heardView.setText(sb.toString());
    }

    private static String shortName(String perm) {
        return perm.substring(perm.lastIndexOf('.') + 1);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
}
