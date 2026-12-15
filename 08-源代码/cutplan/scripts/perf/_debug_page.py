import sys
from playwright.sync_api import sync_playwright

URL = "http://127.0.0.1:5273/#/plans/1/gantt"

with sync_playwright() as p:
    b = p.chromium.launch(channel="chrome", headless=True)
    pg = b.new_page(viewport={"width": 1600, "height": 1000})
    logs = []
    pg.on("console", lambda m: logs.append("CONSOLE %s: %s" % (m.type, m.text[:300])))
    pg.on("pageerror", lambda e: logs.append("PAGEERROR: %s" % str(e)[:300]))
    fails = []
    pg.on("response", lambda r: fails.append("%s %s" % (r.status, r.url)) if r.status >= 400 else None)
    pg.goto("http://127.0.0.1:5273/", wait_until="load")
    pg.evaluate("sessionStorage.setItem('cutplan.userId','5001')")
    pg.goto(URL, wait_until="load")
    pg.wait_for_timeout(6000)
    print("URL:", pg.url)
    print("TEXT:", pg.inner_text("body")[:600].replace("\n", " | "))
    print("CANVAS:", pg.evaluate("document.querySelectorAll('canvas').length"))
    print("FAILS:", fails[:10])
    print("LOGS:", logs[:15])
    b.close()
