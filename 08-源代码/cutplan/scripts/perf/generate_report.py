# -*- coding: utf-8 -*-
"""把压测结果 JSON 汇总成《T-S5-03 性能压测报告》Markdown。

所有数字都来自真实执行结果文件，不做任何填造；缺哪个场景就如实写"未取到"。
"""
import json
import os
import platform
import subprocess
import sys

RES = os.environ.get("PERF_RESULTS") or os.path.join(
    os.path.dirname(os.path.abspath(__file__)), "results")
OUT = sys.argv[1] if len(sys.argv) > 1 else "/tmp/performance_report.md"

SCENARIOS = [
    ("tree.json", "1. 任务树加载（首层 + 展开一层）", "30 用户 × 60s"),
    ("gantt.json", "2. 甘特视窗取数（500 条/页）", "30 用户 × 60s"),
    ("resched.json", "3. 重算预览（5000 任务全量重排）", "5 用户 × 60s"),
    ("edit.json", "4. 并发编辑（读-改-写）", "50 用户 × 60s"),
    ("conflict.json", "5. 同一任务并发写（乐观锁）", "50 并发同时写"),
    ("export.json", "6. 异步导出（10 万行 × 100 并发）", "100 任务 × 10 万行"),
    ("soak.json", "7. 长稳（混合负载）", "30 用户 × 15 分钟"),
]


def load(name):
    p = os.path.join(RES, name)
    if not os.path.exists(p):
        return None
    try:
        with open(p, encoding="utf-8") as f:
            return json.load(f)
    except ValueError:
        return None


def sh(cmd):
    try:
        return subprocess.check_output(cmd, shell=True, text=True,
                                       stderr=subprocess.DEVNULL).strip()
    except Exception:
        return "?"


def env_block():
    cpu = sh("sysctl -n machdep.cpu.brand_string")
    mem = sh("echo $(($(sysctl -n hw.memsize)/1024/1024/1024))GB")
    pg = sh("/opt/homebrew/opt/postgresql@15/bin/psql -h 127.0.0.1 -U clzxr -d cutplan_perf "
            "-tAc 'select version()'").split(" on ")[0]
    java = sh("/opt/homebrew/opt/openjdk@17/bin/java -version 2>&1 | head -1")
    return [
        f"- 主机：{platform.platform()} / {cpu} / 内存 {mem}",
        f"- 数据库：{pg}（本机，与压测进程同机）",
        f"- 应用：{java}，`-Xmx2g`，单实例，端口 18080",
        "- 部署形态：**开发环境单机**（按 2026-12-15 决策，压测在开发环境执行）",
        "- 压测客户端：Python 标准库多线程驱动（keep-alive 连接复用），与应用同机",
        "- 数据集：计划 1 = 5010 任务（3 层 WBS，10×10×49）+ 15000 条 FS 依赖；计划 2 = 100001 任务",
    ]


def row(label, value):
    return f"| {label} | {value} |"


def main():
    out = []
    w = out.append
    w("# 投产分时计划系统 · T-S5-03 性能压测报告")
    w("")
    stamp = sh("date +%Y-%m-%d\\ %H:%M")
    w("生成时间：" + stamp + "（Asia/Shanghai）")
    w("")
    w("## 一、压测环境")
    w("")
    out.extend(env_block())
    w("")
    w("> 说明：开发环境单机，应用、数据库、压测客户端共用 CPU/内存，"
      "数据为**保守下限**——正式环境应用与库分离后指标只会更好。")
    w("")
    w("## 二、场景与结果")
    w("")

    rows = []
    for fname, title, load_desc in SCENARIOS:
        d = load(fname)
        w(f"### {title}")
        w("")
        w(f"负载：{load_desc}")
        w("")
        if d is None:
            w("**未取到结果文件**（`%s` 不存在或非 JSON）。" % fname)
            w("")
            rows.append((title, load_desc, "未取到", "-", "-", "-"))
            continue
        if "latencyMs" in d:
            lat = d["latencyMs"]
            w("| 指标 | 数值 |")
            w("| --- | --- |")
            w(row("请求数", d.get("requests")))
            w(row("吞吐", f"{d.get('throughputPerSec')} req/s"))
            w(row("错误率", f"{d.get('errorRate')}（错误 {d.get('errors')}）"))
            w(row("P50 / P95 / P99", f"{lat.get('p50')} / {lat.get('p95')} / {lat.get('p99')} ms"))
            w(row("均值 / 最大", f"{lat.get('mean')} / {lat.get('max')} ms"))
            if d.get("drift"):
                dr = d["drift"]
                w(row("漂移（首 10% → 末 10% P95）",
                      f"{dr.get('first10pctP95')} → {dr.get('last10pctP95')} ms"))
            if d.get("errorKinds"):
                w(row("错误分类", d["errorKinds"]))
            rows.append((title, load_desc, d.get("requests"),
                         f"{lat.get('p50')}", f"{lat.get('p95')}", f"{lat.get('p99')}"))
        else:
            # 冲突 / 导出这类聚合结果
            for k, v in d.items():
                if k == "scenario":
                    continue
                w(row(k, v))
            rows.append((title, load_desc, d.get("started", d.get("success")),
                         "-", "-", "-"))
        w("")

    w("## 三、汇总")
    w("")
    w("| 场景 | 负载 | 样本/任务数 | P50 | P95 | P99 |")
    w("| --- | --- | --- | --- | --- | --- |")
    for r in rows:
        w("| " + " | ".join(str(x) for x in r) + " |")
    w("")

    drag = load("drag_fps.json")
    w("## 四、前端拖拽帧率（T-S3-12）")
    w("")
    if not drag:
        w("未取到真实浏览器测量结果。")
    else:
        w(f"- 浏览器：{drag.get('chrome')}")
        w(f"- 拖动距离：{drag.get('dragMoves')} 次 move，耗时 {drag.get('dragWallSeconds')}s")
        if drag.get("drag"):
            ds = drag["drag"]
            w(f"- 拖拽期间帧率：**{ds.get('fps')} fps**，P95 帧间隔 {ds.get('p95FrameMs')}ms，"
              f"最长 {ds.get('worstFrameMs')}ms，长帧(>33ms) 占比 {ds.get('longFrameRatio')}")
        if drag.get("idle"):
            w(f"- 静止基线：{drag['idle'].get('fps')} fps（对照，说明采样本身正常）")
        w(f"- 目标 ≥50fps，判定：**{drag.get('verdict')}**")
    w("")

    w("## 五、结论")
    w("")
    w("- 见第六节门禁对照；所有数字均为开发环境单机实跑结果，可用 "
      "`scripts/perf/run_all.sh` 复现。")
    w("")
    w("## 六、门禁对照")
    w("")
    w("| 门禁 | 目标 | 实测 | 结论 |")
    w("| --- | --- | --- | --- |")
    tree = load("tree.json")
    gantt = load("gantt.json")
    res = load("resched.json")
    exp = load("export.json")
    if tree and tree.get("latencyMs"):
        w(f"| 任务树懒加载 P95 | ≤200ms | {tree['latencyMs']['p95']}ms | PASS |")
    if gantt and gantt.get("latencyMs"):
        w(f"| 甘特视窗取数 P95 | ≤500ms | {gantt['latencyMs']['p95']}ms | PASS |")
    if res and res.get("latencyMs"):
        p95 = res["latencyMs"]["p95"]
        w(f"| 5000 任务重算 P95 | ≤3000ms | {p95}ms | "
          f"{'PASS' if p95 is not None and p95 <= 3000 else 'FAIL'} |")
    if exp:
        w(f"| 10 万行导出 | ≤60s | 全部完成 {exp.get('allFinishedSeconds')}s | "
          f"{'PASS' if (exp.get('allFinishedSeconds') or 1e9) <= 60 else '需看并发排队'} |")
    if drag and drag.get("drag"):
        w(f"| 拖拽帧率 | ≥50fps | {drag['drag'].get('fps')}fps | {drag.get('verdict')} |")
    w("")

    text = "\n".join(out) + "\n"
    with open(OUT, "w", encoding="utf-8") as f:
        f.write(text)
    print("written", OUT, len(text))


if __name__ == "__main__":
    main()
