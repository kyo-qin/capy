#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# 优先使用外部传入的环境变量；其次自动加载同目录下的 .env.local（已被 .gitignore 忽略）
_EXT_AI_URL="${CAPY_AI_URL:-${SYSTOOL_AI_URL-}}"
_EXT_AI_KEY="${CAPY_AI_KEY:-${SYSTOOL_AI_KEY-}}"
_EXT_AI_MODEL="${CAPY_AI_MODEL:-${SYSTOOL_AI_MODEL-}}"

if [[ -f "$SCRIPT_DIR/.env.local" ]]; then
  set -a
  # shellcheck disable=SC1091
  source "$SCRIPT_DIR/.env.local"
  set +a
fi

[[ -n "$_EXT_AI_URL" ]] && CAPY_AI_URL="$_EXT_AI_URL"
[[ -n "$_EXT_AI_KEY" ]] && CAPY_AI_KEY="$_EXT_AI_KEY"
[[ -n "$_EXT_AI_MODEL" ]] && CAPY_AI_MODEL="$_EXT_AI_MODEL"

# ==================== AI 接口配置区（推荐写入 .env.local） ====================
# OpenAI Chat Completions 兼容接口地址（默认使用 DeepSeek 公网地址），兼容旧 SYSTOOL_AI_* 变量
AI_API_URL="${CAPY_AI_URL:-${SYSTOOL_AI_URL:-https://api.deepseek.com/v1/chat/completions}}"
# 请在 .env.local 或此处填写 API Key（例如: sk-xxxxxxxx），或启动前 export CAPY_AI_KEY="..."
AI_API_KEY="${CAPY_AI_KEY:-${SYSTOOL_AI_KEY:-}}"
# 默认模型名称（DeepSeek 常用: deepseek-chat / deepseek-reasoner）
AI_MODEL="${CAPY_AI_MODEL:-${SYSTOOL_AI_MODEL:-deepseek-chat}}"
# ==============================================================================

PID_FILE="$SCRIPT_DIR/capy.pid"
JAR_FILE="$SCRIPT_DIR/target/capy.jar"

FORCE_BUILD=false
APP_ARGS=()
for arg in "$@"; do
  case "$arg" in
    --build)
      FORCE_BUILD=true
      ;;
    *)
      APP_ARGS+=("$arg")
      ;;
  esac
done

# 若已有通过本脚本运行的实例，提示先停止或直接退出
if [[ -f "$PID_FILE" ]]; then
  EXISTING_PID="$(tr -d '[:space:]' < "$PID_FILE")"
  if [[ -n "$EXISTING_PID" ]] && kill -0 "$EXISTING_PID" 2>/dev/null; then
    echo "Capy 已在运行中 (PID=$EXISTING_PID)。如需关闭请执行: $SCRIPT_DIR/stop.sh"
    exit 1
  fi
  rm -f "$PID_FILE"
fi

if [[ "$FORCE_BUILD" == "true" ]] || [[ ! -f "$JAR_FILE" ]]; then
  echo "正在编译打包 Capy..."
  (cd "$SCRIPT_DIR" && mvn -q clean package -DskipTests)
fi

if [[ ! -f "$JAR_FILE" ]]; then
  echo "未找到可执行 JAR: $JAR_FILE" >&2
  exit 1
fi

# 通过环境变量注入 AI 配置，避免 API Key 暴露在 ps/jps 命令行参数中
export CAPY_AI_URL="$AI_API_URL"
export CAPY_AI_KEY="$AI_API_KEY"
export CAPY_AI_MODEL="$AI_MODEL"

if [[ -z "$CAPY_AI_KEY" ]]; then
  echo "[提示] 尚未配置 CAPY_AI_KEY（TUI 中按 I 进行应用AI诊断 / 按 C 进行AI多轮对话；可在 .env.local 中填写）"
fi

echo "$$" > "$PID_FILE"
cleanup() {
  rm -f "$PID_FILE"
}
trap cleanup EXIT

if [[ ${#APP_ARGS[@]} -gt 0 ]]; then
  java -Dfile.encoding=UTF-8 -jar "$JAR_FILE" "${APP_ARGS[@]}"
else
  java -Dfile.encoding=UTF-8 -jar "$JAR_FILE"
fi
