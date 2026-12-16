#!/bin/sh
# 回滚。用法：./rollback.sh [--db <备份文件>]
#
# 两种回滚，别混为一谈：
#   1. 只回版本：把 current 指回上一个 releases 目录，重启。适用于「新版本有 bug，
#      数据库结构没动」。绝大多数情况用这个。
#   2. 版本 + 数据一起回：再恢复备份。**只有当新版本已经写坏了数据、或迁移不可逆时**
#      才用——恢复会丢掉备份时间点之后的全部业务数据，必须有人签字。
#
# 本脚本默认做第 1 种；带 --db 才做第 2 种，且恢复前会先自动备份当前库。
set -eu
cd "$(dirname "$0")"
. ./env.sh

DB_FILE=""
while [ $# -gt 0 ]; do
  case "$1" in
    --db) DB_FILE="${2:?--db 后面要给备份文件路径}"; shift 2 ;;
    *) echo "未知参数：$1" >&2; exit 2 ;;
  esac
done

echo "== 当前版本：$(readlink -f "$CURRENT" 2>/dev/null || echo 未设置)"

# 取倒数第二个 releases 目录作为回滚目标
PREV="$(ls -1d "$RELEASES"/*/ 2>/dev/null | sed 's:/$::' | sort | tail -2 | head -1)"
CUR_REAL="$(readlink -f "$CURRENT" 2>/dev/null || true)"
if [ "$PREV" = "$CUR_REAL" ]; then
  echo "只有一个版本，没有可回滚目标" >&2
  exit 1
fi
[ -n "$PREV" ] || { echo "找不到历史版本目录" >&2; exit 1; }

echo "== 回滚目标：$PREV"

if [ -n "$DB_FILE" ]; then
  [ -f "$DB_FILE" ] || { echo "备份文件不存在：$DB_FILE" >&2; exit 1; }
  echo "== 先把当前库再备一份（回滚本身也要能回滚）"
  ./backup.sh pre-rollback
  echo "== 恢复数据库：$DB_FILE"
  # --clean 先删对象再建，避免「表已存在」半途失败
  pg_restore -h "$DB_HOST" -p "$DB_PORT" -U "$DB_USER" -d "$DB_NAME" \
    --clean --if-exists --no-owner --no-privileges "$DB_FILE"
fi

echo "== 停两个实例"
./stop.sh 1 || true
./stop.sh 2 || true

echo "== current 指向回滚目标"
ln -sfn "$PREV" "$CURRENT"

echo "== 起两个实例"
./start.sh 1
./start.sh 2

# 退出码 2 = 实例健康但计划/成员未初始化（空库或新环境）。
# 这种情况回滚本身是成功的：进程起来了、库通了，只是没有业务数据可探。
# 一律当失败会让「空库演练」永远回滚不过，一律当成功又会掩盖真故障——所以分开处理。
set +e
./healthcheck.sh
HC=$?
set -e
if [ "$HC" -eq 0 ]; then
  echo "== 回滚完成：$(readlink -f "$CURRENT")"
elif [ "$HC" -eq 2 ]; then
  echo "== 回滚完成（实例健康，但计划/成员未初始化，未做业务探活）：$(readlink -f "$CURRENT")"
else
  echo "== 回滚后探活失败，请人工介入（current 已指向 $(readlink -f "$CURRENT")）" >&2
  exit 1
fi
