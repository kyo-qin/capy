#!/usr/bin/env bash
set -euo pipefail

BASE_URL="$1"
FAILURES=0

while true; do
  for path in /api/fast /api/fast /api/fast /api/slow; do
    timestamp="$(date '+%H:%M:%S')"
    if result="$(curl --silent --show-error --fail --noproxy '*' --max-time 3 \
        --output /dev/null --write-out '%{http_code} %{time_total}s' "$BASE_URL$path" 2>&1)"; then
      printf '%s GET %s %s\n' "$timestamp" "$path" "$result"
      FAILURES=0
    else
      printf '%s GET %s 失败：%s\n' "$timestamp" "$path" "$result" >&2
      FAILURES=$((FAILURES + 1))
      if [[ "$FAILURES" -ge 8 ]]; then
        exit 1
      fi
    fi
  done
  sleep 0.8
done
