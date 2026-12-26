#!/usr/bin/env bash
# 构建 MetaStream Android WebView 壳 APK（不依赖 Gradle：aapt2 -> javac -> d8 -> zipalign -> apksigner）
# 依赖：Android build-tools（aapt2 / zipalign / lib/d8.jar / lib/apksigner.jar）、Android platform（android.jar）、JDK 11+
#
# 用法：
#   bash android/build.sh
# 可用环境变量覆盖：
#   ANDROID_SDK（默认 E:/android-sdk，内含 android-16=build-tools 36、android-36=platform）
#   SERVER_URL（写入 App 的默认服务器地址，默认 http://192.168.31.178:8080）
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_SDK:-E:/android-sdk}"
BT="${BUILD_TOOLS:-$SDK/android-16}"
PLATFORM_JAR="${PLATFORM_JAR:-$SDK/android-36/android.jar}"
if [ -z "${JAVA_HOME:-}" ] || [ ! -x "$JAVA_HOME/bin/javac.exe" ] && [ ! -x "$JAVA_HOME/bin/javac" ]; then
  for j in "/c/Program Files/Eclipse Adoptium/jdk-21.0.13.10002-hotspot" "/c/Program Files/Eclipse Adoptium/jdk-25.0.5.10002-hotspot"; do
    if [ -x "$j/bin/javac.exe" ]; then JAVA_HOME="$j"; break; fi
  done
fi
JAVA="$JAVA_HOME/bin/java.exe"; JAVAC="$JAVA_HOME/bin/javac.exe"; JAR="$JAVA_HOME/bin/jar.exe"; KEYTOOL="$JAVA_HOME/bin/keytool.exe"
[ -x "$JAVA" ] || { echo "找不到 JDK，请设置 JAVA_HOME"; exit 1; }
[ -f "$BT/aapt2.exe" ] || { echo "找不到 build-tools: $BT"; exit 1; }
[ -f "$PLATFORM_JAR" ] || { echo "找不到 android.jar: $PLATFORM_JAR"; exit 1; }

SERVER_URL="${SERVER_URL:-http://192.168.31.178:8080}"
OUT="dist/MetaStream-android.apk"
KS="debug.keystore"

rm -rf build && mkdir -p build/gen build/classes build/dex dist
# 把默认服务器地址写进源码（仅替换常量那一行）
mkdir -p build/src/app/metastream/mobile
sed "s#private static final String DEFAULT_SERVER = \"[^\"]*\";#private static final String DEFAULT_SERVER = \"${SERVER_URL}\";#" \
  src/app/metastream/mobile/MainActivity.java > build/src/app/metastream/mobile/MainActivity.java

echo "[1/7] aapt2 compile"
"$BT/aapt2.exe" compile --dir res -o build/res.zip

echo "[2/7] aapt2 link"
"$BT/aapt2.exe" link -o build/base.apk -I "$PLATFORM_JAR" \
  --manifest AndroidManifest.xml --java build/gen \
  --min-sdk-version 23 --target-sdk-version 34 \
  --version-code 5 --version-name 1.0.4 \
  build/res.zip

echo "[3/7] javac"
find build/gen build/src -name '*.java' > build/sources.txt
"$JAVAC" --release 11 -nowarn -encoding UTF-8 -classpath "$PLATFORM_JAR" -d build/classes @build/sources.txt

echo "[4/7] d8"
mapfile -t CLASSES < <(find build/classes -name '*.class')
"$JAVA" -Xmx1g -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 23 \
  --lib "$PLATFORM_JAR" --output build/dex "${CLASSES[@]}"

echo "[5/7] package"
(cd build/dex && "$JAR" uf ../base.apk classes.dex)
"$BT/zipalign.exe" -f -p 4 build/base.apk build/aligned.apk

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
ls -la "$OUT"
echo "APK OK -> android/$OUT (默认服务器 ${SERVER_URL})"
