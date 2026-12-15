#!/bin/sh
# 灰度切换。用法：./switch.sh [1|2|both] [版本目录]
#
# 灰度节奏（方案见 T-S5-07 文档）：
#   ./switch.sh 1            只把实例 1 切到 current，实例 2 保持旧版
#   ./switch.sh 2            实例 2 切到 current
#   ./switch.sh both         两个实例都切到 current（全量）
#
# 每次切换都是「停 → 指版本 → 起 → 探活」，失败即自动退回上一版本。
set -eu
cd "$(dirname "$0")"
. ./env.sh

TARGET="${1:?用法: switch.sh <1|2|both> [版本目录]}"
VER_DIR="${2:-$CURRENT}"

switch_one() {
  N="$1"
  OLD_DIR=""
  if [ -f "$RUN/instance-$N.version" ]; then
    OLD_DIR="$(cat "$RUN/instance-$N.version")"
  elif [ -L "$CURRENT" ]; then
    # 没有记录时取上一个 release 目录，**不用 current**——current 可能已被
    # release.sh 指到新版本，拿它当旧版等于没有回退目标
    OLD_DIR="$(ls -1d "$RELEASES"/*/ 2>/dev/null | sed 's:/$::' | sort | tail -2 | head -1)"
  fi
  if [ "$OLD_DIR" = "$( cd "$VER_DIR" && pwd -P )" ]; then
    OLD_DIR=""
  fi

  ./stop.sh "$N" || true
  if ! ./start.sh "$N" "$VER_DIR"; then
    echo "实例 $N 用新版本起不来" >&2
    if [ -n "$OLD_DIR" ] && [ -d "$OLD_DIR" ]; then
      echo "自动退回：$OLD_DIR" >&2
      ./stop.sh "$N" --force || true
      ./start.sh "$N" "$OLD_DIR" || echo "退回也失败，需要人工介入" >&2
    fi
    return 1
  fi

  readlink -f "$VER_DIR" > "$RUN/instance-$N.version" 2>/dev/null || echo "$VER_DIR" > "$RUN/instance-$N.version"
  echo "实例 $N 已切到 $(cat "$RUN/instance-$N.version")"
}

case "$TARGET" in
  1) switch_one 1 || exit 1 ;;
  2) switch_one 2 || exit 1 ;;
  # 不能写 `switch_one 1 && switch_one 2` 后什么都不接：命令链失败时脚本仍会
  # 继续跑到下面的 healthcheck，而旧进程还占着端口→端口 200→报「全部探活通过」。
  # 这就是 E-1 同一类错误：把失败当成功。启动失败必须直接退出。
  both) { switch_one 1 && switch_one 2; } || exit 1 ;;
  *) echo "只能是 1 / 2 / both" >&2; exit 2 ;;
esac

./healthcheck.sh || { echo "切换后探活失败" >&2; exit 1; }
