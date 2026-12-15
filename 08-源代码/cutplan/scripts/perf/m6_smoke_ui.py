# -*- coding: utf-8 -*-
"""M6 上线形态验收：浏览器经 nginx 访问（静态 + /api 反代），网关身份头由 context 注入。

验的是「上线后用户真的能看到什么」，不是 curl。
"""
import sys
from playwright.sync_api import sync_playwright

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:18090"
USER = sys.argv[2] if len(sys.argv) > 2 else "5001"

with sync_playwright() as p:
    browser = p.chromium.launch(
        headless=False, channel="chrome", args=["--no-proxy-server"]
    )
    ctx = browser.new_context(
        viewport={"width": 1440, "height": 900},
        extra_http_headers={"X-Gateway-User": USER},
    )
    page = ctx.new_page()
    logs = []
    page.on("console", lambda m: logs.append(f"{m.type}:{m.text}"[:200]))
    page.on("pageerror", lambda e: logs.append(f"pageerror:{str(e)[:200]}"))

    page.goto(BASE + "/#/", wait_until="networkidle")
    page.wait_for_timeout(1200)
    body = page.inner_text("body")
    print("URL:", page.url)
    print("TITLE:", page.title())
    print("BODY_HEAD:", " | ".join(body.split("\n")[:12]))
    cards = page.locator("[data-plan-id], .plan-card, li, .plan-row").count()
    print("CARD_LOCATOR_COUNT:", cards)
    print("HAS_PERF5000:", "PERF5000" in body, " HAS_TOTAL:", "共" in body)

    # 进入甘特：直接导航（hash 路由），验证真实后端任务能渲染
    page.goto(BASE + "/#/plans/1/gantt", wait_until="networkidle")
    page.wait_for_timeout(2500)
    txt = page.inner_text("body")
    print("GANTT_URL:", page.url)
    print("GANTT_HAS_5010:", "5010" in txt)
    head = [l for l in txt.split("\n") if "任务" in l][:3]
    print("GANTT_TASK_LINES:", head)
    page.screenshot(path="/tmp/m6_gantt.png", full_page=False)
    print("CONSOLE:", logs[-6:])
    browser.close()
