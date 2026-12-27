#!/usr/bin/env bash
# 一键构建手机版与 TV 版的 universal + 各 ABI 分包，输出到 dist/release-<版本>/android/
#
# 注意：MetaStream 安卓端是纯 Java WebView 壳，本身不含原生代码，universal 包可在任何
# Android 6.0+（minSdk 23）支持的 CPU 上运行。ABI 分包会打入对应架构的无依赖 ELF 标记
# 库（App 从不加载它），使 PackageManager 按 ABI 过滤安装；ARMv5/v6 老盒子若系统低于
# Android 6.0 仍无法安装 armeabi 分包。
#
# ABI 标记库用 Zig cc 交叉编译（免下载庞大 NDK）。可用 ZIG_BIN 或 ZIG_PYTHONPATH 指定。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

APP_VERSION="${APP_VERSION:-1.0.5}"
SERVER_VERSION="$(tr -d '[:space:]' < VERSION)"
OUT_DIR="${OUT_DIR:-$ROOT/dist/release-${SERVER_VERSION}}"
APK_OUT="$OUT_DIR/android"
MARKER_DIR="$OUT_DIR/.abi-markers"
mkdir -p "$APK_OUT" "$MARKER_DIR" "$OUT_DIR/.zig-cache" "$OUT_DIR/.zig-tmp"
export ZIG_GLOBAL_CACHE_DIR="$OUT_DIR/.zig-cache/global"
export ZIG_LOCAL_CACHE_DIR="$OUT_DIR/.zig-cache/local"
export TMP="$OUT_DIR/.zig-tmp" TEMP="$OUT_DIR/.zig-tmp" TMPDIR="$OUT_DIR/.zig-tmp"

if [ -n "${ZIG_BIN:-}" ]; then
  ZIG=("$ZIG_BIN")
elif [ -n "${ZIG_PYTHONPATH:-}" ]; then
  ZIG=(env "PYTHONPATH=$ZIG_PYTHONPATH" python -m ziglang)
elif python -c 'import ziglang' >/dev/null 2>&1; then
  ZIG=(python -m ziglang)
else
  echo "未找到 Zig：请设置 ZIG_BIN=/path/to/zig 或 ZIG_PYTHONPATH=/path/to/python-ziglang" >&2
  exit 1
fi

echo "生成无依赖 ELF ABI 标记库…"
printf 'int metastream_abi_marker(void) { return 1; }\n' > "$MARKER_DIR/marker.c"
build_marker() {
  local abi="$1"; shift
  if [ ! -f "$MARKER_DIR/$abi.so" ]; then
    "${ZIG[@]}" cc "$@" -shared -nostdlib -fno-stack-protector -Wl,--strip-all -O2 \
      "$MARKER_DIR/marker.c" -o "$MARKER_DIR/$abi.so"
  fi
}
build_marker armeabi      -target arm-linux-musleabi     -mcpu=arm926ej_s
build_marker armeabi-v7a  -target arm-linux-musleabihf   -mcpu=cortex_a9
build_marker arm64-v8a    -target aarch64-linux-musl
build_marker x86          -target x86-linux-musl
build_marker x86_64       -target x86_64-linux-musl

build_one() {
  local mode="$1" abi="$2" label="$3" out="$4"
  echo ""
  echo "=== 构建 $label ($mode / $abi) ==="
  (cd android && APP_MODE="$mode" ABI="$abi" ABI_MARKER_DIR="$MARKER_DIR" \
    APP_VERSION="$APP_VERSION" VERSION_NAME="$APP_VERSION" OUT="$out" \
    SERVER_URL="${SERVER_URL:-http://192.168.31.178:8080}" bash build.sh)
}

build_one mobile universal "手机版全兼容包" "$APK_OUT/MetaStream-Android-${APP_VERSION}-universal.apk"
for abi in arm64-v8a armeabi-v7a armeabi x86 x86_64; do
  build_one mobile "$abi" "手机版 $abi" "$APK_OUT/MetaStream-Android-${APP_VERSION}-${abi}.apk"
done

build_one tv universal "TV 版全兼容包" "$APK_OUT/MetaStream-TV-${APP_VERSION}-universal.apk"
for abi in armeabi armeabi-v7a arm64-v8a; do
  build_one tv "$abi" "TV 版 $abi" "$APK_OUT/MetaStream-TV-${APP_VERSION}-${abi}.apk"
done

(cd "$APK_OUT" && sha256sum ./*.apk > SHA256SUMS.txt)
echo ""
echo "全部 APK 构建完成：$APK_OUT"
