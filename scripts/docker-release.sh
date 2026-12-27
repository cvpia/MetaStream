#!/usr/bin/env bash
# MetaStream Docker 自动版本打包与推送脚本
#
# 每次执行自动递增版本号（默认 patch：0.3.0 -> 0.3.1），同步写入：
#   - VERSION（版本唯一来源）
#   - internal/server/version.go（go build 默认版本）
# 并通过 -ldflags 把版本号编译进二进制、「关于」页面展示的也是该版本。
# 镜像同时打上 xxoo520zls/metastream:<版本号> 和 :latest 两个标签并推送 Docker Hub。
#
# 用法：
#   bash scripts/docker-release.sh                 # 递增 patch -> 构建 -> 推送 :版本号 和 :latest
#   bash scripts/docker-release.sh --minor         # 递增次版本号（0.3.1 -> 0.4.0）
#   bash scripts/docker-release.sh --version 1.0.0 # 指定版本号
#   bash scripts/docker-release.sh --build-only    # 只自动升版本并打包镜像，不推送
#   bash scripts/docker-release.sh --no-bump       # 使用当前 VERSION 重新打包（不递增）
#   bash scripts/docker-release.sh --full          # 用完整多阶段 Dockerfile 构建（需拉取 golang 基础镜像）
#
# 默认走本地 Go 交叉编译 Linux 静态二进制 + Dockerfile.prebuilt 增量打包（复用现有运行时镜像层），
# 避免 C 盘爆满时拉取/解压 golang 基础镜像失败。Windows Git Bash 与 Linux/macOS 均可运行。
set -euo pipefail

export MSYS_NO_PATHCONV=1
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

IMAGE="${IMAGE:-xxoo520zls/metastream}"
BASE_IMAGE="${BASE_IMAGE:-xxoo520zls/metastream:latest}"
PART="patch"
BUMP=1
PUSH=1
FULL=0
SKIP_TESTS=0
EXPLICIT_VER=""

while [ $# -gt 0 ]; do
  case "$1" in
    --major) PART="major"; shift ;;
    --minor) PART="minor"; shift ;;
    --patch) PART="patch"; shift ;;
    --version) EXPLICIT_VER="${2:-}"; [ -n "$EXPLICIT_VER" ] || { echo "--version 需要参数"; exit 2; }; shift 2 ;;
    --no-bump) BUMP=0; shift ;;
    --build-only|--no-push) PUSH=0; shift ;;
    --full) FULL=1; shift ;;
    --image) IMAGE="${2:-}"; shift 2 ;;
    --base-image) BASE_IMAGE="${2:-}"; shift 2 ;;
    --skip-tests) SKIP_TESTS=1; shift ;;
    -h|--help) sed -n '1,25p' "$0"; exit 0 ;;
    *) echo "未知参数: $1（用 --help 查看用法）"; exit 2 ;;
  esac
done

# 定位 Go（支持 PATH 或本机 Windows 安装路径）
find_go() {
  if [ -n "${GO:-}" ] && command -v "$GO" >/dev/null 2>&1; then echo "$GO"; return; fi
  if command -v go >/dev/null 2>&1; then command -v go; return; fi
  for g in \
    "/c/Users/$USERNAME/tools/go/bin/go.exe" \
    /c/Users/*/tools/go/bin/go.exe \
    /c/Users/*/sdk/go-toolchain/go/bin/go.exe \
    "/c/Program Files/Go/bin/go.exe"; do
    if [ -x "$g" ]; then echo "$g"; return; fi
  done
  return 1
}
GO_BIN="$(find_go)" || { echo "找不到 Go 工具链，请把 go 加入 PATH 或设置 GO=/path/to/go"; exit 1; }
export PATH="$(dirname "$GO_BIN"):$PATH"
export GOPROXY="${GOPROXY:-https://goproxy.cn,direct}"
export CGO_ENABLED=0

CUR_VER="$(tr -d ' \r\n' < VERSION 2>/dev/null || echo "0.0.0")"
if [ -n "$EXPLICIT_VER" ]; then
  NEW_VER="${EXPLICIT_VER#v}"
elif [ "$BUMP" -eq 0 ]; then
  NEW_VER="$CUR_VER"
else
  if [[ ! "$CUR_VER" =~ ^([0-9]+)\.([0-9]+)\.([0-9]+)$ ]]; then
    echo "VERSION 内容不是合法语义版本号: $CUR_VER"; exit 1
  fi
  MA="${BASH_REMATCH[1]}"; MI="${BASH_REMATCH[2]}"; PA="${BASH_REMATCH[3]}"
  case "$PART" in
    major) MA=$((MA + 1)); MI=0; PA=0 ;;
    minor) MI=$((MI + 1)); PA=0 ;;
    patch) PA=$((PA + 1)) ;;
  esac
  NEW_VER="$MA.$MI.$PA"
fi
[[ "$NEW_VER" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "非法版本号: $NEW_VER"; exit 1; }

echo "=========================================="
echo " MetaStream 镜像发布  $CUR_VER -> $NEW_VER"
echo " 仓库: $IMAGE   模式: $([ "$FULL" -eq 1 ] && echo full-Dockerfile || echo prebuilt-cross)   推送: $PUSH"
echo "=========================================="

echo "==> [1/5] 写入版本文件"
printf '%s\n' "$NEW_VER" > VERSION
cat > internal/server/version.go <<EOF
package server

// Version is the application version. Overridden at build time via -ldflags "-X meta/internal/server.Version=...".
var Version = "$NEW_VER"
EOF

if [ "$SKIP_TESTS" -eq 0 ]; then
  echo "==> [2/5] 运行 go vet / go test"
  "$GO_BIN" vet ./...
  "$GO_BIN" test ./...
else
  echo "==> [2/5] 跳过测试（--skip-tests）"
fi

if [ "$FULL" -eq 1 ]; then
  echo "==> [3/5] 完整 Dockerfile 构建"
  DOCKER_BUILDKIT="${DOCKER_BUILDKIT:-0}" docker build \
    --build-arg "VERSION=$NEW_VER" \
    --build-arg "GOPROXY=$GOPROXY" \
    -t "$IMAGE:$NEW_VER" -t "$IMAGE:latest" \
    -f Dockerfile .
else
  echo "==> [3/5] 交叉编译 Linux 静态二进制"
  mkdir -p dist
  CGO_ENABLED=0 GOOS=linux GOARCH=amd64 "$GO_BIN" build -trimpath \
    -ldflags="-s -w -X meta/internal/server.Version=$NEW_VER" \
    -o dist/meta-linux-amd64 .
  ls -lh dist/meta-linux-amd64
  echo "==> [4/5] 打包运行时镜像（基础层 $BASE_IMAGE）"
  DOCKER_BUILDKIT="${DOCKER_BUILDKIT:-0}" docker build \
    --build-arg "BASE_IMAGE=$BASE_IMAGE" \
    --build-arg "VERSION=$NEW_VER" \
    -t "$IMAGE:$NEW_VER" -t "$IMAGE:latest" \
    -f Dockerfile.prebuilt .
fi

if [ "$PUSH" -eq 1 ]; then
  echo "==> 推送 $IMAGE:$NEW_VER 与 $IMAGE:latest 到 Docker Hub"
  docker push "$IMAGE:$NEW_VER"
  docker push "$IMAGE:latest"
else
  echo "==> [5/5] 按参数仅打包不推送（--build-only）"
fi

echo "------------------------------------------"
echo "完成：MetaStream v$NEW_VER"
docker image inspect "$IMAGE:$NEW_VER" --format '镜像 ID: {{.Id}}   版本标签: {{.Config.Labels}}'
if [ "$PUSH" -eq 1 ]; then
  docker inspect --format '远端摘要: {{json .RepoDigests}}' "$IMAGE:$NEW_VER"
  echo "NAS 更新：docker compose pull && docker compose up -d"
fi
