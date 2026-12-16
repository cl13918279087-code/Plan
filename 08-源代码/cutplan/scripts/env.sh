#!/bin/sh
# 项目环境变量：source 一次即可，避免每条命令都手打 JAVA_HOME 与 Maven 路径。
#   用法：. ./scripts/env.sh          （zsh/bash 均可，注意前面的点）
# 只在当前 shell 生效，不写用户 ~/.zshrc——同一个人的其它项目未必用 JDK 17。
#
# 为什么要这个文件：本机默认为系统自带 JDK（版本不符），Maven 也不是 brew 装的，
# 每次开新窗口都要 export 两条路径，漏一次就得到 "invalid target release: 17"
# 或 "mvn: command not found"，排查成本远高于维护这十行。

# 允许外部覆盖：CI 或换机器时先 export 再 source，这里的默认值就不会生效
CP_JDK="${CP_JDK:-}"
CP_MAVEN_HOME="${CP_MAVEN_HOME:-}"

if [ -z "$CP_JDK" ]; then
    for c in /opt/homebrew/opt/openjdk@17 /usr/lib/jvm/java-17-openjdk-amd64 \
             /usr/lib/jvm/java-17-openjdk "$HOME/tools/jdk-17"; do
        if [ -x "$c/bin/javac" ]; then CP_JDK="$c"; break; fi
    done
fi
if [ -z "$CP_JDK" ]; then
    echo "✗ 未找到 JDK 17。请先 export CP_JDK=/path/to/jdk17 再 source 本文件。" >&2
    return 1 2>/dev/null || exit 1
fi

if [ -z "$CP_MAVEN_HOME" ]; then
    for c in "$HOME/tools/apache-maven-3.9.9" /opt/homebrew/opt/maven /usr/share/maven; do
        if [ -x "$c/bin/mvn" ]; then CP_MAVEN_HOME="$c"; break; fi
    done
fi

export JAVA_HOME="$CP_JDK"
export PATH="$JAVA_HOME/bin:$PATH"
if [ -n "$CP_MAVEN_HOME" ]; then
    export PATH="$CP_MAVEN_HOME/bin:$PATH"
fi

# PostgreSQL 客户端（brew 安装的 15 在 keg-only 路径下，不在默认 PATH）
if [ -d /opt/homebrew/opt/postgresql@15/bin ]; then
    export PATH="/opt/homebrew/opt/postgresql@15/bin:$PATH"
fi
# 本机 PostgreSQL 的库不是 UTF8 locale 聚类时，中文排序与大小写行为会和建库脚本不一致；
# 统一进程 locale 可避开「本地过、换机挂」这类假失败。已有值则不覆盖。
export LC_ALL="${LC_ALL:-en_US.UTF-8}"

echo "JAVA_HOME   = $JAVA_HOME"
echo "mvn         = $(command -v mvn || echo '(未找到)')"
echo "psql        = $(command -v psql || echo '(未找到)')"
"$JAVA_HOME/bin/java" -version 2>&1 | head -1
