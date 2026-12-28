#!/usr/bin/env bash
# 构建 MetaStream 原生 Android 双端 Release APK（手机端 + TV 端），输出到 dist/release-<版本>/android/。
#
# 用法：
#   bash android/build-release.sh               # 默认先跑 :core/:mobile/:tv 单元测试，再构建 release APK
#   bash android/build-release.sh --skip-tests  # 跳过单元测试直接构建
#   DEFAULT_SERVER=http://192.168.1.10:8080 bash android/build-release.sh
#   PROXY=http://127.0.0.1:7890 bash android/build-release.sh
#   OUT_DIR=/path/to/out bash android/build-release.sh
#
# 说明：
#   - 发布目录版本号取自仓库根目录 VERSION；APK 内部 versionName/versionCode 见 android/mobile|tv/build.gradle
#   - 默认使用 android/debug.keystore 签名以便直接安装；正式分发请在 build.gradle 的 signingConfigs.release 替换为自己的 keystore
#   - 环境变量 GRADLE / PROXY / ANDROID_HOME 含义同 build.sh
set -euo pipefail
cd "$(dirname "$0")"
ROOT="$(cd .. && pwd)"
# shellcheck source=gradle-common.sh
. ./gradle-common.sh

RUN_TESTS=1
for arg in "$@"; do
  case "$arg" in
    --skip-tests) RUN_TESTS=0 ;;
    --test) RUN_TESTS=1 ;;
    -h|--help) sed -n '2,18p' "$0"; exit 0 ;;
    *) echo "未知参数: $arg（可用: --skip-tests / --test / --help）" >&2; exit 1 ;;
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
TASKS+=(:mobile:assembleRelease :tv:assembleRelease)

echo "Gradle: $GRADLE_BIN"
echo "任务: ${TASKS[*]}"
"$GRADLE_BIN" "${ARGS[@]}" "${TASKS[@]}"

APP_VERSION="$(tr -d '[:space:]' < "$ROOT/VERSION" 2>/dev/null || true)"
[ -n "$APP_VERSION" ] || APP_VERSION="$(grep -m1 "versionName" mobile/build.gradle | sed -E "s/.*versionName[[:space:]]*'([^']+)'.*/\1/")"
OUT_DIR="${OUT_DIR:-$ROOT/dist/release-${APP_VERSION}/android}"
rm -rf "$OUT_DIR"
mkdir -p "$OUT_DIR"

copy_apis() {
  local mod="$1" label="$2" dir="$1/build/outputs/apk/release" f base abi
  shopt -s nullglob
  for f in "$dir/${mod}-"*-release.apk; do
    base="$(basename "$f" .apk)"       # e.g. mobile-arm64-v8a-release
    abi="${base#${mod}-}"              # arm64-v8a | universal
    abi="${abi%-release}"
    cp -f "$f" "$OUT_DIR/MetaStream-${label}-${APP_VERSION}-${abi}.apk"
  done
  shopt -u nullglob
  if ! ls "$OUT_DIR/MetaStream-${label}-${APP_VERSION}-"*.apk >/dev/null 2>&1; then
    cp -f "$dir/${mod}-release.apk" "$OUT_DIR/MetaStream-${label}-${APP_VERSION}-universal.apk"
  fi
}
copy_apis mobile Mobile
copy_apis tv TV
(
  cd "$OUT_DIR"
  rm -f SHA256SUMS.txt
  sha256sum ./*.apk > SHA256SUMS.txt
)
echo ""
echo "Release APK 已输出到：$OUT_DIR"
ls -lh "$OUT_DIR"
echo "默认服务器: ${DEFAULT_SERVER:-(build.gradle 默认值)}"
