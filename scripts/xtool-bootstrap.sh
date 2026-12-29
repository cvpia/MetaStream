#!/usr/bin/env bash
set -euo pipefail

echo "========================================"
echo " MetaStream local iOS toolchain setup (xtool)"
echo "========================================"

if [ ! -f /etc/os-release ]; then
  echo "This script must be run inside a Linux (WSL) shell." >&2
  exit 1
fi
. /etc/os-release
echo "Distro: ${ID} ${VERSION_ID}"

if [ "${ID}" != "ubuntu" ]; then
  echo "WARNING: Tested on Ubuntu 22.04 / 24.04. Continuing on ${ID}..." >&2
fi

ARCH="$(uname -m)"
if [ "${ARCH}" != "x86_64" ] && [ "${ARCH}" != "aarch64" ]; then
  echo "Unsupported architecture: ${ARCH}" >&2
  exit 1
fi

echo "[1/4] Installing system packages..."
export DEBIAN_FRONTEND=noninteractive
sudo apt-get update
PKGS=(
  binutils binutils-gold git gnupg2 ca-certificates curl
  libc6-dev libcurl4-openssl-dev libedit2 libncurses-dev
  libpython3-dev libsqlite3-0 libxml2-dev libz3-dev
  pkg-config tzdata zip unzip zlib1g-dev xz-utils
  usbmuxd libimobiledevice-utils
)
if [ "${VERSION_ID}" = "24.04" ] || [ "${VERSION_ID}" = "26.04" ]; then
  PKGS+=(libgcc-13-dev libstdc++-13-dev)
  sudo apt-get install -y "${PKGS[@]}"
  sudo apt-get install -y libfuse2t64 || sudo apt-get install -y libfuse2 || true
else
  PKGS+=(libgcc-11-dev libstdc++-11-dev)
  sudo apt-get install -y "${PKGS[@]}"
  sudo apt-get install -y libfuse2 || true
fi

echo "[2/4] Installing Swift 6.4.4 toolchain..."
if command -v swift >/dev/null 2>&1 && swift --version 2>/dev/null | grep -q "6\.4"; then
  echo "Swift 6.4 already installed:"
  swift --version
else
  case "${VERSION_ID}" in
    24.04) SWIFT_PKG="swift-6.4.4-RELEASE-ubuntu24.04" ;;
    22.04) SWIFT_PKG="swift-6.4.4-RELEASE-ubuntu22.04" ;;
    *)
      echo "Unsupported Ubuntu version ${VERSION_ID} for prebuilt Swift 6.4.4 tarball."
      echo "If you are on Ubuntu 26.04 or Debian, please tell the assistant."
      exit 1
      ;;
  esac
  SWIFT_URL="https://download.swift.org/swift-6.4.4-release/ubuntu${VERSION_ID/./}/swift-6.4.4-RELEASE/${SWIFT_PKG}.tar.gz"
  mkdir -p /tmp/swift-install
  echo "Downloading ${SWIFT_URL} (~1.1 GB)..."
  curl -fL --retry 5 -C - "${SWIFT_URL}" -o /tmp/swift-install/swift.tar.gz
  echo "Extracting Swift..."
  rm -rf /tmp/swift-install/extracted
  mkdir -p /tmp/swift-install/extracted
  tar -xzf /tmp/swift-install/swift.tar.gz -C /tmp/swift-install/extracted
  SRC_USR="$(find /tmp/swift-install/extracted -maxdepth 2 -type d -name usr | head -1)"
  if [ -z "${SRC_USR}" ]; then
    echo "Could not locate usr/ directory inside Swift archive" >&2
    exit 1
  fi
  sudo cp -a "${SRC_USR}/." /usr/local/
  rm -rf /tmp/swift-install/extracted /tmp/swift-install/swift.tar.gz
  hash -r
  swift --version
fi

echo "[3/4] Installing xtool 1.27.0..."
XTOOL_URL="https://github.com/xtool-org/xtool/releases/download/1.27.0/xtool-${ARCH}.AppImage"
TMP_XTOOL="/tmp/xtool.AppImage"
curl -fL --retry 5 -C - "${XTOOL_URL}" -o "${TMP_XTOOL}"
chmod +x "${TMP_XTOOL}"

# Try running AppImage directly (needs FUSE); fall back to extraction if FUSE unavailable.
if sudo cp "${TMP_XTOOL}" /usr/local/bin/xtool && sudo chmod +x /usr/local/bin/xtool && /usr/local/bin/xtool --help >/dev/null 2>&1; then
  echo "xtool AppImage runs natively."
else
  echo "FUSE not available or AppImage failed directly; extracting to /opt/xtool..."
  sudo rm -rf /opt/xtool
  sudo mkdir -p /opt/xtool
  (cd /tmp && "${TMP_XTOOL}" --appimage-extract >/dev/null)
  sudo cp -a /tmp/squashfs-root/. /opt/xtool/
  sudo tee /usr/local/bin/xtool >/dev/null <<'EOF'
#!/usr/bin/env bash
exec /opt/xtool/AppRun "$@"
EOF
  sudo chmod +x /usr/local/bin/xtool
  rm -rf /tmp/squashfs-root
fi
rm -f "${TMP_XTOOL}"

echo "[4/4] Verifying tools..."
swift --version
xtool --help | head -n 12

cat <<'EOF'

========================================
 Base toolchain ready!
 Next step (no Apple login to xtool needed):
   xtool sdk install --slim /mnt/e/MetaStream/.workbuddy/tmp/Xcode.xip
========================================
EOF
