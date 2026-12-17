#!/bin/sh
# 启动一个实例。用法：./start.sh <1|2> [版本目录]
# 不传版本目录则用 current。
set -eu
cd "$(dirname "$0")"
. ./env.sh

N="${1:?用法: start.sh <1|2> [版本目录]}"
VER_DIR="${2:-$CURRENT}"

case "$N" in
  1) PORT="$INSTANCE_1_PORT" ;;
  2) PORT="$INSTANCE_2_PORT" ;;
  *) echo "实例号只能是 1 或 2，收到：$N" >&2; exit 2 ;;
esac

JAR="$VER_DIR/$APP_JAR_NAME"
[ -f "$JAR" ] || { echo "找不到 jar：$JAR" >&2; exit 1; }

PID_FILE="$RUN/instance-$N.pid"
LOG_FILE="$LOGS/instance-$N.log"

if [ -f "$PID_FILE" ] && is_alive "$(cat "$PID_FILE")"; then
  echo "实例 $N 已在运行（pid $(cat "$PID_FILE")），先停再启" >&2
  exit 1
fi

echo "启动实例 ${N}：port=$PORT jar=$JAR"

# 端口预检（E-4）：上次的进程被 kill 掉了但 pid 文件丢了时，新实例会因端口占用
# 启动即退出，日志里一大堆栈看不出原因。先直说谁占着。
if command -v lsof >/dev/null 2>&1; then
  OCCUPIED="$(lsof -ti tcp:"$PORT" 2>/dev/null | tr '\n' ' ')"
  if [ -n "$OCCUPIED" ]; then
    echo "端口 $PORT 已被占用（pid ${OCCUPIED}），先确认是不是遗留进程再启" >&2
    exit 1
  fi
fi
# 日志是追加的，不能整文件扫 Started——上一版本留下的那行会让本次秒判就绪。
# 只认本次启动之后新增的内容。
LOG_OFFSET=0
[ -f "$LOG_FILE" ] && LOG_OFFSET=$(wc -c < "$LOG_FILE" | tr -d ' ')

# 启动前固定工作目录到部署根：实例、worker、运维手敲命令的 cwd 不可能永远一致，
# 任何相对路径（尤其是导出文件存储）都会因此分叉——L-37 就是这么冒出来的。
# 这里 cd 到 DEPLOY_ROOT，叠加 env.sh 里已导出的 CUTPLAN_EXPORT_DIR 绝对路径，双保险。
cd "$DEPLOY_ROOT"

DB_USER="$DB_USER" DB_PASSWORD="$PGPASSWORD" DB_HOST="$DB_HOST" DB_PORT="$DB_PORT" \
DB_NAME="$DB_NAME" SERVER_PORT="$PORT" PLAN_ACCESS_MODE="$PLAN_ACCESS_MODE" \
INSTANCE_ID="$N" \
CUTPLAN_EXPORT_DIR="$CUTPLAN_EXPORT_DIR" CUTPLAN_EXPORT_TMP_DIR="$CUTPLAN_EXPORT_TMP_DIR" \
nohup "$JAVA_BIN" $JAVA_OPTS -jar "$JAR" >> "$LOG_FILE" 2>&1 &

PID=$!
echo $PID > "$PID_FILE"
echo "pid ${PID}，日志 $LOG_FILE"

# 等就绪：只认本次新增日志里的 Started，不认端口能连——端口能连时 Flyway 可能还没跑完
i=0
while [ $i -lt 90 ]; do
  if tail -c +$((LOG_OFFSET + 1)) "$LOG_FILE" 2>/dev/null | grep -q "Started CutPlanApplication"; then
    echo "实例 $N 就绪（${i}s）"
    # 记下这个实例真正在跑的版本；切换时的「旧版本」靠它，不靠猜
    ( cd "$VER_DIR" && pwd -P ) > "$RUN/instance-$N.version"
    exit 0
  fi
  if ! is_alive "$PID"; then
    echo "实例 $N 启动即退出，看日志：$LOG_FILE" >&2
    tail -20 "$LOG_FILE" >&2
    rm -f "$PID_FILE"
    exit 1
  fi
  i=$((i + 1))
  sleep 1
done

echo "实例 $N 90 秒内未就绪，判失败" >&2
exit 1
