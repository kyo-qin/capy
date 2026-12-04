#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PID_FILE="$SCRIPT_DIR/systool.pid"
JAR_FILE="$SCRIPT_DIR/target/systool.jar"

TARGET_PIDS=()

if [[ -f "$PID_FILE" ]]; then
  WRAPPER_PID="$(tr -d '[:space:]' < "$PID_FILE")"
  if [[ -n "$WRAPPER_PID" ]] && kill -0 "$WRAPPER_PID" 2>/dev/null; then
    if command -v pgrep >/dev/null 2>&1; then
      CHILD_PIDS="$(pgrep -P "$WRAPPER_PID" || true)"
      for cp in $CHILD_PIDS; do
        TARGET_PIDS+=("$cp")
      done
    fi
    TARGET_PIDS+=("$WRAPPER_PID")
  fi
fi

# 兜底按 JAR 绝对路径或相对启动命令查找正在运行的 systool.jar 进程
if [[ ${#TARGET_PIDS[@]} -eq 0 ]] && command -v pgrep >/dev/null 2>&1; then
  MATCHED="$(pgrep -f "$JAR_FILE" || true)"
  if [[ -z "$MATCHED" ]]; then
    MATCHED="$(pgrep -f "target/systool.jar" || true)"
  fi
  for mp in $MATCHED; do
    TARGET_PIDS+=("$mp")
  done
fi

if [[ ${#TARGET_PIDS[@]} -eq 0 ]]; then
  rm -f "$PID_FILE"
  echo "SysTool 当前未运行。"
  exit 0
fi

echo "正在停止 SysTool (PID: ${TARGET_PIDS[*]})..."
for p in "${TARGET_PIDS[@]}"; do
  kill "$p" 2>/dev/null || true
done

# 最多等待 5 秒优雅退出
for _ in {1..10}; do
  STILL_ALIVE=false
  for p in "${TARGET_PIDS[@]}"; do
    if kill -0 "$p" 2>/dev/null; then
      STILL_ALIVE=true
      break
    fi
  done
  if [[ "$STILL_ALIVE" == "false" ]]; then
    rm -f "$PID_FILE"
    echo "SysTool 已停止。"
    exit 0
  fi
  sleep 0.5
done

echo "优雅退出超时，发送 SIGKILL 强制终止..."
for p in "${TARGET_PIDS[@]}"; do
  kill -9 "$p" 2>/dev/null || true
done
sleep 0.2
rm -f "$PID_FILE"
echo "SysTool 已强制停止。"
