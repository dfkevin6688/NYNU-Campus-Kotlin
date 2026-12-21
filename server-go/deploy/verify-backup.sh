#!/usr/bin/env bash
# 独立校验一个备份目录（清单、数据库 integrity_check、原图数量/大小/SHA-256、关联一致性、封面与派生图）。
# 用法：deploy/verify-backup.sh <备份目录>
set -euo pipefail
DIR="${1:?backup dir}"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
if [ -n "${NYNU_BACKUP_BIN:-}" ]; then
  BIN="$NYNU_BACKUP_BIN"
elif [ -x "$SCRIPT_DIR/nynu-campus-backup" ]; then
  BIN="$SCRIPT_DIR/nynu-campus-backup"
elif [ -x "$SCRIPT_DIR/../dist/linux-amd64/nynu-campus-backup" ]; then
  BIN="$SCRIPT_DIR/../dist/linux-amd64/nynu-campus-backup"
else
  BIN="$(command -v nynu-campus-backup)"
fi
exec "$BIN" verify --dir "$DIR"
