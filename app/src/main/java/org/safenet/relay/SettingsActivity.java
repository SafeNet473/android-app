package org.safenet.relay;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.text.InputType;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.util.List;

/** The raw settings, for fixing things by hand, plus re-run setup and stop. */
public class SettingsActivity extends Activity {
    private Ui ui;
    private Settings settings;
    private EditText sms, webhook, ntfy, company, site, wearers;
    private CheckBox shareLoc;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ui = new Ui(this);
        settings = new Settings(this);
        setTitle("Settings");
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        build();
    }

    @Override
    public boolean onNavigateUp() {
        finish();
        return true;
    }

    private void build() {
        LinearLayout col = ui.scrollPage();
        addFields(col);
        addActions(col);
    }

    private void addFields(LinearLayout col) {
        col.addView(ui.heading("Alerts"));
        webhook = ui.field(col, "Dashboard address (webhook, receives JSON)", settings.webhookUrl(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        ntfy = ui.field(col, "Push when the dashboard can't be reached (ntfy topic or URL)",
                settings.ntfy(), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        sms = ui.field(col, "Text messages to (numbers, comma separated)", settings.smsNumbers(),
                InputType.TYPE_CLASS_PHONE);
        shareLoc = new CheckBox(this);
        shareLoc.setText("Include this phone's location in alerts");
        shareLoc.setTextSize(16);
        shareLoc.setChecked(settings.shareLocation());
        col.addView(shareLoc);

        col.addView(ui.heading("Wearers"));
        site = ui.field(col, "Site name", settings.site(), InputType.TYPE_CLASS_TEXT);
        wearers = ui.field(col, "One per line: ID: name  (empty = every wearable heard)",
                SetupLink.formatWearerLines(settings.wearers()),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        company = ui.field(col, "Company ID (hex; FFFE = team bench builds, FFFF = not set up)",
                String.format("%04X", settings.company()), InputType.TYPE_CLASS_TEXT);
    }

    private void addActions(LinearLayout col) {
        col.addView(ui.space(8));
        col.addView(ui.bigButton("Save", this::save));
        col.addView(ui.plainButton("Send a test alert (dashboard and texts)", this::testAlert));
        col.addView(ui.plainButton("Battery: let it run in the background", this::askBatteryExemption));
        col.addView(ui.plainButton("Set up again with a QR code", () ->
                startActivity(new Intent(this, SetupActivity.class))));
        if (settings.running()) {
            col.addView(ui.bigButton("Stop watching", Ui.RED, () -> {
                RelayService.stop(this);
                toast("Stopped. Alerts are no longer passed on by this phone.");
                build();
            }));
        } else {
            col.addView(ui.bigButton("Start watching", Ui.GREEN, () -> {
                RelayService.restart(this);
                build();
            }));
        }
    }

    private void save() {
        int c = SetupLink.parseCompany(company.getText().toString());
        if (c < 0) {
            toast("Company ID: up to 4 hex digits, e.g. FFFE");
            return;
        }
        String url = webhook.getText().toString().trim();
        if (!url.isEmpty() && SetupLink.hostOf(url) == null) {
            toast("The dashboard address must start with http:// or https://");
            return;
        }
        String push = ntfy.getText().toString().trim();
        if (!push.isEmpty() && (push.contains(" ") || (push.contains("/") && SetupLink.hostOf(push) == null))) {
            toast("ntfy: a topic name, or an address starting with https://");
            return;
        }
        List<SetupLink.Wearer> ws;
        try {
            ws = SetupLink.parseWearerLines(wearers.getText().toString());
        } catch (IllegalArgumentException e) {
            toast(e.getMessage());
            return;
        }
        settings.save(sms.getText().toString(), url, push, c, site.getText().toString(), ws, shareLoc.isChecked());
        if (settings.running()) RelayService.restart(this);
        toast("Saved");
        finish();
    }

    private void testAlert() {
        int id = settings.wearers().isEmpty() ? SnAdvert.WEAR_MIN : settings.wearers().get(0).id;
        AlertSender.send(this, SnAdvert.forTest(id), 0, SnAdvert.BATT_UNKNOWN, true);
        toast("Test alert sent for " + settings.label(id) + " (uses the saved settings)");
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
        } catch (RuntimeException e) {
            startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
}
