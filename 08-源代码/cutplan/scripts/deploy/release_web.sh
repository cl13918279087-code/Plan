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
  # 灰度名单：本机演练可用 GRAY_USERS="5001|5002" 覆盖；不传则**保留现有名单**
  # （渲染配置不该把运行期刚加的灰度用户抹掉，这是“改配置顺手清名单”的经典坑）。
  MAP_FILE="$OUT_DIR/canary_users.map"
  if [ -n "${GRAY_USERS:-}" ]; then
    printf '~^(%s)$  cutplan_canary;\n' "$GRAY_USERS" > "$MAP_FILE"
  elif [ ! -f "$MAP_FILE" ]; then
    : > "$MAP_FILE"
  fi
  # 监听端口也不能被「不传就回默认」抹掉：本机 8080 常被别的服务占着，
  # 演练时通常用 WEB_PORT=18088 起。若这次没传 WEB_PORT 就把已有的 18088
  # 改回 8080，下一次 nginx reload 直接 bind 失败——而当前进程还跑着旧配置，
  # 现场看上去一切正常，直到重启才发现。与灰度名单同理：改配置不该丢失运行期设定。
  PORT="${WEB_PORT:-}"
  if [ -z "$PORT" ] && [ -f "$OUT" ]; then
    PORT="$(sed -n 's/^[[:space:]]*listen[[:space:]]*\([0-9]\{1,5\}\);.*$/\1/p' "$OUT" | head -1)"
  fi
  PORT="${PORT:-8080}"
  # 端口占位符必须一起渲染：模板写死 18080/18081，而 start.sh 允许换端口，
  # 两处不一致的表现是「实例起来了但 nginx 502」，且只在非默认端口复现。
  sed -e "s#/opt/cutplan#$DEPLOY_ROOT#g" \
      -e "s#listen 80;#listen ${PORT};#" \
      -e "s#@INSTANCE_1_PORT@#${INSTANCE_1_PORT:-18080}#g" \
      -e "s#@INSTANCE_2_PORT@#${INSTANCE_2_PORT:-18081}#g" \
      "$TEMPLATE" > "$OUT"

  # 全量形态（GRAY_MODE=full）：把实例 2 也拉进稳定池，并把灰度名单清空。
  # 不这么做的话，全量上线后稳定池仍只有实例 1 一个后端——它一挂全站 502，
  # 即使实例 2 好好活着。灰度结束必须在 nginx 上做这一步。
  if [ "${GRAY_MODE:-gray}" = "full" ]; then
    # 不用 sed -i（BSD 要跟空参数、GNU 不要），改完再 mv，两个平台都能跑
    sed \
      -e "s#^    \# CUTPLAN_STABLE_EXTRA.*#    server 127.0.0.1:${INSTANCE_2_PORT:-18081} max_fails=3 fail_timeout=10s;#" \
      "$OUT" > "$OUT.tmp" && mv -f "$OUT.tmp" "$OUT"
    # 全量后灰度名单必须清空：留着等于“全部用户又被打回实例 1”
    : > "$MAP_FILE"
    echo "全量形态：稳定池 = ${INSTANCE_1_PORT:-18080} + ${INSTANCE_2_PORT:-18081}，灰度名单已清空"
  fi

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
    # 演练日志带上 upstream_addr：否则「两个实例都 200」看不出分流是否真的生效
    echo '  log_format drill "$status up=$upstream_addr req=$request";'
    echo "  access_log $OUT_DIR/access.log drill;"
    echo "  client_body_temp_path $OUT_DIR/tmp_body;"
    echo "  proxy_temp_path $OUT_DIR/tmp_proxy;"
    echo "  fastcgi_temp_path $OUT_DIR/tmp_fastcgi;"
    echo "  uwsgi_temp_path $OUT_DIR/tmp_uwsgi;"
    echo "  scgi_temp_path $OUT_DIR/tmp_scgi;"
    echo "  include $OUT;"
    echo "}"
  } > "$WRAP"

  echo "已渲染：$OUT"
  COUNT="$(grep -c . "$MAP_FILE" 2>/dev/null || true)"
  echo "灰度名单：${MAP_FILE}（${COUNT:-0} 条）"
  echo "演练用壳：$WRAP"
  echo "校验：nginx -t -c $WRAP -p $OUT_DIR"
  echo "启动：nginx -c $WRAP -p ${OUT_DIR}　停止：nginx -s stop -c $WRAP -p $OUT_DIR"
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
