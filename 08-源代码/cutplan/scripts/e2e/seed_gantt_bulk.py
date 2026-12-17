# -*- coding: utf-8 -*-
"""E-05 前置：把 5010 个任务的甘特数据集灌进一个一次性计划（不动既有计划）。

10 个 L1 × 10 个 L2 × 49 个叶子 = 5010，层级 3，结构照 T-S5-03 压测集。
只 INSERT 指定 plan_id 的行，不 TRUNCATE——压测脚本会清库，这里不能。
"""
import os
import subprocess
import sys
import time

DB = dict(host=os.environ.get("DB_HOST", "127.0.0.1"),
          port=os.environ.get("DB_PORT", "5432"),
          name=os.environ.get("DB_NAME", "cutplan_perf"),
          user=os.environ.get("DB_USER", "clzxr"),
          pwd=os.environ.get("DB_PASSWORD", "cutplan_dev"))
ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))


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
    code = "E2E-GANTT-%s" % time.strftime("%H%M%S")
    subprocess.run(["bash", "scripts/deploy/seed_first_plan.sh", code, "甘特大数据（一次性）", "5001"],
                   cwd=ROOT, check=True, capture_output=True,
                   env=dict(os.environ, DB_HOST=DB["host"], DB_NAME=DB["name"],
                            DB_USER=DB["user"], DB_PASSWORD=DB["pwd"]))
    plan = int(psql("SELECT id FROM plan WHERE plan_code='%s' AND deleted_at IS NULL" % code))

    base = int(psql("SELECT COALESCE(MAX(task_id::bigint), 0) FROM task"))

    # 三层结构用一条 INSERT + row_number 生成：SQL 里手算 base+偏移很容易撞号
    # （第一次就这么撞了 (plan,task_id) 唯一键），row_number 天然唯一。
    sql = """
WITH rows AS (
  SELECT 1 AS lvl, p1::text AS wbs, p1 AS sort_no, true AS summary, '阶段' || p1 AS nm,
         NULL::text AS parent_wbs
  FROM generate_series(1, 10) p1
  UNION ALL
  SELECT 2, p1 || '.' || p2, p2, true, '组' || p1 || '-' || p2, p1::text
  FROM generate_series(1, 10) p1 CROSS JOIN generate_series(1, 10) p2
  UNION ALL
  SELECT 3, p1 || '.' || p2 || '.' || p3, p3, false,
         '任务' || p1 || '-' || p2 || '-' || p3, p1 || '.' || p2
  FROM generate_series(1, 10) p1 CROSS JOIN generate_series(1, 10) p2
       CROSS JOIN generate_series(1, 49) p3
), numbered AS (
  SELECT *, row_number() OVER (ORDER BY lvl, wbs) AS rn FROM rows
)
INSERT INTO task (task_id, plan_id, parent_id, wbs_code, sort_no, level, is_summary, name,
                  plan_start, plan_finish, duration_minutes, duration_unit, calendar_id,
                  is_milestone, time_locked, constraint_type, status, progress, executor_ids,
                  version, created_by, updated_by)
SELECT lpad((%(b)s + rn)::text, 6, '0'), %(plan)s, NULL, wbs, sort_no, lvl, summary, nm,
       '2027-01-04 20:00:00+08', '2027-01-04 21:00:00+08', 60, 'MINUTE',
       (SELECT id FROM plan_calendar WHERE plan_id = %(plan)s ORDER BY id LIMIT 1),
       false, false, 'ASAP', 'NOT_STARTED', 0, '{}', 0, 5001, 5001
FROM numbered;

-- parent_id 用 wbs 反查（同一计划内 wbs 唯一）
UPDATE task c SET parent_id = p.id
FROM task p
WHERE c.plan_id = %(plan)s AND p.plan_id = %(plan)s
  AND c.parent_id IS NULL
  AND p.wbs_code = regexp_replace(c.wbs_code, '[.][0-9]+$', '')
  AND p.wbs_code <> c.wbs_code;
""" % {"plan": plan, "b": base}
    psql(sql, quiet=False)
    psql("SELECT setval('task_id_seq', (SELECT MAX(id) FROM task));"
         "SELECT setval('task_id_seq_global', (SELECT MAX(task_id::bigint) FROM task));")
    n = psql("SELECT count(*) FROM task WHERE plan_id=%d" % plan)
    print("plan=%d code=%s tasks=%s" % (plan, code, n))
    if n != "5010":
        print("FAIL 任务数不符")
        return 1
    print("PASS 数据集就绪 plan=%d" % plan)
    return 0


if __name__ == "__main__":
    sys.exit(main())
