#!/usr/bin/env bash
# 构建 MetaStream Android WebView 壳 APK（不依赖 Gradle：aapt2 -> javac -> d8 -> zipalign -> apksigner）
# 依赖：Android build-tools（aapt2 / zipalign / lib/d8.jar / lib/apksigner.jar）、Android platform（android.jar）、JDK 11+
#
# 用法：
#   bash android/build.sh
#   APP_MODE=tv bash android/build.sh
#   APP_MODE=tv ABI=armeabi-v7a ABI_MARKER_DIR=/path/to/markers bash android/build.sh
#
# 可用环境变量覆盖：
#   ANDROID_SDK    自动查找常见路径（含 E:/android-sdk、F:/SDK）
#   BUILD_TOOLS    自动选择最高版本（兼容自定义 android-16 目录）
#   PLATFORM_JAR   自动选择 platforms 下最高版本 android.jar
#   APP_MODE       mobile（默认，加载 /m）或 tv（加载 /tv，独立包名）
#   ABI            universal（默认）或 armeabi / armeabi-v7a / arm64-v8a / x86 / x86_64
#   ABI_MARKER_DIR ABI 非 universal 时，内含对应 <abi>.so 标记库的目录
#   SERVER_URL     默认服务器地址，默认 http://192.168.31.178:8080（App 内可修改）
set -euo pipefail
cd "$(dirname "$0")"

if [ -z "${ANDROID_SDK:-}" ]; then
  for s in "E:/android-sdk" "F:/SDK" "${LOCALAPPDATA:-/nonexistent}/Android/Sdk"; do
    if [ -d "$s" ]; then SDK="$s"; break; fi
  done
fi
SDK="${SDK:-${ANDROID_SDK:-E:/android-sdk}}"

if [ -z "${BUILD_TOOLS:-}" ]; then
  for d in $(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -Vr); do
    if [ -f "$d/aapt2.exe" ] || [ -f "$d/aapt2" ]; then BUILD_TOOLS="$d"; break; fi
  done
  [ -z "${BUILD_TOOLS:-}" ] && [ -d "$SDK/android-16" ] && BUILD_TOOLS="$SDK/android-16"
fi
BT="${BUILD_TOOLS:-}"

if [ -z "${PLATFORM_JAR:-}" ]; then
  for d in $(ls -d "$SDK"/platforms/android-* 2>/dev/null | sort -Vr); do
    if [ -f "$d/android.jar" ]; then PLATFORM_JAR="$d/android.jar"; break; fi
  done
  [ -z "${PLATFORM_JAR:-}" ] && [ -f "$SDK/android-36/android.jar" ] && PLATFORM_JAR="$SDK/android-36/android.jar"
fi

if [ -z "${JAVA_HOME:-}" ] || { [ ! -x "$JAVA_HOME/bin/javac.exe" ] && [ ! -x "$JAVA_HOME/bin/javac" ]; }; then
  JAVA_HOME=""
  for j in "/e/jdk-17.0.1" "/c/Program Files/Eclipse Adoptium/jdk-21.0.13.10002-hotspot" "/c/Program Files/Eclipse Adoptium/jdk-25.0.5.10002-hotspot"; do
    if [ -x "$j/bin/javac.exe" ] || [ -x "$j/bin/javac" ]; then JAVA_HOME="$j"; break; fi
  done
fi
if [ -z "$JAVA_HOME" ] && command -v javac >/dev/null 2>&1; then
  JAVA_HOME="$(cd "$(dirname "$(command -v javac)")/.." && pwd)"
fi

SUFFIX=""
if [[ "$BT" == *.exe ]] || [[ -f "$BT/aapt2.exe" ]]; then SUFFIX=".exe"; fi
JAVA="$JAVA_HOME/bin/java$SUFFIX"
JAVAC="$JAVA_HOME/bin/javac$SUFFIX"
JAR="$JAVA_HOME/bin/jar$SUFFIX"
KEYTOOL="$JAVA_HOME/bin/keytool$SUFFIX"
AAPT2="$BT/aapt2$SUFFIX"
ZIPALIGN="$BT/zipalign$SUFFIX"

[ -n "$BT" ] && [ -f "$AAPT2" ] || { echo "找不到 build-tools，请设置 BUILD_TOOLS 或 ANDROID_SDK"; exit 1; }
[ -n "${PLATFORM_JAR:-}" ] && [ -f "$PLATFORM_JAR" ] || { echo "找不到 android.jar，请设置 PLATFORM_JAR"; exit 1; }
[ -x "$JAVA" ] || [ -f "$JAVA" ] || { echo "找不到 JDK，请设置 JAVA_HOME"; exit 1; }

APP_MODE="${APP_MODE:-mobile}"
ABI="${ABI:-universal}"
MIN_SDK="${MIN_SDK:-23}"
TARGET_SDK="${TARGET_SDK:-34}"
VERSION_NAME="${VERSION_NAME:-1.0.5}"
VERSION_CODE="${VERSION_CODE:-6}"
SERVER_URL="${SERVER_URL:-http://192.168.31.178:8080}"

case "$APP_MODE" in
  mobile)
    MANIFEST="${MANIFEST:-AndroidManifest.xml}"
    PKG="${PACKAGE_NAME:-app.metastream.mobile}"
    APP_LABEL="MetaStream"
    DEFAULT_OUT="dist/MetaStream-android.apk"
    [ "$ABI" != "universal" ] && DEFAULT_OUT="dist/MetaStream-android-${ABI}.apk"
    ;;
  tv)
    MANIFEST="${MANIFEST:-AndroidTvManifest.xml}"
    PKG="${PACKAGE_NAME:-app.metastream.tv}"
    APP_LABEL="MetaStream TV"
    DEFAULT_OUT="dist/MetaStream-tv.apk"
    [ "$ABI" != "universal" ] && DEFAULT_OUT="dist/MetaStream-tv-${ABI}.apk"
    ;;
  *) echo "APP_MODE 只能是 mobile 或 tv: $APP_MODE"; exit 1 ;;
esac

case "$ABI" in
  universal|armeabi|armeabi-v7a|arm64-v8a|x86|x86_64) ;;
  *) echo "不支持的 ABI: $ABI"; exit 1 ;;
esac

if [ "$ABI" != "universal" ]; then
  [ -n "${ABI_MARKER_DIR:-}" ] && [ -f "$ABI_MARKER_DIR/$ABI.so" ] || {
    echo "ABI=$ABI 需要 ABI_MARKER_DIR/$ABI.so 标记库（可由 android/build-release.sh 自动生成）"
    exit 1
  }
fi

OUT="${OUT:-$DEFAULT_OUT}"
KS="${KEYSTORE:-debug.keystore}"

sed_escape() { printf '%s' "$1" | sed 's/[\\&|]/\\&/g'; }
SERVER_ESC="$(sed_escape "$SERVER_URL")"

rm -rf build && mkdir -p build/gen build/classes build/dex build/res build/src/app/metastream/mobile
cp -r res/. build/res/
printf '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n    <string name="app_name">%s</string>\n</resources>\n' "$APP_LABEL" > build/res/values/strings.xml

sed -e "s#package=\"[^\"]*\"#package=\"$PKG\"#" \
    -e "s#android:versionCode=\"[^\"]*\"#android:versionCode=\"$VERSION_CODE\"#" \
    -e "s#android:versionName=\"[^\"]*\"#android:versionName=\"$VERSION_NAME\"#" \
    "$MANIFEST" > build/AndroidManifest.xml

# 仅替换常量那一行，不改源码
sed -e "s|private static final String DEFAULT_SERVER = \"[^\"]*\";|private static final String DEFAULT_SERVER = \"${SERVER_ESC}\";|" \
    -e "s|private static final String APP_MODE = \"[^\"]*\";|private static final String APP_MODE = \"${APP_MODE}\";|" \
  src/app/metastream/mobile/MainActivity.java > build/src/app/metastream/mobile/MainActivity.java

echo "[1/7] aapt2 compile (mode=$APP_MODE abi=$ABI)"
"$AAPT2" compile --dir build/res -o build/res.zip

echo "[2/7] aapt2 link"
"$AAPT2" link -o build/base.apk -I "$PLATFORM_JAR" \
  --manifest build/AndroidManifest.xml --java build/gen \
  --min-sdk-version "$MIN_SDK" --target-sdk-version "$TARGET_SDK" \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" --replace-version \
  build/res.zip

echo "[3/7] javac"
find build/gen build/src -name '*.java' > build/sources.txt
"$JAVAC" --release 11 -nowarn -encoding UTF-8 -classpath "$PLATFORM_JAR" -d build/classes @build/sources.txt

echo "[4/7] d8"
mapfile -t CLASSES < <(find build/classes -name '*.class')
"$JAVA" -Xmx1g -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --min-api "$MIN_SDK" \
  --lib "$PLATFORM_JAR" --output build/dex "${CLASSES[@]}"

echo "[5/7] package"
JAR_ITEMS=(classes.dex)
if [ "$ABI" != "universal" ]; then
  mkdir -p "build/dex/lib/$ABI"
  cp "$ABI_MARKER_DIR/$ABI.so" "build/dex/lib/$ABI/libmetastream_abi.so"
  JAR_ITEMS+=(lib)
fi
(cd build/dex && "$JAR" uf ../base.apk "${JAR_ITEMS[@]}")
"$ZIPALIGN" -f -p 4 build/base.apk build/aligned.apk

echo "[6/7] sign"
if [ ! -f "$KS" ]; then
  "$KEYTOOL" -genkeypair -keystore "$KS" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=MetaStream, OU=Mobile, O=MetaStream, L=Local, C=CN" >/dev/null 2>&1
fi
"$JAVA" -jar "$BT/lib/apksigner.jar" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias androiddebugkey --out "$OUT" build/aligned.apk

echo "[7/7] verify"
"$JAVA" -jar "$BT/lib/apksigner.jar" verify --print-certs "$OUT" | head -4
"$ZIPALIGN" -c -p 4 "$OUT"
ls -la "$OUT"
echo "APK OK -> android/$OUT (APP_MODE=$APP_MODE ABI=$ABI DEFAULT_SERVER=$SERVER_URL)"
