# -*- coding: utf-8 -*-
"""E-03b：编辑锁 TTL 到期后能被别人接管（真 Redis + 真后端）。

E-03 验的是「有人持锁时别人抢不到」，这一点如果只有前半句，锁一旦没释放就是永久死锁。
本片补的是后半句：锁到期自动失效、失效后立刻可被接管、原持有人不能再假装持锁。

做法：加锁后把 Redis 里那条 key 的 TTL 压到 1s（等价于「30 秒过去了」，
不真等 30 秒），再让另一个身份去抢。这样验的是同一段代码路径，且不拖时间。

  1. 5001 加锁成功，TTL 在 25–35s 之间（配置值确实是 30s，不是 0/永久）
  2. 压 TTL 到 1s 后 key 真的消失（无 TTL 的 key 是永久锁，属于设计事故）
  3. 到期后 5003 能直接加锁成功（不返回 E30221）
  4. 到期后 5003 看到的持有人是自己、mine=true
  5. 到期后 5001 再释放，不能把 5003 的锁弄掉
  6. 全程不产生残留锁

退出码 = 失败条数。
"""
import json
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

BASE = "http://127.0.0.1:18080"
PLAN = 19            # 一次性大数据计划，不碰 plan 1/2
U1 = "5001"
U2 = "5003"

ok = 0
fail = 0
lines = []


def call(method, path, user, body=None, name=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, method=method)
    req.add_header("X-User-Id", user)
    if name:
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


def redis(*args):
    p = subprocess.run(["redis-cli"] + list(args), capture_output=True, text=True)
    return p.stdout.strip()


def lock_key(task_pk):
    # 与 RedisEditLockStore 的 key 规则一致：lock:task:{pk}
    return "lock:task:%d" % task_pk


def main():
    # 取 plan 19 的一个叶子任务
    st, body = call("GET", "/api/v1/plans/%d/tasks?level=3&size=1" % PLAN, U1)
    if st != 200:
        print("前置失败：取任务 %s %s" % (st, body))
        return 1
    items = body.get("data", {}).get("items") or body.get("data", {}).get("records") or []
    if not items:
        print("前置失败：plan %d 没有叶子任务" % PLAN)
        return 1
    task_pk = items[0].get("id") or items[0].get("taskPk")
    key = lock_key(task_pk)

    # 1) 5001 加锁
    st, b = call("POST", "/api/v1/tasks/%d/lock" % task_pk, U1, name="陈黎")
    ttl = int(redis("ttl", key) or -1)
    check(1, "5001 加锁成功", st == 200 and b.get("code") == "0",
          "http=%s code=%s" % (st, b.get("code")))
    check(2, "TTL 是有限值（不是永久锁）", 20 <= ttl <= 40, "ttl=%ss" % ttl)

    # 2) 把 TTL 压到 1s，等价于「30 秒过去了」
    redis("expire", key, "1")
    time.sleep(2.5)
    exists = redis("exists", key)
    check(3, "到期后 key 自动消失（锁不会永久占用）", exists == "0", "exists=%s" % exists)

    # 3) 到期后别人直接接管
    st, b = call("POST", "/api/v1/tasks/%d/lock" % task_pk, U2, name="张三")
    holder = (b.get("data") or {}).get("ownerName") or (b.get("data") or {}).get("ownerId")
    check(4, "到期后 5003 可直接加锁（不返回 E30221）", st == 200 and b.get("code") == "0",
          "http=%s code=%s holder=%s" % (st, b.get("code"), holder))

    # 4) 持有人视角
    st, b = call("GET", "/api/v1/tasks/%d/lock" % task_pk, U2)
    d = b.get("data") or {}
    check(5, "5003 视角 mine=true 且持有人是自己",
          st == 200 and d.get("locked") is True and d.get("mine") is True,
          "locked=%s mine=%s holder=%s" % (d.get("locked"), d.get("mine"), d.get("ownerName")))

    # 5) 原持有人释放不应影响新持有人
    st, b = call("DELETE", "/api/v1/tasks/%d/lock" % task_pk, U1)
    st2, b2 = call("GET", "/api/v1/tasks/%d/lock" % task_pk, U2)
    d2 = b2.get("data") or {}
    check(6, "5001 晚到的释放不会把 5003 的锁弄掉",
          d2.get("mine") is True and d2.get("locked") is True,
          "delete http=%s / 复查 locked=%s mine=%s" % (st, d2.get("locked"), d2.get("mine")))

    # 6) 收尾：不残留锁
    call("DELETE", "/api/v1/tasks/%d/lock" % task_pk, U2)
    exists = redis("exists", key)
    check(7, "收尾无残留锁", exists == "0", "exists=%s" % exists)

    print("\n".join(lines))
    print("\nSUMMARY: %d 通过 / %d 失败" % (ok, fail))
    return fail


if __name__ == "__main__":
    sys.exit(main())
