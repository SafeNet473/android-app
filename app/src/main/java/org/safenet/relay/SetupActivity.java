package org.safenet.relay;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * First-run wizard, one step per screen:
 *   1. welcome: scan the dashboard's QR with the camera (or paste the link)
 *   2. confirm the site, alert address and wearers from the link
 *   3. permissions, one at a time with the reason
 *   4. send a test alert to the dashboard
 *   5. done
 *
 * The camera opens this screen through the safenet://setup link (intent
 * filter in the manifest); onCreate/onNewIntent then jump to step 2.
 */
public class SetupActivity extends Activity {
    private static final int REQ_PERM = 1;
    private static final int TOTAL_STEPS = 5;

    private Ui ui;
    private Settings settings;
    private SetupLink link;
    private List<PermStep> perms;
    private int permIndex;
    private boolean permDenied;
    /** Which screen is up, for back and onResume. */
    private int screen;
    private static final int S_WELCOME = 1, S_PASTE = 2, S_CONFIRM = 3, S_PERM = 4, S_TEST = 5, S_DONE = 6;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ui = new Ui(this);
        settings = new Settings(this);
        RelayService.createChannels(this);
        setTitle("Set up SafeNet");
        if (!openLink(getIntent())) showWelcome();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        openLink(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        /* Back from the battery or app-settings page: check the step again. */
        if (screen == S_PERM) showPerm(permIndex, permDenied);
    }

    @Override
    public void onBackPressed() {
        switch (screen) {
            case S_PASTE:
            case S_CONFIRM:
                showWelcome();
                break;
            case S_PERM: // earlier steps are allowed already and would skip forward again
                showConfirm();
                break;
            default:
                super.onBackPressed();
        }
    }

    /** Opens the confirm step if the intent carries a setup link. */
    private boolean openLink(Intent intent) {
        Uri data = intent == null ? null : intent.getData();
        if (data == null) return false;
        return useLink(data.toString());
    }

    private boolean useLink(String text) {
        try {
            link = SetupLink.parse(text);
        } catch (IllegalArgumentException e) {
            showLinkError(e.getMessage());
            return true;
        }
        showConfirm();
        return true;
    }

    private static String step(int n) {
        return "Step " + n + " of " + TOTAL_STEPS;
    }

    /* ---- 1. welcome ---- */

    private void showWelcome() {
        screen = S_WELCOME;
        Ui.Page p = ui.wizardPage(step(1), "Welcome to SafeNet",
                "This phone will listen for the SafeNet wearable nearby and pass on a fall or a call "
                        + "for help when the wearer is away from home.");
        p.content.addView(ui.heading("Scan the setup code"));
        p.content.addView(ui.body("1. On the SafeNet dashboard, open Setup and show the phone QR code.\n"
                + "2. Open this phone's Camera app and point it at the code.\n"
                + "3. Tap the link that appears. It opens this app with everything filled in."));
        p.actions.addView(ui.bigButton("Paste the link instead", this::showPaste));
        if (settings.setupDone()) {
            p.actions.addView(ui.plainButton("Cancel", this::finish));
        }
    }

    private void showPaste() {
        screen = S_PASTE;
        Ui.Page p = ui.wizardPage(step(1), "Paste the setup link",
                "If the camera does not offer to open the app, copy the link shown under the QR code "
                        + "on the dashboard and paste it here. It starts with safenet://setup");
        final EditText box = ui.field(p.content, "Setup link", "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        p.actions.addView(ui.bigButton("Continue", () -> useLink(box.getText().toString())));
        p.actions.addView(ui.plainButton("Paste from clipboard", () -> box.setText(clipboardText())));
        p.actions.addView(ui.plainButton("Back", this::showWelcome));
    }

    private String clipboardText() {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        ClipData c = cm == null ? null : cm.getPrimaryClip();
        if (c == null || c.getItemCount() == 0) return "";
        CharSequence t = c.getItemAt(0).coerceToText(this);
        return t == null ? "" : t.toString();
    }

    private void showLinkError(String why) {
        screen = S_PASTE;
        Ui.Page p = ui.wizardPage(step(1), "That link did not work", why);
        p.content.addView(ui.body("Show the QR code on the dashboard again and scan it, or paste the link."));
        p.actions.addView(ui.bigButton("Paste the link", this::showPaste));
        p.actions.addView(ui.plainButton("Back", this::showWelcome));
    }

    /* ---- 2. confirm ---- */

    private void showConfirm() {
        screen = S_CONFIRM;
        Ui.Page p = ui.wizardPage(step(2), "Is this the right place?",
                "These settings came from the SafeNet dashboard.");
        LinearLayout card = ui.card(Ui.CARD_BG);
        card.addView(ui.row("Site", link.site.isEmpty() ? "(no name)" : link.site));
        card.addView(ui.row("Alerts go to", SetupLink.hostOf(link.webhookUrl)
                + (link.encrypted() ? "" : "\n(not encrypted: local network only)")));
        card.addView(ui.row("Company ID", String.format("%04X", link.company)));
        p.content.addView(card);

        p.content.addView(ui.heading(link.wearers.isEmpty() ? "Wearers" : "Wearers (" + link.wearers.size() + ")"));
        if (link.wearers.isEmpty()) {
            p.content.addView(ui.body("No wearers listed: this phone will pass on alerts from any SafeNet wearable it hears."));
        }
        for (SetupLink.Wearer w : link.wearers) {
            LinearLayout wc = ui.card(Ui.CARD_BG);
            wc.addView(ui.text(w.label(), 20, Ui.TEXT, true));
            wc.addView(ui.label("Wearable ID " + w.id));
            p.content.addView(wc);
        }
        p.actions.addView(ui.bigButton("Yes, use these settings", this::confirm));
        p.actions.addView(ui.plainButton("No, scan again", this::showWelcome));
    }

    private void confirm() {
        settings.applySetup(link);
        if (settings.running()) RelayService.restart(this); // the scan filter holds the company ID
        perms = permSteps();
        showPerm(0, false);
    }

    /* ---- 3. permissions, one at a time ---- */

    /** One permission screen. kind tells how to ask for it. */
    private static final class PermStep {
        static final int RUNTIME = 0, BATTERY = 1, SMS = 2;
        final int kind;
        final String title, reason;
        final String[] perms;
        final boolean optional;

        PermStep(int kind, String title, String reason, boolean optional, String... perms) {
            this.kind = kind;
            this.title = title;
            this.reason = reason;
            this.optional = optional;
            this.perms = perms;
        }
    }

    private List<PermStep> permSteps() {
        List<PermStep> l = new ArrayList<>();
        int sdk = Build.VERSION.SDK_INT;
        if (sdk >= 31) {
            l.add(new PermStep(PermStep.RUNTIME, "Find the wearable nearby",
                    "SafeNet listens for the wearable's Bluetooth signal. Android calls this \"Nearby devices\". "
                            + "The app only listens; it does not connect to or control anything.",
                    false, Manifest.permission.BLUETOOTH_SCAN));
        }
        l.add(new PermStep(PermStep.RUNTIME, "Location",
                (sdk < 31 ? "On this version of Android, an app needs location access to hear Bluetooth devices. " : "")
                        + "SafeNet also adds this phone's location to an alert, so helpers know where to go. "
                        + "It is never tracked or sent at other times.",
                sdk >= 31, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION));
        if (sdk >= 29) {
            l.add(new PermStep(PermStep.RUNTIME, "Location all the time",
                    (sdk <= 30 ? "So the phone keeps hearing the wearable with the screen off, choose "
                            : "So an alert can carry a fresh location while the app is closed, choose ")
                            + "\"Allow all the time\" on the next screen. SafeNet only looks up the location "
                            + "when an alert starts or this app is open.",
                    sdk >= 31, Manifest.permission.ACCESS_BACKGROUND_LOCATION));
        }
        if (sdk >= 33) {
            l.add(new PermStep(PermStep.RUNTIME, "Notifications",
                    "So this phone can ring and show an alert when the wearer falls or asks for help.",
                    false, Manifest.permission.POST_NOTIFICATIONS));
        }
        l.add(new PermStep(PermStep.BATTERY, "Keep running in the background",
                "Android pauses apps to save battery. SafeNet must keep listening all day, so allow it to run "
                        + "in the background. It uses very little battery.\n\n"
                        + "Samsung and Xiaomi phones: also set SafeNet to \"Never sleeping\" in their battery settings.",
                false));
        l.add(new PermStep(PermStep.SMS, "Text messages (optional)",
                "SafeNet can also send a text message to family or carers when an alert goes out. "
                        + "Enter their numbers, or skip this step. The dashboard is told either way.",
                true, Manifest.permission.SEND_SMS));
        return l;
    }

    private boolean granted(PermStep s) {
        if (s.kind == PermStep.BATTERY) {
            PowerManager pm = getSystemService(PowerManager.class);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        }
        for (String perm : s.perms) {
            if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    /** Shows step i, skipping ones already allowed. denied: the user just said no. */
    private void showPerm(int i, boolean denied) {
        while (i < perms.size() && perms.get(i).kind != PermStep.SMS && granted(perms.get(i))) i++;
        permIndex = i;
        permDenied = denied;
        if (i >= perms.size()) {
            startRelay();
            showTest();
            return;
        }
        screen = S_PERM;
        final PermStep s = perms.get(i);
        Ui.Page p = ui.wizardPage(step(3) + "  -  permission " + (i + 1) + " of " + perms.size(),
                s.title, s.reason);
        if (s.kind == PermStep.SMS) {
            buildSmsStep(p, s);
            return;
        }
        if (denied) {
            LinearLayout warn = ui.card(Ui.AMBER_BG);
            warn.addView(ui.body(s.optional ? "Not allowed. That part will be off; everything else works."
                    : "Not allowed. SafeNet may miss alerts without it. If Android no longer asks, "
                    + "open the app settings and allow it there."));
            p.content.addView(warn);
        }
        p.actions.addView(ui.bigButton("Allow", () -> ask(s)));
        if (denied) p.actions.addView(ui.plainButton("Open app settings", this::openAppSettings));
        p.actions.addView(ui.plainButton(s.optional ? "Skip" : "Not now", () -> showPerm(permIndex + 1, false)));
    }

    private void buildSmsStep(Ui.Page p, final PermStep s) {
        final EditText numbers = ui.field(p.content, "Phone numbers, separated by commas",
                settings.smsNumbers(), InputType.TYPE_CLASS_PHONE);
        if (!granted(s) && !settings.smsNumbers().isEmpty()) {
            p.content.addView(ui.label("Text messages are not allowed yet: press the button below."));
        }
        p.actions.addView(ui.bigButton("Save numbers", () -> {
            settings.setSmsNumbers(numbers.getText().toString());
            if (settings.smsNumbers().isEmpty() || granted(s)) showPerm(permIndex + 1, false);
            else ask(s);
        }));
        p.actions.addView(ui.plainButton("Skip, no text messages", () -> {
            settings.setSmsNumbers("");
            showPerm(permIndex + 1, false);
        }));
    }

    private void ask(PermStep s) {
        if (s.kind == PermStep.BATTERY) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
            } catch (RuntimeException e) {
                startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            }
            return; // onResume re-checks it
        }
        requestPermissions(s.perms, REQ_PERM);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] results) {
        if (code != REQ_PERM || perms == null || permIndex >= perms.size()) return;
        PermStep s = perms.get(permIndex);
        if (granted(s)) showPerm(permIndex + 1, false);
        else if (s.kind == PermStep.SMS) showPerm(permIndex + 1, false); // numbers kept; texts stay off
        else showPerm(permIndex, true);
    }

    private void openAppSettings() {
        startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName())));
    }

    private void startRelay() {
        RelayService.restart(this);
    }

    /* ---- 4. test alert ---- */

    private void showTest() {
        screen = S_TEST;
        Ui.Page p = ui.wizardPage(step(4), "Send a test alert",
                "Check that this phone can reach the SafeNet dashboard at "
                        + SetupLink.hostOf(settings.webhookUrl()) + ". It shows up there as a test, "
                        + "and no one is called or texted.");
        final TextView result = ui.body("");
        p.content.addView(result);
        p.actions.addView(ui.bigButton("Send test alert", () -> runTest(result)));
        p.actions.addView(ui.plainButton("Skip", this::showDone));
    }

    private void runTest(final TextView result) {
        result.setText("Sending...");
        result.setTextColor(Ui.DIM);
        new Thread(() -> {
            final String err = AlertSender.postTest(this);
            runOnUiThread(() -> showTestResult(result, err));
        }, "test-alert").start();
    }

    private void showTestResult(TextView result, String err) {
        if (screen != S_TEST) return;
        if (err == null) {
            Ui.Page p = ui.wizardPage(step(4), "Test alert received",
                    "The dashboard got the test. Alerts from this phone will reach it.");
            p.content.addView(ui.text("Success", 22, Ui.GREEN, true));
            p.actions.addView(ui.bigButton("Next", this::showDone));
            p.actions.addView(ui.plainButton("Send another", () -> showTest()));
            return;
        }
        result.setTextColor(Ui.RED);
        result.setText("The test did not arrive: " + err + ".\n\nCheck that this phone is on the same "
                + "Wi-Fi as the dashboard (or has internet if the address is public), then try again.");
    }

    /* ---- 5. done ---- */

    private void showDone() {
        screen = S_DONE;
        settings.setSetupDone(true);
        String site = settings.site().isEmpty() ? "" : " at " + settings.site();
        Ui.Page p = ui.wizardPage(step(5), "All set",
                RelayService.watchingText(this) + site + ".\n\n"
                        + "Keep this phone charged and near the wearer when they are out. "
                        + "If they fall or press SOS, this phone rings and the dashboard is told.");
        p.actions.addView(ui.bigButton("Open SafeNet", () -> {
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
            finish();
        }));
    }
}
