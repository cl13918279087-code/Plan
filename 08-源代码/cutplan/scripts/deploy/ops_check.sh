#!/bin/sh
# 业务侧巡检。用法：./ops_check.sh
#
# 出箱与导出都是异步的：接口 200ms 就返回成功，用户在等文件，而 HTTP 指标全绿。
# 这类「静默失败」只能靠查业务表发现——所以这些 SQL 必须真的有人跑。
set -eu
cd "$(dirname "$0")"
. ./env.sh

export PGPASSWORD="$PGPASSWORD"
Q() { psql -h "$DB_HOST" -p "$DB_PORT" -U "$DB_USER" -d "$DB_NAME" -tAc "$1" 2>/dev/null | tr -d ' '; }

OUTBOX_READY=$(Q "SELECT count(*) FROM msg_outbox WHERE status='PENDING' AND next_retry_at <= now()")
OUTBOX_STALE=$(Q "SELECT count(*) FROM msg_outbox WHERE status='PENDING' AND created_at < now() - interval '5 min'")
OUTBOX_FAILED=$(Q "SELECT count(*) FROM msg_outbox WHERE status='FAILED'")
EXPORT_PENDING=$(Q "SELECT count(*) FROM export_job WHERE status='PENDING'")
EXPORT_STUCK=$(Q "SELECT count(*) FROM export_job WHERE status='PENDING' AND created_at < now() - interval '10 min'")
EXPORT_FAILED=$(Q "SELECT count(*) FROM export_job WHERE status='FAILED' AND created_at > now() - interval '1 hour'")

printf '出箱待处理        %s\n' "$OUTBOX_READY"
printf '出箱滞留>5min     %s\n' "$OUTBOX_STALE"
printf '出箱FAILED        %s\n' "$OUTBOX_FAILED"
printf '导出排队          %s\n' "$EXPORT_PENDING"
printf '导出卡住>10min    %s\n' "$EXPORT_STUCK"
printf '导出FAILED(1h)    %s\n' "$EXPORT_FAILED"

# 磁盘：导出目录与库所在分区，任一不足即判失败
DATA_DIR="$(dirname "$BACKUPS")"
AVAIL=$(df -Pk "$DATA_DIR" | awk 'NR==2 {print $4}')
PCT=$(df -Pk "$DATA_DIR" | awk 'NR==2 {gsub("%","",$5); print $5}')
printf '备份分区剩余      %s MB (%s%% 已用)\n' "$((AVAIL / 1024))" "$PCT"

FAIL=0

# 版本一致性：实例打开的 jar 必须就是 current 指向的那个。
# 反例是本项目真实发生过的两种事故：current 指向旧发布（L-36，代码对、跑的是旧包），
# 以及实例对着 target/*.jar 起、jar 被重新构建覆盖（L-49，进程还在但请求随机挂死）。
# 这两种从端口、日志、存活状态都看不出来。
#
# 比 inode 而不是比路径：ps/lsof 会把中文路径转义成 \\xe6\\x8a... 八进制串，
# 字符串比对必然假报（本次就假报了一次）；inode 不受编码影响，也不受软链影响。
INODE_OF() {
  if stat -f %i "$1" >/dev/null 2>&1; then stat -f %i "$1"
  else stat -c %i "$1"; fi
}
# 从某进程已打开的文件里，找出 jar 的 inode
JAR_INODE_OF_PID() {
  lsof -p "$1" -F ni 2>/dev/null | awk -v jar="$APP_JAR_NAME" \
    '/^n/ { hit = (index($0, jar) > 0); next } /^i/ { if (hit) { print substr($0, 2); exit } }'
}
CUR_JAR="$CURRENT/$APP_JAR_NAME"
if [ -f "$CUR_JAR" ]; then
  CUR_INODE="$(INODE_OF "$CUR_JAR")"
  printf 'current 版本     %s (%s)\n' "$(basename "$(readlink "$CURRENT")")" "$(cat "$CURRENT/GIT_REV" 2>/dev/null || echo unknown)"
  for N in 1 2; do
    PID_FILE="$RUN/instance-$N.pid"
    [ -f "$PID_FILE" ] || { printf '实例 %s 版本      未由 start.sh 起（无 pid 文件）\n' "$N"; continue; }
    PID="$(cat "$PID_FILE")"
    is_alive "$PID" || { printf '实例 %s 版本      进程不在了（pid 文件残留）\n' "$N"; continue; }
    RUN_INODE="$(JAR_INODE_OF_PID "$PID")"
    if [ -z "$RUN_INODE" ]; then
      echo "!! 实例 ${N}（pid ${PID}）找不到已打开的 jar，无法判定版本"; FAIL=1; continue
    fi
    if [ "$RUN_INODE" != "$CUR_INODE" ]; then
      echo "!! 实例 ${N} 打开的 jar 与 current 不一致（inode ${RUN_INODE} ≠ ${CUR_INODE}）——换包后必须重启（L-36/L-49）"
      FAIL=1
    else
      printf '实例 %s 版本      与 current 一致\n' "$N"
    fi
  done
fi
[ "$OUTBOX_FAILED" -eq 0 ] || { echo "!! 有出箱消息 FAILED，需人工处理（见手册 F-04）"; FAIL=1; }
[ "$OUTBOX_STALE" -lt 50 ] || { echo "!! 出箱滞留超过 50 条（见 F-04）"; FAIL=1; }
[ "$EXPORT_STUCK" -eq 0 ] || { echo "!! 有导出卡住超过 10 分钟（见 F-07）"; FAIL=1; }
[ "$PCT" -lt 92 ] || { echo "!! 磁盘已用超过 92%（见 F-03）"; FAIL=1; }

exit "$FAIL"