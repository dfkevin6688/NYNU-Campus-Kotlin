#!/usr/bin/env bash
# 健康检查：存活（/healthz）+ 数据库就绪（/readyz）。可用于 systemd/cron/监控探针。
# 用法：deploy/healthcheck.sh [base_url，默认 http://127.0.0.1:8790]
set -euo pipefail
BASE="${1:-http://127.0.0.1:8790}"
for path in /healthz /readyz; do
  body="$(curl -fsS --max-time 3 "$BASE$path")"
  echo "$path -> $body"
done
