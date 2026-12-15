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

mkdir -p "$RELEASES" "$BACKUPS" "$LOGS" "$RUN"
