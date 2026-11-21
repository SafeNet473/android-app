#!/bin/sh
# Builds SafeNetRelay.apk without Gradle or Android Studio:
#   sh build_apk.sh /path/to/android.jar      (android.jar of API 33 or newer)
# Tools (Ubuntu/Debian): sudo apt install aapt dalvik-exchange apksigner zipalign openjdk-17-jdk-headless
# Android Studio users can instead open this folder (see settings.gradle).
set -eu
HERE=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ANDROID_JAR=${1:?usage: sh build_apk.sh /path/to/android.jar}
OUT="$HERE/out"
SRC="$HERE/app/src/main"
rm -rf "$OUT" && mkdir -p "$OUT/classes" "$OUT/dex"

# 1. Manifest (the app has no resource files) -> unsigned apk shell.
#    Gradle normally injects package/version/SDK levels; do the same here.
sed -e 's#<manifest xmlns:android="http://schemas.android.com/apk/res/android">#<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="org.safenet.relay" android:versionCode="1" android:versionName="0.1"><uses-sdk android:minSdkVersion="26" android:targetSdkVersion="34" />#' \
    "$SRC/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"
grep -q 'package="org.safenet.relay"' "$OUT/AndroidManifest.xml"
aapt package -f -M "$OUT/AndroidManifest.xml" -I "$ANDROID_JAR" -F "$OUT/base.apk"

# 2. Java -> classes (Java 8 bytecode for the dexer)
javac -nowarn -source 8 -target 8 -encoding UTF-8 -bootclasspath "$ANDROID_JAR" \
      -d "$OUT/classes" $(find "$SRC/java" -name '*.java')

# 3. classes -> classes.dex
DX=$(command -v dalvik-exchange || command -v dx)
"$DX" --dex --min-sdk-version=26 --output="$OUT/dex/classes.dex" "$OUT/classes"

# 4. add dex, align, sign (debug key, created on first build)
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q "$OUT/unsigned.apk" classes.dex)
zipalign -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
KS="$HERE/debug.keystore"
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=SafeNet Debug" >/dev/null 2>&1
apksigner sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
    --out "$HERE/SafeNetRelay.apk" "$OUT/aligned.apk"
apksigner verify "$HERE/SafeNetRelay.apk"
echo "OK: $HERE/SafeNetRelay.apk"
