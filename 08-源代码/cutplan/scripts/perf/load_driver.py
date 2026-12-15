# -*- coding: utf-8 -*-
"""T-S5-03 压测驱动（纯标准库，无第三方依赖）。

用法：
  python3 load_driver.py tree --users 30 --seconds 60
  python3 load_driver.py gantt --users 30 --seconds 60
  python3 load_driver.py reschedule --users 5 --seconds 60
  python3 load_driver.py edit --users 50 --seconds 60
  python3 load_driver.py export --jobs 100 --concurrency 100
  python3 load_driver.py soak --users 30 --minutes 15

输出 JSON 摘要到 stdout，原始样本写 --out 指定的 jsonl（可选）。
"""
import argparse
import http.client
import json
import random
import statistics
import threading
import time
from urllib.parse import urlparse

BASE = "http://127.0.0.1:18080"
PLAN = 1
# 计划级授权（T-S5-05）上线后，发请求的人必须是该计划成员。
# 早期结果是在拦截器上线前跑的，用 user 1（plan.created_by）也能过；现在会被 403，
# 所以统一用 plan1/plan2 都在里的 EDITOR 5001。
USER = "5001"
EXPORT_USER = "5001"


class Client:
    """每个线程复用一条 keep-alive 连接。

    早期版本每请求新建连接，30 并发下本机会把临时端口耗尽（Errno 49），
    测出来的是客户端端口瓶颈而不是服务端能力。
    """

    def __init__(self, base):
        u = urlparse(base)
        self.host = u.hostname
        self.port = u.port or 80
        self._local = threading.local()

    def _conn(self, timeout):
        conn = getattr(self._local, "conn", None)
        if conn is None:
            conn = http.client.HTTPConnection(self.host, self.port, timeout=timeout)
            self._local.conn = conn
        return conn

    def _drop(self):
        conn = getattr(self._local, "conn", None)
        if conn is not None:
            try:
                conn.close()
            except Exception:
                pass
            self._local.conn = None

    def request(self, method, path, body=None, timeout=120, user=None):
        # 计划级授权上线后（T-S5-05，enforce），发请求的人必须是该计划成员，
        # 否则一律 403。压测跨计划时（如导出用 10 万行计划）必须显式给成员 id，
        # 否则测出来的是「被授权拦住」而不是性能。
        headers = {"X-User-Id": user or USER}
        payload = None
        if body is not None:
            payload = json.dumps(body).encode()
            headers["Content-Type"] = "application/json"
        last = None
        for _ in range(2):
            try:
                conn = self._conn(timeout)
                t0 = time.perf_counter()
                conn.request(method, path, body=payload, headers=headers)
                resp = conn.getresponse()
                raw = resp.read()
                ms = (time.perf_counter() - t0) * 1000
                try:
                    data = json.loads(raw) if raw else None
                except ValueError:
                    data = None
                return resp.status, data, ms, len(raw)
            except (http.client.HTTPException, OSError) as ex:
                last = ex
                self._drop()
        raise last


def pct(values, p):
    if not values:
        return None
    s = sorted(values)
    k = max(0, min(len(s) - 1, int(round((p / 100.0) * (len(s) - 1)))))
    return round(s[k], 2)


def summarize(name, samples, errors, elapsed_s, extra=None):
    lat = [s for s in samples]
    out = {
        "scenario": name,
        "wallSeconds": round(elapsed_s, 1),
        "requests": len(lat),
        "throughputPerSec": round(len(lat) / elapsed_s, 1) if elapsed_s else 0,
        "errors": errors,
        "errorRate": round(errors / len(lat), 4) if lat else 0,
        "latencyMs": {
            "min": round(min(lat), 2) if lat else None,
            "mean": round(statistics.fmean(lat), 2) if lat else None,
            "p50": pct(lat, 50),
            "p95": pct(lat, 95),
            "p99": pct(lat, 99),
            "max": round(max(lat), 2) if lat else None,
        },
    }
    if extra:
        out.update(extra)
    return out


class Runner:
    def __init__(self, users, seconds, fn):
        self.users = users
        self.seconds = seconds
        self.fn = fn
        self.samples = []
        self.errors = 0
        self.err_kinds = {}
        self.lock = threading.Lock()
        self.stop = threading.Event()

    def record(self, ms, status):
        with self.lock:
            self.samples.append(ms)
            if status >= 400:
                self.errors += 1
                self.err_kinds[status] = self.err_kinds.get(status, 0) + 1

    def run(self):
        t0 = time.perf_counter()

        def worker(idx):
            while not self.stop.is_set():
                try:
                    self.fn(idx, self)
                except Exception as ex:  # 网络抖动计一次失败，不让线程直接死掉
                    with self.lock:
                        self.transport_errors = getattr(self, "transport_errors", 0) + 1
                        self.err_kinds[type(ex).__name__] = \
                            self.err_kinds.get(type(ex).__name__, 0) + 1
                    time.sleep(0.01)

        threads = [threading.Thread(target=worker, args=(i,), daemon=True)
                   for i in range(self.users)]
        for t in threads:
            t.start()
        time.sleep(self.seconds)
        self.stop.set()
        for t in threads:
            t.join(timeout=30)
        return time.perf_counter() - t0


def task_rows(client, plan=PLAN):
    """A-02 列表接口返回 {total, items}；叶子用 hasChildren=false 判定。"""
    st, data, _, _ = client.request("GET", f"/api/v1/plans/{plan}/tasks")
    assert st == 200, st
    return data["data"]["items"]


def leaf_pks(client):
    return [r["taskPk"] for r in task_rows(client) if not r.get("hasChildren")]


def sc_tree(c, args):
    r = Runner(args.users, args.seconds, None)

    def fn(idx, r):
        st, data, ms, _ = c.request("GET", f"/api/v1/plans/{PLAN}/tasks/tree")
        r.record(ms, st)
        if st != 200:
            return
        roots = data["data"]
        if not roots:
            return
        pk = roots[idx % len(roots)]["taskPk"]
        st2, _, ms2, _ = c.request(
            "GET", f"/api/v1/plans/{PLAN}/tasks/tree?parentPk={pk}")
        r.record(ms2, st2)

    r.fn = fn
    el = r.run()
    return summarize("tree(首层+展开一层)", r.samples, r.errors, el,
                     {"errorKinds": r.err_kinds})


def sc_gantt(c, args):
    r = Runner(args.users, args.seconds, None)

    def fn(idx, r):
        page = random.randint(1, 10)
        path = (f"/api/v1/plans/{PLAN}/gantt?viewStart=2027-01-04T00:00:00Z"
                f"&viewEnd=2027-01-06T00:00:00Z&page={page}&size=500")
        st, _, ms, _ = c.request("GET", path)
        r.record(ms, st)

    r.fn = fn
    el = r.run()
    return summarize("gantt(视窗取数 500/页)", r.samples, r.errors, el,
                     {"errorKinds": r.err_kinds})


def sc_reschedule(c, args):
    leaves = leaf_pks(c)
    r = Runner(args.users, args.seconds, None)

    def fn(idx, r):
        pk = leaves[(idx * 37 + random.randint(0, 50)) % len(leaves)]
        body = {"seeds": [{"taskPk": pk, "durationMinutes": 90}],
                "cause": "MANUAL"}
        st, _, ms, _ = c.request("POST", f"/api/v1/plans/{PLAN}/reschedule/preview", body)
        r.record(ms, st)

    r.fn = fn
    el = r.run()
    return summarize("reschedule(重算预览)", r.samples, r.errors, el,
                     {"errorKinds": r.err_kinds})


def sc_edit(c, args):
    """并发编辑：每个虚拟用户固定编辑自己的任务，避免人为造 409。"""
    leaves = [r2 for r2 in task_rows(c) if not r2.get("hasChildren")]
    r = Runner(args.users, args.seconds, None)

    def fn(idx, r):
        row = leaves[(idx * 7) % len(leaves)]
        pk = row["taskPk"]
        # 每次都先读一次树，模拟真实编辑链路（打开页面-读-改-写）
        st1, _, ms1, _ = c.request("GET", f"/api/v1/plans/{PLAN}/tasks/tree")
        r.record(ms1, st1)
        ver = row.get("version", 0)
        body = {"version": ver, "durationValue": random.randint(30, 180),
                "durationUnit": "MINUTE"}
        st2, _, ms2, _ = c.request("PATCH", f"/api/v1/tasks/{pk}", body)
        r.record(ms2, st2)
        if st2 in (200, 409):
            row["version"] = ver + 1

    r.fn = fn
    el = r.run()
    return summarize("edit(并发编辑 读-改-写)", r.samples, r.errors, el,
                     {"errorKinds": r.err_kinds})


def sc_conflict(c, args):
    """同一任务 50 人同时改：只应有 1 个成功，其余 409。"""
    leaf = next(r2 for r2 in task_rows(c) if not r2.get("hasChildren"))
    pk, ver = leaf["taskPk"], leaf.get("version", 0)
    results = []
    lock = threading.Lock()

    def one(i):
        body = {"version": ver, "durationValue": 60 + i, "durationUnit": "MINUTE"}
        s, _, ms, _ = c.request("PATCH", f"/api/v1/tasks/{pk}", body)
        with lock:
            results.append((s, ms))

    threads = [threading.Thread(target=one, args=(i,)) for i in range(args.users)]
    t0 = time.perf_counter()
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    el = time.perf_counter() - t0
    ok = sum(1 for s, _ in results if s == 200)
    conflict = sum(1 for s, _ in results if s == 409)
    other = len(results) - ok - conflict
    return {
        "scenario": f"conflict({args.users} 人同改同一任务)",
        "wallSeconds": round(el, 2),
        "success": ok,
        "conflict409": conflict,
        "otherStatus": other,
        "latencyMs": {"p95": pct([m for _, m in results], 95)},
        "verdict": "PASS 恰好 1 个成功" if ok == 1 and other == 0 else "FAIL",
    }


def sc_export(c, args):
    jobs = []
    lock = threading.Lock()
    sem = threading.Semaphore(args.concurrency)

    def start_one(i):
        with sem:
            st, d, ms, _ = c.request("POST", f"/api/v1/plans/2/exports", {}, user=EXPORT_USER)
            with lock:
                if st == 200:
                    jobs.append((d["data"]["jobId"], ms))
                else:
                    jobs.append((None, ms))

    t0 = time.perf_counter()
    threads = [threading.Thread(target=start_one, args=(i,)) for i in range(args.jobs)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    submit_elapsed = time.perf_counter() - t0
    ids = [j for j, _ in jobs if j]
    done = {}
    deadline = time.time() + 1800
    while len(done) < len(ids) and time.time() < deadline:
        for jid in ids:
            if jid in done:
                continue
            st, d, _, _ = c.request("GET", f"/api/v1/exports/{jid}", user=EXPORT_USER)
            if st == 200 and d["data"]["status"] in ("SUCCEEDED", "FAILED"):
                done[jid] = d["data"]["status"]
        if len(done) < len(ids):
            time.sleep(1)
    total_elapsed = time.perf_counter() - t0
    rows = []
    for jid in ids:
        st, d, _, _ = c.request("GET", f"/api/v1/exports/{jid}")
        if st == 200:
            rows.append(d["data"].get("totalRows") or 0)
    return {
        "scenario": f"export({args.jobs} 并发 × 10 万行)",
        "submitSeconds": round(submit_elapsed, 2),
        "submitP95Ms": pct([m for _, m in jobs], 95),
        "allFinishedSeconds": round(total_elapsed, 1),
        "started": len(ids),
        "succeeded": sum(1 for v in done.values() if v == "SUCCEEDED"),
        "failed": sum(1 for v in done.values() if v == "FAILED"),
        "unfinished": len(ids) - len(done),
        "avgTotalRows": round(statistics.fmean(rows), 0) if rows else None,
        "verdict": "PASS" if done and all(v == "SUCCEEDED" for v in done.values()) else "CHECK",
    }


def sc_soak(c, args):
    leaves = leaf_pks(c)
    r = Runner(args.users, args.minutes * 60, None)
    buckets = []  # (timestamp, ms)
    lock = threading.Lock()

    def fn(idx, r):
        op = random.random()
        if op < 0.5:
            st, _, ms, _ = c.request("GET", f"/api/v1/plans/{PLAN}/tasks/tree")
        elif op < 0.8:
            page = random.randint(1, 10)
            st, _, ms, _ = c.request(
                "GET", f"/api/v1/plans/{PLAN}/gantt?viewStart=2027-01-04T00:00:00Z"
                f"&viewEnd=2027-01-06T00:00:00Z&page={page}&size=500")
        else:
            pk = leaves[random.randrange(len(leaves))]
            st, _, ms, _ = c.request(
                "POST", f"/api/v1/plans/{PLAN}/reschedule/preview",
                {"seeds": [{"taskPk": pk, "durationMinutes": 75}], "cause": "MANUAL"})
        with lock:
            buckets.append((time.time(), ms))
        r.record(ms, st)

    r.fn = fn
    el = r.run()
    if buckets:
        buckets.sort()
        n = len(buckets)
        head = [m for _, m in buckets[: max(1, n // 10)]]
        tail = [m for _, m in buckets[-max(1, n // 10):]]
        drift = {
            "first10pctP95": pct(head, 95),
            "last10pctP95": pct(tail, 95),
        }
    else:
        drift = {}
    return summarize(f"soak(混合负载 {args.minutes} 分钟)", r.samples, r.errors, el,
                     {"errorKinds": r.err_kinds, "drift": drift})


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("scenario", choices=["tree", "gantt", "reschedule", "edit",
                                         "conflict", "export", "soak"])
    ap.add_argument("--base", default=BASE)
    ap.add_argument("--users", type=int, default=30)
    ap.add_argument("--seconds", type=int, default=60)
    ap.add_argument("--minutes", type=int, default=15)
    ap.add_argument("--jobs", type=int, default=100)
    ap.add_argument("--concurrency", type=int, default=100)
    args = ap.parse_args()

    c = Client(args.base)
    fn = {"tree": sc_tree, "gantt": sc_gantt, "reschedule": sc_reschedule,
          "edit": sc_edit, "conflict": sc_conflict, "export": sc_export,
          "soak": sc_soak}[args.scenario]
    result = fn(c, args)
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
