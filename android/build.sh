#!/usr/bin/env bash
# 构建 MetaStream 原生 Android 双端 Debug APK（手机端 + TV 端），并复制到 android/dist/。
#
# 用法：
#   bash android/build.sh                  # 构建 :mobile:assembleDebug :tv:assembleDebug
#   bash android/build.sh --test           # 先跑 :core/:mobile/:tv 单元测试，再构建
#   bash android/build.sh --release        # 转交 build-release.sh 构建 Release APK
#   DEFAULT_SERVER=http://192.168.1.10:8080 bash android/build.sh
#   PROXY=http://127.0.0.1:7890 bash android/build.sh
#
# 环境变量：
#   DEFAULT_SERVER  预置服务器地址（不传则沿用 build.gradle 中的默认值，App 内可随时修改）
#   GRADLE          Gradle 可执行文件（不传则依次查找 ./gradlew、PATH、/e/gradle-dist、/c/Gradle）
#   PROXY           可选 HTTP 代理，透传给 Gradle 与 Robolectric 测试 JVM
#   ANDROID_HOME    缺少 android/local.properties 时用于生成 sdk.dir
set -euo pipefail
cd "$(dirname "$0")"
# shellcheck source=gradle-common.sh
. ./gradle-common.sh

RUN_TESTS=0
for arg in "$@"; do
  case "$arg" in
    --test) RUN_TESTS=1 ;;
    --release) exec bash build-release.sh ;;
    -h|--help) sed -n '2,17p' "$0"; exit 0 ;;
    *) echo "未知参数: $arg（可用: --test / --release / --help）" >&2; exit 1 ;;
  esac
done

GRADLE_BIN="$(ms_pick_gradle || true)"
[ -n "$GRADLE_BIN" ] || { echo "未找到 Gradle：请设置 GRADLE=/path/to/gradle，或安装 Gradle 8.13 并加入 PATH" >&2; exit 1; }
ms_ensure_local_properties
ms_ensure_keystore
GRADLE_OPTS="$(ms_gradle_opts)"
export GRADLE_OPTS

ARGS=(--no-daemon)
[ -n "${DEFAULT_SERVER:-}" ] && ARGS+=("-PDEFAULT_SERVER=$DEFAULT_SERVER")
TASKS=()
if [ "$RUN_TESTS" = 1 ]; then
  TASKS+=(:core:testDebugUnitTest :mobile:testDebugUnitTest :tv:testDebugUnitTest)
fi
TASKS+=(:mobile:assembleDebug :tv:assembleDebug)

echo "Gradle: $GRADLE_BIN"
echo "任务: ${TASKS[*]}"
"$GRADLE_BIN" "${ARGS[@]}" "${TASKS[@]}"

VERSION_NAME="$(grep -m1 "versionName" mobile/build.gradle | sed -E "s/.*versionName[[:space:]]*'([^']+)'.*/\1/")"
DIST="dist"
mkdir -p "$DIST"
MOBILE_OUT="$DIST/MetaStream-Mobile-${VERSION_NAME}-debug.apk"
TV_OUT="$DIST/MetaStream-TV-${VERSION_NAME}-debug.apk"
MOBILE_SRC="mobile/build/outputs/apk/debug/mobile-universal-debug.apk"
TV_SRC="tv/build/outputs/apk/debug/tv-universal-debug.apk"
[ -f "$MOBILE_SRC" ] || MOBILE_SRC="mobile/build/outputs/apk/debug/mobile-debug.apk"
[ -f "$TV_SRC" ] || TV_SRC="tv/build/outputs/apk/debug/tv-debug.apk"
cp -f "$MOBILE_SRC" "$MOBILE_OUT"
cp -f "$TV_SRC" "$TV_OUT"
echo ""
echo "Debug APK 已输出到 android/dist/："
ls -lh "$MOBILE_OUT" "$TV_OUT"
echo "版本: $VERSION_NAME  默认服务器: ${DEFAULT_SERVER:-(build.gradle 默认值)}"
