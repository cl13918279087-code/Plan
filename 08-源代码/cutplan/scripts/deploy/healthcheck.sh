#!/bin/sh
# 探活。用法：./healthcheck.sh [用户ID]
# 探的不是「端口通」，是「能查到一个真实计划的树」——端口通但 Flyway 没跑完、
# 或数据库连不上时，端口照样是通的。
set -eu
cd "$(dirname "$0")"
. ./env.sh

PLAN_ID="${PLAN_ID:-1}"
FAIL=0
DATA_NOT_READY=0

# 探活用户不能只认一个固定值：
#   种子脚本（seed_first_plan.sh）建的库 owner=1；
#   压测/演练库的成员是 5001/5002/5003，用 1 去探必然是 403。
# 所以按「显式指定 > 1 > 5001」依次试，任意一个能读到树就算通过。
# 全都不行且 actuator 是 200，才是「实例健康、业务数据未初始化」（退出码 2）。
if [ $# -ge 1 ] && [ -n "$1" ]; then
  CANDIDATES="$1"
else
  CANDIDATES="${PROBE_USER_ID:-1} 5001"
fi

# curl 连不上时 %{http_code} 会输出 000 且退出码非 0。
# 早先写成 `|| echo 000`，失败时得到 "000000"，与任何分支都比不上，
# 最终落进「health=000000」这种看不懂的日志里。这里统一取空则补 000。
http_code() {
  C="$(curl -s -o /dev/null -w '%{http_code}' --max-time 10 "$@" 2>/dev/null || true)"
  [ -n "$C" ] || C=000
  printf '%s' "$C"
}

probe() {
  PORT="$1"
  # 进程级健康：与业务数据无关，实例活着且库通就应该是 200
  HCODE="$(http_code "http://127.0.0.1:$PORT/actuator/health")"
  TREE_CODES=""
  for U in $CANDIDATES; do
    CODE="$(http_code -H "X-User-Id: $U" \
      "http://127.0.0.1:$PORT/api/v1/plans/$PLAN_ID/tasks/tree")"
    if [ "$CODE" = "200" ]; then
      echo "  端口 ${PORT}：health=${HCODE} tree=200（用户 ${U}）"
      return 0
    fi
    TREE_CODES="${TREE_CODES} ${U}:${CODE}"
  done
  # 403/E10003 有两种含义，不能一律算故障：
  # ① 空库/新环境：计划或成员还没初始化 → 实例是好的，数据没就绪；
  # ② 鉴权回归：成员身份读不到自己的计划 → 真故障（D-23 那类）。
  # 用 actuator 区分：health 200 说明实例与库都通，属 ①；health 不通直接判故障。
  # 404 同样算「数据未就绪」：E-07 之后「计划不存在」统一回 404 + E20002
  # （之前是 403 混在权限里），探活拿一个不存在的 PLAN_ID 试，必然落到 404。
  # 只认 403 不认 404，会让自检从「退出码 2」变成「退出码 1」，
  # 把「新环境数据没初始化」误报成「实例挂了」——正是退出码 2 要避免的混淆。
  case "$TREE_CODES" in
    *:403* | *:404*)
      if [ "$HCODE" = "200" ]; then
        echo "  端口 ${PORT}：health=200，计划 ${PLAN_ID} 对所有候选用户不可见（${TREE_CODES# }）——数据未初始化，实例本身健康"
        DATA_NOT_READY=1
        return 0
      fi
      ;;
  esac
  echo "  端口 ${PORT}：health=${HCODE} tree=${TREE_CODES# }"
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
  if ! is_alive "$PID"; then
    echo "  实例 ${N}：pid $PID 不存活" >&2
    FAIL=1
  fi
done

if [ "$FAIL" -ne 0 ]; then
  echo "探活失败" >&2
  exit 1
fi
if [ "$DATA_NOT_READY" -ne 0 ]; then
  # 用独立退出码：调用方（rollback.sh / 值守脚本）能区分「实例挂了」与「数据没就绪」，
  # 后者不该阻断回滚，也不该在值守记录里报成实例故障。
  echo "实例存活，但计划/成员未初始化（数据未就绪，退出码 2）" >&2
  exit 2
fi
echo "全部实例探活通过"