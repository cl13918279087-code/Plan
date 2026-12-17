# -*- coding: utf-8 -*-
"""生成 T-S5-03 压测数据集（5000 任务/15000 依赖 + 10 万行导出集）。

直接输出 COPY 文本，psql -f 执行，避免 10 万条 INSERT 的往返开销。
"""
import io
import os

OUT = "/tmp/cutplan_perf_seed.sql"

FAR_PAST = "2027-01-04 00:00:00+08"


def wbs(segs):
    return ".".join(str(s) for s in segs)


def main():
    buf = io.StringIO()
    w = buf.write
    w("BEGIN;\n")
    w("TRUNCATE dependency, task, plan_member, plan_calendar, plan RESTART IDENTITY CASCADE;\n")

    plans = []  # (plan_id, code, name, calendar_id, created_by)
    write_plans(w, plans)
    write_members(w)
    write_tasks_5000(w)
    write_deps(w)
    write_tasks_100k(w)
    w("COMMIT;\n")
    # 复制装载（COPY）写的是显式 id，不推进序列；不同步就会让下一条普通 INSERT
    # 撞到主键上——冒烟实跑就是这样炸出 500 的。生产做数据迁移同理。
    # plan / plan_calendar 也写显式 id（plan_member 不写，走序列，无需补）。
    w("SELECT setval('plan_id_seq', (SELECT COALESCE(MAX(id), 1) FROM plan));\n")
    w("SELECT setval('plan_calendar_id_seq', (SELECT COALESCE(MAX(id), 1) FROM plan_calendar));\n")
    w("SELECT setval('task_id_seq', (SELECT COALESCE(MAX(id), 1) FROM task));\n")
    w("SELECT setval('task_id_seq_global', (SELECT MAX(task_id::bigint) FROM task));\n")
    w("SELECT setval('dependency_id_seq', (SELECT COALESCE(MAX(id), 1) FROM dependency));\n")
    w("ANALYZE task; ANALYZE dependency;\n")

    with open(OUT, "w", encoding="utf-8") as f:
        f.write(buf.getvalue())
    print("written", OUT, len(buf.getvalue()), "bytes")


def write_plans(w, plans):
    w("INSERT INTO plan (id, plan_code, plan_name, batch_no, cutover_start, cutover_finish,"
      " calendar_id, status, numbering_scope, created_by, updated_by) VALUES\n")
    w("(1,'PERF5000','压测-5000任务','B2027-P1','2027-01-04 20:00:00+08','2027-01-05 06:00:00+08',"
      "1,'DRAFT','GLOBAL',1,1),\n")
    w("(2,'PERF100K','压测-10万行导出','B2027-P2','2027-01-04 20:00:00+08','2027-01-05 06:00:00+08',"
      "2,'DRAFT','GLOBAL',1,1);\n")
    w("INSERT INTO plan_calendar (id, plan_id, cal_name, day_minutes, work_week, work_periods,"
      " holidays, created_by, updated_by) VALUES\n")
    wp = "'[{\"start\":\"00:00:00\",\"end\":\"23:59:00\"}]'::jsonb"
    w(f"(1,1,'7x24',1440,'{{1,2,3,4,5,6,7}}',{wp},'{{}}',1,1),\n")
    w(f"(2,2,'7x24',1440,'{{1,2,3,4,5,6,7}}',{wp},'{{}}',1,1);\n")


def write_members(w):
    """重建成员角色（TRUNCATE 会一并清掉）。

    <p>必须有 OWNER：基线发布/撤销只对 OWNER 开放（PlanRole.canManageBaseline），
    而此前种子只靠手工插过 EDITOR/VIEWER，重播一次就全没了——
    联调时表现为基线接口一律 E10003，看起来像权限 bug，其实是没有数据。
    """
    w("INSERT INTO plan_member (plan_id, user_id, role, data_scope, created_by) VALUES\n")
    rows = []
    for plan_id in (1, 2):
        rows.append(f"({plan_id},5001,'OWNER','ALL',1)")
        rows.append(f"({plan_id},5002,'VIEWER','ALL',1)")
        rows.append(f"({plan_id},5003,'EDITOR','ALL',1)")
    w(",\n".join(rows) + ";\n")


def write_tasks_5000(w):
    """10 个 L1 × 10 个 L2 × 49 个叶子 = 5010 个任务，层级 3。"""
    w("COPY task (id, task_id, plan_id, parent_id, wbs_code, sort_no, level, is_summary, name,"
      " plan_start, plan_finish, duration_minutes, duration_unit, calendar_id, is_milestone,"
      " time_locked, constraint_type, status, progress, executor_ids, version, created_by,"
      " updated_by) FROM stdin;\n")
    tid = 0
    next_task_no = 900001
    start = "2027-01-04 20:00:00+08"
    finish = "2027-01-04 21:00:00+08"
    for p1 in range(1, 11):
        tid += 1
        l1 = tid
        w(f"{l1}\t{next_task_no:06d}\t1\t\\N\t{p1}\t{p1}\t1\tt\t阶段{p1}\t{start}\t{finish}\t60\tMINUTE\t"
          f"1\tf\tf\tASAP\tNOT_STARTED\t0\t{{}}\t0\t1\t1\n")
        next_task_no += 1
        for p2 in range(1, 11):
            tid += 1
            l2 = tid
            w(f"{l2}\t{next_task_no:06d}\t1\t{l1}\t{p1}.{p2}\t{p2}\t2\tt\t组{p1}-{p2}\t{start}\t{finish}\t60\tMINUTE\t"
              f"1\tf\tf\tASAP\tNOT_STARTED\t0\t{{}}\t0\t1\t1\n")
            next_task_no += 1
            for p3 in range(1, 50):
                tid += 1
                w(f"{tid}\t{next_task_no:06d}\t1\t{l2}\t{p1}.{p2}.{p3}\t{p3}\t3\tf\t任务{p1}-{p2}-{p3}\t{start}\t{finish}\t60\tMINUTE\t"
                  f"1\tf\tf\tASAP\tNOT_STARTED\t0\t{{}}\t0\t1\t1\n")
                next_task_no += 1
    w("\\.\n")
    print("plan1 tasks", tid)


def write_deps(w):
    """叶子按插入序构成主链（500 条跨组边），再加 14500 条「前向跳跃」边，总计 15000。"""
    w("COPY dependency (plan_id, predecessor_id, successor_id, dep_type, lag_minutes, created_by)"
      " FROM stdin;\n")
    # 叶子 id 序列：从 12 开始，每组 49 个，组间隔 11（L1 + 10 个 L2 之后第一条叶子）
    leaves = []
    # 重建精确的叶子 id：L1=1, 然后每段 1 个 L2 + 49 叶
    cur = 0
    for p1 in range(10):
        cur += 1  # L1
        for p2 in range(10):
            cur += 1  # L2
            for p3 in range(49):
                cur += 1
                leaves.append(cur)
    assert len(leaves) == 4900, len(leaves)
    edges = set()

    def emit(a, b):
        if a == b:
            return
        key = (a, b)
        if key in edges:
            return
        edges.add(key)
        w(f"1\t{a}\t{b}\tFS\t0\t1\n")

    # 主链：每个叶子 → 下一个叶子（跨组也连），共 4899
    for i in range(len(leaves) - 1):
        emit(leaves[i], leaves[i + 1])
    # 旁支：每个叶子向后跳 50/137/311 个位置，累计补到 15000
    offsets = (50, 137, 311)
    i = 0
    while len(edges) < 15000 and i < len(leaves):
        for off in offsets:
            if i + off < len(leaves):
                emit(leaves[i], leaves[i + off])
                if len(edges) >= 15000:
                    break
        i += 1
    w("\\.\n")
    print("deps", len(edges))


def write_tasks_100k(w):
    """10 万个平铺叶子（一个 L1 汇总下），用于 10 万行导出。"""
    w("COPY task (id, task_id, plan_id, parent_id, wbs_code, sort_no, level, is_summary, name,"
      " plan_start, plan_finish, duration_minutes, duration_unit, calendar_id, is_milestone,"
      " time_locked, constraint_type, status, progress, executor_ids, version, created_by,"
      " updated_by) FROM stdin;\n")
    base = 100000
    root = base + 1
    w(f"{root}\t000001\t2\t\\N\t1\t1\t1\tt\t导出根\t2027-01-04 20:00:00+08\t2027-01-04 21:00:00+08\t60\tMINUTE\t"
      f"2\tf\tf\tASAP\tNOT_STARTED\t0\t{{}}\t0\t1\t1\n")
    for i in range(1, 100001):
        pk = base + 1 + i
        w(f"{pk}\t{i + 1:06d}\t2\t{root}\t1.{i}\t{i}\t2\tf\t导出任务{i}\t2027-01-04 20:00:00+08\t"
          f"2027-01-04 21:00:00+08\t60\tMINUTE\t2\tf\tf\tASAP\tNOT_STARTED\t0\t{{}}\t0\t1\t1\n")
    w("\\.\n")
    print("plan2 tasks", 100001)


if __name__ == "__main__":
    main()
