#!/usr/bin/env bash
# 独立校验一个 Go 备份目录（数据库、媒体、SHA-256 与关联关系）。
# 用法：deploy/verify-backup.sh <备份目录>
set -euo pipefail

if [ "$#" -ne 1 ]; then
  echo "usage: $0 <backup_dir>" >&2
  exit 2
fi
DIR="$1"
if [ -z "$DIR" ]; then
  echo "backup directory must not be empty" >&2
  exit 2
fi

SCRIPT_DIR="$(cd -- "$(dirname -- "$0")" && pwd)"
if [ -n "${NYNU_BACKUP_BIN:-}" ]; then
  BIN="$NYNU_BACKUP_BIN"
elif [ -x "$SCRIPT_DIR/nynu-campus-backup" ]; then
  BIN="$SCRIPT_DIR/nynu-campus-backup"
elif [ -x "$SCRIPT_DIR/../dist/linux-amd64/nynu-campus-backup" ]; then
  BIN="$SCRIPT_DIR/../dist/linux-amd64/nynu-campus-backup"
else
  BIN="$(command -v nynu-campus-backup || true)"
fi
if [ -z "${BIN:-}" ] || [ ! -x "$BIN" ]; then
  echo "nynu-campus-backup not found; build it or set NYNU_BACKUP_BIN" >&2
  exit 1
fi
exec "$BIN" verify --dir "$DIR"
