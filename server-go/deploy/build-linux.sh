#!/usr/bin/env bash
# 构建南师一览 Go 服务端的 Linux 纯 Go 产物（静态 WebP 后端，无 CGO、无系统 libwebp 依赖）。
# 用法：bash deploy/build-linux.sh [版本号，默认 dev；仅允许字母、数字、点、下划线、加号、短横线]
# 环境变量：NYNU_BUILD_OUT=<输出目录>，默认 dist/linux-amd64（相对 server-go/）。
set -euo pipefail

if [ "$#" -gt 1 ]; then
  echo "usage: $0 [version]" >&2
  exit 2
fi
VERSION="${1:-dev}"
case "$VERSION" in
  ""|*[!A-Za-z0-9._+-]*)
    echo "invalid version: use only letters, digits, dot, underscore, plus or hyphen" >&2
    exit 2
    ;;
esac

SCRIPT_DIR="$(cd -- "$(dirname -- "$0")" && pwd)"
cd -- "$SCRIPT_DIR/.."
OUT="${NYNU_BUILD_OUT:-dist/linux-amd64}"
case "$OUT" in
  ""|"/"|"."|"..")
    echo "refuse unsafe or empty NYNU_BUILD_OUT: '$OUT'" >&2
    exit 2
    ;;
esac
if ! command -v go >/dev/null 2>&1; then
  echo "go toolchain not found in PATH" >&2
  exit 1
fi

export CGO_ENABLED=0
export GOOS="${GOOS:-linux}"
export GOARCH="${GOARCH:-amd64}"
mkdir -p -- "$OUT"

build_one() {
  local name="$1" pkg="$2"
  go build -trimpath -tags nodynamic -ldflags "-s -w -X main.version=${VERSION}" \
    -o "$OUT/$name" "$pkg"
  chmod 0755 -- "$OUT/$name"
}
build_one nynu-campus ./cmd/campus
build_one nynu-campus-migrate ./cmd/migrate
build_one nynu-campus-backup ./cmd/backup
build_one nynu-campus-seed ./cmd/seed
build_one nynu-campus-quizpublish ./cmd/quizpublish

{
  echo "version=${VERSION}"
  echo "goos=${GOOS}"
  echo "goarch=${GOARCH}"
  echo "cgo_enabled=${CGO_ENABLED}"
  echo "build_tags=nodynamic"
  echo "webp=pure-go"
  echo "go_version=$(go version | awk '{print $3}')"
} > "$OUT/build-info.txt"
printf '%s\n' "$VERSION" > "$OUT/version.txt"
(
  cd -- "$OUT"
  sha256sum nynu-campus nynu-campus-migrate nynu-campus-backup nynu-campus-seed nynu-campus-quizpublish > SHA256SUMS
)

echo "built version=${VERSION} os=${GOOS} arch=${GOARCH} into ${OUT} (CGO_ENABLED=0, -tags nodynamic)"
ls -l -- "$OUT/nynu-campus" "$OUT/nynu-campus-migrate" "$OUT/nynu-campus-backup" "$OUT/nynu-campus-seed" "$OUT/nynu-campus-quizpublish" "$OUT/SHA256SUMS" "$OUT/build-info.txt"
