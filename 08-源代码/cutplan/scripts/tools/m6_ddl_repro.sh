#!/bin/sh
# M6 证据包复跑：空库建基线 + 关键约束负向校验（对齐 CI ddl-check 作业）
set -eu
DB=cutplan_m6v2
PSQL="psql -h 127.0.0.1 -U clzxr -d $DB -v ON_ERROR_STOP=1"
export PGPASSWORD=cutplan_dev

n=0
for f in $(ls cutplan-infrastructure/src/main/resources/db/migration/*.sql | sort); do
  $PSQL -f "$f" > /dev/null
  n=$((n+1))
done
echo "applied_migrations=$n"
echo "tables=$($PSQL -tAc "select count(*) from information_schema.tables where table_schema='public'")"
echo "indexes=$($PSQL -tAc "select count(*) from pg_indexes where schemaname='public'")"
echo "constraints=$($PSQL -tAc "select count(*) from pg_constraint c join pg_namespace ns on ns.oid=c.connamespace where ns.nspname='public'")"
echo "sequences=$($PSQL -tAc "select count(*) from information_schema.sequences where sequence_schema='public'")"

# 负向 1：dependency 只允许 FS 类型
if $PSQL -q -c "insert into dependency(plan_id,predecessor_id,successor_id,dep_type,created_by) values (1,1,2,'SS',1)" >/dev/null 2>&1; then
  echo "NEG1=DEP_TYPE_NOT_ENFORCED"
else
  echo "NEG1=OK(rejected non-FS dependency)"
fi

# 负向 2：audit_log 追加后不可改（分区表，按真实列插入）
$PSQL -q -c "insert into audit_log(plan_id,module,action,operator_id,result,after_data) values (1,'task','CREATE',1,'SUCCESS','{}'::jsonb)" >/dev/null 2>&1 || true
ROWS=$($PSQL -tAc "select count(*) from audit_log")
if $PSQL -q -c "update audit_log set action='TAMPERED'" >/dev/null 2>&1; then
  echo "NEG2=AUDIT_MUTABLE(rows=$ROWS)"
else
  echo "NEG2=OK(audit_log is append-only, rows=$ROWS)"
fi
if $PSQL -q -c "delete from audit_log" >/dev/null 2>&1; then
  echo "NEG4=AUDIT_DELETABLE(rows=$ROWS)"
else
  echo "NEG4=OK(audit_log not deletable)"
fi
echo "triggers=$($PSQL -tAc "select count(*) from pg_trigger where not tgisinternal")"
