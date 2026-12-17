#!/usr/bin/env bash
# 全新环境首计划初始化（S6-04 从零拉起验证脚本）
#
# 背景：本系统没有「创建计划」的对外接口——计划是上线前由实施人员按批次
# 建档的，属数据初始化而非业务操作。全新库 Migrate 完之后如果没有这一步，
# 前端列表为空、任何 /plans/{id} 都返回 E20002，新接手人会误以为部署失败。
#
# 幂等：plan_code 已存在则直接返回既有 plan id，不重复插入。
#
# 用法：
#   ./seed_first_plan.sh [plan_code] [plan_name] [owner_user_id]
# 环境变量：DB_HOST DB_PORT DB_NAME DB_USER DB_PASSWORD（与 start.sh 一致）
set -euo pipefail

PLAN_CODE="${1:-CUT202612}"
PLAN_NAME="${2:-投产割接计划（示例）}"
OWNER_ID="${3:-1}"

DB_HOST="${DB_HOST:-localhost}"
DB_PORT="${DB_PORT:-5432}"
DB_NAME="${DB_NAME:-cutplan_dev}"
DB_USER="${DB_USER:-postgres}"
export PGPASSWORD="${DB_PASSWORD:-postgres}"

PSQL="psql -h $DB_HOST -p $DB_PORT -U $DB_USER -d $DB_NAME -v ON_ERROR_STOP=1 -qtA"

esc() { printf '%s' "$1" | sed "s/'/''/g"; }
PLAN_NAME_SQL="$(esc "$PLAN_NAME")"

existing="$($PSQL -c "SELECT id FROM plan WHERE plan_code = '$PLAN_CODE' AND deleted_at IS NULL")"
if [ -n "$existing" ]; then
  echo "计划已存在：plan_code=$PLAN_CODE id=$existing"
  exit 0
fi

# plan.calendar_id 非空、plan_calendar.plan_id 又引用 plan，只能分三步走。
# 不要试图用一条 WITH ... INSERT ... UPDATE 语句解决：同一条语句里的
# data-modifying CTE 互相看不到对方新插入的行（快照隔离），UPDATE 会匹配 0 行。
PLAN_ID="$($PSQL -c "INSERT INTO plan (plan_code, plan_name, batch_no, cutover_start, cutover_finish,
                    calendar_id, status, created_by, updated_by)
                  VALUES ('$PLAN_CODE', '$PLAN_NAME_SQL', '$PLAN_CODE',
                          date_trunc('day', now()) + interval '1 day',
                          date_trunc('day', now()) + interval '2 day',
                          0, 'DRAFT', $OWNER_ID, $OWNER_ID)
                  RETURNING id")"

# work_periods 必须给真实工作时段：空数组会让排程预览直接报 E10001「工作时段不能为空」，
# 全新环境拉起后第一个计划就成了「建得出来、算不出来」——D-31 实测发现。
CAL_ID="$($PSQL -c "INSERT INTO plan_calendar (plan_id, cal_name, day_minutes, work_week, work_periods,
                           created_by, updated_by)
                  VALUES ($PLAN_ID, '7x24 连续作业', 1440, '{1,2,3,4,5,6,7}',
                          '[{\"start\":\"00:00:00\",\"end\":\"23:59:00\"}]', $OWNER_ID, $OWNER_ID)
                  RETURNING id")"

$PSQL -c "UPDATE plan SET calendar_id = $CAL_ID WHERE id = $PLAN_ID" >/dev/null

$PSQL -c "INSERT INTO plan_member (plan_id, user_id, role, created_by)
          VALUES ($PLAN_ID, $OWNER_ID, 'OWNER', $OWNER_ID)
          ON CONFLICT (plan_id, user_id) DO NOTHING" >/dev/null

echo "已创建计划：plan_code=$PLAN_CODE id=$PLAN_ID calendar_id=$CAL_ID owner=$OWNER_ID"
$PSQL -c "SELECT id, plan_code, plan_name, calendar_id, status FROM plan WHERE id = $PLAN_ID"
