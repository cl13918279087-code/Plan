# -*- coding: utf-8 -*-
"""E-06：全端点越权矩阵扫描（非成员 / 匿名 × 计划范围路由）。

思路：不猜哪些接口需要授权，而是把**每一个**计划范围路由都拿陌生人打一遍。
判定标准只有一条：非成员/匿名拿到 403 + E10003 才算「拒绝」；
拿到 400（参数校验失败）、0（成功）、404（查不到）都说明**请求已经进了业务层**，
即授权没拦住——后者比前者更严重。

安全：所有写路由一律发空体或不可满足的体，真被放行也只会撞校验；
删除类只针对一次性计划里的临时任务。绝不碰 plan 1/2。

退出码 = 失败条数。
"""
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.request

BASE = os.environ.get("E2E_BASE", "http://127.0.0.1:18080")
ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
OWNER = "5001"
OUTSIDER = "5999"   # 不是任何计划的成员
ANON = None         # 不带头

DB = dict(host="127.0.0.1", port=os.environ.get("DB_PORT", "5432"),
          name=os.environ.get("DB_NAME", "cutplan_perf"),
          user=os.environ.get("DB_USER", "clzxr"),
          pwd=os.environ.get("DB_PASSWORD", "cutplan_dev"))

ok = 0
fail = []


def check(desc, cond, detail=""):
    global ok
    if cond:
        ok += 1
        print("PASS | %s | %s" % (desc, detail))
    else:
        fail.append(desc)
        print("FAIL | %s | %s" % (desc, detail))


def http(method, path, body=None, user=OWNER):
    headers = {"Content-Type": "application/json"}
    if user:
        headers["X-User-Id"] = user
    data = None if body is None else json.dumps(body).encode("utf-8")
    req = urllib.request.Request(BASE + path, data=data, method=method, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=15) as r:
            return r.status, json.loads(r.read().decode("utf-8") or "{}")
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "replace")
        try:
            return e.code, json.loads(raw or "{}")
        except ValueError:
            return e.code, {"raw": raw[:200]}
    except Exception as e:  # 连接层异常
        return 0, {"error": str(e)}


def http_multipart(path, fields, filename, content, user=OWNER):
    """手搭 multipart：只为了拿到一个真实 import jobId（apply 路由靠 job 反查 planId）。"""
    boundary = "----E06Boundary8f2a"
    parts = []
    for k, v in fields.items():
        parts.append(("--%s\r\nContent-Disposition: form-data; name=\"%s\"\r\n\r\n%s\r\n"
                      % (boundary, k, v)).encode("utf-8"))
    parts.append(("--%s\r\nContent-Disposition: form-data; name=\"file\"; filename=\"%s\"\r\n"
                  "Content-Type: text/csv\r\n\r\n" % (boundary, filename)).encode("utf-8"))
    parts.append(content)
    parts.append(("\r\n--%s--\r\n" % boundary).encode("utf-8"))
    data = b"".join(parts)
    headers = {"Content-Type": "multipart/form-data; boundary=%s" % boundary}
    if user:
        headers["X-User-Id"] = user
    req = urllib.request.Request(BASE + path, data=data, method="POST", headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, json.loads(r.read().decode("utf-8") or "{}")
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "replace")
        try:
            return e.code, json.loads(raw or "{}")
        except ValueError:
            return e.code, {"raw": raw[:200]}


def psql(sql):
    env = dict(os.environ, PGPASSWORD=DB["pwd"], LC_ALL="en_US.UTF-8")
    out = subprocess.run(["psql", "-h", DB["host"], "-p", DB["port"], "-U", DB["user"],
                          "-d", DB["name"], "-qtAX", "-v", "ON_ERROR_STOP=1", "-c", sql],
                         capture_output=True, text=True, env=env)
    if out.returncode != 0:
        raise RuntimeError("psql 失败: %s\n%s" % (sql[:60], out.stderr[:200]))
    return out.stdout.strip()


def seed_plan(code):
    subprocess.run(["bash", "scripts/deploy/seed_first_plan.sh", code, "越权矩阵扫描（一次性）", OWNER],
                   cwd=ROOT, check=True, capture_output=True,
                   env=dict(os.environ, DB_HOST=DB["host"], DB_NAME=DB["name"],
                            DB_USER=DB["user"], DB_PASSWORD=DB["pwd"]))
    return int(psql("SELECT id FROM plan WHERE plan_code='%s' AND deleted_at IS NULL" % code))


def denied(status, body):
    return status == 403 and body.get("code") == "E10003"


def main():
    global ok
    code = "E2E-AUTHZ-%s" % time.strftime("%H%M%S")
    plan = seed_plan(code)
    st, r = http("POST", "/api/v1/plans/%d/tasks" % plan, {
        "name": "越权扫描任务", "durationValue": 60, "durationUnit": "MINUTE"})
    pk = r["data"]["taskPk"] if isinstance(r.get("data"), dict) else r.get("data")
    print("一次性计划 code=%s id=%s 任务 pk=%s" % (code, plan, pk))

    # 拿一个真实导出 job，用于验证 job 反查路线（否则 jobId 查不到会退化成 404，测不出授权）
    st, r = http("POST", "/api/v1/plans/%d/exports" % plan, {"format": "XLSX"})
    job = (r.get("data") or {}).get("jobId") if isinstance(r.get("data"), dict) else None
    check("前置：建导出 job", job is not None, "http=%d job=%s" % (st, job))
    if job is None:
        job = 1

    # 拿一个真实 import job：apply 路由靠 jobId 反查 planId，job 不存在时
    # 会退化成 404，测不出授权（首轮就是这么误报的）
    # 导出是异步的：不等到 SUCCEEDED 就下载只会 404（首轮就是这种 404，别当成缺陷）
    for _ in range(40):
        st, r = http("GET", "/api/v1/exports/%s" % job)
        state = (r.get("data") or {}).get("status") if isinstance(r.get("data"), dict) else None
        if state in ("SUCCEEDED", "FAILED"):
            break
        time.sleep(0.5)
    check("前置：导出完成", state == "SUCCEEDED", "status=%s" % state)

    # 导入素材必须用 xlsx：CSV 会让 POI 报 500（L-42），拿导出的件反手上传。
    xlsx = b""
    try:
        req = urllib.request.Request(BASE + "/api/v1/exports/%s/download" % job,
                                     headers={"X-User-Id": OWNER})
        with urllib.request.urlopen(req, timeout=30) as r:
            xlsx = r.read()
    except urllib.error.HTTPError as e:
        print("下载导出件失败 http=%d" % e.code)
    check("前置：下载导出件作导入素材", len(xlsx) > 1000, "bytes=%d" % len(xlsx))
    st, r = http_multipart("/api/v1/plans/%d/imports" % plan, {"strategy": "SKIP"},
                           "authz_probe.xlsx", xlsx)
    ijob = (r.get("data") or {}).get("jobId") if isinstance(r.get("data"), dict) else None
    check("前置：建导入 job", ijob is not None, "http=%d job=%s" % (st, ijob))

    # 路由表：(method, path, body, 说明)
    # 写路由一律空体/无关体：真被放行也只会 400，不产生数据
    routes = [
        ("GET", "/api/v1/plans/%d" % plan, None, "读计划详情"),
        ("GET", "/api/v1/plans/%d/tasks" % plan, None, "读任务列表"),
        ("GET", "/api/v1/plans/%d/tasks/tree" % plan, None, "读任务树"),
        ("GET", "/api/v1/plans/%d/undo/preview" % plan, None, "读撤销预览"),
        ("GET", "/api/v1/plans/%d/baselines/%d/snapshot" % (plan, 1), None, "读基线快照"),
        ("GET", "/api/v1/tasks/%s/lock" % pk, None, "读锁状态"),
        ("GET", "/api/v1/tasks/locks?planId=%d" % plan, None, "批量锁状态"),
        ("GET", "/api/v1/exports/%s" % job, None, "读导出 job"),
        ("GET", "/api/v1/exports/%s/download" % job, None, "下载导出件"),
        ("GET", "/api/v1/plans/%d/gantt" % plan, None, "读甘特"),
        ("GET", "/api/v1/plans/%d/formula-columns/values" % plan, None, "读公式列值"),
        ("PUT", "/api/v1/plans/%d/formula-columns" % plan, {}, "写公式列"),
        ("POST", "/api/v1/plans/%d/tasks" % plan, {}, "建任务"),
        ("POST", "/api/v1/plans/%d/tasks/reorder" % plan, {}, "批量排序"),
        ("POST", "/api/v1/plans/%d/reschedule/preview" % plan, {}, "重算预览"),
        ("POST", "/api/v1/plans/%d/reschedule/apply" % plan, {}, "重算应用"),
        ("POST", "/api/v1/plans/%d/undo" % plan, {}, "撤销执行"),
        ("POST", "/api/v1/plans/%d/exports" % plan, {}, "建导出 job"),
        ("POST", "/api/v1/plans/%d/imports" % plan, "XLSX_STREAM", "建导入 job"),
        ("POST", "/api/v1/plans/%d/baselines" % plan, {}, "发布基线"),
        ("POST", "/api/v1/plans/%d/baselines/%d/revoke" % (plan, 1), {}, "撤销基线"),
        ("POST", "/api/v1/imports/%s/apply" % (ijob or 1), {}, "应用导入"),
        ("POST", "/api/v1/tasks/%s/lock" % pk, {}, "加锁"),
        ("DELETE", "/api/v1/tasks/%s/lock" % pk, None, "解锁"),
        ("PATCH", "/api/v1/tasks/%s" % pk, {}, "改任务"),
        ("POST", "/api/v1/tasks/%s/move" % pk, {}, "移动任务"),
        ("POST", "/api/v1/tasks/%s/dependencies" % pk, {}, "加依赖"),
        ("DELETE", "/api/v1/tasks/%s/dependencies" % pk, None, "删依赖"),
        ("DELETE", "/api/v1/tasks/%s" % pk, None, "删任务（临时数据）"),
    ]

    print("\n== 陌生人 %s / 匿名 打 %d 条路由 ==" % (OUTSIDER, len(routes)))
    leaks = []
    for user, label in ((OUTSIDER, "陌生人"), (ANON, "匿名")):
        for method, path, body, desc in routes:
            if body == "XLSX_STREAM":
                # multipart 必须发真文件：空体会在映射阶段就 415/500，测不到授权
                st, r = http_multipart(path, {"strategy": "SKIP"}, "authz_probe.xlsx", xlsx, user=user)
            else:
                st, r = http(method, path, body, user=user)
            if not denied(st, r):
                leaks.append("%s %s %s -> http=%s code=%s" % (label, method, desc, st, r.get("code")))
                print("FAIL | %s %s | http=%s code=%s" % (label, desc, st, r.get("code")))
            else:
                ok += 1
    print("\n授权拒绝合计通过: %d / %d" % (ok, ok + len(leaks)))

    # 正向对照：负责人自己能读（防止「全拒」被误当成功）
    st, r = http("GET", "/api/v1/plans/%d/tasks" % plan, user=OWNER)
    check("对照：负责人可读任务列表", st == 200 and r.get("code") == "0", "http=%d" % st)
    st, r = http("GET", "/api/v1/plans/%d/tasks" % plan, user=OUTSIDER)
    check("对照：陌生人读同一列表被拒", denied(st, r), "http=%d code=%s" % (st, r.get("code")))

    print("\nSUMMARY: %d 通过 / %d 失败" % (ok, len(fail)))
    if leaks:
        print("泄漏路由：")
        for l in leaks:
            print("  - " + l)
    print("PLAN_ID=%d CODE=%s" % (plan, code))
    return len(fail) + len(leaks)


if __name__ == "__main__":
    sys.exit(main())
