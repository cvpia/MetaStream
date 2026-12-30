#!/usr/bin/env bash
# Fetch ffmpeg.exe / ffprobe.exe into internal/media/bundled/ for Windows builds.
# These binaries are embedded into meta.exe by internal/media/bundled_windows.go.
#
# Must use a FULL gpl build (npmmirror ffmpeg-builds mirror of static builds):
# the gyan "essentials" and npm @ffmpeg-installer builds lack libplacebo (needed
# for HDR / Dolby Vision tone mapping) and have outdated audio demuxers/decoders.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
dest="$root/internal/media/bundled"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$dest"

FFMPEG_VER="${FFMPEG_VER:-9.1.0}"
PKG="ffmpeg-${FFMPEG_VER}-win32-x64-gpl.tar.xz"
DEFAULT_URL="https://registry.npmmirror.com/-/binary/ffmpeg-builds/v${FFMPEG_VER}/${PKG}"
PKG_URL="${FFMPEG_PKG_URL:-$DEFAULT_URL}"

echo "==> fetching $PKG"
if [ -n "${FFMPEG_ARCHIVE:-}" ] && [ -f "$FFMPEG_ARCHIVE" ]; then
  cp "$FFMPEG_ARCHIVE" "$tmp/ffmpeg.tar.xz"
else
  curl -fSL -m 600 --retry 2 -o "$tmp/ffmpeg.tar.xz" "$PKG_URL"
fi

python - "$tmp/ffmpeg.tar.xz" "$dest" <<'PY'
import gzip
import os
import sys
import tarfile

archive, dest = sys.argv[1], sys.argv[2]
found = set()
with tarfile.open(archive, "r:xz") as tf:
    for m in tf.getmembers():
        norm = m.name.replace("\\", "/")
        base = os.path.basename(norm)
        if base in ("ffmpeg.exe", "ffprobe.exe") and "/bin/" in norm and not m.issym():
            out = os.path.join(dest, base)
            src = tf.extractfile(m)
            with open(out, "wb") as f:
                while True:
                    chunk = src.read(1 << 20)
                    if not chunk:
                        break
                    f.write(chunk)
            found.add(base)
if found != {"ffmpeg.exe", "ffprobe.exe"}:
    raise SystemExit(f"archive missing binaries, extracted only: {sorted(found)}")
for base in ("ffmpeg.exe", "ffprobe.exe"):
    src = os.path.join(dest, base)
    with open(src, "rb") as fi, gzip.open(src + ".gz", "wb", compresslevel=6) as fo:
        while True:
            chunk = fi.read(1 << 20)
            if not chunk:
                break
            fo.write(chunk)
PY

ls -lh "$dest/ffmpeg.exe.gz" "$dest/ffprobe.exe.gz"
# 仅 Windows 主机可直接执行校验；Linux/macOS 交叉编译 Windows 包时跳过执行。
case "$(uname -s 2>/dev/null || echo unknown)" in
  MINGW*|MSYS*|CYGWIN*)
    chmod +x "$dest/ffmpeg.exe" "$dest/ffprobe.exe"
    "$dest/ffmpeg.exe" -hide_banner -version | head -1
    "$dest/ffprobe.exe" -hide_banner -version | head -1
    "$dest/ffmpeg.exe" -hide_banner -filters | grep -E "libplacebo|zscale" >/dev/null || {
      echo "error: downloaded ffmpeg lacks libplacebo/zscale" >&2
      exit 1
    }
    ;;
  *)
    echo "non-Windows host: skip executing Windows ffmpeg/ffprobe binaries"
    ;;
esac
