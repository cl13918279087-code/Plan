#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""汇总各模块 JaCoCo 行覆盖率。

为什么要有它：jacoco 的报告是「一个模块一份 CSV」，六份摆在那儿没人会去加。
本项目最大的误判源就是只看某一层——infrastructure 单测只覆盖 31%，看着像仓储层没测，
实际上 20 个 IT 把它盖到 94%。所以：

- `mvn verify -DskipITs=false` 之后报告里已经是「单测 + IT」合并结果（两段 agent 共用 jacoco.exec）
- 本脚本只做一件事：把六份 CSV 加总成一行，让 CI 日志里有个可读的总数

用法：python3 scripts/tools/coverage_summary.py   （在 cutplan 仓库根跑）
退出码：0 = 正常输出；1 = 一份报告都没找到（说明 agent 没挂上，不能当成 0% 通过）
"""
import csv
import os
import sys

MODULES = [
    "cutplan-domain",
    "cutplan-application",
    "cutplan-infrastructure",
    "cutplan-adapter-web",
    "cutplan-adapter-job",
    "cutplan-bootstrap",
]

# 回归底线：只在「没有任何报告」时兜底，正常判断由 pom 里的 jacoco:check 做
FLOOR = 0.25


def agg(path):
    covered = missed = 0
    with open(path, newline="", encoding="utf-8") as fh:
        for row in csv.DictReader(fh):
            covered += int(row["LINE_COVERED"])
            missed += int(row["LINE_MISSED"])
    return covered, missed


def main():
    rows = []
    found = 0
    for mod in MODULES:
        report = os.path.join(mod, "target", "site", "jacoco", "jacoco.csv")
        if os.path.exists(report):
            covered, missed = agg(report)
            found += 1
        else:
            covered, missed = 0, 0
        rows.append((mod, covered, missed))

    if not found:
        print("FAIL: 一份 jacoco.csv 都没找到——agent 没挂上，不能当成 0% 通过")
        return 1

    print(f"{'模块':<24}{'行覆盖':>14}{'覆盖率':>9}")
    tc = tm = 0
    for mod, covered, missed in rows:
        total = covered + missed
        ratio = f"{covered / total * 100:.1f}%" if total else "-"
        print(f"{mod:<24}{covered:>6}/{total:<7}{ratio:>9}")
        tc += covered
        tm += missed

    grand = tc / (tc + tm) if tc + tm else 0
    print("")
    print(f"合计 {tc}/{tc + tm} = {grand * 100:.1f}%")
    if grand < FLOOR:
        print(f"FAIL: 合计行覆盖 {grand * 100:.1f}% 低于底线 {FLOOR * 100:.0f}%")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
