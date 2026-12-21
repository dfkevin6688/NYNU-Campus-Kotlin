#!/usr/bin/env bash
# 一致性备份 Go 服务端的 SQLite 数据库与媒体目录。
# 用法：deploy/backup.sh <源数据库> <源媒体目录> <备份输出父目录>
# 二进制查找顺序：NYNU_BACKUP_BIN，脚本同目录，dist/linux-amd64/，PATH。
set -euo pipefail

if [ "$#" -ne 3 ]; then
  echo "usage: $0 <db> <cat_dir> <output_parent_dir>" >&2
  exit 2
fi
DB="$1"; CATS="$2"; OUT="$3"
for value in "$DB" "$CATS" "$OUT"; do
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

mkdir -p -- "$OUT"
exec "$BIN" backup --db "$DB" --cat-dir "$CATS" --out "$OUT"
