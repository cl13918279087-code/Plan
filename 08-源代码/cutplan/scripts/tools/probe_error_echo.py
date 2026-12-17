# -*- coding: utf-8 -*-
"""E-07：错误码前端回显抽检——先保证「码能触发、文案是中文人话」。

前端所有弹窗/抽屉都是 `e.message` 直接上屏（见 UndoDialog/ImportDialog/TaskDrawer），
所以回显质量 = 后端 ErrorCode 表里那句文案的质量。本脚本对 12 个可从界面触发的码
逐个触发，断言四件事：

  1. HTTP 状态与 ErrorCode 里登记的一致（前端按状态做分支，不能飘）
  2. 返回的 code 就是预期那个（不是被别的异常抢先包装成 E10005）
  3. 文案非空、含中文、占位符已填（**不能把 "{0}" 甩给用户**）
  4. 文案里不出现 Java 异常类名/堆栈（`Exception`、`at com.` 之类）

退出码 = 失败条数。
"""
import json
import re
import sys
import urllib.error
import urllib.request

BASE = "http://127.0.0.1:18080"
PLAN = 19          # 一次性大数据计划
OWNER = "5001"
EDITOR = "5003"
STRANGER = "5999"
TASK_MISSING = 999999999
BOUNDARY = "----E07Boundary"

ok = 0
fail = 0
lines = []
CN = re.compile(u"[\u4e00-\u9fff]")


def call(method, path, user=OWNER, body=None, raw_body=None, ctype="application/json"):
    data = raw_body if raw_body is not None else (
        json.dumps(body).encode("utf-8") if body is not None else None)
    req = urllib.request.Request(BASE + path, data=data, method=method)
    if user:
        req.add_header("X-User-Id", user)
    if data is not None:
        req.add_header("Content-Type", ctype)
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, json.loads(r.read().decode("utf-8") or "{}")
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8") or "{}"
        try:
            return e.code, json.loads(raw)
        except ValueError:
            return e.code, {"code": None, "message": raw[:200]}


def boundary_type():
    return "multipart/form-data; boundary=%s" % BOUNDARY


def multipart(fields, filename, content):
    """拼一个最小 multipart 体：几个文本字段 + 一个文件字段。"""
    parts = []
    for k, v in fields.items():
        parts.append((u"--%s\r\nContent-Disposition: form-data; name=\"%s\"\r\n\r\n%s\r\n"
                      % (BOUNDARY, k, v)).encode("utf-8"))
    parts.append((u"--%s\r\nContent-Disposition: form-data; name=\"file\"; filename=\"%s\"\r\n"
                  u"Content-Type: application/vnd.openxmlformats-officedocument.spreadsheetml.sheet\r\n\r\n"
                  % (BOUNDARY, filename)).encode("utf-8"))
    parts.append(content)
    parts.append((u"\r\n--%s--\r\n" % BOUNDARY).encode("utf-8"))
    return b"".join(parts)


def make_xlsx(rows):
    """在内存里造一个真 xlsx（表头可以是任意列）。没装 openpyxl 就跳过这一条。"""
    try:
        from io import BytesIO
        import openpyxl
    except ImportError:
        return None
    wb = openpyxl.Workbook()
    ws = wb.active
    for row in rows:
        ws.append(row)
    buf = BytesIO()
    wb.save(buf)
    return buf.getvalue()


def check(desc, want_http, want_code, status, body):
    global ok, fail
    code = body.get("code")
    msg = body.get("message") or body.get("msg") or ""
    problems = []
    if status != want_http:
        problems.append(u"HTTP 期望 %s 实际 %s" % (want_http, status))
    if code != want_code:
        problems.append(u"码期望 %s 实际 %s" % (want_code, code))
    if not msg.strip():
        problems.append(u"文案为空")
    else:
        if not CN.search(msg):
            problems.append(u"文案无中文")
        if re.search(r"\{[0-9]+\}", msg):
            problems.append(u"占位符未填")
        if re.search(r"Exception|at [a-z]+\.|java\.", msg):
            problems.append(u"文案泄了技术细节")
    detail = u"%s %s → %s「%s」" % (want_code, desc, status, msg[:60])
    if problems:
        fail += 1
        lines.append(u"FAIL | %s | %s" % (detail, u"；".join(problems)))
    else:
        ok += 1
        lines.append(u"PASS | %s" % detail)


def first_task_pk():
    """取一个叶子任务（汇总任务的工期/名称有额外约束，不适合当错误码抽样的靶子）。

    返回 (taskPk, version)：版本必须取实数。写死 0 会碰上「本来就不冲突」的 200 OK——
    探针报 FAIL 的时候要能分清是后端没拦住还是探针条件没造对。
    """
    st, b = call("GET", "/api/v1/plans/%d/tasks" % PLAN)
    items = (b.get("data") or {}).get("items") or (b.get("data") or {}).get("records") or []
    for it in items:
        if not it.get("hasChildren"):
            return it.get("taskPk"), int(it.get("version") or 0)
    if items:
        return items[0].get("taskPk"), int(items[0].get("version") or 0)
    return None, 0


def main():
    pk, ver = first_task_pk()
    if not pk:
        print(u"前置失败：plan %d 取不到任务" % PLAN)
        return 1

    # ---- 网关/权限层 ----
    check(u"gantt 缺 viewStart/viewEnd", 400, "E10001",
          *call("GET", "/api/v1/plans/%d/gantt" % PLAN))
    check(u"不带 X-User-Id", 401, "E10002",
          *call("GET", "/api/v1/plans/%d" % PLAN, user=None))
    check(u"非计划成员读计划详情", 403, "E10003",
          *call("GET", "/api/v1/plans/%d" % PLAN, user=STRANGER))
    check(u"对只写接口发 GET", 405, "E10007",
          *call("GET", "/api/v1/plans/%d/exports" % PLAN))
    check(u"不存在的接口", 404, "E10008",
          *call("POST", "/api/v1/definitely-not-here", body={}))

    # ---- 计划层 ----
    check(u"不存在的计划", 404, "E20002",
          *call("GET", "/api/v1/plans/999999"))

    # ---- 任务层 ----
    # 用比实际小 1 的版本号：后端应回 409 E30220 并带上服务端快照（冲突弹窗的输入）
    stale = ver - 1 if ver > 0 else -1
    check(u"版本号陈旧的 PATCH", 409, "E30220",
          *call("PATCH", "/api/v1/tasks/%d" % pk,
                body={"name": u"改名", "version": stale}))

    call("POST", "/api/v1/tasks/%d/lock" % pk, user=EDITOR)
    st, b = call("PATCH", "/api/v1/tasks/%d" % pk,
                 body={"name": u"改名", "version": 1})
    check(u"别人持锁时改任务", 409, "E30221", st, b)

    check(u"不存在的任务加锁", 404, "E30222",
          *call("POST", "/api/v1/tasks/%d/lock" % TASK_MISSING))

    # ---- 撤销层 ----
    # 先过 Bean Validation（previewToken 必填），才能走到 confirmed 这一层
    check(u"撤销缺 confirmed", 409, "E30411",
          *call("POST", "/api/v1/plans/%d/undo" % PLAN,
                body={"previewToken": "e07-probe-not-a-real-token", "changeSetId": 1,
                      "confirmed": False}))

    # 缺必填列：必须是「真 xlsx、但表头不对」。这一步用临时生成的 workbook，
    # 不能用坏字节流——坏字节流走的是另一条分支（E30613，见下一条）。
    good = make_xlsx([[u"随便写", u"别的列"], [u"1", u"2"]])
    if good is None:
        lines.append(u"SKIP | 导入缺必填列的表（本机无 openpyxl，造不出真 workbook）")
    else:
        check(u"导入缺必填列的表", 400, "E30601",
              *call("POST", "/api/v1/plans/%d/imports" % PLAN,
                    raw_body=multipart({"strategy": "SKIP"}, "no-header.xlsx", good),
                    ctype=boundary_type()))

    # 整份文件读不出来：改了后缀的 csv / 截断文件，应回 400 而不是 500 系统繁忙
    check(u"导入非 xlsx 内容", 400, "E30613",
          *call("POST", "/api/v1/plans/%d/imports" % PLAN,
                raw_body=multipart({"strategy": "SKIP"}, "bad.xlsx",
                                   u"这不是一个 xlsx".encode("utf-8")),
                ctype=boundary_type()))

    check(u"应用不存在的导入任务", 404, "E30610",
          *call("POST", "/api/v1/imports/999999/apply", body={}))

    call("DELETE", "/api/v1/tasks/%d/lock" % pk, user=EDITOR)

    print("\n".join(lines))
    print("\nSUMMARY: %d 通过 / %d 失败" % (ok, fail))
    return fail


if __name__ == "__main__":
    sys.exit(main())
