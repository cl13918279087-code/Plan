#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""投产分时计划系统 · 实施进度检查

解析实施任务清单中的勾选状态，结合仓库证据，输出五段式进度报告。
设计原则：只提示、不代勾。脚本不修改清单文件。
"""
from __future__ import annotations

import re
import subprocess
import sys
from dataclasses import dataclass, field
from datetime import date, datetime, timedelta
from pathlib import Path

PROJECT = Path("/Users/clzxr/Cework/MyWorkspace/投产分时计划")
CHECKLIST = PROJECT / "07-实施计划/投产分时计划系统_实施任务清单_V1.0.md"

PHASES = [
    # 阶段起始周：S0–S4 为历史实际耗时（已全部完成）；S5/S6 按 2026-12-16《紧凑重排实施计划 V1.0》：
    # S6 的准备物（台账/归档/值守包/陪跑包/复盘初稿）不再等全量上线，与 S5 同期并行开工，
    # 所以 S6 起始周从 7 提前到 2。
    ("S0", "环境与骨架", 1),
    ("S1", "任务与结构", 1),
    ("S2", "依赖与排程", 1),
    ("S3", "甘特与协同", 2),
    ("S4", "导入导出与基线", 2),
    ("S5", "联调压测上线", 2),
    ("S6", "上线观察移交", 2),
]
# 紧凑重排后的总周期：W1=2026-12-07 起算，W6 收口（2027-01-09 前）。
# 不取 max(PHASES) 了：S6 起始周提前后 max 会变成 2，把总周期算成 2 周。
TOTAL_WEEKS = 6

# 证据根：代码全部位于 08-源代码/ 下，后端 cutplan、前端 cutplan-web
CODE_ROOT = PROJECT / "08-源代码"
BACKEND_ROOT = CODE_ROOT / "cutplan"
WEB_ROOT = CODE_ROOT / "cutplan-web"

# 任务 -> [(证据根, 相对该根的路径)]。缺失只提示，不判失败。
EVIDENCE = {
    "T-S0-03": [(BACKEND_ROOT, "pom.xml")],
    "T-S0-04": [(BACKEND_ROOT, "cutplan-domain/src/test/java")],
    "T-S0-05": [(BACKEND_ROOT, "cutplan-infrastructure/src/main/resources/db/migration")],
    "T-S0-06": [(BACKEND_ROOT, ".github/workflows"), (BACKEND_ROOT, "Jenkinsfile")],
    "T-S1-02": [(BACKEND_ROOT, "cutplan-domain/src/main/java")],
    "T-S2-13": [(BACKEND_ROOT, "cutplan-domain/src/test/resources/golden")],
    "T-S3-01": [(WEB_ROOT, "package.json")],
    "T-S3-03": [(WEB_ROOT, "src/views/GanttView.vue")],
}

TASK_RE = re.compile(r"^- \[( |x|X|~)\]\s+\*\*(T-S(\d)-\d+)\*\*\s*(.*)$")
KEY_RE = re.compile(r"🔴")


@dataclass
class Task:
    tid: str
    phase: str
    done: bool
    text: str
    key: bool
    started: bool = False   # 清单里写作 [~]：已开工未完成，不计完成但必须出现在关键路径里


@dataclass
class Phase:
    code: str
    name: str
    due_week: int
    tasks: list[Task] = field(default_factory=list)

    @property
    def done(self) -> int:
        return sum(1 for t in self.tasks if t.done)

    @property
    def total(self) -> int:
        return len(self.tasks)


def parse() -> list[Phase]:
    if not CHECKLIST.exists():
        raise SystemExit(f"清单文件不存在：{CHECKLIST}")
    text = CHECKLIST.read_text(encoding="utf-8")
    phases = {p[0]: Phase(*p) for p in PHASES}
    for line in text.splitlines():
        m = TASK_RE.match(line.strip())
        if not m:
            continue
        mark, tid, phase_code, rest = m.group(1), m.group(2), m.group(3), m.group(4)
        key = f"S{phase_code}"
        if key not in phases:
            continue
        phases[key].tasks.append(
            Task(tid=tid, phase=key, done=mark.lower() == "x", text=rest.strip(),
                 key=bool(KEY_RE.search(rest)), started=(mark == "~"))
        )
    return [phases[p[0]] for p in PHASES]


def git_commits_since(days: int = 7) -> tuple[int, str]:
    try:
        out = subprocess.run(
            ["git", "-C", str(PROJECT), "log", f"--since={days} days ago", "--oneline"],
            capture_output=True, text=True, timeout=20, check=False,
        )
        lines = [l for l in out.stdout.strip().splitlines() if l.strip()]
        return len(lines), lines[0] if lines else ""
    except Exception:
        return 0, ""


def bar(done: int, total: int, width: int = 20) -> str:
    if total == 0:
        return "░" * width
    filled = round(width * done / total)
    return "█" * filled + "░" * (width - filled)


def current_week(start: date | None) -> int:
    """以实际启动周（2026-12-07）为 W1 起点，按自然周计数。"""
    if start is None:
        start = date(2026, 12, 7)  # 实际启动周周一（S0 骨架于本周开工）
    delta = (date.today() - start).days
    return max(1, min(TOTAL_WEEKS, delta // 7 + 1))


def main() -> int:
    phases = parse()
    all_tasks = [t for p in phases for t in p.tasks]
    done = sum(1 for t in all_tasks if t.done)
    total = len(all_tasks)
    week = current_week(None)
    today = date.today().isoformat()

    lines: list[str] = []
    lines.append(f"【投产分时计划 · 实施进度】{today}（第 {week} 周 / 共 {TOTAL_WEEKS} 周）")
    lines.append("")
    pct = 0 if total == 0 else round(done * 100 / total)
    started = sum(1 for t in all_tasks if t.started and not t.done)
    lines.append(f"总进度  {bar(done, total)}  {done}/{total}（{pct}%）"
                 + (f"｜进行中 {started} 项" if started else ""))

    # 本周应完成 = 起始周不晚于当前周的各阶段任务
    due_tasks = [t for p in phases if p.due_week <= week for t in p.tasks]
    due_done = sum(1 for t in due_tasks if t.done)
    if due_tasks:
        lines.append(f"截至本周应完成 {len(due_tasks)} 项，实际完成 {due_done} 项")
    lines.append("")

    red: list[str] = []
    suggest: list[str] = []
    warn: list[str] = []

    for p in phases:
        if p.total == 0:
            continue
        if p.done == 0 and week < p.due_week:
            lines.append(f"{p.code} {p.name}  未开始")
            continue
        lines.append(f"{p.code} {p.name}   {bar(p.done, p.total, 14)}  {p.done}/{p.total}")
        for t in p.tasks:
            box = "✅" if t.done else ("◐" if t.started else "☐")
            head = f"  {box} {t.tid} {short(t.text)}"
            lines.append(head)
            # 证据核对
            paths = EVIDENCE.get(t.tid)
            has_ev = bool(paths) and any((root / rel).exists() for root, rel in paths)
            if t.done and paths and not has_ev:
                missing = " / ".join(f"{rel}" for _root, rel in paths)
                warn.append(f"{t.tid}（缺证据：{missing}）")
            if not t.done and has_ev:
                suggest.append(f"{t.tid}（证据已存在）")
            if t.key and not t.done and week > p.due_week:
                red.append(f"{t.tid} 计划 W{p.due_week} 完成，当前 W{week}")
        lines.append("")

    commits, last = git_commits_since(7)
    lines.append(f"近 7 天提交 {commits} 次" + (f"，最新：{last[:60]}" if last else ""))

    if red:
        for r in red:
            lines.append(f"🔴 关键路径：{r}")
    else:
        lines.append("🔴 关键路径：无逾期")
    lines.append("🔔 证据齐备建议勾选：" + ("无" if not suggest else "；".join(suggest)))
    lines.append("⚠️ 已勾选待补证据：" + ("无" if not warn else "；".join(warn)))

    print("\n".join(lines))
    return 0


def short(text: str, limit: int = 40) -> str:
    t = text.replace("｜", " ｜ ")
    t = re.split(r"[｜|]", t)[0].strip()
    t = re.sub(r"^\*\*|\\*\\*$", "", t)
    return t if len(t) <= limit else t[: limit - 1] + "…"


if __name__ == "__main__":
    sys.exit(main())
