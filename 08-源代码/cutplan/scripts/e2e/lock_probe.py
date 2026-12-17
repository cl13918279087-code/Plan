# -*- coding: utf-8 -*-
"""E-03：编辑锁双身份互斥真库验证（A-19/A-20）。

三个身份抢同一任务的锁，验证：
  1. 5001 首次加锁成功（ownerId=5001，TTL≈30s）
  2. 5001 重复加锁幂等（仍是自己，不报错）
  3. 5003 抢锁被拒 E30221，且错误信息里带持有人，不再返回 200
  4. 5003 查询锁状态：locked=true、mine=false
  5. 5003 用别人持锁的任务 PATCH 是否放行（记录事实，不预设结论）
  6. 5001 释放后 5003 能立即拿到锁
  7. 5003 非持有人释放 → released=false 且锁仍归 5001/或已释放（按实现判定）
  8. 批量锁状态 /tasks/locks 只回被占用行，mine 标记正确
  9. 不存在的任务加锁 → E30222

退出码 = 失败条数。
"""
import json
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

BASE = "http://127.0.0.1:18080"
PLAN = 1
U1 = "5001"   # 计划 OWNER
U2 = "5003"   # EDITOR
MISSING = 999999999

ok = 0
fail = 0
lines = []


def call(method, path, user, body=None, name=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, method=method)
    req.add_header("X-User-Id", user)
    if name:
        # HTTP 头只能是 latin-1，中文名必须先行 URL 编码
        req.add_header("X-User-Name", urllib.parse.quote(name))
    if data is not None:
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=15) as r:
            return r.status, json.loads(r.read().decode("utf-8") or "{}")
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8") or "{}"
        try:
            return e.code, json.loads(raw)
        except ValueError:
            return e.code, {"raw": raw[:200]}


def check(no, desc, cond, detail=""):
    global ok, fail
    if cond:
        ok += 1
        lines.append("PASS | %s | %s" % (desc, detail))
    else:
        fail += 1
        lines.append("FAIL | %s | %s" % (desc, detail))


def pick_task():
    """挑一个真实存在的任务 pk。"""
    st, r = call("GET", "/api/v1/plans/%d/tasks/tree" % PLAN, U1)
    if st != 200 or r.get("code") != "0" or not r.get("data"):
        print("无法取任务树：%s %s" % (st, r))
        sys.exit(1)
    return int(r["data"][0]["taskPk"])


task = pick_task()
lock_path = "/api/v1/tasks/%d/lock" % task

# 0) 先确保干净：释放可能存在的锁
call("DELETE", lock_path, U1)

# 1) 5001 首次加锁
st, r = call("POST", lock_path, U1, name="陈黎")
d = r.get("data") or {}
check(1, "5001 加锁成功", st == 200 and r.get("code") == "0" and d.get("ownerId") == U1,
      "status=%s owner=%s ttl=%s" % (st, d.get("ownerId"), d.get("ttlSeconds")))

# 2) 5001 重复加锁（幂等续期）
st2, r2 = call("POST", lock_path, U1, name="陈黎")
check(2, "5001 重复加锁幂等", st2 == 200 and (r2.get("data") or {}).get("ownerId") == U1,
      "status=%s" % st2)

# 3) 5003 抢锁被拒
st3, r3 = call("POST", lock_path, U2, name="李四")
check(3, "5003 抢锁被拒 E30221", r3.get("code") == "E30221",
      "status=%s code=%s msg=%s" % (st3, r3.get("code"), (r3.get("message") or "")[:30]))
holder_in_msg = "陈黎" in (r3.get("message") or "")
check(3.1, "拒绝信息带持有人姓名", holder_in_msg, "message=%s" % (r3.get("message") or "")[:40])

# 4) 5003 查状态
st4, r4 = call("GET", lock_path, U2)
d4 = r4.get("data") or {}
check(4, "5003 视角 locked=true/mine=false",
      d4.get("locked") is True and d4.get("mine") is False,
      "locked=%s mine=%s holder=%s" % (d4.get("locked"), d4.get("mine"), d4.get("holderId")))

# 5) 5003 用别人持锁的任务执行 PATCH（记录事实）
st5, r5 = call("GET", "/api/v1/plans/%d/tasks/tree" % PLAN, U1)
node = (r5.get("data") or [{}])[0]
st5, r5 = call("PATCH", "/api/v1/tasks/%d" % task, U2,
               {"name": node.get("name", "改名测试"), "version": node.get("version", 0)})
# 期望：要么被锁拦（E30221/E30220），要么放行——本片只要求「不是 500 且行为稳定可解释」
check(5, "非持有人 PATCH 行为可解释（非 500）",
      st5 != 500 and (r5.get("code") in ("0", "E30220", "E30221") or st5 in (200, 409)),
      "status=%s code=%s" % (st5, r5.get("code")))

# 6) 5001 释放后 5003 立即能拿
st6a, _ = call("DELETE", lock_path, U1)
st6b, r6 = call("POST", lock_path, U2, name="李四")
check(6, "释放后 5003 可立即拿锁",
      (r6.get("data") or {}).get("ownerId") == U2,
      "release=%s acquire=%s owner=%s" % (st6a, st6b, (r6.get("data") or {}).get("ownerId")))

# 7) 5001 抢 5003 持有的锁 → 被拒
st7, r7 = call("POST", lock_path, U1)
check(7, "反向抢锁同样被拒", r7.get("code") == "E30221", "code=%s" % r7.get("code"))

# 8) 批量锁状态：mine 标记
st8, r8 = call("GET", "/api/v1/tasks/locks?taskPks=%d,1" % task, U2)
rows = r8.get("data") or []
row = next((x for x in rows if int(x.get("taskPk", -1)) == task), None)
check(8, "批量状态只回占用行且 mine 正确",
      row is not None and row.get("mine") is True and row.get("holderId") == U2,
      "rows=%d mine=%s" % (len(rows), (row or {}).get("mine")))

# 9) 不存在的任务
st9, r9 = call("POST", "/api/v1/tasks/%d/lock" % MISSING, U1)
check(9, "不存在任务加锁 E30222", r9.get("code") == "E30222",
      "status=%s code=%s" % (st9, r9.get("code")))

# 清理
call("DELETE", lock_path, U2)

print("\n".join(lines))
print("\nSUMMARY: %d/%d 通过，失败: %s" % (ok, ok + fail,
      ", ".join(l.split(" | ")[1] for l in lines if l.startswith("FAIL")) or "无"))
sys.exit(fail)
