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
[ "$OUTBOX_FAILED" -eq 0 ] || { echo "!! 有出箱消息 FAILED，需人工处理（见手册 F-04）"; FAIL=1; }
[ "$OUTBOX_STALE" -lt 50 ] || { echo "!! 出箱滞留超过 50 条（见 F-04）"; FAIL=1; }
[ "$EXPORT_STUCK" -eq 0 ] || { echo "!! 有导出卡住超过 10 分钟（见 F-07）"; FAIL=1; }
[ "$PCT" -lt 92 ] || { echo "!! 磁盘已用超过 92%（见 F-03）"; FAIL=1; }

exit "$FAIL"