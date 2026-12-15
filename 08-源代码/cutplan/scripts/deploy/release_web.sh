#!/bin/sh
# 前端发布。用法：
#   ./release_web.sh <dist目录>        发布一版前端
#   ./release_web.sh --render           只渲染本机 nginx 配置（不改版本）
#   ./release_web.sh --list             看现有前端版本与 current 指向
#
# 为什么前端独立发版、不进 jar：界面改一版要重打 60MB 后端包，还被迫跟着后端一起
# 回滚——两件不同频率的事情被绑成一件。这里用和 jar 一样的套路：版本目录 + current
# 软链，回滚就是改软链，秒级完成。
set -eu
cd "$(dirname "$0")"
. ./env.sh

WEB_ROOT="${WEB_ROOT:-$DEPLOY_ROOT/web}"
WEB_RELEASES="$WEB_ROOT/releases"
WEB_CURRENT="$WEB_ROOT/current"
KEEP="${KEEP:-5}"

render_nginx() {
  TEMPLATE="$(pwd)/nginx/cutplan.conf"
  OUT_DIR="$DEPLOY_ROOT/nginx"
  OUT="$OUT_DIR/cutplan.local.conf"
  [ -f "$TEMPLATE" ] || { echo "找不到模板：$TEMPLATE" >&2; exit 1; }
  mkdir -p "$OUT_DIR"
  # 模板里写的是生产路径 /opt/cutplan；本机演练把它换成真实 DEPLOY_ROOT。
  # 只替换路径，不动 upstream 与灰度规则——否则演练验的不是同一份配置。
  sed "s#/opt/cutplan#$DEPLOY_ROOT#g; s#listen 80;#listen ${WEB_PORT:-8080};#" \
    "$TEMPLATE" > "$OUT"

  # 模板是一段「可 include 到 http{} 的片段」（生产上 cp 进 conf.d 就行，
  # 全局的 upstream/map 在 http 层合法），但单独跑 nginx -t 必须有 events/http
  # 这两层。生成一个只给本机演练用的壳，避免为了测试把生产模板改形。
  MIME=""
  for M in /opt/homebrew/etc/nginx/mime.types /etc/nginx/mime.types /usr/local/etc/nginx/mime.types; do
    [ -f "$M" ] && MIME="$M" && break
  done
  WRAP="$OUT_DIR/nginx.test.conf"
  {
    echo "worker_processes 1;"
    echo "pid $OUT_DIR/nginx.pid;"
    echo "error_log $OUT_DIR/error.log warn;"
    echo "events { worker_connections 256; }"
    echo "http {"
    [ -n "$MIME" ] && echo "  include $MIME;"
    echo "  access_log $OUT_DIR/access.log;"
    echo "  client_body_temp_path $OUT_DIR/tmp_body;"
    echo "  proxy_temp_path $OUT_DIR/tmp_proxy;"
    echo "  fastcgi_temp_path $OUT_DIR/tmp_fastcgi;"
    echo "  uwsgi_temp_path $OUT_DIR/tmp_uwsgi;"
    echo "  scgi_temp_path $OUT_DIR/tmp_scgi;"
    echo "  include $OUT;"
    echo "}"
  } > "$WRAP"

  echo "已渲染：$OUT"
  echo "演练用壳：$WRAP"
  echo "校验：nginx -t -c $WRAP -p $OUT_DIR"
  echo "启动：nginx -c $WRAP -p $OUT_DIR　停止：nginx -s stop -c $WRAP -p $OUT_DIR"
}

case "${1:-}" in
  --render) render_nginx; exit 0 ;;
  --list)
    echo "current → $(readlink "$WEB_CURRENT" 2>/dev/null || echo '（未发布）')"
    ls -1 "$WEB_RELEASES" 2>/dev/null | tail -"$KEEP" || true
    exit 0
    ;;
  "") echo "用法: release_web.sh <dist目录> | --render | --list" >&2; exit 2 ;;
esac

DIST="$1"
[ -f "$DIST/index.html" ] || { echo "不是前端产物目录（缺 index.html）：$DIST" >&2; exit 1; }
ls "$DIST"/assets/*.js >/dev/null 2>&1 || { echo "缺 assets/*.js，可能构建未完成：$DIST" >&2; exit 1; }

TS="$(date +%Y%m%d-%H%M%S)"
TARGET="$WEB_RELEASES/$TS"
mkdir -p "$TARGET"
# 拷到新目录（本来就是空目录，不会出现半份文件）；软链在拷贝完成后才切
cp -R "$DIST"/. "$TARGET"/
[ -f "$TARGET/index.html" ] || { echo "拷贝后仍缺 index.html，发布失败" >&2; exit 1; }

# 切换软链：必须用 ln -sfn。
# 早先写的「先建 current.tmp 再 mv -f tmp current」在 macOS/Linux 上都会把
# current 当成「指向目录的软链」而把 tmp 挪进那个目录里，current 本身没变——
# 表现就是「发布成功但页面还是旧版」。这类错误只能靠发布后看 readlink 才看得出。
ln -sfn "$TARGET" "$WEB_CURRENT"
ACTUAL="$(readlink "$WEB_CURRENT")"
[ "$ACTUAL" = "$TARGET" ] || { echo "软链切换未生效：$ACTUAL ≠ $TARGET" >&2; exit 1; }
echo "已发布前端：$TARGET"
echo "current → $ACTUAL"

# 只留最近 KEEP 个版本；删的时候跳过 current 指向的那个
COUNT="$(ls -1 "$WEB_RELEASES" | wc -l | tr -d ' ')"
if [ "$COUNT" -gt "$KEEP" ]; then
  ls -1d "$WEB_RELEASES"/*/ | sed 's:/$::' | sort | head -n $((COUNT - KEEP)) | while read -r OLD; do
    [ "$OLD" = "$(readlink "$WEB_CURRENT")" ] && continue
    echo "清理旧版本：$OLD"
    rm -rf "$OLD"
  done
fi
