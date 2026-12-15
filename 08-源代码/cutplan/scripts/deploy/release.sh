#!/bin/sh
# 发布一个新版本。用法：./release.sh <jar路径>
# 做法：建 releases/<时间戳> 目录 → 拷 jar → current 指向它；不重启（重启交给 deploy/switch）。
set -eu
cd "$(dirname "$0")"
. ./env.sh

JAR_SRC="${1:?用法: release.sh <jar路径>}"
[ -f "$JAR_SRC" ] || { echo "找不到 jar：$JAR_SRC" >&2; exit 1; }

STAMP="$(date +%Y%m%d-%H%M%S)"
VER_DIR="$RELEASES/$STAMP"
mkdir -p "$VER_DIR"
cp "$JAR_SRC" "$VER_DIR/$APP_JAR_NAME"

# 记下这次发布从哪来，回滚要看
echo "$JAR_SRC" > "$VER_DIR/SOURCE"
( cd "$VER_DIR" && shasum -a 256 "$APP_JAR_NAME" > "$APP_JAR_NAME.sha256" 2>/dev/null || true )

# 原子切换软链：ln -sfn 在同一文件系统上是原子的
ln -sfn "$VER_DIR" "$CURRENT"
echo "已发布：$VER_DIR"
echo "current → $(readlink "$CURRENT")"
echo "回滚命令：scripts/deploy/rollback.sh"
