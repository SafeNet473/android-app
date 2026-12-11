# SafeNet phone relay (Android)

When the wearer is away from the anchors, a phone nearby can still hear the
wearable's Bluetooth advert. This app listens for it and passes on falls and
SOS presses, the same way the root does:

- **The cancel window still applies.** A FALL waits 20 s and an SOS 5 s, as on
  the wearable (`SN_GRACE_*_MS`). A green press (CANCEL) in that time stops it,
  and nothing is sent. A CANCEL after the alert went out sends a "cancelled"
  follow-up.
- **When an alert goes out,** the phone shows a high-priority notification, texts
  the numbers you entered (with the wearer's name, the site, the phone's location
  and the wearable's battery), and POSTs JSON to the dashboard.
- **The home screen** shows whether the phone is watching, a countdown while an
  alert is in its cancel window, and one card per wearer: name, last heard,
  signal, battery, worn, last alert. Settings sit behind the menu.

The wearable firmware doesn't change. The app reads `sn_adv_t` (8 bytes, company
ID first) and the battery Service Data (UUID 0x180F), exactly as anchors do.

## Setup (QR code)

1. Install `SafeNetRelay.apk` on the phone (allow installing apps from that
   source when asked) and open it. The setup wizard starts.
2. On the SafeNet dashboard open **Setup**, which shows the phone QR code. Scan it
   with the phone's normal **Camera** app and tap the link it offers. SafeNet
   opens on the confirm screen. If the camera does nothing, press **Paste the
   link instead** and paste the link shown under the QR code.
3. Check the **site**, where alerts go, and the **wearers** (ID and name), then
   press **Yes, use these settings**.
4. Allow the permissions, one screen each: nearby devices (Bluetooth), location,
   notifications, running in the background, and text messages (optional: enter
   the numbers or skip). Samsung and Xiaomi phones also need the app set to
   "never sleeping" in their own battery settings.
5. Press **Send test alert**. It POSTs a `type: "test"` alert to the dashboard and
   shows whether it arrived. Nobody is called or texted.
6. **Done.** The home screen says "Watching Alice and Bob".

To change things later: menu > **Settings** (raw fields, start/stop) or menu >
**Set up again**. Scanning a new QR code at any time also opens the confirm screen.

### The setup link

The dashboard's `GET /setup/phone-qr?pin=<pin>` returns it:

```
safenet://setup?u=<webhook URL>&c=FFFE&s=<site>&w=<wid>:<name>,<wid>:<name>[&n=<ntfy topic>[&ns=<ntfy server>]]
```

`u` (including `/phone/<token>`), `s` and each name are URL-encoded. `c` is the
company ID in hex (FFFE if missing). No `w` means "every SafeNet wearable heard".
`n` (optional) is the Pi's `NTFY_TOPIC`, `ns` its `NTFY_SERVER` when that is not ntfy.sh.
A bad `n`/`ns` is ignored (no push) rather than refusing the setup.

### Wearer list from the hub

The QR code is a snapshot. A wearable set up later, or set up again under a new
number, would be ignored, so the app keeps the list in step with the hub:
`GET <webhook URL>/wearers` (that is, `/phone/<token>/wearers`, through the same
tunnel route) returns `{"company": "FFFE", "site": "...", "wearers": [{"id": 91,
"name": "Alice"}]}`. The app asks when the service starts, every minute, when the
home screen opens, and when it hears a wearable of its company that is not on
its list (at most every 15 s). The hub's list replaces the one on the phone, including one typed
in Settings; an empty list is ignored. Only for a webhook with `/phone/` in its
path (a SafeNet hub).

To try it without a QR code (emulator or a test phone over adb):

```
adb shell am start -a android.intent.action.VIEW \
  -d 'safenet://setup?u=http%3A%2F%2F192.168.1.20%3A8080%2Fphone%2Fabc123\&c=FFFE\&s=Sunrise%20House\&w=64:Alice,91:Bob%20Smith'
```

(The `\&` keeps the device shell from splitting the command.)

## Webhook payload

Unchanged from 0.1, so the Pi accepts it as before:

```json
{"type":"alert","source":"phone","wearable":64,"kind":"FALL","event_seq":12,
 "company":"0xFFFE","rssi":-71,"battery_pct":80,"time":"2026-12-05T14:02:11Z",
 "lat":42.28,"lon":-83.74,"accuracy_m":12}
```

`type` is `alert`, `cancel` or `test`. `tools/relay_webhook.py` is a minimal
receiver for testing without the Pi.

**No hub reachable:** if the dashboard address is empty or its first POST fails,
the app also pushes the alert's text to the ntfy URL (Settings, or `n` from the
QR; a bare topic means ntfy.sh), so the ntfy app hears falls with the Pi off.
That needs internet on the phone. If a later retry reaches the dashboard, the
hub pushes as well: two pushes rather than none. SMS goes out from this phone's
own SIM either way (not Twilio; Twilio is the Pi's phone call).

## How it stays running

- **A foreground service** (type `connectedDevice`, plus `location` when location is allowed and the app was opened, so an alert can get a fresh fix) with a permanent notification.
  Android lets these run through Doze.
- **A scan filter** on the company ID. With the screen off, Android drops scans
  that have no filter.
- **Scan restart:** the scan restarts every 20 minutes, before Android quietly
  weakens long-running scans.
- **Restart after reboot:** it comes back after a phone reboot or an app update.

## Known limits

- **First sighting.** The first time the phone hears a wearable, it only records
  the counter, because it can't tell how old that event is.
- **The phone doesn't coordinate with the root.** If the wearer is also in range of
  an anchor, both the root and the phone report the fall. Point the webhook at the
  Pi so the dashboard can de-duplicate on (wearable, event_seq), as it already does
  for anchors.
- **A pending alert is lost if Android kills the app** during the 20 s window.
- **No iPhone version.** iOS only passes adverts that carry a service UUID to a
  background app.
- **Location can be missing.** It's the phone's last known position, which can be
  empty while the app runs in the background on Android 12+.
- **SMS needs a SIM card** in the phone.
- **Adverts aren't authenticated.** Anyone can fake one, as with the anchors.

## Building

**Without Android Studio** (how `SafeNetRelay.apk` is made). Everything can live in
user space, no root needed:

1. A JDK 17, e.g. the Temurin tarball unpacked in `~/Android/jdk`.
2. Google's Android commandline-tools unpacked as
   `~/Android/sdk/cmdline-tools/latest`, then
   `sdkmanager --sdk_root=$HOME/Android/sdk "platforms;android-34" "build-tools;34.0.0"`.
3. Build:
   ```
   JAVA_HOME=~/Android/jdk/jdk-17... sh build_apk.sh
   ```
   `ANDROID_HOME` (default `~/Android/sdk`), `ANDROID_PLATFORM`, `BUILD_TOOLS`,
   `ANDROID_JAR` and `LAMBDA_STUBS` override the defaults; see the top of
   `build_apk.sh`. The old `sh build_apk.sh /path/to/android.jar` form still works.

**With Android Studio:** open this folder: AGP 8.5, compileSdk/targetSdk 34,
minSdk 26. This Gradle build hasn't been run.

**Signing:** the APK is signed with a debug key made on first build
(`debug.keystore`, not committed). Use your own key before giving the app to
anyone outside the team.

**Parser tests** (host Java, no Android):
```
javac -d /tmp/t app/src/main/java/org/safenet/relay/{SnAdvert,SetupLink}.java test/*.java
java -cp /tmp/t SnAdvertTest && java -cp /tmp/t SetupLinkTest
```
