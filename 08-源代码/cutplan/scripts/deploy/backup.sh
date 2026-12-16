#!/bin/sh
# 数据库备份。用法：./backup.sh [标签]
# 产出：backups/<时间戳>-<标签>.dump + .sha256，并校验可读（pg_restore -l）。
set -eu
cd "$(dirname "$0")"
. ./env.sh

TAG="${1:-manual}"
STAMP="$(date +%Y%m%d-%H%M%S)"
OUT="$BACKUPS/$STAMP-$TAG.dump"

echo "备份 $DB_NAME → $OUT"
# -Fc 自定义格式：可选择性恢复单表，且自带压缩
pg_dump -h "$DB_HOST" -p "$DB_PORT" -U "$DB_USER" -d "$DB_NAME" -Fc -f "$OUT"

# 校验：备份文件读不出目录就等于没有备份
if ! pg_restore -l "$OUT" > /dev/null 2>&1; then
  echo "备份文件自检失败：$OUT" >&2
  exit 1
fi

if command -v shasum > /dev/null 2>&1; then
  shasum -a 256 "$OUT" > "$OUT.sha256"
else
  sha256sum "$OUT" > "$OUT.sha256"
fi

SIZE="$(du -h "$OUT" | awk '{print $1}')"
echo "完成：${OUT}（${SIZE}）"
echo "$OUT"
