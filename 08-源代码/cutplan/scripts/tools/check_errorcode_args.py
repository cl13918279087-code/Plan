# -*- coding: utf-8 -*-
"""扫描「ErrorCode 文案带 {n} 占位符，但 BusinessException 调用处没传参」的调用点。

机制上 renderMessage() 会按 args 顺序替换 {0}/{1}…；调用处漏传参，
用户就会看到「导入任务不存在：{0}」这种原始占位符（T-S5-06 缺陷 D-09）。
"""
import re
import sys
from pathlib import Path

# 脚本在 <cutplan>/scripts/tools/ 下，ROOT 由自身位置推出——
# 原先写死本机绝对路径，CI 上直接 FileNotFoundError（run 50190255997 实证）。
ROOT = Path(__file__).resolve().parents[2]
CODE_FILE = ROOT / "cutplan-domain/src/main/java/com/bank/cutplan/shared/ErrorCode.java"

enum_re = re.compile(r'\b(E\d{5})\((\d{3}),\s*"((?:[^"\\]|\\.)*)"\)')
placeholders = {}
for m in enum_re.finditer(CODE_FILE.read_text(encoding="utf-8")):
    name, _, msg = m.groups()
    n = len(set(re.findall(r"\{(\d+)\}", msg)))
    if n:
        placeholders[name] = (n, msg)

print(f"带占位符的错误码：{len(placeholders)} 个")
for k, (n, msg) in sorted(placeholders.items()):
    print(f"  {k} 需要 {n} 个参数  {msg}")

problems = []
for path in ROOT.rglob("src/main/java/**/*.java"):
    text = path.read_text(encoding="utf-8")
    for m in re.finditer(r"new\s+BusinessException\(\s*ErrorCode\.(E\d{5})\s*(,?)([^;]*?)\)\s*[;.)]", text, re.S):
        name, comma, rest = m.groups()
        if name not in placeholders:
            continue
        need = placeholders[name][0]
        args = [a for a in rest.split(",") if a.strip()] if rest.strip() else []
        # 允许 (code, cause, args...) 形式：参数个数 >= need
        if len(args) < need:
            line = text[: m.start()].count("\n") + 1
            problems.append((path.relative_to(ROOT), line, name, need, len(args)))

print()
if problems:
    print(f"发现 {len(problems)} 处漏传参：")
    for p, line, name, need, got in problems:
        print(f"  {p}:{line}  {name} 需要 {need} 实得 {got}")
    sys.exit(1)
print("未发现漏传参的调用点")
