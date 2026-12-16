#!/bin/sh
# 静态检查：shell 里「$VAR 紧跟非 ASCII 字符」（D-24 的回归守卫）。
#
# 为什么需要它：UTF-8 locale 下 bash 把全角标点当成变量名的一部分，
# `echo "启动实例 $N：port=$PORT"` 会报 `N？: unbound variable` 并直接退出
# （脚本带 set -u 时）。C locale 下完全复现不出来，所以本地测再多次也发现不了，
# 一上 Linux 服务器（默认 LANG=en_US.UTF-8）就全线启动失败。
#
# 用法：sh scripts/tools/lint_shell_vars.sh [目录，默认 scripts]
# 退出码：0 干净；1 有命中
set -u
TARGET="${1:-scripts}"
PATTERN='[$][A-Za-z_][A-Za-z0-9_]*[^ -~]'
FAIL=0

for f in $(find "$TARGET" -name '*.sh' -type f | sort); do
  # LC_ALL=C 是关键：让 grep 按字节匹配，多字节标点才会被 [^ -~] 捕获
  HITS="$(LC_ALL=C grep -n "$PATTERN" "$f" 2>/dev/null | grep -v ':[[:space:]]*#' || true)"
  if [ -n "$HITS" ]; then
    echo "✗ $f"
    echo "$HITS" | sed 's/^/    /'
    FAIL=1
  fi
done

if [ "$FAIL" -eq 0 ]; then
  echo "✓ 未发现「\$VAR 紧跟非 ASCII 字符」（D-24 守卫）"
fi
exit "$FAIL"
