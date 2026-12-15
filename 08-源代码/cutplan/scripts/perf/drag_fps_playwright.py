# -*- coding: utf-8 -*-
"""T-S3-12 拖拽帧率实测（Playwright + 本机真实 Chrome，带窗口）。

为什么不用 CDP 手写派发：CDP 的 Input.dispatchMouseEvent 在部分画布实现下
拿不到命中（interactionLayerDirtyPixels=0），测出来的"拖拽"其实是空拖，
帧率再高也不能算通过。Playwright 走的是浏览器真实输入链路，拖拽后能观察到
重算确认弹窗，证明交互确实触发。

判定：
- 拖拽必须真的触发（弹窗或重算横幅出现），否则 INVALID，不出假数字；
- 采样只统计拖拽区间内的 requestAnimationFrame 间隔，剔除 0ms 重复时间戳；
- 目标 ≥50fps（p95 帧间隔 ≤20ms 且均值 ≥50fps）。
"""
import json
import statistics
import sys
import time

from playwright.sync_api import sync_playwright

ORIGIN = "http://127.0.0.1:5273"
URL = ORIGIN + "/#/plans/1/gantt"
USER_ID = "5001"  # plan 1 的真实 EDITOR 成员

START = """
(() => {
  window.__fps = {frames: [], last: 0, on: true};
  const loop = (t) => {
    if (!window.__fps.on) return;
    if (window.__fps.last) {
      const dt = t - window.__fps.last;
      if (dt > 0) window.__fps.frames.push(dt);
    }
    window.__fps.last = t;
    requestAnimationFrame(loop);
  };
  requestAnimationFrame(loop);
  return true;
})()
"""

STOP = "(() => { window.__fps.on = false; return window.__fps.frames; })()"


def stats(frames):
    if not frames:
        return None
    frames = sorted(frames)
    n = len(frames)
    mean = sum(frames) / n
    return {
        "frames": n,
        "meanFrameMs": round(mean, 2),
        "fps": round(1000.0 / mean, 1),
        "p50FrameMs": round(frames[int(n * 0.50)], 1),
        "p95FrameMs": round(frames[min(n - 1, int(n * 0.95))], 1),
        "worstFrameMs": round(frames[-1], 1),
        "longFramesOver33ms": sum(1 for f in frames if f > 33),
        "longFrameRatio": round(sum(1 for f in frames if f > 33) / n, 4),
    }


def main():
    out = {"url": URL, "target": "≥50fps"}
    with sync_playwright() as p:
        # headless=False：要的是真实窗口的合成路径，headless 的 rAF 节奏不代表用户所见
        browser = p.chromium.launch(channel="chrome", headless=False,
                                    args=["--no-proxy-server",
                                          "--window-size=1600,1000",
                                          "--disable-background-timer-throttling",
                                          "--disable-renderer-backgrounding"])
        page = browser.new_page(viewport={"width": 1600, "height": 1000})
        page.goto(ORIGIN + "/", wait_until="load")
        page.evaluate("sessionStorage.setItem('cutplan.userId','%s')" % USER_ID)
        page.goto(URL, wait_until="load")
        page.wait_for_timeout(6000)

        out["chrome"] = browser.version
        out["taskCountText"] = page.locator("text=/共 \\d+ 个任务/").first.inner_text()

        scroller = page.locator(".gantt__scroll").first
        box = scroller.bounding_box()
        # 第一行任务条：L3 档（12px/小时）下 60 分钟任务宽 12px，起点约 x+12
        x = box["x"] + 18
        y = box["y"] + 14

        # 基线：静止 1 秒
        page.evaluate(START)
        page.wait_for_timeout(1000)
        out["idle"] = stats(page.evaluate(STOP))

        # 拖拽：按住后 60 次移动，每次等 16ms（模拟 60Hz 输入）
        page.evaluate(START)
        page.mouse.move(x, y)
        page.mouse.down()
        t0 = time.time()
        for i in range(60):
            page.mouse.move(x + (i + 1) * 6, y)
            page.wait_for_timeout(16)
        page.mouse.up()
        out["dragWallSeconds"] = round(time.time() - t0, 2)
        out["drag"] = stats(page.evaluate(STOP))
        page.wait_for_timeout(600)

        # 交互是否真的触发：改时间会出重算确认弹窗，结构拖拽会出横幅
        dialog = page.locator("[role=dialog]").count()
        banner = page.locator("[data-test=reschedule-banner]").count()
        out["dragTriggered"] = bool(dialog or banner)
        out["dialogCount"] = dialog
        out["bannerCount"] = banner

        browser.close()

    drag = out.get("drag")
    if not out.get("dragTriggered"):
        out["verdict"] = "INVALID(拖拽未触发)"
    elif drag and drag["fps"] >= 50 and drag["p95FrameMs"] <= 20:
        out["verdict"] = "PASS"
    else:
        out["verdict"] = "FAIL"

    print(json.dumps(out, ensure_ascii=False, indent=2))
    return 0 if out["verdict"] == "PASS" else 1


if __name__ == "__main__":
    sys.exit(main())
