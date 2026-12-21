#!/usr/bin/env bash
# 将已校验的备份恢复到全新的数据库路径与媒体目录；不覆盖已有目标。
# 用法：deploy/restore.sh <备份目录> <新数据库路径> <新媒体目录>
set -euo pipefail

if [ "$#" -ne 3 ]; then
  echo "usage: $0 <backup_dir> <new_db_path> <new_cat_dir>" >&2
  exit 2
fi
DIR="$1"; TO_DB="$2"; TO_CATS="$3"
for value in "$DIR" "$TO_DB" "$TO_CATS"; do
  if [ -z "$value" ]; then
    echo "arguments must not be empty" >&2
    exit 2
  fi
done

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
exec "$BIN" restore --dir "$DIR" --to-db "$TO_DB" --to-cat-dir "$TO_CATS"
