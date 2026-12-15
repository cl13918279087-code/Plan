# -*- coding: utf-8 -*-
"""T-S5-03 慢查询核对：对六个场景的核心 SQL 跑 EXPLAIN (ANALYZE, BUFFERS)。

为什么用 EXPLAIN 而不是 pg_stat_statements：该扩展要改 shared_preload_libraries
并重启整个 PG 实例，本机还有别的库在用；为了一个单机基线报告去重启服务不值当。
EXPLAIN ANALYZE 给的是同一条 SQL 的真实执行计划与耗时，对「有没有走索引、
扫了多少行、有没有排序落地（external merge / disk）」足够定论。

结果写 JSON，供 generate_report.py 引用。
"""
import json
import os
import re
import subprocess
import sys

DB = "cutplan_perf"
USER = "clzxr"
PSQL = "/opt/homebrew/opt/postgresql@15/bin/psql"

# (标签, 说明, SQL)。SQL 里用参数占位，执行时替换成具体值
CASES = [
    (
        "tree-root",
        "任务树根层：取 plan1 的顶层任务",
        "SELECT id, task_id, parent_id, wbs_code, sort_no, name, level"
        " FROM task WHERE plan_id = 1 AND parent_id IS NULL AND deleted_at IS NULL"
        " ORDER BY sort_no",
    ),
    (
        "tree-children",
        "展开一层：按父取子（plan1 根节点）",
        "SELECT id, task_id, parent_id, wbs_code, sort_no, name, level"
        " FROM task WHERE plan_id = 1 AND parent_id = (SELECT id FROM task"
        " WHERE plan_id = 1 AND parent_id IS NULL AND deleted_at IS NULL"
        " ORDER BY sort_no LIMIT 1) AND deleted_at IS NULL ORDER BY sort_no",
    ),
    (
        "count-children-null",
        "顶层同级计数（D-02 的 SQL）：parent_id IS NULL",
        "SELECT count(*) FROM task WHERE plan_id = 1 AND parent_id IS NULL AND deleted_at IS NULL",
    ),
    (
        "gantt-page",
        "甘特视窗分页：10 万行计划按时间窗 + limit 500",
        "SELECT id, task_id, plan_start, plan_finish FROM task"
        " WHERE plan_id = 2 AND deleted_at IS NULL AND plan_start IS NOT NULL"
        " ORDER BY plan_start, sort_no LIMIT 500",
    ),
    (
        "subtree-prefix",
        "子树前缀查询（物化路径）",
        "SELECT id, wbs_code FROM task WHERE plan_id = 2 AND deleted_at IS NULL"
        " AND wbs_code LIKE '1.1%' ORDER BY wbs_code",
    ),
    (
        "export-full",
        "导出全量取数：10 万行计划一次性读",
        "SELECT id, task_id, name, wbs_code, sort_no, level FROM task"
        " WHERE plan_id = 2 AND deleted_at IS NULL ORDER BY wbs_code, sort_no",
    ),
]


def run_sql(sql):
    cmd = [PSQL, "-U", USER, "-d", DB, "-X", "-A", "-F", "|", "-c",
           "EXPLAIN (ANALYZE, BUFFERS, FORMAT TEXT) " + sql]
    out = subprocess.run(cmd, capture_output=True, text=True,
                         env={**os.environ, "LC_ALL": "en_US.UTF-8"})
    if out.returncode != 0:
        return {"error": out.stderr.strip()[:500]}
    plan = out.stdout.strip().splitlines()
    text = "\n".join(plan)

    # 从计划文本里抽可判定的信号，而不是让人去读 40 行计划
    m = re.search(r"Execution Time: ([\d.]+) ms", text)
    rows = re.search(r"rows=(\d+)", text)
    seq = "Seq Scan on task" in text
    idx = "Index Scan" in text or "Index Only Scan" in text or "Bitmap Index Scan" in text
    disk_sort = "external merge Disk" in text or "Sort Method: external" in text
    return {
        "executionMs": float(m.group(1)) if m else None,
        "firstRows": int(rows.group(1)) if rows else None,
        "seqScan": seq,
        "indexScan": idx,
        "diskSort": disk_sort,
        "planHead": plan[:6],
    }


def main():
    result = []
    for label, desc, sql in CASES:
        r = run_sql(sql)
        r.update({"label": label, "desc": desc})
        result.append(r)
        print(f"{label:22s} {r.get('executionMs')} ms  seq={r.get('seqScan')}"
              f" idx={r.get('indexScan')} diskSort={r.get('diskSort')}", file=sys.stderr)

    out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "results",
                       "explain.json")
    with open(out, "w", encoding="utf-8") as f:
        json.dump(result, f, ensure_ascii=False, indent=2)
    print(f"written {out}", file=sys.stderr)


if __name__ == "__main__":
    main()
