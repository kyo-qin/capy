#!/usr/bin/env bash
set -euo pipefail

# 解析脚本所在绝对目录，支持从任意路径调用
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PID_FILE="$SCRIPT_DIR/agent-app.pid"
LOG_DIR="$SCRIPT_DIR/logs"
APP_LOG="$LOG_DIR/app.log"
GC_LOG="$LOG_DIR/gc.log"
JAR_FILE="$SCRIPT_DIR/target/agent-app.jar"
LOAD_PID_FILE="$SCRIPT_DIR/http-load.pid"
LOAD_LOG="$LOG_DIR/http-load.log"
LOAD_SCRIPT="$SCRIPT_DIR/http-load.sh"

FORCE_BUILD=false
HTTP_LOAD=false
WITH_AGENT=false
for arg in "$@"; do
  case "$arg" in
    --build)
      FORCE_BUILD=true
      ;;
    --http-load)
      HTTP_LOAD=true
      ;;
    --with-agent)
      WITH_AGENT=true
      ;;
    -h|--help)
      echo "用法：$0 [--build] [--with-agent] [--http-load]"
      echo "  --build                   重新构建靶机"
      echo "  --with-agent              加载 OpenTelemetry Agent 和 Capy 扩展"
      echo "  --http-load               加载 Agent 并持续请求快慢两个接口"
      echo "  CAPY_OTLP_ENDPOINT        接收地址，默认 http://127.0.0.1:4318"
      echo "  OTEL_JAVAAGENT_JAR        Agent JAR 路径，默认 ../target/opentelemetry-javaagent.jar"
      echo "  CAPY_AGENT_EXTENSION_JAR 扩展 JAR 路径，默认与 Agent JAR 同目录"
      echo "  JAVA_OPTS                 额外 JVM 参数，例如 -Dagent.http.port=0"
      exit 0
      ;;
    *)
      echo "未知参数: $arg" >&2
      echo "使用 --help 查看帮助" >&2
      exit 1
      ;;
  esac
done

# 检查是否已存在运行中的实例，避免重复启动
if [[ -f "$PID_FILE" ]]; then
  EXISTING_PID="$(tr -d '[:space:]' < "$PID_FILE")"
  if [[ -n "$EXISTING_PID" ]] && kill -0 "$EXISTING_PID" 2>/dev/null; then
    echo "agent-app 已在运行中 (PID=$EXISTING_PID)。如需重启请先执行 $SCRIPT_DIR/stop.sh"
    exit 0
  else
    rm -f "$PID_FILE"
  fi
fi

if [[ "$WITH_AGENT" == "true" || "$HTTP_LOAD" == "true" ]]; then
  AGENT_JAR="${OTEL_JAVAAGENT_JAR:-$SCRIPT_DIR/../target/opentelemetry-javaagent.jar}"
  STACK_EXTENSION="${CAPY_AGENT_EXTENSION_JAR:-$(dirname "$AGENT_JAR")/capy-request-stack.jar}"
  OTLP_ENDPOINT="${CAPY_OTLP_ENDPOINT:-http://127.0.0.1:4318}"
  if [[ ! -f "$AGENT_JAR" || ! -r "$AGENT_JAR" ]]; then
    echo "未找到 OpenTelemetry Java Agent JAR：$AGENT_JAR" >&2
    echo "可以在 Capy 项目根目录执行 mvn package 生成所需 JAR。" >&2
    exit 1
  fi
  if [[ ! -f "$STACK_EXTENSION" || ! -r "$STACK_EXTENSION" ]]; then
    if [[ "$WITH_AGENT" == "true" || -n "${CAPY_AGENT_EXTENSION_JAR:-}" ]]; then
      echo "未找到 Capy 扩展 JAR：$STACK_EXTENSION" >&2
      echo "可以在 Capy 项目根目录执行 mvn package 生成所需 JAR。" >&2
      exit 1
    fi
    echo "未找到 Capy 扩展，本次只启动基础遥测：$STACK_EXTENSION" >&2
    STACK_EXTENSION=""
  fi
fi

if [[ "$HTTP_LOAD" == "true" ]] && ! command -v curl >/dev/null 2>&1; then
  echo "持续发送 HTTP 请求需要 curl。" >&2
  exit 1
fi

# 未打包或显式指定 --build 时执行 Maven 打包
if [[ "$FORCE_BUILD" == "true" ]] || [[ ! -f "$JAR_FILE" ]]; then
  echo "正在构建 agent-app..."
  MVN_CMD=(mvn -q clean package)
  if [[ -n "${MVN_OPTS:-}" ]]; then
    read -r -a EXTRA_MVN_OPTS <<< "${MVN_OPTS}"
    MVN_CMD=(mvn -q "${EXTRA_MVN_OPTS[@]}" clean package)
  fi
  (cd "$SCRIPT_DIR" && "${MVN_CMD[@]}")
fi

if [[ ! -f "$JAR_FILE" ]]; then
  echo "构建失败：未找到 JAR 文件 $JAR_FILE" >&2
  exit 1
fi

mkdir -p "$LOG_DIR"

JAVA_CMD=(
  java
  -Xms128m
  -Xmx256m
  -XX:+UseG1GC
  -XX:+PrintGCDetails
  -XX:+PrintGCDateStamps
  "-Xloggc:$GC_LOG"
  -Dcapy.mock=true
)

if [[ -n "${JAVA_OPTS:-}" ]]; then
  read -r -a EXTRA_JAVA_OPTS <<< "${JAVA_OPTS}"
  JAVA_CMD+=("${EXTRA_JAVA_OPTS[@]}")
fi

if [[ "$WITH_AGENT" == "true" || "$HTTP_LOAD" == "true" ]]; then
  JAVA_CMD+=(
    "-javaagent:$AGENT_JAR"
    -Dotel.service.name=agent-app
    "-Dotel.exporter.otlp.endpoint=$OTLP_ENDPOINT"
    -Dotel.exporter.otlp.protocol=http/protobuf
    -Dotel.traces.exporter=otlp
    -Dotel.metrics.exporter=otlp
    -Dotel.logs.exporter=none
    -Dotel.bsp.schedule.delay=5000
    -Dotel.metric.export.interval=5000
  )
  if [[ -n "$STACK_EXTENSION" ]]; then
    JAVA_CMD+=("-Dotel.javaagent.extensions=$STACK_EXTENSION")
  fi
fi

JAVA_CMD+=(-jar "$JAR_FILE")

touch "$APP_LOG"
APP_LOG_START=$(( $(wc -l < "$APP_LOG") + 1 ))
nohup "${JAVA_CMD[@]}" >> "$APP_LOG" 2>&1 < /dev/null &
APP_PID=$!
echo "$APP_PID" > "$PID_FILE"

# 等待短暂时间确认进程稳定启动
sleep 1
if ! kill -0 "$APP_PID" 2>/dev/null; then
  echo "agent-app 启动失败，最近日志如下：" >&2
  tail -n 30 "$APP_LOG" >&2 || true
  rm -f "$PID_FILE"
  exit 1
fi

if [[ "$HTTP_LOAD" == "true" ]]; then
  HTTP_PORT=""
  for _ in {1..40}; do
    HTTP_PORT="$(tail -n "+$APP_LOG_START" "$APP_LOG" |
      awk -F= '/^HTTP_PORT=[0-9]+$/ { port=$2 } /^AGENT_APP_READY$/ { if (port > 0) print port }')"
    if [[ -n "$HTTP_PORT" ]] || ! kill -0 "$APP_PID" 2>/dev/null; then
      break
    fi
    sleep 0.25
  done
  if [[ -z "$HTTP_PORT" ]]; then
    echo "HTTP 接口启动失败，最近日志如下：" >&2
    tail -n 20 "$APP_LOG" >&2
    kill "$APP_PID" 2>/dev/null || true
    rm -f "$PID_FILE"
    exit 1
  fi
  HTTP_URL="http://127.0.0.1:$HTTP_PORT"
  nohup bash "$LOAD_SCRIPT" "$HTTP_URL" >> "$LOAD_LOG" 2>&1 < /dev/null &
  LOAD_PID=$!
  echo "$LOAD_PID" > "$LOAD_PID_FILE"
  echo "  HTTP 靶机地址：$HTTP_URL"
  echo "  请求进程 PID：$LOAD_PID"
  echo "  HTTP 请求日志：$LOAD_LOG"
fi

echo "agent-app 启动成功！"
if [[ "$WITH_AGENT" == "true" || "$HTTP_LOAD" == "true" ]]; then
  echo "  OTLP 接收地址：$OTLP_ENDPOINT"
  if [[ -n "$STACK_EXTENSION" ]]; then
    echo "  Capy 扩展：$STACK_EXTENSION"
  fi
fi
echo "  PID:      $APP_PID"
echo "  JAR:      $JAR_FILE"
echo "  应用日志: $APP_LOG"
echo "  GC 日志:  $GC_LOG"
echo "  关键启动输出:"
tail -n 10 "$APP_LOG" | sed 's/^/    /'
