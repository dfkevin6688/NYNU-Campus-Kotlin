#!/usr/bin/env bash
# 在线备份 Go 后端 SQLite 数据库 + 照片目录（一致性快照 + 全量校验 + 清单）。
# 用法：deploy/backup.sh <db路径> <cat目录> <备份输出目录>
# 说明：
#   - 先复制不可变媒体文件，再对数据库执行 VACUUM INTO 一致性快照，随后校验
#     完整性、原图 SHA-256、封面/待审派生图、关联关系；任一步失败立即非零退出。
#   - 只有全部校验通过才把 .partial 目录原子重命名为 backup-<时间戳>；
#     失败不会留下冒充成功的备份。
#   - 备份二进制位置：$NYNU_BACKUP_BIN，或脚本同目录，或 PATH 中的 nynu-campus-backup。
set -euo pipefail

DB="${1:?db path}"; CATS="${2:?cat dir}"; OUT="${3:?output dir}"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
if [ -n "${NYNU_BACKUP_BIN:-}" ]; then
  BIN="$NYNU_BACKUP_BIN"
elif [ -x "$SCRIPT_DIR/nynu-campus-backup" ]; then
  BIN="$SCRIPT_DIR/nynu-campus-backup"
elif [ -x "$SCRIPT_DIR/../dist/linux-amd64/nynu-campus-backup" ]; then
  BIN="$SCRIPT_DIR/../dist/linux-amd64/nynu-campus-backup"
elif command -v nynu-campus-backup >/dev/null 2>&1; then
  BIN="$(command -v nynu-campus-backup)"
else
  echo "nynu-campus-backup binary not found (set NYNU_BACKUP_BIN)" >&2
  exit 1
fi

mkdir -p "$OUT"
exec "$BIN" backup --db "$DB" --cat-dir "$CATS" --out "$OUT"
