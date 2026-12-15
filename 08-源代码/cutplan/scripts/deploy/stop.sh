#!/bin/sh
# 停一个实例。用法：./stop.sh <1|2> [--force]
# 先 TERM 等 30 秒让它把出箱、导出任务收尾；超时才 KILL。
set -eu
cd "$(dirname "$0")"
. ./env.sh

N="${1:?用法: stop.sh <1|2> [--force]}"
MODE="${2:-}"
PID_FILE="$RUN/instance-$N.pid"

if [ ! -f "$PID_FILE" ]; then
  echo "实例 $N 没有 pid 文件，视为已停"
  exit 0
fi

PID="$(cat "$PID_FILE")"
if ! kill -0 "$PID" 2>/dev/null; then
  echo "实例 $N 进程 $PID 已不存在，清理 pid 文件"
  rm -f "$PID_FILE"
  exit 0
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
