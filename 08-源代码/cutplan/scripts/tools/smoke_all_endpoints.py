# -*- coding: utf-8 -*-
"""T-S5-06 缺陷轮：全部 HTTP 端点的真实进程冒烟。

不测"接口能不能通"，测"接口在真实数据与真实权限下会不会炸"：
每个用例带真实身份、真实 planId，断言 HTTP 状态，并抓响应体里的 code。
5xx 一律记为缺陷（P1/P2 按能否自解区分），4xx 按预期清单核对，
不在预期清单里的 4xx 记为"语义待确认"。

用法：python3 smoke_all_endpoints.py [planId]
"""
import json
import sys
import time
import urllib.request
import urllib.error

BASE = "http://127.0.0.1:18080"
PLAN = int(sys.argv[1]) if len(sys.argv) > 1 else 1
EDITOR = "5001"
VIEWER = "5002"
# 同计划的另一个编辑者：用来验证业务层的抢锁冲突（不同人但都有编辑权）
EDITOR2 = "5003"
# 完全不在计划里的用户：用来验证授权层（T-S5-06 后 /tasks/** 也要拦）
STRANGER = "7777"

results = []


def call(method, path, body=None, user=EDITOR, headers=None, raw=False):
    url = BASE + path
    data = None
    hdrs = {}
    if user:
        hdrs["X-User-Id"] = user
    if body is not None:
        data = json.dumps(body).encode()
        hdrs["Content-Type"] = "application/json"
    if headers:
        hdrs.update(headers)
    req = urllib.request.Request(url, data=data, headers=hdrs, method=method)
    t0 = time.time()
    try:
        with urllib.request.urlopen(req, timeout=120) as resp:
            payload = resp.read()
            ms = (time.time() - t0) * 1000
            return resp.status, payload, dict(resp.headers), ms
    except urllib.error.HTTPError as e:
        payload = e.read()
        ms = (time.time() - t0) * 1000
        return e.code, payload, dict(e.headers), ms
    except Exception as e:  # 连接层失败
        ms = (time.time() - t0) * 1000
        return -1, str(e).encode(), {}, ms


def as_json(payload):
    try:
        return json.loads(payload.decode() or "null")
    except Exception:
        return None


def case(name, expect, method, path, body=None, user=EDITOR, check=None):
    status, payload, headers, ms = call(method, path, body, user)
    body_json = as_json(payload)
    code = body_json.get("code") if isinstance(body_json, dict) else None
    ok = status in expect
    detail = ""
    if ok and check is not None:
        try:
            ok, detail = check(body_json, headers)
        except Exception as e:
            ok, detail = False, "断言异常：%s" % e
    results.append({
        "case": name, "method": method, "path": path, "expect": list(expect),
        "status": status, "code": code, "ms": round(ms, 1),
        "ok": ok, "detail": detail,
        "body": None if ok else payload.decode("utf-8", "replace")[:300],
    })
    flag = "OK  " if ok else "FAIL"
    print("%s %-42s %s %s -> %s %s (%.0fms)" %
          (flag, name, method, path, status, code or "", ms))
    return body_json


print("=" * 90)
print("冒烟开始 plan=%d editor=%s viewer=%s" % (PLAN, EDITOR, VIEWER))
print("=" * 90)

# ---------- 读接口 ----------
tree = case("树一层子节点", (200,), "GET", "/api/v1/plans/%d/tasks/tree" % PLAN,
            check=lambda b, h: (isinstance(b.get("data"), list), "节点数=%d" % len(b.get("data") or [])))

lst = case("列表（扇平）", (200,), "GET", "/api/v1/plans/%d/tasks" % PLAN,
           check=lambda b, h: (b["data"].get("total", 0) > 0, "total=%s" % b["data"].get("total")))

case("甘特视窗", (200,), "GET",
     "/api/v1/plans/%d/gantt?viewStart=2027-01-01T00:00:00Z&viewEnd=2027-02-01T00:00:00Z&page=1&size=500" % PLAN,
     check=lambda b, h: (len(b["data"].get("tasks") or []) > 0,
                         "行数=%s" % len(b["data"].get("tasks") or [])))

case("甘特视窗越界参数（size=2000 应 400）", (400,), "GET",
     "/api/v1/plans/%d/gantt?viewStart=2027-01-01T00:00:00Z&viewEnd=2027-02-01T00:00:00Z&size=2000" % PLAN)

case("甘特时间格式非法（应 400）", (400,), "GET",
     "/api/v1/plans/%d/gantt?viewStart=not-a-date&viewEnd=2027-02-01T00:00:00Z" % PLAN)

case("基线列表", (200,), "GET", "/api/v1/plans/%d/baselines" % PLAN)
case("自定义列列表", (200,), "GET", "/api/v1/plans/%d/formula-columns" % PLAN)
case("自定义列求值", (200,), "GET", "/api/v1/plans/%d/formula-columns/values?limit=3" % PLAN)
case("撤销预览", (200, 409), "GET", "/api/v1/plans/%d/undo/preview" % PLAN)
case("编辑锁列表", (200,), "GET", "/api/v1/tasks/locks?planId=%d" % PLAN)

# ---------- 权限边界 ----------
case("VIEWER 建任务（应 403）", (403,), "POST", "/api/v1/plans/%d/tasks" % PLAN,
     body={"name": "smoke-越权"}, user=VIEWER)
case("无身份建任务（应 403）", (403,), "POST", "/api/v1/plans/%d/tasks" % PLAN,
     body={"name": "smoke-匿名"}, user=None)
case("无成员用户读列表（应 403）", (403,), "GET", "/api/v1/plans/%d/tasks" % PLAN, user="9999")
case("路径不存在（应 404 而非 500）", (404,), "GET", "/api/v1/no-such-endpoint")
case("对只写接口发 GET（应 405 而非 500）", (405,), "GET", "/api/v1/tasks/1/dependencies")

# ---------- 写接口 ----------
created = case("建任务", (201,), "POST", "/api/v1/plans/%d/tasks" % PLAN,
               body={"name": "smoke-冒烟任务", "durationValue": 60, "durationUnit": "MINUTE"},
               check=lambda b, h: (b["data"].get("taskPk") is not None, str(b["data"].get("taskPk"))))
task_pk = (created or {}).get("data", {}).get("taskPk")

if task_pk:
    upd = case("改任务名", (200,), "PATCH", "/api/v1/tasks/%s" % task_pk,
               body={"version": 0, "name": "smoke-冒烟任务改"},
               check=lambda b, h: (b["data"].get("version") == 1, "version=%s" % b["data"].get("version")))
    case("版本冲突（旧 version 应 409）", (409,), "PATCH", "/api/v1/tasks/%s" % task_pk,
         body={"version": 0, "name": "smoke-冲突写"})
    case("缺 version（应 400）", (400,), "PATCH", "/api/v1/tasks/%s" % task_pk, body={"name": "x"})
    case("上锁", (200,), "POST", "/api/v1/tasks/%s/lock" % task_pk, user=EDITOR)
    case("只读成员上锁（应 403）", (403,), "POST", "/api/v1/tasks/%s/lock" % task_pk, user=VIEWER)
    case("同计划另一编辑者抢锁（应 409）", (409,), "POST", "/api/v1/tasks/%s/lock" % task_pk,
         user=EDITOR2)
    case("非成员上锁（应 403）", (403,), "POST", "/api/v1/tasks/%s/lock" % task_pk, user=STRANGER)
    case("非成员改任务（应 403）", (403,), "PATCH", "/api/v1/tasks/%s" % task_pk,
         body={"version": 1, "name": "stranger-write"}, user=STRANGER)
    case("非成员删任务（应 403）", (403,), "DELETE", "/api/v1/tasks/%s" % task_pk, user=STRANGER)
    case("解锁", (200,), "DELETE", "/api/v1/tasks/%s/lock" % task_pk)

    # 依赖：拿一个已存在的任务当下游，避免自己依赖自己
    cand = None
    if lst:
        for item in lst["data"].get("items", [])[:5]:
            if str(item.get("taskPk")) != str(task_pk):
                cand = item.get("taskPk")
                break
    if cand:
        dep = case("建依赖", (201,), "POST", "/api/v1/tasks/%s/dependencies" % task_pk,
                   body={"predecessorPk": cand, "lagMinutes": 0})
        # 设计 A-09：按后继 taskPk + 前置 predecessorPk 删（建依赖不返回 depId）
        case("删依赖", (200,), "DELETE",
             "/api/v1/tasks/%s/dependencies?predecessorPk=%s" % (task_pk, cand),
             check=lambda b, h: (b["data"].get("removedCount") == 1,
                                 "removed=%s" % b["data"].get("removedCount")))
        case("删不存在的依赖（应 404/200 幂等）", (200, 404), "DELETE",
             "/api/v1/tasks/%s/dependencies?predecessorPk=%s" % (task_pk, cand))

    case("移动任务（同级）", (200,), "POST", "/api/v1/tasks/%s/move" % task_pk,
         body={"newParentPk": None, "newSortNo": 2, "expectedVersion": 1})
    case("移动任务越界位置（应 400）", (400,), "POST", "/api/v1/tasks/%s/move" % task_pk,
         body={"newParentPk": None, "newSortNo": 999, "expectedVersion": 2})

# ---------- 重算与导出 ----------
if lst and lst["data"].get("items"):
    seed_pk = lst["data"]["items"][0]["taskPk"]
    prev = case("重算预览", (200, 409), "POST", "/api/v1/plans/%d/reschedule/preview" % PLAN,
                body={"seeds": [{"taskPk": seed_pk}], "cause": "MANUAL"})
    token = (prev or {}).get("data", {}).get("previewToken")
    if token:
        case("重算应用", (200, 409), "POST", "/api/v1/plans/%d/reschedule/apply" % PLAN,
             body={"previewToken": token, "acceptConflicts": True})
    case("空 seeds（应 400）", (400,), "POST", "/api/v1/plans/%d/reschedule/preview" % PLAN,
         body={"seeds": []})

exp = case("发起导出", (200, 202), "POST", "/api/v1/plans/%d/exports" % PLAN, body={"templateId": None})
job = (exp or {}).get("data", {}).get("jobId")
if job:
    for _ in range(20):
        time.sleep(2)
        st = case("导出进度", (200,), "GET", "/api/v1/exports/%s" % job)
        status = (st or {}).get("data", {}).get("status")
        if status in ("SUCCEEDED", "FAILED"):
            break
    status, payload, headers, ms = call("GET", "/api/v1/exports/%s/download" % job, user=EDITOR)
    results.append({"case": "下载导出件", "method": "GET", "path": "/api/v1/exports/%s/download" % job,
                    "expect": [200], "status": status, "code": None, "ms": round(ms, 1),
                    "ok": status == 200 and len(payload) > 1000,
                    "detail": "字节=%d" % len(payload),
                    "body": payload[:200].decode("utf-8", "replace") if status != 200 else None})
    print("%s %-42s GET %s -> %s 字节=%d" %
          ("OK  " if results[-1]["ok"] else "FAIL", "下载导出件",
           "/api/v1/exports/%s/download" % job, status, len(payload)))
    case("他人下载导出件（应 403）", (403,), "GET", "/api/v1/exports/%s/download" % job, user="9999")

# ---------- 清理 ----------
if task_pk:
    case("删任务", (200,), "DELETE", "/api/v1/tasks/%s" % task_pk)

print("=" * 90)
bad = [r for r in results if not r["ok"]]
print("用例 %d，失败 %d" % (len(results), len(bad)))
for r in bad:
    print("\nFAIL %s\n  %s %s\n  期望 %s 实际 %s code=%s\n  %s\n  body=%s" %
          (r["case"], r["method"], r["path"], r["expect"], r["status"], r["code"],
           r["detail"], r["body"]))
with open("/tmp/smoke_result.json", "w") as f:
    json.dump(results, f, ensure_ascii=False, indent=2)
print("\n明细已写 /tmp/smoke_result.json")
