#!/bin/sh
# 探活。用法：./healthcheck.sh [用户ID]
# 探的不是「端口通」，是「能查到一个真实计划的树」——端口通但 Flyway 没跑完、
# 或数据库连不上时，端口照样是通的。
set -eu
cd "$(dirname "$0")"
. ./env.sh

USER_ID="${1:-5001}"
PLAN_ID="${PLAN_ID:-1}"
FAIL=0

probe() {
  PORT="$1"
  CODE="$(curl -s -o /dev/null -w '%{http_code}' --max-time 10 \
    -H "X-User-Id: $USER_ID" \
    "http://127.0.0.1:$PORT/api/v1/plans/$PLAN_ID/tasks/tree" || echo 000)"
  if [ "$CODE" = "200" ]; then
    echo "  端口 $PORT：200 OK"
    return 0
  fi
  echo "  端口 $PORT：$CODE"
  return 1
}

for P in "$INSTANCE_1_PORT" "$INSTANCE_2_PORT"; do
  probe "$P" || FAIL=1
done

# 端口通不等于「新起的那个进程在跑」：旧进程还占着端口时探活也是 200，
# 新版本根本没启动也会报通过（E-4）。pid 文件存在就必须存活。
for N in 1 2; do
  PID_FILE="$RUN/instance-$N.pid"
  [ -f "$PID_FILE" ] || continue
  PID="$(cat "$PID_FILE")"
  if ! kill -0 "$PID" 2>/dev/null; then
    echo "  实例 $N：pid $PID 不存活" >&2
    FAIL=1
  fi
done

if [ "$FAIL" -ne 0 ]; then
  echo "探活失败" >&2
  exit 1
fi
echo "全部实例探活通过"
