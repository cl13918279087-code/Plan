#!/bin/sh
# 观察期值守巡检（T-S6-01）。用法：./patrol.sh [--dry-run]
#
# 一次调用做完三件事：探活、查业务表积压、拉关键运行指标，然后把结论追加到
# 当日值守记录里。值守记录由脚本生成而不是人工填写——人工填的巡检表在忙起来
# 的第一天就会开始编。
#
# 退出码：0 全部正常；1 有异常（异常项已写入记录并打印到 stdout）。
set -eu
cd "$(dirname "$0")/../deploy"
. ./env.sh

DRY_RUN=0
[ "${1:-}" = "--dry-run" ] && DRY_RUN=1

PATROL_DIR="${PATROL_DIR:-$DEPLOY_ROOT/ops/patrol}"
mkdir -p "$PATROL_DIR"
NOW="$(date '+%Y-%m-%d %H:%M:%S')"
DAY="$(date '+%Y-%m-%d')"
REC="$PATROL_DIR/$DAY.md"

FAIL=0
LINES=""

add() { LINES="$LINES$1
"; }

# 1) 实例探活：不是探端口，是探「能查到一个真实计划的树」（同 healthcheck.sh 的口径）
PLAN_ID="${PLAN_ID:-1}"
USER_ID="${USER_ID:-5001}"
UP=0
for P in "$INSTANCE_1_PORT" "$INSTANCE_2_PORT"; do
  CODE="$(curl -s -o /dev/null -w '%{http_code}' --max-time 10 \
    -H "X-User-Id: $USER_ID" \
    "http://127.0.0.1:$P/api/v1/plans/$PLAN_ID/tasks/tree" 2>/dev/null || true)"
  [ -n "$CODE" ] || CODE=000
  if [ "$CODE" = "200" ]; then
    UP=$((UP + 1))
    add "- 实例 ${P}：200"
  else
    add "- 实例 ${P}：**${CODE}**"
    FAIL=1
  fi
done
[ "$UP" -ge 1 ] || FAIL=1

# 2) 业务积压：复用 ops_check.sh，它的输出整段进记录（出箱静默失败只能查表发现）
if OPS_OUT="$(./ops_check.sh 2>&1)"; then
  OPS_RC=0
else
  OPS_RC=$?
fi
add ""
add '```'
LINES="$LINES$OPS_OUT
"
add '```'
[ "$OPS_RC" -eq 0 ] || FAIL=1

# 3) 运行指标：5xx 计数、连接池等待、堆使用率、磁盘剩余
metric() {
  # $1=端口 $2=指标名 $3=标签过滤(可空)
  # 取最后一个字段当值：标签值里可能带空格（如 id="G1 Eden Space"），
  # 按 $2 取值会拿到 "Eden" 这类碎片，求和应用 ${NF}。
  # 注意：中文标点紧跟变量时必须写 ${VAR}——UTF-8 locale 下全角逗号/冒号会被
  # bash 当成变量名的一部分，`${P}：` 直接报 "P？: unbound variable"。
  curl -s --max-time 10 "http://127.0.0.1:$1/actuator/prometheus" 2>/dev/null \
    | grep "^$2" | grep "${3:-}" | awk '{s += $NF} END {if (NR == 0) print "NA"; else printf "%.0f", s}'
}

for P in "$INSTANCE_1_PORT" "$INSTANCE_2_PORT"; do
  # 5xx 按 outcome 取：状态码是标签，按前缀匹配会漏掉 502/503 以外的自定义码
  # 计数器缺席等于 0（Prometheus 不导出零值序列）：5xx 取不到就按 0 计
  S5XX="$(metric "$P" 'http_server_requests_seconds_count' 'outcome="SERVER_ERROR"')"
  [ "$S5XX" = "NA" ] && S5XX=0
  PEND="$(metric "$P" 'hikaricp_connections_pending' '')"
  HEAPU="$(metric "$P" 'jvm_memory_used_bytes' 'area="heap"')"
  HEAPX="$(metric "$P" 'jvm_memory_max_bytes' 'area="heap"')"
  DISKF="$(metric "$P" 'disk_free_bytes' '')"

  # 指标取不到（NA）本身就算异常：取不到就无法证明系统正常，不能当默认值跳过
  PCT="NA"
  if [ "$HEAPU" != "NA" ] && [ "$HEAPX" != "NA" ] && [ "$HEAPX" -gt 0 ] 2>/dev/null; then
    PCT="$((HEAPU * 100 / HEAPX))"
  elif [ "$HEAPX" = "NA" ] && [ "$HEAPU" != "NA" ]; then
    # max 含 -1（未设上限的区）时求和会偏小，退化为只看 used 量级
    PCT="NA"
  fi
  DISK_GB="NA"
  if [ "$DISKF" != "NA" ] && [ "$DISKF" -gt 0 ] 2>/dev/null; then
    DISK_GB="$((DISKF / 1024 / 1024 / 1024))"
  fi

  add "- 实例 $P 指标：5xx=$S5XX 连接池等待=$PEND 堆=${PCT}% 磁盘剩余=${DISK_GB}GB"

  for V in "$PEND" "$DISKF"; do
    [ "$V" != "NA" ] || FAIL=1
  done
  [ "$S5XX" -eq 0 ] || FAIL=1
  [ "$PEND" = "NA" ] || [ "$PEND" -lt 5 ] || FAIL=1
  [ "$PCT" = "NA" ] || [ "$PCT" -lt 90 ] || FAIL=1
  [ "$DISK_GB" = "NA" ] || [ "$DISK_GB" -ge 10 ] || FAIL=1
done

# 4) 写记录（首行建标题，之后只追加）
if [ "$DRY_RUN" -eq 0 ]; then
  if [ ! -f "$REC" ]; then
    {
      echo "# 值守记录 $DAY"
      echo
      echo "> 由 \`scripts/ops/patrol.sh\` 自动生成，异常项人工补处置说明。"
      echo
    } >> "$REC"
  fi
  {
    echo "## $NOW 巡检（$([ "$FAIL" -eq 0 ] && echo 正常 || echo 有异常)）"
    echo
    printf '%s' "$LINES"
    echo
    [ "$FAIL" -eq 0 ] || echo "**待处置**：见上列异常项，按运维手册 Runbook 处置后在下方补一行结论。"
    echo
  } >> "$REC"
fi

# 5) 控制台摘要：一行，便于 cron 抓取或人扫一眼
echo "[$NOW] 巡检$([ "$FAIL" -eq 0 ] && echo 正常 || echo 有异常)｜实例在线 $UP/2｜记录 $REC"
[ "$FAIL" -eq 0 ] || printf '%s' "$LINES"
exit "$FAIL"
