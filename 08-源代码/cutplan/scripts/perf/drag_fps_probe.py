# -*- coding: utf-8 -*-
"""用真实 Chrome + CDP 测量甘特拖拽帧率（T-S3-12 证据）。

不依赖第三方库：自己实现最小 WebSocket 客户端，只用标准库。

流程：
1. 启动 Chrome（远程调试端口 9222，独立 profile）
2. 打开 http://127.0.0.1:5273/#/plans/1/gantt（vite dev server → 真实后端 18080）
3. 等任务列表加载完成
4. 在画布上按像素找到第一行任务条的横向区间（读 bar 层像素，不猜坐标）
5. 派发 mousedown → 多次 mousemove → mouseup，全程采样 requestAnimationFrame 间隔
6. 用交互层像素变化确认拖拽预览确实被触发（否则报告 INVALID，不出假数据）
"""
import base64
import json
import os
import socket
import struct
import subprocess
import sys
import time
import urllib.request

CHROME = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
PROFILE = "/tmp/chrome-perf-profile"
DEBUG_PORT = 9222
URL = "http://127.0.0.1:5273/#/plans/1/gantt"
ORIGIN = "http://127.0.0.1:5273"


# ---------------------------------------------------------------- 最小 WS 客户端
class WS:
    def __init__(self, url):
        assert url.startswith("ws://")
        rest = url[5:]
        hostport, path = rest.split("/", 1)
        host, port = hostport.split(":")
        self.sock = socket.create_connection((host, int(port)), timeout=30)
        key = base64.b64encode(os.urandom(16)).decode()
        req = (
            f"GET /{path} HTTP/1.1\r\nHost: {hostport}\r\nUpgrade: websocket\r\n"
            f"Connection: Upgrade\r\nSec-WebSocket-Key: {key}\r\n"
            "Sec-WebSocket-Version: 13\r\n\r\n"
        )
        self.sock.sendall(req.encode())
        buf = b""
        while b"\r\n\r\n" not in buf:
            buf += self.sock.recv(4096)
        head, self.buf = buf.split(b"\r\n\r\n", 1)
        if b"101" not in head.split(b"\r\n")[0]:
            raise RuntimeError("websocket 握手失败: " + head.decode(errors="replace"))
        self.msg_id = 0

    def _read(self, n):
        while len(self.buf) < n:
            chunk = self.sock.recv(65536)
            if not chunk:
                raise RuntimeError("连接被关闭")
            self.buf += chunk
        out, self.buf = self.buf[:n], self.buf[n:]
        return out

    def send_text(self, text):
        payload = text.encode()
        header = bytearray([0x81])
        n = len(payload)
        if n < 126:
            header.append(0x80 | n)
        elif n < 65536:
            header.append(0x80 | 126)
            header += struct.pack(">H", n)
        else:
            header.append(0x80 | 127)
            header += struct.pack(">Q", n)
        mask = os.urandom(4)
        header += mask
        masked = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
        self.sock.sendall(bytes(header) + masked)

    def recv_text(self):
        while True:
            b1, b2 = self._read(2)
            opcode = b1 & 0x0F
            fin = b1 & 0x80
            length = b2 & 0x7F
            if length == 126:
                length = struct.unpack(">H", self._read(2))[0]
            elif length == 127:
                length = struct.unpack(">Q", self._read(8))[0]
            if b2 & 0x80:
                mask = self._read(4)
                data = bytes(x ^ mask[i % 4] for i, x in enumerate(self._read(length)))
            else:
                data = self._read(length)
            if opcode == 0x8:
                raise RuntimeError("对端关闭")
            if opcode == 0x9:  # ping → pong
                self.sock.sendall(bytes([0x8A, 0x80]) + os.urandom(4))
                continue
            if opcode == 0xA:
                continue
            if opcode in (0x1, 0x2):
                if fin:
                    return data.decode(errors="replace")
                chunks = [data]
                while True:
                    b1, b2 = self._read(2)
                    ln = b2 & 0x7F
                    if ln == 126:
                        ln = struct.unpack(">H", self._read(2))[0]
                    elif ln == 127:
                        ln = struct.unpack(">Q", self._read(8))[0]
                    if b2 & 0x80:
                        m = self._read(4)
                        chunks.append(bytes(x ^ m[i % 4] for i, x in enumerate(self._read(ln))))
                    else:
                        chunks.append(self._read(ln))
                    if b1 & 0x80:
                        return b"".join(chunks).decode(errors="replace")

    def call(self, method, params=None):
        self.msg_id += 1
        mid = self.msg_id
        self.send_text(json.dumps({"id": mid, "method": method, "params": params or {}}))
        while True:
            msg = json.loads(self.recv_text())
            if msg.get("id") == mid:
                if "error" in msg:
                    raise RuntimeError(f"{method} 失败: {msg['error']}")
                return msg.get("result", {})

    def evaluate(self, expr, await_promise=False):
        r = self.call("Runtime.evaluate", {
            "expression": expr, "returnByValue": True,
            "awaitPromise": await_promise, "userGesture": True,
        })
        if "exceptionDetails" in r:
            raise RuntimeError("页面脚本异常: " + json.dumps(r["exceptionDetails"], ensure_ascii=False)[:400])
        return r["result"].get("value")


def launch_chrome():
    if os.path.exists(PROFILE):
        pass
    args = [CHROME, f"--remote-debugging-port={DEBUG_PORT}",
            f"--user-data-dir={PROFILE}", "--no-first-run",
            "--no-default-browser-check", "--window-size=1600,1000",
            "--disable-background-timer-throttling",
            "--disable-renderer-backgrounding",
            "--disable-backgrounding-occluded-windows",
            # 本机系统代理指向已关闭的 127.0.0.1:7897，不压掉就 ERR_CONNECTION_REFUSED
            "--no-proxy-server", "--proxy-bypass-list=*", "about:blank"]
    proc = subprocess.Popen(args, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    for _ in range(60):
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{DEBUG_PORT}/json/version", timeout=1):
                return proc
        except Exception:
            time.sleep(0.5)
    raise RuntimeError("Chrome 调试端口未就绪")


def page_ws():
    with urllib.request.urlopen(f"http://127.0.0.1:{DEBUG_PORT}/json", timeout=5) as r:
        tabs = json.load(r)
    tab = next(t for t in tabs if t.get("type") == "page")
    return tab["webSocketDebuggerUrl"]


FIND_BAR = r"""
(() => {
  const cs = [...document.querySelectorAll('canvas')];
  if (cs.length < 2) return {error: 'canvas 不足: ' + cs.length,
    href: location.href, bodyLen: (document.body ? document.body.innerText.length : -1),
    body: document.body ? document.body.innerText.slice(0, 200) : ''};
  const bar = cs[1];
  const inter = cs[cs.length - 1];
  const ctx = bar.getContext('2d');
  const dpr = bar.width / Math.max(1, bar.clientWidth);
  const rowH = 28 * dpr;
  const rect = bar.getBoundingClientRect();
  const r2 = inter.getBoundingClientRect();
  // 逐行扫条：只取第一行容易拿到 11px 的短条，点不中。扫前 25 行取最宽的一条。
  let best = null;
  const rows = Math.min(25, Math.floor(bar.height / rowH));
  for (let i = 0; i < rows; i++) {
    const y = Math.floor(rowH * (i + 0.5));
    const img = ctx.getImageData(0, y, bar.width, 1).data;
    let start = -1;
    for (let x = 0; x <= bar.width; x++) {
      const on = x < bar.width && img[x * 4 + 3] > 0;
      if (on && start < 0) start = x;
      if (!on && start >= 0) {
        const w = x - start;
        // 60 分钟的任务在 L3（12px/小时）下只有 12px 宽，阈值太高会一个都扫不到
        if (w >= 6 && (!best || w > best.w)) best = {row: i, start: start, end: x, w: w};
        start = -1;
      }
    }
  }
  return {canvasCount: cs.length, dpr, rowH,
          best: best,
          barLeft: rect.left, barTop: rect.top,
          barWidth: rect.width, barHeight: rect.height,
          interLeft: r2.left, interTop: r2.top};
})()
"""

START_SAMPLER = r"""
(() => {
  window.__fps = {frames: [], last: 0, on: true};
  const loop = (t) => {
    if (!window.__fps.on) return;
    if (window.__fps.last) window.__fps.frames.push(t - window.__fps.last);
    window.__fps.last = t;
    requestAnimationFrame(loop);
  };
  requestAnimationFrame(loop);
  return true;
})()
"""

STOP_SAMPLER = r"""
(() => { window.__fps.on = false; return window.__fps.frames; })()
"""


def mouse(ws, kind, x, y, buttons=1):
    ws.call("Input.dispatchMouseEvent", {
        "type": kind, "x": x, "y": y, "button": "left" if buttons else "none",
        "buttons": buttons, "clickCount": 1, "pointerType": "mouse",
    })


def main():
    proc = launch_chrome()
    try:
        ws = WS(page_ws())
        ws.call("Page.enable")
        ws.call("Runtime.enable")
        # 身份必须先进 sessionStorage 再进带路由的页面：直接落在 about:blank 上写
        # sessionStorage 会抛 SecurityError（无源）。分两步导航既干净又不靠时序巧合。
        ws.call("Page.navigate", {"url": ORIGIN + "/"})
        time.sleep(4)
        for _ in range(10):
            try:
                ws.evaluate("sessionStorage.setItem('cutplan.userId','5001'); true")
                break
            except RuntimeError:
                time.sleep(1)
        ws.call("Page.navigate", {"url": URL})
        time.sleep(3)
        # 等任务数据加载（画布上出现像素）
        ready = None
        for _ in range(120):
            time.sleep(1)
            ready = ws.evaluate(FIND_BAR)
            if ready and ready.get("best"):
                break
        if not ready or not ready.get("best"):
            print(json.dumps({"verdict": "INVALID", "reason": "画布上没找到任务条",
                              "detail": ready}, ensure_ascii=False))
            return
        b = ready["best"]
        x = ready["barLeft"] + (b["start"] + b["w"] / 2.0) / ready["dpr"]
        y = ready["barTop"] + ready["rowH"] * (b["row"] + 0.5)

        # 基线：不动的 1 秒
        ws.evaluate(START_SAMPLER)
        time.sleep(1.0)
        idle = ws.evaluate(STOP_SAMPLER)

        # 拖拽：按下 → 60 次移动（约 8px/次）→ 松开
        ws.evaluate(START_SAMPLER)
        mouse(ws, "mousePressed", x, y)
        steps = 60
        t0 = time.perf_counter()
        for i in range(steps):
            mouse(ws, "mouseMoved", x + 8 * (i + 1), y)
            time.sleep(0.008)
        mouse(ws, "mouseReleased", x + 8 * steps, y)
        drag_wall = time.perf_counter() - t0
        drag = ws.evaluate(STOP_SAMPLER)
        time.sleep(0.3)
        # 交互层是否有像素（确认拖拽真的进了状态机）
        engaged = ws.evaluate(
            "(() => { const cs=[...document.querySelectorAll('canvas')];"
            " const c=cs[cs.length-1]; const d=c.getContext('2d')"
            ".getImageData(0,0,c.width,c.height).data;"
            " let n=0; for (let i=3;i<d.length;i+=4) if (d[i]>0) n++; return n; })()")

        def stats(frames):
            if not frames:
                return None
            frames = sorted(frames)
            n = len(frames)
            mean = sum(frames) / n
            def q(p):
                return round(frames[min(n - 1, int(p * (n - 1)))], 2)
            long_frames = sum(1 for f in frames if f > 33.4)
            return {
                "frames": n,
                "meanFrameMs": round(mean, 2),
                "fps": round(1000.0 / mean, 1) if mean else None,
                "p50FrameMs": q(0.5), "p95FrameMs": q(0.95), "worstFrameMs": round(frames[-1], 2),
                "longFramesOver33ms": long_frames,
                "longFrameRatio": round(long_frames / n, 3),
            }

        idle_s, drag_s = stats(idle), stats(drag)
        verdict = "PASS" if drag_s and drag_s["fps"] >= 50 and engaged and engaged > 0 else \
                  ("INVALID(拖拽未触发)" if not engaged else "FAIL")
        print(json.dumps({
            "url": URL,
            "chrome": "Google Chrome (CDP, 真实窗口, dpr=%s)" % ready["dpr"],
            "bar": {"x": round(x, 1), "y": round(y, 1), "row": b["row"],
                    "barWidthCss": round(b["w"] / ready["dpr"], 1)},
            "dragMoves": steps, "dragWallSeconds": round(drag_wall, 2),
            "interactionLayerDirtyPixels": engaged,
            "idle": idle_s, "drag": drag_s,
            "target": "≥50fps",
            "verdict": verdict,
        }, ensure_ascii=False, indent=2))
    finally:
        try:
            if os.environ.get("KEEP_CHROME") != "1":
                proc.terminate()
        except Exception:
            pass


if __name__ == "__main__":
    main()
