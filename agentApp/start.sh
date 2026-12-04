#!/usr/bin/env bash
set -euo pipefail

# 解析脚本所在绝对目录，支持从任意路径调用
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PID_FILE="$SCRIPT_DIR/agent-app.pid"
LOG_DIR="$SCRIPT_DIR/logs"
APP_LOG="$LOG_DIR/app.log"
GC_LOG="$LOG_DIR/gc.log"
JAR_FILE="$SCRIPT_DIR/target/agent-app.jar"

FORCE_BUILD=false
for arg in "$@"; do
  case "$arg" in
    --build)
      FORCE_BUILD=true
      ;;
    -h|--help)
      echo "用法: $0 [--build]"
      echo "  --build    强制重新执行 Maven 构建后启动"
      echo "  JAVA_OPTS  可选环境变量，追加自定义 JVM 参数（如 -Dagent.deadlock=true -Dagent.port=18081）"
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
  -Dsystool.mock=true
)

if [[ -n "${JAVA_OPTS:-}" ]]; then
  read -r -a EXTRA_JAVA_OPTS <<< "${JAVA_OPTS}"
  JAVA_CMD+=("${EXTRA_JAVA_OPTS[@]}")
fi

JAVA_CMD+=(-jar "$JAR_FILE")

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

echo "agent-app 启动成功！"
echo "  PID:      $APP_PID"
echo "  JAR:      $JAR_FILE"
echo "  应用日志: $APP_LOG"
echo "  GC 日志:  $GC_LOG"
echo "  关键启动输出:"
tail -n 10 "$APP_LOG" | sed 's/^/    /'
