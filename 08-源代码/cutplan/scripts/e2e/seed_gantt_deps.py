# -*- coding: utf-8 -*-
"""E-05b 前置：给 E-05 的 5010 任务计划灌 15000 条 FS 依赖（不动既有计划）。

为什么单独一个脚本：E-05 只造了任务、**0 条依赖**，所以「依赖线绘制」在真机上一直没有证据。
15000 条正好对上 T-S5-03 压测集的依赖规模。

无环保证：叶子按 wbs 排个全局名次 rank，只允许 rank 小的指向 rank 大的，
差 1/2/3 各一遍（4900×3=14700），再补 300 条差 4 → 15000。rank 严格递增即天然无环，
不需要跑环检测去「碰运气」。

用法：
  python3 scripts/e2e/seed_gantt_deps.py                 # 取最新的 E2E-GANTT-* 计划
  PLAN=19 python3 scripts/e2e/seed_gantt_deps.py         # 指定计划
  RESET=1 ...                                            # 先删该计划已有依赖再灌
"""
import os
import subprocess
import sys

DB = dict(host=os.environ.get("DB_HOST", "127.0.0.1"),
          port=os.environ.get("DB_PORT", "5432"),
          name=os.environ.get("DB_NAME", "cutplan_perf"),
          user=os.environ.get("DB_USER", "clzxr"),
          pwd=os.environ.get("DB_PASSWORD", "cutplan_dev"))

TARGET = 15000


def psql(sql, quiet=True):
    env = dict(os.environ, PGPASSWORD=DB["pwd"], LC_ALL="en_US.UTF-8")
    args = ["psql", "-h", DB["host"], "-p", DB["port"], "-U", DB["user"], "-d", DB["name"],
            "-qtAX", "-v", "ON_ERROR_STOP=1"]
    if quiet:
        args += ["-c", sql]
    out = subprocess.run(args, input=None if quiet else sql, capture_output=True, text=True, env=env)
    if out.returncode != 0:
        raise RuntimeError("psql 失败: %s" % out.stderr[:400])
    return out.stdout.strip()


def main():
    plan = os.environ.get("PLAN")
    if not plan:
        plan = psql("SELECT id FROM plan WHERE plan_code LIKE 'E2E-GANTT%' "
                    "AND deleted_at IS NULL ORDER BY id DESC LIMIT 1")
    if not plan:
        print("FAIL 找不到 E2E-GANTT 计划，先跑 seed_gantt_bulk.py")
        return 1
    plan = int(plan)

    leaves = int(psql("SELECT count(*) FROM task WHERE plan_id=%d AND is_summary=false" % plan))
    if leaves < 4900:
        print("FAIL 叶子任务只有 %d 个，先跑 seed_gantt_bulk.py" % leaves)
        return 1

    if os.environ.get("RESET") == "1":
        psql("DELETE FROM dependency WHERE plan_id=%d" % plan)

    # d=1/2/3 各一遍 + 头部 306 条 d=4。
    # 为什么是 306 不是 300：d=1/2/3 到队尾各断 1/2/3 条（rn+d 越界），
    # 合计 4899+4898+4897=14694，差 306 才到 15000。写死 300 会少 6 条。
    sql = """
WITH ranked AS (
  SELECT id, row_number() OVER (ORDER BY wbs_code) AS rn
  FROM task WHERE plan_id = %(plan)s AND is_summary = false
), edges AS (
  SELECT rn AS a, rn + d AS b FROM ranked CROSS JOIN generate_series(1, 3) d
  UNION ALL
  SELECT rn, rn + 4 FROM ranked WHERE rn <= 306
)
INSERT INTO dependency (plan_id, predecessor_id, successor_id, dep_type, lag_minutes, created_by)
SELECT %(plan)s, p.id, s.id, 'FS', 0, 5001
FROM edges e
JOIN ranked p ON p.rn = e.a
JOIN ranked s ON s.rn = e.b
ON CONFLICT (predecessor_id, successor_id) DO NOTHING;
""" % {"plan": plan}
    psql(sql, quiet=False)
    psql("SELECT setval('dependency_id_seq', (SELECT COALESCE(MAX(id), 1) FROM dependency));")

    n = int(psql("SELECT count(*) FROM dependency WHERE plan_id=%d" % plan))
    print("plan=%d dependencies=%d (目标 %d)" % (plan, n, TARGET))
    if n != TARGET:
        print("FAIL 依赖数不符")
        return 1
    print("PASS 依赖数据集就绪 plan=%d" % plan)
    return 0


if __name__ == "__main__":
    sys.exit(main())
