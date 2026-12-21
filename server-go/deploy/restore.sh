#!/usr/bin/env bash
# 从备份目录恢复到全新的数据库路径与照片目录（目标必须不存在；失败不留残留）。
# 用法：deploy/restore.sh <备份目录> <目标db路径> <目标cat目录>
# 恢复前会再次完整校验备份；恢复后对暂存目录做二次校验，通过后原子发布。
set -euo pipefail
DIR="${1:?backup dir}"; TO_DB="${2:?target db}"; TO_CATS="${3:?target cat dir}"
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
exec "$BIN" restore --dir "$DIR" --to-db "$TO_DB" --to-cat-dir "$TO_CATS"
