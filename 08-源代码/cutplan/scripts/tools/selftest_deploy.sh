#!/bin/sh
# 部署脚本自检：把「本地能不能跑通」之外的静态与负向检查一次跑完。
#
# 为什么需要它：本轮已经用过两次教训——D-24（shell 变量紧跟全角标点）
# 在 C locale 本地怎么跑都正常，到 Linux 必挂；D-25（探活码拼接 + 用户写死）
# 只在「实例正常但数据没准备好」这种组合下误报。这些都不是读代码能看出来的，
# 也不该等到彩排当天才发现。这个脚本把三类检查固化成一条命令：
#   1. 语法：每个部署脚本 sh -n
#   2. 门禁：lint_shell_vars.sh（D-24 回归守卫，与 CI Gate 7 同源）
#   3. 负向：healthcheck.sh 在「实例没起」「计划不存在」时必须给非 0 退出码
#
# 用法：
#   sh scripts/tools/selftest_deploy.sh          # 只跑 1、2（不需要实例在跑）
#   SELFTEST_LIVE=1 sh scripts/tools/selftest_deploy.sh   # 追加 3（需要实例在跑）
#
# 退出码：0 全过；1 有失败
set -u

HERE="$(cd "$(dirname "$0")/.." && pwd)"
DEPLOY="$HERE/deploy"
FAIL=0

pass() { echo "✓ $1"; }
fail() { echo "✗ $1"; FAIL=1; }

# ---------------------------------------------------------------- 1. 语法
echo "== 1/3 语法检查（sh -n）"
SYNTAX_BAD=0
for f in $(find "$DEPLOY" -name '*.sh' -type f | sort); do
  if ! sh -n "$f" 2>/tmp/selftest_syntax.err; then
    fail "语法错误：$f"
    sed 's/^/    /' /tmp/selftest_syntax.err
    SYNTAX_BAD=1
  fi
done
[ "$SYNTAX_BAD" -eq 0 ] && pass "全部部署脚本语法正确"

# ---------------------------------------------------------------- 2. 门禁
echo "== 2/3 shell 变量定界（D-24 守卫，与 CI Gate 7 同源）"
if sh "$HERE/tools/lint_shell_vars.sh" "$HERE" >/tmp/selftest_lint.out 2>&1; then
  pass "$(tail -1 /tmp/selftest_lint.out | sed 's/^✓ //')"
else
  fail "lint_shell_vars.sh 命中"
  sed 's/^/    /' /tmp/selftest_lint.out
fi

# ---------------------------------------------------------------- 3. 负向（可选）
# 负向用例要求有正在运行的实例；没起实例时跳过而不是判失败——
# 判失败会让这条自检在 CI 里永远红，然后所有人开始忽略它。
if [ "${SELFTEST_LIVE:-0}" = "1" ]; then
  echo "== 3/3 探活负向用例（需要实例在跑）"
  HC="$DEPLOY/healthcheck.sh"
  if [ ! -f "$HC" ]; then
    fail "找不到 $HC"
  else
    # 3a 计划不存在：实例健康、数据在，但 PLAN_ID 指向不存在的计划
    #    期望退出码 2（「数据未就绪」），不能是 0，也不能与实例挂掉(1)混淆
    set +e
    PLAN_ID=99999999 sh "$HC" >/tmp/selftest_hc_a.out 2>&1
    RC_A=$?
    set -e
    if [ "$RC_A" -eq 2 ]; then
      pass "PLAN_ID 不存在 → 退出码 2"
    else
      fail "PLAN_ID 不存在时期望退出码 2，实际 ${RC_A}"
      sed 's/^/    /' /tmp/selftest_hc_a.out
    fi

    # 3b 端口无人监听：把实例 2 的端口指向一个空端口，必须退出 1（实例挂）。
    #    只测「用户不存在」是不行的：探活脚本按 D-25 会继续拿候选用户试，
    #    写死的坏用户会被 5001 兜住而报通过——这不是缺陷，是刻意留的降级。
    CLOSED_PORT=18098
    set +e
    INSTANCE_2_PORT="$CLOSED_PORT" sh "$HC" >/tmp/selftest_hc_b.out 2>&1
    RC_B=$?
    set -e
    if [ "${RC_B}" -eq 1 ]; then
      pass "端口 ${CLOSED_PORT} 无人监听 → 退出码 1（判实例挂）"
    else
      fail "端口 ${CLOSED_PORT} 无人监听时期望退出码 1，实际 ${RC_B}"
      sed 's/^/    /' /tmp/selftest_hc_b.out
    fi
  fi
else
  echo "== 3/3 探活负向用例：跳过（设置 SELFTEST_LIVE=1 且实例在跑时执行）"
fi

echo
if [ "$FAIL" -eq 0 ]; then
  echo "✓ 部署脚本自检通过"
else
  echo "✗ 部署脚本自检失败"
fi
exit "$FAIL"
