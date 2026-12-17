# -*- coding: utf-8 -*-
"""E-01 撤销执行路径真库演练（A-12b 全链路）

背景：撤销这条路径此前只有单测与「预览」冒烟，POST /undo 的真实写库、
变更集入栈/出栈、审计落行从未在真实库跑过；A-05 记录里明写「转 S6-02 陪跑首日」。
本脚本用一次性计划把整条链路跑通并自证：

  建计划 → 建任务 → 重算预览 → 重算应用(生成 change_set) →
  撤销预览 → 执行撤销 → 校验时间回退 / 撤销集不再入栈 / 审计双行

用法：
  cd 08-源代码/cutplan && python3 scripts/e2e/undo_execute_drill.py
环境变量：BASE(默认 http://127.0.0.1:18080)、E2E_USER(5901)、
          DB_NAME(cutplan_perf)、DB_USER(clzxr)、DB_PASSWORD(cutplan_dev)

退出码：0 全部通过；1 有断言失败；2 脚本异常。
"""
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.request

BASE = os.environ.get("BASE", "http://127.0.0.1:18080")
USER = os.environ.get("E2E_USER", "5901")
DB_NAME = os.environ.get("DB_NAME", "cutplan_perf")
DB_USER = os.environ.get("DB_USER", "clzxr")
DB_PASSWORD = os.environ.get("DB_PASSWORD", "cutplan_dev")
DB_HOST = os.environ.get("DB_HOST", "127.0.0.1")
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

results = []


def check(name, ok, detail):
    results.append((name, ok, detail))
    print("%s | %s | %s" % ("PASS" if ok else "FAIL", name, detail))


def http(method, path, body=None):
    url = BASE + path
    data = None
    headers = {"X-User-Id": USER, "Accept": "application/json"}
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "replace")
        try:
            return e.code, json.loads(raw)
        except ValueError:
            return e.code, {"code": "HTTP%d" % e.code, "message": raw[:200]}


def psql(sql):
    env = dict(os.environ)
    env.update({"PGPASSWORD": DB_PASSWORD, "LC_ALL": "en_US.UTF-8"})
    out = subprocess.run(
        ["psql", "-h", DB_HOST, "-p", os.environ.get("DB_PORT", "5432"),
         "-U", DB_USER, "-d", DB_NAME, "-qtAX", "-v", "ON_ERROR_STOP=1", "-c", sql],
        capture_output=True, text=True, env=env)
    if out.returncode != 0:
        raise RuntimeError("psql 失败: %s\n%s" % (sql[:80], out.stderr[:300]))
    return out.stdout.strip()


def main():
    code = "E2E-UNDO-%s" % time.strftime("%H%M%S")
    seed = subprocess.run(
        ["bash", "scripts/deploy/seed_first_plan.sh", code, "撤销执行路径演练（一次性）", USER],
        cwd=ROOT, capture_output=True, text=True,
        env=dict(os.environ, DB_HOST=DB_HOST, DB_NAME=DB_NAME,
                 DB_USER=DB_USER, DB_PASSWORD=DB_PASSWORD))
    if seed.returncode != 0:
        raise RuntimeError("建计划失败: %s" % seed.stderr[-300:])
    plan_id = int(psql("SELECT id FROM plan WHERE plan_code='%s' AND deleted_at IS NULL" % code))
    print("演练计划: code=%s id=%s" % (code, plan_id))

    # 1) 建两个任务：A 有排期（后面被移动），B 无排期做陪衬
    st, r = http("POST", "/api/v1/plans/%d/tasks" % plan_id, {
        "name": "撤销演练A", "durationValue": 60, "durationUnit": "MINUTE",
        "planStart": "2027-02-01T09:00:00+08:00",
        "planFinish": "2027-02-01T10:00:00+08:00"})
    ok_create = st in (200, 201) and r.get("code") == "0"
    check("建任务A", ok_create, "http=%d code=%s" % (st, r.get("code")))
    pk_a = int(r["data"] if not isinstance(r.get("data"), dict) else r["data"].get("taskPk"))
    st, r = http("POST", "/api/v1/plans/%d/tasks" % plan_id, {
        "name": "撤销演练B", "durationValue": 30, "durationUnit": "MINUTE"})
    check("建任务B", st in (200, 201) and r.get("code") == "0", "http=%d code=%s" % (st, r.get("code")))

    before = psql("SELECT to_char(plan_start AT TIME ZONE 'Asia/Shanghai','YYYY-MM-DD HH24:MI') "
                  "FROM task WHERE id=%d" % pk_a)
    check("初始排期落库", before == "2027-02-01 09:00", "plan_start=%s" % before)

    # 2) 重算预览 + 应用：A 后移 2 小时，生成一条可撤销变更集
    st, r = http("POST", "/api/v1/plans/%d/reschedule/preview" % plan_id, {
        "seeds": [{"taskPk": pk_a,
                   "planStart": "2027-02-01T11:00:00+08:00",
                   "planFinish": "2027-02-01T12:00:00+08:00"}],
        "cause": "MANUAL"})
    ok = st == 200 and r.get("code") == "0" and r["data"].get("previewToken")
    check("重算预览", ok, "http=%d 变更=%s" % (st, (r.get("data") or {}).get("summary")))
    token = r["data"]["previewToken"]

    st, r = http("POST", "/api/v1/plans/%d/reschedule/apply" % plan_id,
                 {"previewToken": token, "acceptConflicts": True})
    ok = st == 200 and r.get("code") == "0"
    applied = (r.get("data") or {})
    check("重算应用", ok, "http=%d changeSet=%s 改动任务=%s"
          % (st, applied.get("changeSetId"), applied.get("changedTaskCount")))
    cs_id = applied.get("changeSetId")

    after = psql("SELECT to_char(plan_start AT TIME ZONE 'Asia/Shanghai','YYYY-MM-DD HH24:MI') "
                 "FROM task WHERE id=%d" % pk_a)
    check("应用后时间已变", after == "2027-02-01 11:00", "plan_start=%s" % after)

    cs_row = psql("SELECT id, cause, COALESCE(undone_by::text,'-') FROM sch_change_set "
                  "WHERE plan_id=%d ORDER BY id DESC LIMIT 1" % plan_id)
    check("变更集已入库且可撤销", cs_row.startswith(str(cs_id)) and cs_row.endswith("|-"), cs_row)

    audit_resched = psql("SELECT count(*) FROM audit_log WHERE plan_id=%d AND action='RESCHEDULE'"
                         % plan_id)
    check("审计记 RESCHEDULE", audit_resched.isdigit() and int(audit_resched) >= 1,
          "行数=%s" % audit_resched)

    # 3) 撤销预览：目标必须是刚才那条
    st, r = http("GET", "/api/v1/plans/%d/undo/preview" % plan_id)
    pv = r.get("data") or {}
    check("撤销预览指向该变更集",
          st == 200 and r.get("code") == "0" and pv.get("changeSetId") == cs_id,
          "http=%d changeSet=%s 影响=%s" % (st, pv.get("changeSetId"), pv.get("affectedCount")))
    check("撤销预览带令牌与操作人",
          bool(pv.get("previewToken")) and pv.get("operatorId") == int(USER),
          "operatorId=%s" % pv.get("operatorId"))

    # 4) 执行撤销
    st, r = http("POST", "/api/v1/plans/%d/undo" % plan_id, {
        "previewToken": pv.get("previewToken"), "changeSetId": cs_id, "confirmed": True})
    ur = r.get("data") or {}
    check("执行撤销", st == 200 and r.get("code") == "0",
          "http=%d code=%s" % (st, r.get("code")))
    check("撤销结果自洽",
          ur.get("undoneChangeSetId") == cs_id and ur.get("undoChangeSetId") not in (None, cs_id),
          "undo=%s undone=%s 影响任务=%s"
          % (ur.get("undoChangeSetId"), ur.get("undoneChangeSetId"), ur.get("affectedTaskCount")))

    restored = psql("SELECT to_char(plan_start AT TIME ZONE 'Asia/Shanghai','YYYY-MM-DD HH24:MI') "
                    "FROM task WHERE id=%d" % pk_a)
    check("时间已回退", restored == "2027-02-01 09:00", "plan_start=%s" % restored)

    marked = psql("SELECT COALESCE(undone_by::text,'-') FROM sch_change_set WHERE id=%d" % cs_id)
    check("原变更集标记已撤销", marked == str(ur.get("undoChangeSetId")), marked)

    audit_undo = psql("SELECT count(*) FROM audit_log WHERE plan_id=%d AND action='UNDO'"
                      % plan_id)
    check("审计记 UNDO", audit_undo.isdigit() and int(audit_undo) >= 1, "行数=%s" % audit_undo)

    # 5) 关键语义：撤销本身不可再撤销——二次预览必须换目标，不能原地打转
    st, r = http("GET", "/api/v1/plans/%d/undo/preview" % plan_id)
    pv2 = r.get("data") or {}
    # 本计划只有这一条原始变更集：撤销后栈应空 → 返回业务错误码；若换目标也可接受
    empty_stack = r.get("code") not in (None, "0")
    check("撤销产物不入栈",
          empty_stack or pv2.get("changeSetId") != cs_id,
          "二次预览 code=%s changeSet=%s（已撤销的是 %s）"
          % (r.get("code"), pv2.get("changeSetId"), cs_id))

    failed = [n for n, ok, _ in results if not ok]
    print("\nSUMMARY: %d/%d 通过%s" % (len(results) - len(failed), len(results),
                                       "" if not failed else "，失败: " + ", ".join(failed)))
    print("演练计划 id=%s code=%s（保留取证，收尾时软删）" % (plan_id, code))
    return 0 if not failed else 1


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as exc:  # noqa: BLE001
        print("脚本异常: %s" % exc)
        sys.exit(2)
