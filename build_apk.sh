#!/bin/sh
# Builds SafeNetRelay.apk without Gradle or Android Studio.
#
#   sh build_apk.sh                       # uses $ANDROID_HOME (default ~/Android/sdk)
#   sh build_apk.sh /path/to/android.jar  # old form, still works
#
# Settings (environment variables, all optional):
#   ANDROID_HOME     SDK root                    (default: $ANDROID_SDK_ROOT or ~/Android/sdk)
#   ANDROID_PLATFORM platform to compile against (default: android-34)
#   BUILD_TOOLS      build-tools directory       (default: newest in $ANDROID_HOME/build-tools)
#   ANDROID_JAR      android.jar                 (default: $ANDROID_HOME/platforms/$ANDROID_PLATFORM/android.jar)
#   JAVA_HOME        a JDK 17 (javac, keytool)   (default: the javac on PATH)
#   LAMBDA_STUBS     core-lambda-stubs.jar       (default: in BUILD_TOOLS)
#
# User-space toolchain (no root): a Temurin 17 JDK tarball plus Google's
# commandline-tools, then
#   sdkmanager --sdk_root=$HOME/Android/sdk "platforms;android-34" "build-tools;34.0.0"
# Distro packages (aapt dalvik-exchange apksigner zipalign) also work if
# LAMBDA_STUBS points at a core-lambda-stubs.jar.
set -eu
HERE=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
OUT="$HERE/out"
SRC="$HERE/app/src/main"

ANDROID_HOME=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/sdk}}
ANDROID_PLATFORM=${ANDROID_PLATFORM:-android-34}
ANDROID_JAR=${1:-${ANDROID_JAR:-$ANDROID_HOME/platforms/$ANDROID_PLATFORM/android.jar}}
if [ -z "${BUILD_TOOLS:-}" ] && [ -d "$ANDROID_HOME/build-tools" ]; then
    BUILD_TOOLS=$(ls -d "$ANDROID_HOME"/build-tools/*/ 2>/dev/null | sort -V | tail -n 1)
fi
if [ -n "${BUILD_TOOLS:-}" ]; then PATH="${BUILD_TOOLS%/}:$PATH"; fi
if [ -n "${JAVA_HOME:-}" ]; then PATH="$JAVA_HOME/bin:$PATH"; fi
export PATH
[ -f "$ANDROID_JAR" ] || { echo "android.jar not found: $ANDROID_JAR (set ANDROID_HOME or ANDROID_JAR)" >&2; exit 1; }
for t in aapt javac zipalign apksigner keytool zip; do
    command -v "$t" >/dev/null || { echo "missing tool: $t (set BUILD_TOOLS / JAVA_HOME)" >&2; exit 1; }
done

rm -rf "$OUT" && mkdir -p "$OUT/classes" "$OUT/dex"

# 1. Manifest (the app has no resource files) -> unsigned apk shell.
#    Gradle normally injects package/version/SDK levels; do the same here.
sed -e 's#<manifest xmlns:android="http://schemas.android.com/apk/res/android">#<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="org.safenet.relay" android:versionCode="2" android:versionName="0.2"><uses-sdk android:minSdkVersion="26" android:targetSdkVersion="34" />#' \
    "$SRC/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"
grep -q 'package="org.safenet.relay"' "$OUT/AndroidManifest.xml"
aapt package -f -M "$OUT/AndroidManifest.xml" -I "$ANDROID_JAR" -F "$OUT/base.apk"

# 2. Java -> classes (Java 8 bytecode for the dexer). The code uses lambdas:
#    javac needs LambdaMetafactory, which android.jar lacks; build-tools ships
#    it as core-lambda-stubs.jar (Gradle uses the same file). d8 desugars them.
STUBS=${LAMBDA_STUBS:-}
if [ -z "$STUBS" ]; then
    for d in "${BUILD_TOOLS:-}" "$(dirname "$(command -v d8 || echo /x/x)")"; do
        if [ -n "$d" ] && [ -f "${d%/}/core-lambda-stubs.jar" ]; then STUBS="${d%/}/core-lambda-stubs.jar"; break; fi
    done
fi
[ -f "$STUBS" ] || { echo "core-lambda-stubs.jar not found (in build-tools; or set LAMBDA_STUBS)" >&2; exit 1; }
javac -nowarn -Xlint:-options -source 8 -target 8 -encoding UTF-8 -bootclasspath "$ANDROID_JAR" \
      -classpath "$STUBS" -d "$OUT/classes" $(find "$SRC/java" -name '*.java')

# 3. classes -> classes.dex (d8 from build-tools; dx/dalvik-exchange from distro packages)
if command -v d8 >/dev/null; then
    d8 --release --min-api 26 --lib "$ANDROID_JAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')
else
    DX=$(command -v dalvik-exchange || command -v dx)
    "$DX" --dex --min-sdk-version=26 --output="$OUT/dex/classes.dex" "$OUT/classes"
fi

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
