# SafeNet phone relay (Android)

When the wearer is away from the anchors, a phone nearby can still hear the
wearable's Bluetooth advert. This app listens for it and passes on falls and
SOS presses, the same way the root does:

- **The cancel window still applies.** A FALL waits 13 s and an SOS 3 s
  (`SN_GRACE_*_MS`). A green press (CANCEL) in that time stops it, and nothing is
  sent. A CANCEL after the alert went out sends a "cancelled" follow-up.
- **When an alert goes out,** the phone shows a high-priority notification, texts
  the numbers you entered (with the phone's location and the wearable's battery),
  and POSTs JSON to a webhook if you set one. `tools/relay_webhook.py` is a
  ready-made receiver for the Pi.
- **The screen** lists every wearable heard, with signal, event counter, worn or
  not, battery and the raw advert bytes.

The wearable firmware doesn't change. The app reads `sn_adv_t` (8 bytes, company
ID first) and the battery Service Data (UUID 0x180F), exactly as anchors do.

## Install

1. Copy `SafeNetRelay.apk` to the phone and open it. Allow installing apps from
   that source when asked.
2. Enter the **company ID** for the wearables you want to hear:
   - the one the totem printed (`safenet_provision.py list`),
   - `FFFE` for the team's bench builds,
   - `FFFF` for wearables never set up.

   Then enter the SMS number(s), the webhook (optional), and the wearable IDs to
   watch (empty = all).
3. Press **Save & start** and allow the permissions it asks for.
4. Press **Let it run in the background** and choose *Allow*. Samsung and Xiaomi
   phones also need the app set to "never sleeping" in their own battery settings.
5. Press **Test alert** to check that the SMS and webhook arrive.

## How it stays running

- **A foreground service** (type `connectedDevice`) with a permanent notification.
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
- **A pending alert is lost if Android kills the app** during the 13 s window.
- **No iPhone version.** iOS only passes adverts that carry a service UUID to a
  background app.
- **Location can be missing.** It's the phone's last known position, which can be
  empty while the app runs in the background on Android 12+.
- **SMS needs a SIM card** in the phone.
- **Adverts aren't authenticated.** Anyone can fake one, as with the anchors.

## Building

**Without Android Studio** (how `SafeNetRelay.apk` was made):
```
sudo apt install aapt dalvik-exchange apksigner zipalign openjdk-17-jdk-headless
sh build_apk.sh /path/to/android.jar        # Android SDK platform 34
```

**With Android Studio:** open this folder: AGP 8.5, compileSdk/targetSdk 34,
minSdk 26. This Gradle build hasn't been run.

**Signing:** the APK is signed with a debug key made on first build
(`debug.keystore`, not committed). Use your own key before giving the app to
anyone outside the team.

**Parser test:**
```
javac -d /tmp/t app/src/main/java/org/safenet/relay/SnAdvert.java test/SnAdvertTest.java && java -cp /tmp/t SnAdvertTest
```
