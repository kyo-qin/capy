#!/usr/bin/env bash
set -euo pipefail

# 解析脚本所在绝对目录，支持从任意路径调用
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PID_FILE="$SCRIPT_DIR/agent-app.pid"
JAR_FILE="$SCRIPT_DIR/target/agent-app.jar"
LOAD_PID_FILE="$SCRIPT_DIR/http-load.pid"
LOAD_SCRIPT="$SCRIPT_DIR/http-load.sh"

if [[ -f "$LOAD_PID_FILE" ]]; then
  LOAD_PID="$(tr -d '[:space:]' < "$LOAD_PID_FILE")"
  if [[ "$LOAD_PID" =~ ^[1-9][0-9]*$ ]]; then
    LOAD_COMMAND="$(ps -p "$LOAD_PID" -o command= 2>/dev/null || true)"
    if [[ "$LOAD_COMMAND" == "bash $LOAD_SCRIPT "* ]]; then
      kill "$LOAD_PID" 2>/dev/null || true
      echo "已停止 HTTP 请求循环（PID=${LOAD_PID}）。"
    fi
  fi
  rm -f "$LOAD_PID_FILE"
fi

TARGET_PID=""

if [[ -f "$PID_FILE" ]]; then
  CANDIDATE_PID="$(tr -d '[:space:]' < "$PID_FILE")"
  if [[ -n "$CANDIDATE_PID" ]] && kill -0 "$CANDIDATE_PID" 2>/dev/null; then
    TARGET_PID="$CANDIDATE_PID"
  fi
fi

# PID 文件缺失或已失效时，兜底按 JAR 绝对路径查找遗留进程
if [[ -z "$TARGET_PID" ]] && command -v pgrep >/dev/null 2>&1; then
  MATCHED_PIDS="$(pgrep -f "$JAR_FILE" || true)"
  if [[ -n "$MATCHED_PIDS" ]]; then
    TARGET_PID="$(printf '%s\n' "$MATCHED_PIDS" | head -n 1)"
  fi
fi

if [[ -z "$TARGET_PID" ]]; then
  rm -f "$PID_FILE"
  echo "agent-app 当前未运行。"
  exit 0
fi

echo "正在停止 agent-app (PID=$TARGET_PID)..."
kill "$TARGET_PID" 2>/dev/null || true

# 最多等待 5 秒优雅退出
for _ in {1..10}; do
  if ! kill -0 "$TARGET_PID" 2>/dev/null; then
    rm -f "$PID_FILE"
    echo "agent-app 已停止。"
    exit 0
  fi
  sleep 0.5
done

echo "优雅退出超时，发送 SIGKILL 强制终止 (PID=$TARGET_PID)..."
kill -9 "$TARGET_PID" 2>/dev/null || true
sleep 0.2
rm -f "$PID_FILE"
echo "agent-app 已强制停止。"
