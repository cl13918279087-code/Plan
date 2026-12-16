#!/bin/sh
# 灰度名单管理 + 全量/回退一键切换（T-S5-10 切片 10-a / 10-b）。
#
# 用法：
#   ./canary.sh add 5001 5002      把用户加进灰度名单（幂等）
#   ./canary.sh remove 5001        从名单移除
#   ./canary.sh list               查看当前名单与实际生效的 nginx 配置
#   ./canary.sh promote            结束灰度 → 全量（两实例都在稳定池，名单清空）
#   ./canary.sh demote             回退 → 回到灰度形态（稳定池只有实例 1）
#
# 为什么单独一个脚本管名单：
# 1) 加一个灰度用户不该重渲染整份 nginx 配置——重渲染会把 GRAY_MODE 状态、
#    路径替换、端口覆盖等一并重算，一次手抖就把灰度形态改回全量。
# 2) 名单是运行期数据，配置是发布物。混在一起的结果是「谁记得上次的
#    GRAY_USERS 环境变量是什么」这种无法审计的状态。
#
# 为什么改完必须回读校验：
# 脚本改文件成功 ≠ nginx 已生效。E-1/D-17 那类「回显成功、实际没切」的事故，
# 根因都是只信自己的 echo。这里改完一定 grep 一遍实际配置再说话。
set -eu
cd "$(dirname "$0")"
. ./env.sh

NGINX_DIR="${NGINX_DIR:-$DEPLOY_ROOT/nginx}"
MAP_FILE="$NGINX_DIR/canary_users.map"
CONF="$NGINX_DIR/cutplan.local.conf"
WRAP="$NGINX_DIR/nginx.test.conf"

usage() {
  sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'
  exit 2
}

# 写名单：整份重写再用 mv，避免 reload 读到半个文件（nginx 读不到 include 会起不来）
write_map() {
  TMP="$MAP_FILE.tmp.$$"
  : > "$TMP"
  for U in "$@"; do
    # 只接受数字工号：名单是正则片段，放任任意字符串等于允许注入 nginx 配置
    case "$U" in
      ''|*[!0-9]*) echo "工号只能是数字：$U" >&2; rm -f "$TMP"; exit 2 ;;
    esac
    printf '~^(%s)$  cutplan_canary;\n' "$U" >> "$TMP"
  done
  mv -f "$TMP" "$MAP_FILE"
}

# 从现有名单读出工号（反向解析 ~^(1|2)$ 行）
read_map() {
  [ -f "$MAP_FILE" ] || return 0
  sed -n 's/^~^(\([0-9|]*\))\$.*/\1/p' "$MAP_FILE" | tr '|' '\n' | grep -v '^$' || true
}

reload_nginx() {
  # 没有在跑的 nginx（纯配置演练）就只做配置校验，不当成失败
  if command -v nginx > /dev/null 2>&1 && [ -f "$WRAP" ]; then
    if ! nginx -t -c "$WRAP" -p "$NGINX_DIR" > /dev/null 2>&1; then
      echo "nginx 配置校验失败，拒绝 reload：" >&2
      nginx -t -c "$WRAP" -p "$NGINX_DIR" >&2 || true
      exit 1
    fi
    if [ -f "$NGINX_DIR/nginx.pid" ]; then
      nginx -s reload -c "$WRAP" -p "$NGINX_DIR" > /dev/null 2>&1 || true
      # reload 不是同步生效：老 worker 要把在飞请求跑完才退，新配置接入有秒级窗口。
      # 实测过：add 完立即请求，第一次仍落在稳定池。脚本等一拍，少一次「改了没生效」的误判。
      sleep 1
      echo "已 reload nginx（1s 后生效）"
    else
      echo "nginx 未运行，仅完成配置校验（演练形态）"
    fi
  fi
}

cmd="${1:-}"
[ -n "$cmd" ] || usage
shift || true

case "$cmd" in
  add)
    [ $# -gt 0 ] || usage
    # 合并去重：重复 add 同一个工号不该产生第二行（nginx map 同 key 两行是隐患）
    write_map $( { read_map; for U in "$@"; do echo "$U"; done; } | sort -u )
    echo "当前名单：$(read_map | tr '\n' ' ')"
    reload_nginx
    ;;
  remove)
    [ $# -gt 0 ] || usage
    KEEP=""
    for U in $(read_map); do
      DROP=0
      for R in "$@"; do [ "$U" = "$R" ] && DROP=1; done
      [ "$DROP" = 0 ] && KEEP="$KEEP $U"
    done
    # shellcheck disable=SC2086
    write_map $KEEP
    echo "当前名单：$(read_map | tr '\n' ' ')"
    reload_nginx
    ;;
  list)
    echo "名单文件：$MAP_FILE"
    echo "当前名单：$(read_map | tr '\n' ' ')"
    if [ -f "$CONF" ]; then
      echo "--- 实际生效的 map 段 ---"
      sed -n '/^map .*cutplan_pool/,/^}/p' "$CONF"
    else
      echo "（尚未渲染 ${CONF}，先跑 ./release_web.sh --render）"
    fi
    ;;
  promote)
    # 全量：稳定池拉入实例 2 + 名单清空；渲染后回读校验两件事都真的发生了
    GRAY_MODE=full ./release_web.sh --render
    if ! sed -n '/^upstream cutplan_stable/,/^}/p' "$CONF" | grep -q "18081"; then
      echo "回读校验失败：稳定池没有实例 2，全量未生效" >&2
      exit 1
    fi
    if [ "$(read_map | wc -l | tr -d ' ')" != "0" ]; then
      echo "回读校验失败：灰度名单未清空" >&2
      exit 1
    fi
    echo "已全量：稳定池 = 实例1 + 实例2，灰度名单为空（已回读校验）"
    reload_nginx
    ;;
  demote)
    # 回退到灰度形态：重新按 gray 渲染（应清掉的实例 2 从稳定池移除）
    GRAY_MODE=gray ./release_web.sh --render
    if sed -n '/^upstream cutplan_stable/,/^}/p' "$CONF" | grep -q "18081"; then
      echo "回读校验失败：稳定池仍有实例 2，未真正回到灰度形态" >&2
      exit 1
    fi
    echo "已回到灰度形态：稳定池仅实例 1（已回读校验）"
    reload_nginx
    ;;
  *) usage ;;
esac