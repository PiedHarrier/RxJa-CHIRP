#!/usr/bin/env bash
# Linux build equivalent of build.ps1. Requires JDK 17+, Android SDK platform 35,
# and Android build-tools 35.0.0.
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(dirname "$SCRIPT_DIR")"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [[ -z "$SDK" ]]; then
  echo "Set ANDROID_SDK_ROOT or ANDROID_HOME to your Android SDK directory." >&2
  exit 1
fi
ANDROID_JAR="$SDK/platforms/android-35/android.jar"
BT="$SDK/build-tools/35.0.0"
for f in "$ANDROID_JAR" "$BT/aapt2" "$BT/d8" "$BT/zipalign" "$BT/apksigner"; do
  [[ -e "$f" ]] || { echo "Missing Android build tool: $f" >&2; exit 1; }
done
command -v javac >/dev/null || { echo "JDK 17+ is required (javac not found)." >&2; exit 1; }
command -v jar >/dev/null || { echo "JDK jar tool not found." >&2; exit 1; }

# Keep packaged attribution in sync with the repository notice.
if ! cmp -s "$ROOT_DIR/NOTICE" "$SCRIPT_DIR/assets/NOTICE.txt"; then
  echo "android-port/assets/NOTICE.txt differs from repository NOTICE." >&2
  exit 1
fi

BUILD="$SCRIPT_DIR/build-linux"
APK_DIR="$SCRIPT_DIR/apk"
rm -rf "$BUILD"
mkdir -p "$BUILD/classes" "$BUILD/dex" "$APK_DIR"

"$BT/aapt2" compile --dir "$SCRIPT_DIR/res" -o "$BUILD/res.zip"
"$BT/aapt2" link -o "$BUILD/base.apk" -I "$ANDROID_JAR" \
  --manifest "$SCRIPT_DIR/AndroidManifest.xml" \
  -A "$SCRIPT_DIR/assets" \
  --min-sdk-version 24 --target-sdk-version 34 \
  --version-code 26 --version-name '1.3.0' \
  "$BUILD/res.zip"

mapfile -t SOURCES < <(find "$SCRIPT_DIR/src" -type f -name '*.java' -print | sort)
javac -source 8 -target 8 -bootclasspath "$ANDROID_JAR:$BT/core-lambda-stubs.jar" \
  -encoding UTF-8 -nowarn -d "$BUILD/classes" "${SOURCES[@]}"
mapfile -t CLASSES < <(find "$BUILD/classes" -type f -name '*.class' -print | sort)
"$BT/d8" --min-api 24 --lib "$ANDROID_JAR" --output "$BUILD/dex" "${CLASSES[@]}"
jar uf "$BUILD/base.apk" -C "$BUILD/dex" classes.dex
"$BT/zipalign" -f -p 4 "$BUILD/base.apk" "$BUILD/aligned.apk"

KS_FILE="${UVSTUDIO_KS_FILE:-$SCRIPT_DIR/keystore.jks}"
KS_ALIAS="${UVSTUDIO_KS_ALIAS:-rajachirp}"
KS_PASS="${UVSTUDIO_KS_PASS:-rxjachirp}"
if [[ ! -f "$KS_FILE" ]]; then
  keytool -genkeypair -keystore "$KS_FILE" -alias "$KS_ALIAS" -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -dname 'CN=UV Studio Mobile, O=SmartReFleX, C=RO'
fi
OUT="$APK_DIR/RxJa-Chirp-1.3.0.apk"
"$BT/apksigner" sign --ks "$KS_FILE" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --min-sdk-version 24 --out "$OUT" "$BUILD/aligned.apk"
"$BT/apksigner" verify --min-sdk-version 24 "$OUT"
echo "APK created: $OUT"
