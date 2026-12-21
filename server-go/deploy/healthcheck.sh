#!/usr/bin/env bash
# 健康检查：/healthz 为进程存活，/readyz 会实际检查数据库可读。
# 用法：deploy/healthcheck.sh [http://127.0.0.1:8790]
set -euo pipefail

if [ "$#" -gt 1 ]; then
  echo "usage: $0 [base_url]" >&2
  exit 2
fi
BASE="${1:-http://127.0.0.1:8790}"
case "$BASE" in
  http://*|https://*) ;;
  *) echo "base_url must start with http:// or https://" >&2; exit 2 ;;
esac
if ! command -v curl >/dev/null 2>&1; then
  echo "curl not found in PATH" >&2
  exit 1
fi
for path in /healthz /readyz; do
  body="$(curl -fsS --max-time 3 -- "$BASE$path")"
  printf '%s -> %s\n' "$path" "$body"
done
