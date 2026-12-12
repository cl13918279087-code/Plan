#!/usr/bin/env bash
# 本地一键重建数据库：删库建库 → Flyway migrate → 校验
# 用法：./rebuild.sh [dbname] [pguser] [pghost] [pgport]
set -euo pipefail

DB="${1:-cutplan_dev}"
PGUSER="${2:-postgres}"
PGHOST="${3:-localhost}"
PGPORT="${4:-5432}"

export PGPASSWORD="${PGPASSWORD:-postgres}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MIGRATION_DIR="$SCRIPT_DIR/cutplan-infrastructure/src/main/resources/db/migration"

PSQL="psql -h $PGHOST -p $PGPORT -U $PGUSER -v ON_ERROR_STOP=1"

echo "==> 检查连接"
$PSQL -d postgres -c "SELECT version();" >/dev/null

echo "==> 重建数据库 $DB"
$PSQL -d postgres -c "DROP DATABASE IF EXISTS \"$DB\";"
$PSQL -d postgres -c "CREATE DATABASE \"$DB\" ENCODING 'UTF8';"

echo "==> 执行基线脚本（按文件名顺序）"
for f in $(ls "$MIGRATION_DIR"/*.sql | sort); do
  echo "    - $(basename "$f")"
  $PSQL -d "$DB" -f "$f" >/dev/null
done

echo "==> 结构校验"
$PSQL -d "$DB" -tAc "SELECT count(*) FROM information_schema.tables WHERE table_schema='public';" \
  | awk '{print "    表数量：" $1}'
$PSQL -d "$DB" -tAc "SELECT count(*) FROM pg_indexes WHERE schemaname='public';" \
  | awk '{print "    索引数量：" $1}'
$PSQL -d "$DB" -tAc "SELECT count(*) FROM pg_constraint WHERE connamespace='public'::regnamespace;" \
  | awk '{print "    约束数量：" $1}'

echo "==> 关键规则抽检"
# 1) 依赖类型只允许 FS
if $PSQL -d "$DB" -c "INSERT INTO dependency(plan_id,predecessor_id,successor_id,dep_type,created_by)
   VALUES (1,1,2,'SS',1);" >/dev/null 2>&1; then
  echo "    [FAIL] ck_dep_type 未生效"
  exit 1
else
  echo "    [OK] 非 FS 依赖被拒绝"
fi

# 2) 基线撤回必须有理由
if $PSQL -d "$DB" -c "INSERT INTO sch_baseline(plan_id,baseline_no,snapshot,task_count,status,published_by,revoked_by,revoked_at,revoke_reason)
   VALUES (1,1,'{}',0,'REVOKED',1,1,now(),'  ');" >/dev/null 2>&1; then
  echo "    [FAIL] ck_baseline_revoke 未生效"
  exit 1
else
  echo "    [OK] 空理由的基线撤回被拒绝"
fi

# 3) 审计表只增不改
if $PSQL -d "$DB" -c "INSERT INTO audit_log(module,action,operator_id,result,created_at)
   VALUES ('t','a',1,'SUCCESS',now()); UPDATE audit_log SET action='b';" >/dev/null 2>&1; then
  echo "    [FAIL] 审计表可被修改"
  exit 1
else
  echo "    [OK] 审计表 UPDATE 被触发器拒绝"
fi

echo "==> 重建完成：$DB"
