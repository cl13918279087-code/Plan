#!/bin/sh
# 发布一个新版本。用法：./release.sh <jar路径>
# 做法：建 releases/<时间戳> 目录 → 拷 jar → current 指向它；不重启（重启交给 deploy/switch）。
set -eu
cd "$(dirname "$0")"
. ./env.sh

JAR_SRC="${1:?用法: release.sh <jar路径>}"
[ -f "$JAR_SRC" ] || { echo "找不到 jar：$JAR_SRC" >&2; exit 1; }

STAMP="$(date +%Y%m%d-%H%M%S)"

# L-40 守卫：改子模块后 `mvn package` 可能根本没重建 fat jar（bootstrap 自身源码没变，
# 插件判「无需重建」，BUILD SUCCESS 却把旧包发出去）。这里的判定不看 mtime 猜测，
# 只看「源码里有没有比这个 jar 更新的」，比人眼可靠。
REPO_ROOT="$(cd ../.. && pwd)"
if [ "${ALLOW_STALE:-0}" != "1" ]; then
  NEWER="$(find "$REPO_ROOT" -path '*/src/main/*' \
    \( -name '*.java' -o -name '*.xml' -o -name '*.yml' -o -name '*.sql' \) \
    -newer "$JAR_SRC" -print 2>/dev/null | head -3)"
  if [ -n "$NEWER" ]; then
    echo "拒绝发布：jar 比源码旧，先 mvn clean package（L-40）" >&2
    echo "$NEWER" | sed 's/^/  更新过：/' >&2
    echo "  确认这个 jar 就是你要发的，用 ALLOW_STALE=1 $0 <jar> 跳过" >&2
    exit 1
  fi
fi
VER_DIR="$RELEASES/$STAMP"
mkdir -p "$VER_DIR"
cp "$JAR_SRC" "$VER_DIR/$APP_JAR_NAME"

# 记下这次发布从哪来、对应哪个 commit，回滚和「实例跑的到底是哪版」都要看
echo "$JAR_SRC" > "$VER_DIR/SOURCE"
git -C "$REPO_ROOT" rev-parse --short HEAD > "$VER_DIR/GIT_REV" 2>/dev/null || echo unknown > "$VER_DIR/GIT_REV"
( cd "$VER_DIR" && shasum -a 256 "$APP_JAR_NAME" > "$APP_JAR_NAME.sha256" 2>/dev/null || true )

# 原子切换软链：ln -sfn 在同一文件系统上是原子的
ln -sfn "$VER_DIR" "$CURRENT"
echo "已发布：$VER_DIR"
echo "current → $(readlink "$CURRENT")"
echo "回滚命令：scripts/deploy/rollback.sh"
