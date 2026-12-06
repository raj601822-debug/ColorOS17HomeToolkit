#!/usr/bin/env bash
set -euo pipefail

PROJ="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
LIBS_DIR="${LIBS_DIR:-$PROJ/libs}"
SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"

# Auto-detect latest Android SDK build-tools directory if SDK_ROOT is available.
BUILD_TOOLS_DIR=""
if [ -n "$SDK_ROOT" ] && [ -d "$SDK_ROOT/build-tools" ]; then
  BUILD_TOOLS_DIR="$(ls -1d "$SDK_ROOT/build-tools/"* 2>/dev/null | sort -V | tail -n 1 || true)"
fi

resolve_tool() {
  local name="$1"
  if [ -n "$BUILD_TOOLS_DIR" ] && [ -x "$BUILD_TOOLS_DIR/$name" ]; then
    echo "$BUILD_TOOLS_DIR/$name"
  elif command -v "$name" >/dev/null 2>&1; then
    command -v "$name"
  else
    echo ""
  fi
}

AAPT="${AAPT:-$(resolve_tool aapt)}"
ZIPALIGN="${ZIPALIGN:-$(resolve_tool zipalign)}"
APKSIGNER="${APKSIGNER:-$(resolve_tool apksigner)}"
D8_BIN="${D8_BIN:-$(resolve_tool d8)}"

if [ -z "${ANDROID_JAR:-}" ]; then
  if [ -f "$LIBS_DIR/android-35.jar" ]; then
    ANDROID_JAR="$LIBS_DIR/android-35.jar"
  elif [ -n "$SDK_ROOT" ] && [ -f "$SDK_ROOT/platforms/android-35/android.jar" ]; then
    ANDROID_JAR="$SDK_ROOT/platforms/android-35/android.jar"
  else
    echo "Error: android-35.jar not found. Set ANDROID_JAR, LIBS_DIR, or ANDROID_HOME." >&2
    exit 1
  fi
fi

if [ -z "${AAPT_ANDROID_JAR:-}" ]; then
  if [ -f "$LIBS_DIR/android-30.jar" ]; then
    AAPT_ANDROID_JAR="$LIBS_DIR/android-30.jar"
  elif [ -n "$SDK_ROOT" ] && [ -f "$SDK_ROOT/platforms/android-30/android.jar" ]; then
    AAPT_ANDROID_JAR="$SDK_ROOT/platforms/android-30/android.jar"
  else
    AAPT_ANDROID_JAR="$ANDROID_JAR"
  fi
fi

if [ -z "${XPOSED_JAR:-}" ]; then
  if [ -f "$LIBS_DIR/xposed-api-82.jar" ]; then
    XPOSED_JAR="$LIBS_DIR/xposed-api-82.jar"
  elif [ -f "$LIBS_DIR/api-82.jar" ]; then
    XPOSED_JAR="$LIBS_DIR/api-82.jar"
  else
    echo "Error: xposed-api-82.jar not found. Set XPOSED_JAR or place it in $LIBS_DIR." >&2
    exit 1
  fi
fi

R8_JAR="${R8_JAR:-$LIBS_DIR/r8.jar}"

for bin_var in AAPT ZIPALIGN APKSIGNER; do
  if [ -z "${!bin_var}" ]; then
    echo "Error: required tool $bin_var not found in ANDROID_HOME/build-tools or PATH." >&2
    exit 1
  fi
done
if [ ! -f "$R8_JAR" ] && [ -z "$D8_BIN" ]; then
  echo "Error: neither d8 binary nor R8_JAR ($R8_JAR) found." >&2
  exit 1
fi

VERSION_NAME="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$PROJ/src/main/AndroidManifest.xml" | head -n 1)"
VERSION_NAME="${VERSION_NAME:-dev}"

BUILD="${BUILD_DIR:-/tmp/c17hometoolkit_build}"
rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"

echo "[1/6] aapt package..."
"$AAPT" package -f -m \
  -J "$BUILD/gen" \
  -M "$PROJ/src/main/AndroidManifest.xml" \
  -S "$PROJ/src/main/res" \
  -A "$PROJ/src/main/assets" \
  -I "$AAPT_ANDROID_JAR" \
  -F "$BUILD/unaligned.apk"

echo "[2/6] javac..."
javac --release 11 \
  -encoding UTF-8 \
  -classpath "$ANDROID_JAR:$XPOSED_JAR" \
  -d "$BUILD/classes" \
  "$BUILD/gen/io/github/c17hometoolkit/R.java" \
  "$PROJ/src/main/java/io/github/c17hometoolkit/"*.java

echo "[3/6] D8..."
find "$BUILD/classes" -name '*.class' > "$BUILD/class_list.txt"
mapfile -t CLASS_FILES < "$BUILD/class_list.txt"
if [ -f "$R8_JAR" ]; then
  java -cp "$R8_JAR" com.android.tools.r8.D8 \
    --release \
    --min-api 30 \
    --lib "$ANDROID_JAR" \
    --classpath "$XPOSED_JAR" \
    --output "$BUILD/dex" \
    "${CLASS_FILES[@]}"
else
  "$D8_BIN" \
    --release \
    --min-api 30 \
    --lib "$ANDROID_JAR" \
    --classpath "$XPOSED_JAR" \
    --output "$BUILD/dex" \
    "${CLASS_FILES[@]}"
fi

echo "[4/6] Add classes.dex to APK..."
(cd "$BUILD/dex" && "$AAPT" add "$BUILD/unaligned.apk" classes.dex)

echo "[5/6] zipalign..."
"$ZIPALIGN" -f -p 4 "$BUILD/unaligned.apk" "$BUILD/aligned.apk"

KEYSTORE="${KEYSTORE:-$PROJ/module-key.jks}"
KEY_ALIAS="${KEY_ALIAS:-c17fix}"
KEYSTORE_PASS="${KEYSTORE_PASS:-android}"
KEY_PASS="${KEY_PASS:-android}"

if [ ! -f "$KEYSTORE" ]; then
  if [ "${GENERATE_KEYSTORE:-0}" = "1" ]; then
    echo "[key] Generating signing keystore at $KEYSTORE..."
  else
    KEYSTORE="$BUILD/debug.jks"
    echo "[key] No keystore found; generating ephemeral debug keystore at $KEYSTORE..."
  fi
  keytool -genkeypair \
    -keystore "$KEYSTORE" \
    -alias "$KEY_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KEYSTORE_PASS" -keypass "$KEY_PASS" \
    -dname "CN=C17HomeToolkit,OU=Local,O=Local,L=Local,ST=Local,C=CN"
fi

OUT_APK="${OUT_APK:-$PROJ/dist/ColorOS17HomeToolkit-v${VERSION_NAME}.apk}"
mkdir -p "$(dirname "$OUT_APK")"

echo "[6/6] apksigner..."
"$APKSIGNER" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias "$KEY_ALIAS" \
  --ks-pass "pass:$KEYSTORE_PASS" \
  --key-pass "pass:$KEY_PASS" \
  --out "$OUT_APK" \
  "$BUILD/aligned.apk"

"$APKSIGNER" verify --verbose "$OUT_APK"
ls -lh "$OUT_APK"
