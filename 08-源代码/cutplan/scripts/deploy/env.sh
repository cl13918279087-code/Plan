#!/bin/sh
# 部署公共变量。用法：. ./env.sh
# 所有脚本都从这里取路径，避免各脚本各写一份路径后漂移。

set -eu

# 发布根目录：每次发布建一个 releases/<版本>-<时间戳>，current 指向在用版本
DEPLOY_ROOT="${DEPLOY_ROOT:-/opt/cutplan}"
RELEASES="${RELEASES:-$DEPLOY_ROOT/releases}"
CURRENT="${CURRENT:-$DEPLOY_ROOT/current}"
BACKUPS="${BACKUPS:-$DEPLOY_ROOT/backups}"
LOGS="${LOGS:-$DEPLOY_ROOT/logs}"
RUN="${RUN:-$DEPLOY_ROOT/run}"

# 应用参数
APP_JAR_NAME="cutplan-bootstrap-1.0.0-SNAPSHOT.jar"
JAVA_BIN="${JAVA_BIN:-/opt/homebrew/opt/openjdk@17/bin/java}"
JAVA_OPTS="${JAVA_OPTS:--Xmx2g -XX:+UseG1GC -XX:MaxGCPauseMillis=200 -Duser.timezone=Asia/Shanghai}"

# 数据目录：导出文件、临时渲染产物都放这里。
# 必须是绝对路径——导出是异步的（HTTP 入队 → worker 渲染 → 另一实例读文件下载），
# 进程工作目录不一致时相对路径会让下载 500（L-37，2026-12-17 真机发现）。
DATA_DIR="${DATA_DIR:-$DEPLOY_ROOT/data}"
export CUTPLAN_EXPORT_DIR="${CUTPLAN_EXPORT_DIR:-$DATA_DIR/exports}"
export CUTPLAN_EXPORT_TMP_DIR="${CUTPLAN_EXPORT_TMP_DIR:-$DATA_DIR/tmp/poi}"

# 双实例端口（同机双实例；生产建议分机，端口可都用 18080）
INSTANCE_1_PORT="${INSTANCE_1_PORT:-18080}"
INSTANCE_2_PORT="${INSTANCE_2_PORT:-18081}"

# 数据库
DB_HOST="${DB_HOST:-127.0.0.1}"
DB_PORT="${DB_PORT:-5432}"
DB_NAME="${DB_NAME:-cutplan_perf}"
DB_USER="${DB_USER:-clzxr}"
export PGPASSWORD="${PGPASSWORD:-cutplan_dev}"

# 授权模式：本地开发可 shadow，生产必须 enforce
PLAN_ACCESS_MODE="${PLAN_ACCESS_MODE:-enforce}"

mkdir -p "$RELEASES" "$BACKUPS" "$LOGS" "$RUN" "$CUTPLAN_EXPORT_DIR" "$CUTPLAN_EXPORT_TMP_DIR"

# 进程存活判定。
# 刻意不用 `kill -0`：它靠「发信号 0」探活，在受限执行环境（沙箱/审计策略）里
# 会被当成信号类危险操作拦截，导致启停脚本整体不可用；而且它要求调用者有权
# 向目标进程发信号，跨用户运维场景下会误判为「已停」。
# `ps -p` 是只读查询，语义相同（进程存在且可见），且不会误发信号。
is_alive() {
  [ -n "${1:-}" ] && ps -p "$1" -o pid= >/dev/null 2>&1
}
