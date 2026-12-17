#!/bin/sh
# 准生产主机自检（L-08 备料）。用法（在目标 Linux 主机上）：
#   sh ./verify_host.sh
#
# 为什么要有这个脚本：
#   L-08 要求「systemd / nginx 在实机上验证」，但我们手上只有 macOS 沙箱。
#   与其等到 12-18 才在主机上手忙脚乱地逐条翻手册，不如把「该查什么、合格线是多少」
#   先固化成一条命令：运维把输出贴回来，我方就能判断能不能进发布窗口。
#
# 判定原则：
#   - PASS 合规；FAIL 必须修；SKIP 表示当前平台/未安装，不算失败但要说明。
#   - 不用 `set -e`：这是一份体检单，某项不合格要继续查完其余项，最后用退出码汇总。
set -u
cd "$(dirname "$0")" || exit 1

FAIL=0
SKIP=0
say() { printf '%s\n' "$*"; }
ok() { say "  [PASS] $*"; }
bad() { say "  [FAIL] $*"; FAIL=$((FAIL + 1)); }
skip() { say "  [SKIP] $*"; SKIP=$((SKIP + 1)); }

have() { command -v "$1" >/dev/null 2>&1; }

say "== 准生产主机自检（$(date '+%Y-%m-%d %H:%M:%S %Z')）"

say "== 1/9 平台与时区"
say "  $(uname -s) $(uname -r) $(uname -m)"
TZ_NOW=$(date '+%Z' 2>/dev/null || echo '?')
case "$TZ_NOW" in
  *CST*|*Asia/Shanghai*) ok "时区 ${TZ_NOW}" ;;
  *) bad "时区为 ${TZ_NOW}，应为 Asia/Shanghai（导出文件名与到期提醒都按它算）" ;;
esac

say "== 2/9 JDK 17"
if have java; then
  JV=$(java -version 2>&1 | head -1)
  say "  ${JV}"
  case "$JV" in
    *'"17.'*|*'"17"'*) ok "JDK 17" ;;
    *) bad "JDK 版本不是 17（Spring Boot 3 需要 17+，且 21 未验证）" ;;
  esac
else
  bad "未找到 java，或未在 PATH 中（systemd 单元写的是 /usr/bin/java）"
fi

say "== 3/9 运行用户与目录"
if id cutplan >/dev/null 2>&1; then ok "用户 cutplan 存在"; else bad "用户 cutplan 不存在"; fi
for d in /opt/cutplan /data/cutplan/exports /data/cutplan/tmp/poi; do
  if [ -d "$d" ]; then
    OWNER=$(ls -ld "$d" | awk '{print $3":"$4}')
    ok "目录存在 ${d}（${OWNER}）"
  else
    bad "目录缺失 ${d}（导出与临时目录必须提前建好并授权）"
  fi
done
if [ -f /etc/cutplan/env ]; then
  PERM=$(ls -l /etc/cutplan/env | cut -c1-10)
  case "$PERM" in
    -rw-------) ok "/etc/cutplan/env 权限 600" ;;
    *) bad "/etc/cutplan/env 权限为 ${PERM}，应为 600（里面有库口令）" ;;
  esac
else
  bad "缺少 /etc/cutplan/env（可参考 systemd/env.sample）"
fi

say "== 4/9 systemd 单元语法"
if have systemd-analyze; then
  if systemd-analyze verify ./systemd/cutplan@.service 2>&1 | grep -v '^$' | head -5; then
    :
  fi
  if systemd-analyze verify ./systemd/cutplan@.service >/dev/null 2>&1; then
    ok "cutplan@.service 语法通过"
  else
    bad "cutplan@.service 未通过 systemd-analyze verify（看上面输出）"
  fi
else
  skip "非 systemd 主机或未安装 systemd-analyze（本项只能到实机验）"
fi

say "== 5/9 nginx 配置语法"
if have nginx; then
  # 优先验部署目录里已渲染的配置；仓库里那份是模板，带 @INSTANCE_1_PORT@ 这类占位符，直接验必然报错
  CONF=""
  for f in "${DEPLOY_ROOT:-/opt/cutplan}"/nginx/*.conf; do
    [ -f "$f" ] || continue
    grep -q '@[A-Z_0-9]*@' "$f" && continue
    CONF="$f"
    break
  done
  if [ -z "$CONF" ]; then
    CONF="$(pwd)/nginx/cutplan.conf"
    if grep -q '@[A-Z_0-9]*@' "$CONF"; then
      skip "仓库内为配置模板（含 @INSTANCE_x_PORT@ 占位符），请先 release_web.sh --render 或用实机已渲染的配置（DEPLOY_ROOT/nginx/*.conf）"
      CONF=""
    fi
  fi
  if [ -n "$CONF" ]; then
    if grep -qE '^[[:space:]]*(events|http)[[:space:]]*\{' "$CONF"; then
      if nginx -t -c "$CONF" >/dev/null 2>&1; then
        ok "nginx 配置语法通过（主配置 ${CONF}）"
      else
        bad "nginx 语法检查未通过（${CONF}，看 nginx -t 原始输出）"
      fi
    else
      # 片段结构（只有 upstream/server 段）：拼一份最小主配置再验，否则验的不是我们这份
      TMPD=$(mktemp -d 2>/dev/null || echo /tmp/nginx-chk)
      mkdir -p "${TMPD}/logs"
      cat > "${TMPD}/main.conf" <<EOF
pid ${TMPD}/nginx.pid;
error_log ${TMPD}/logs/error.log;
events { worker_connections 64; }
http { include ${CONF}; }
EOF
      if nginx -t -c "${TMPD}/main.conf" -p "${TMPD}" >/dev/null 2>&1; then
        ok "nginx 配置语法通过（片段 ${CONF} 已并入最小主配置验）"
      else
        bad "nginx 语法检查未通过（${CONF} 并入主配置后仍报错）"
      fi
      rm -rf "$TMPD"
    fi
  fi
else
  skip "未安装 nginx（本项只能到实机验）"
fi

say "== 6/9 端口占用（18080/18081/18090/5432）"
if have lsof || have ss; then
  for p in 18080 18081 18090 5432; do
    if have lsof; then
      HIT=$(lsof -nP -iTCP:"$p" -sTCP:LISTEN 2>/dev/null | awk 'NR==2 {print $1}')
    else
      HIT=$(ss -lntp 2>/dev/null | awk -v p=":$p" '$4 ~ p {print $1; exit}')
    fi
    if [ -n "${HIT}" ]; then
      say "  ${p} 被 ${HIT} 占用（上线前应为空，或正是要部署的实例）"
    else
      ok "${p} 空闲"
    fi
  done
else
  skip "无 lsof/ss，无法检查端口"
fi

say "== 7/9 磁盘（C-8 硬条件：上线分区空闲 ≥30%）"
for m in / /data; do
  [ -d "$m" ] || continue
  PCT=$(df -Pk "$m" | awk 'NR==2 {gsub("%","",$5); print $5}')
  AVAIL=$(( $(df -Pk "$m" | awk 'NR==2 {print $4}') / 1024 ))
  if [ "${PCT}" -le 70 ]; then
    ok "${m} 已用 ${PCT}%（空闲 ${AVAIL}MB）"
  else
    bad "${m} 已用 ${PCT}%（空闲 ${AVAIL}MB），超过 70%，不满足 C-8 的「空闲 ≥30%」"
  fi
done

say "== 8/9 时间同步"
if have timedatectl; then
  if timedatectl show 2>/dev/null | grep -q 'NTPSynchronized=yes'; then
    ok "NTP 已同步"
  else
    bad "NTP 未同步（时钟漂移会让令牌过期判定与到期提醒错乱）"
  fi
else
  skip "无 timedatectl，需人工确认 NTP/chrony"
fi

say "== 9/9 数据库连通"
if have psql; then
  # 用子 shell 源 env.sh：它可能带 set -eu 或 exit，不能把体检脚本一起带走
  if ( . ./env.sh >/dev/null 2>&1; \
       PGPASSWORD="${PGPASSWORD:-}" psql -h "${DB_HOST:-127.0.0.1}" -p "${DB_PORT:-5432}" \
         -U "${DB_USER:-postgres}" -d "${DB_NAME:-postgres}" -tAc 'select 1' >/dev/null 2>&1 ); then
    ok "数据库连通（按 scripts/deploy/env.sh 的配置）"
  else
    say "  说明：env.sh 是本地部署目录配置，主机上应按 /etc/cutplan/env 复核后再测"
    skip "数据库连通未验证（凭据/网络待运维确认）"
  fi
else
  skip "未安装 psql 客户端"
fi

say ""
if [ "$FAIL" -eq 0 ]; then
  say "== 自检通过（SKIP ${SKIP} 项）"
else
  say "== 自检未通过：FAIL ${FAIL} 项，SKIP ${SKIP} 项"
fi
exit "$FAIL"
