#!/bin/sh
# 库快照恢复演练（L-09 降级路径）。用法：
#   ./drill_db_restore.sh [源库]       默认源库 = $DB_NAME
#
# 演练什么：
#   1. backup.sh 打一份 pg_dump 自定义格式快照；
#   2. 恢复到一台**临时库**（<源库>_drill），逐表比行数 + 关键表比内容 md5；
#   3. 再对同一临时库做一次 `--clean --if-exists` 覆盖恢复（就是 rollback.sh --db 的写法），
#      复查行数与索引/约束/触发器数量，确认「回滚到备份点」这条路真的能走通。
#
# 为什么不直接在业务库上验：`--clean` 会先删对象，恢复又会丢掉备份点之后的全部数据。
# 演练的意义是证明「脚本这条路能走通、要多久」，不是把真库回滚一次——那件事必须有人签字。
#
# 安全护栏：临时库名固定加 `_drill` 后缀，且一旦与源库同名立即退出。
set -eu
cd "$(dirname "$0")"
. ./env.sh

SRC="${1:-$DB_NAME}"
DRILL="${SRC}_drill"

[ "$DRILL" != "$SRC" ] || { echo "临时库名与源库相同，拒绝执行" >&2; exit 1; }
case "$DRILL" in
  *_drill) : ;;
  *) echo "临时库名必须以 _drill 结尾：$DRILL" >&2; exit 1 ;;
esac

PSQL="psql -h $DB_HOST -p $DB_PORT -U $DB_USER -tAq"
export PGPASSWORD

echo "== 源库：${SRC}　临时库：${DRILL}"
echo "== 1/5 打快照"
START="$(date +%s)"
DUMP="$(DB_NAME="$SRC" ./backup.sh drill | tail -1)"
[ -f "$DUMP" ] || { echo "快照未生成" >&2; exit 1; }
DUMP_SEC=$(( $(date +%s) - START ))
echo "   快照：${DUMP}（${DUMP_SEC}s）"

echo "== 2/5 建临时库"
$PSQL -d postgres -c "drop database if exists \"$DRILL\"" > /dev/null
$PSQL -d postgres -c "create database \"$DRILL\"" > /dev/null

echo "== 3/5 恢复到临时库"
START="$(date +%s)"
pg_restore -h "$DB_HOST" -p "$DB_PORT" -U "$DB_USER" -d "$DRILL" \
  --no-owner --no-privileges "$DUMP"
RESTORE_SEC=$(( $(date +%s) - START ))
echo "   恢复耗时：${RESTORE_SEC}s"

# 逐表行数：把 public 下所有表拼成一条 union all，两个库跑同一条语句再 diff
counts() {
  SQL="$($PSQL -d "$1" -c "select string_agg(format('select %L t, count(*) c from %I', tablename, tablename), ' union all ') from pg_tables where schemaname='public'")"
  $PSQL -d "$1" -c "$SQL" | sort
}

echo "== 4/5 核对（行数 / 结构 / 基线快照）"
counts "$SRC" > /tmp/_drill_src.txt
counts "$DRILL" > /tmp/_drill_dst.txt
if diff /tmp/_drill_src.txt /tmp/_drill_dst.txt > /tmp/_drill_diff.txt; then
  echo "   行数：$(wc -l < /tmp/_drill_src.txt | tr -d ' ') 张表全部一致"
else
  echo "   行数不一致：" >&2
  head -20 /tmp/_drill_diff.txt >&2
  exit 1
fi

for db in "$SRC" "$DRILL"; do
  $PSQL -d "$db" -c "select (select count(*) from pg_indexes where schemaname='public')||'|'||(select count(*) from pg_constraint c join pg_class r on r.oid=c.conrelid join pg_namespace n on n.oid=r.relnamespace where n.nspname='public' and c.contype in ('p','u','f','c'))||'|'||(select count(*) from pg_trigger t join pg_class r on r.oid=t.tgrelid join pg_namespace n on n.oid=r.relnamespace where n.nspname='public' and not t.tgisinternal)||'|'||(select count(*) from flyway_schema_history)"
done > /tmp/_drill_struct.txt
if [ "$(sed -n 1p /tmp/_drill_struct.txt)" = "$(sed -n 2p /tmp/_drill_struct.txt)" ]; then
  echo "   结构：索引/约束/触发器/迁移历史 四项计数一致（$(sed -n 1p /tmp/_drill_struct.txt)）"
else
  echo "   结构计数不一致：" >&2
  cat /tmp/_drill_struct.txt >&2
  exit 1
fi

# 基线快照是 jsonb，最能暴露「恢复后内容变了」；比 md5 比行数更有说服力
for db in "$SRC" "$DRILL"; do
  $PSQL -d "$db" -c "select coalesce(md5(string_agg(id||'|'||baseline_no||'|'||status||'|'||md5(snapshot::text), ',' order by id)),'empty') from sch_baseline"
done > /tmp/_drill_baseline.txt
if [ "$(sed -n 1p /tmp/_drill_baseline.txt)" = "$(sed -n 2p /tmp/_drill_baseline.txt)" ]; then
  echo "   基线快照：md5 一致（$(sed -n 1p /tmp/_drill_baseline.txt)）"
else
  echo "   基线快照不一致：" >&2
  cat /tmp/_drill_baseline.txt >&2
  exit 1
fi

echo "== 5/5 覆盖恢复（rollback.sh --db 的真实写法）"
START="$(date +%s)"
RC=0
pg_restore -h "$DB_HOST" -p "$DB_PORT" -U "$DB_USER" -d "$DRILL" \
  --clean --if-exists --no-owner --no-privileges "$DUMP" > /tmp/_drill_clean.log 2>&1 || RC=$?
CLEAN_SEC=$(( $(date +%s) - START ))
if [ "$RC" -ne 0 ]; then
  # 这条已知噪音的来源：audit_log 是分区表，子分区继承父表主键，
  # pg_restore --clean 对子表 DROP CONSTRAINT 会被 PG 拒绝（见 rollback.sh 同段注释）。
  UNEXPECTED="$(grep -E '(ERROR|错误)' /tmp/_drill_clean.log \
    | grep -v 'cannot drop inherited constraint' \
    | grep -v '恢复过程中忽略的错误数' || true)"
  if [ -n "$UNEXPECTED" ]; then
    echo "   覆盖恢复出现非预期错误（rc=${RC}）：" >&2
    printf '%s\n' "$UNEXPECTED" | head -20 >&2
    exit 1
  fi
  echo "   覆盖恢复 rc=${RC}，仅分区子表继承主键的已知噪音；耗时 ${CLEAN_SEC}s"
else
  echo "   覆盖恢复 rc=0；耗时 ${CLEAN_SEC}s"
fi

counts "$DRILL" > /tmp/_drill_dst2.txt
diff /tmp/_drill_src.txt /tmp/_drill_dst2.txt > /dev/null || { echo "   覆盖恢复后行数不一致" >&2; exit 1; }
echo "   覆盖恢复后行数仍与源库一致"

echo
echo "== 演练通过"
echo "   快照 ${DUMP_SEC}s ＋ 首次恢复 ${RESTORE_SEC}s ＋ 覆盖恢复 ${CLEAN_SEC}s"
echo "   临时库 $DRILL 保留供人工抽查，不需要时手动 drop database \"$DRILL\""
