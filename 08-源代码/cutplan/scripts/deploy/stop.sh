#!/bin/sh
# 停一个实例。用法：./stop.sh <1|2> [--force]
# 先 TERM 等 30 秒让它把出箱、导出任务收尾；超时才 KILL。
set -eu
cd "$(dirname "$0")"
. ./env.sh

N="${1:?用法: stop.sh <1|2> [--force]}"
MODE="${2:-}"
PID_FILE="$RUN/instance-$N.pid"

case "$N" in
  1) PORT="$INSTANCE_1_PORT" ;;
  2) PORT="$INSTANCE_2_PORT" ;;
  *) echo "实例号只能是 1 或 2，收到：$N" >&2; exit 2 ;;
 esac

# 按端口找到真正的进程，并校验它确实是我们的 jar 才认。
# 为什么要这一步：pid 文件会与事实不一致——被别的进程号覆盖、被误删、
# 或上一版 start.sh 写了子进程号。此时只认 pid 文件会出现「以为停了、
# 实际端口还被占」→ 新实例起不来 → 切换/回滚直接卡死（实测踩到：
# 遗留进程跑了 10.5 小时，pid 文件里是另一个已死的号）。
port_pid() {
  command -v lsof > /dev/null 2>&1 || return 0
  for P in $(lsof -ti "tcp:$PORT" 2>/dev/null || true); do
    CMD="$(ps -p "$P" -o command= 2>/dev/null || true)"
    case "$CMD" in
      *cutplan-bootstrap*) echo "$P"; return 0 ;;
    esac
  done
}

if [ ! -f "$PID_FILE" ]; then
  # pid 文件丢了但端口还被我们自己的进程占着：不能当「已停」放过去
  STRAY="$(port_pid)"
  if [ -n "$STRAY" ]; then
    echo "实例 $N 无 pid 文件，但端口 $PORT 被本系统进程 $STRAY 占用，按端口停止"
    echo "$STRAY" > "$PID_FILE"
  else
    echo "实例 $N 没有 pid 文件，视为已停"
    exit 0
  fi
fi

PID="$(cat "$PID_FILE")"
if ! kill -0 "$PID" 2>/dev/null; then
  echo "实例 $N pid 文件里的进程 $PID 已不存在"
  rm -f "$PID_FILE"
  STRAY="$(port_pid)"
  if [ -z "$STRAY" ]; then
    echo "端口 $PORT 无占用，视为已停"
    exit 0
  fi
  echo "但端口 $PORT 仍被本系统进程 $STRAY 占用，按端口停止"
  PID="$STRAY"
  echo "$PID" > "$PID_FILE"
fi

if [ "$MODE" = "--force" ]; then
  echo "强制停止实例 $N（$PID）"
  kill -9 "$PID" 2>/dev/null || true
  rm -f "$PID_FILE"
  exit 0
fi

echo "优雅停止实例 $N（$PID），最多等 30 秒"
kill "$PID"
i=0
while [ $i -lt 30 ]; do
  if ! kill -0 "$PID" 2>/dev/null; then
    echo "实例 $N 已退出（${i}s）"
    rm -f "$PID_FILE"
    exit 0
  fi
  i=$((i + 1))
  sleep 1
done

echo "30 秒未退出，强制 KILL" >&2
kill -9 "$PID" 2>/dev/null || true
rm -f "$PID_FILE"
exit 0
