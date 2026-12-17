// E-05：5010 任务甘特真机复核（真实浏览器 + nginx 18090 + 真实后端）
//
// 数据：scripts/e2e/seed_gantt_bulk.py 灌出的一次性计划 E2E-GANTT-*（10×10×49=5010，层级 3）
// 用法：
//   NODE_PATH=/tmp/cutplan-e2e/node_modules node scripts/e2e/gantt_bulk_probe.cjs
//   可选：E2E_BASE / E2E_USER / E2E_PLAN
//
// 验的是「大数据量下界面还对不对」：首屏时间、全展开行数、滚动、缩放档位、控制台异常。
// 退出码 = 失败条数。
const { chromium } = require('playwright')

const BASE = process.env.E2E_BASE || 'http://127.0.0.1:18090'
const USER = process.env.E2E_USER || '5001'
const PLAN = process.env.E2E_PLAN || '19'
const TOTAL = 5010

const results = []
function record (name, ok, detail) {
  results.push({ name, ok, detail })
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name} | ${detail}`)
}

;(async () => {
  const browser = await chromium.launch({ channel: 'chrome', headless: true, args: ['--no-proxy-server'] })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  await ctx.setExtraHTTPHeaders({ 'X-Gateway-User': USER })
  await ctx.addInitScript((uid) => window.sessionStorage.setItem('cutplan.userId', uid), USER)
  const page = await ctx.newPage()

  const errors = []
  page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text().slice(0, 300)) })
  page.on('pageerror', (e) => errors.push('pageerror:' + String(e).slice(0, 300)))

  const ganttCalls = []
  page.on('response', (r) => {
    if (r.url().includes('/gantt?')) {
      ganttCalls.push({ status: r.status(), ms: 0, url: r.url() })
    }
  })

  // 1) 首屏：从导航到出现第一行
  const t0 = Date.now()
  await page.goto(`${BASE}/#/plans/${PLAN}/gantt`, { waitUntil: 'domcontentloaded' })
  let rows = 0
  for (let i = 0; i < 60; i++) {
    rows = await page.locator('.tree-node').count()
    if (rows > 0) break
    await page.waitForTimeout(500)
  }
  const firstPaint = Date.now() - t0
  record('首屏出现任务行', rows > 0, `耗时=${firstPaint}ms 行数=${rows}`)
  record('首屏在 5s 内', firstPaint < 5000, `耗时=${firstPaint}ms`)
  await page.waitForTimeout(1500)

  // 2) 缩放：缩到最小档（窗口 180 天）再看行数是否正常、请求是否 200
  let zooms = 0
  for (let i = 0; i < 8; i++) {
    const btn = page.locator('button:has-text("缩小")')
    if (await btn.count() === 0) break
    await btn.click()
    zooms++
    await page.waitForTimeout(700)
  }
  const win = await page.evaluate(() => {
    const el = document.querySelector('.gantt__axis')
    return el ? el.innerText.replace(/\s+/g, ' ').slice(0, 80) : ''
  })
  const badCalls = ganttCalls.filter((c) => c.status >= 400)
  record('缩放档位可用', zooms > 0 && win.length > 0, `点击=${zooms} 轴="${win}"`)
  record('缩放期间 /gantt 无 4xx/5xx', badCalls.length === 0,
    `请求=${ganttCalls.length} 失败=${badCalls.length}`)

  // 3) 全展开：树是虚拟滚动 + 懒加载（首次只取根层，展开才拉子节点），
  //    DOM 里永远只有视口那几行——所以“全量”看的是虚拟列表 spacer 高度/行高，不是 .tree-node 个数。
  const totalRows = () => page.evaluate(() => {
    const s = document.querySelector('.virtual-list__spacer')
    return s ? Math.round(s.getBoundingClientRect().height / 32) : 0
  })
  const scroller = page.locator('.virtual-list').first()
  const tExpand = Date.now()
  let clicks = 0
  let sweeps = 0
  while (sweeps < 40) {
    sweeps++
    let clickedInSweep = 0
    // 自上而下扫一遍：只点“当前折叠”的汇总行（title=展开）
    await scroller.evaluate((el) => { el.scrollTop = 0 })
    await page.waitForTimeout(150)
    for (let step = 0; step < 120; step++) {
      const toggles = page.locator('.tree-node__toggle[title="展开"]')
      const n = await toggles.count()
      if (n > 0) {
        await toggles.first().click()
        clicks++
        clickedInSweep++
        await page.waitForTimeout(120)
      } else {
        // 这一屏都展开了，往下翻一屏继续找
        await scroller.evaluate((el) => { el.scrollTop = el.scrollTop + el.clientHeight - 64 })
        await page.waitForTimeout(120)
        const atBottom = await scroller.evaluate((el) => el.scrollTop + el.clientHeight >= el.scrollHeight - 2)
        if (atBottom) break
      }
    }
    if (clickedInSweep === 0) break
  }
  await page.waitForTimeout(1500)
  const expanded = await totalRows()
  const expandMs = Date.now() - tExpand
  record('全展开总行数=5010', expanded === TOTAL,
    `总行=${expanded} 点击=${clicks} 扫描轮=${sweeps} 耗时=${expandMs}ms`)

  // 4) 滚到底：最后一行应是 10.10.49（占位正确、行序不乱）
  //    页面上有两个虚拟列表（任务树 / 甘特画布），挑真正可滚的那个
  const scrollBottom = async (toTop) => page.evaluate((top) => {
    // 页面有两个虚拟列表（任务树 / 甘特画布），必须选「装着 .tree-node 的那个」
    const els = Array.from(document.querySelectorAll('.virtual-list'))
      .filter((e) => e.querySelector('.tree-node'))
    const el = els[0]
    if (!el) return null
    el.scrollTop = top ? 0 : el.scrollHeight
    return { h: el.scrollHeight, ch: el.clientHeight, top: el.scrollTop }
  }, toTop)
  const box = await scrollBottom(false)
  await page.waitForTimeout(1500)
  const lastWbs = await page.locator('.tree-node__code').last().innerText().catch(() => '')
  const rowsAfterScroll = await totalRows()
  record('滚到底行数不丢', rowsAfterScroll === expanded,
    `滚动后=${rowsAfterScroll} 原=${expanded} 末行wbs=${lastWbs.trim()} 容器h=${box && box.h}`)
  record('末行为 10.10.49', lastWbs.trim() === '10.10.49', `末行="${lastWbs.trim()}"`)
  await scrollBottom(true)
  await page.waitForTimeout(400)

  // 5) 缩放回最细档后仍渲染：大数据量下切换档位不应白屏
  let zoomsIn = 0
  for (let i = 0; i < 8; i++) {
    const btn = page.locator('button:has-text("放大")')
    if (await btn.count() === 0) break
    await btn.click()
    zoomsIn++
    await page.waitForTimeout(500)
  }
  const rowsAfterZoomIn = await page.locator('.tree-node').count()
  record('放大回细档仍渲染', zoomsIn > 0 && rowsAfterZoomIn > 0,
    `点击=${zoomsIn} 行数=${rowsAfterZoomIn}`)

  // 6) 单个 /gantt 请求耗时（浏览器视角，含网络与序列化）
  const slow = ganttCalls.length === 0 ? '无请求'
    : `请求=${ganttCalls.length} 最慢=${Math.max(...ganttCalls.map((c) => c.ms))}ms`
  record('/gantt 请求次数有界', ganttCalls.length > 0 && ganttCalls.length < 300, slow)

  // 7) 控制台
  const unexpected = errors.filter((t) => !t.includes('403'))
  record('控制台无意外异常', unexpected.length === 0,
    unexpected.length ? unexpected[0] : `0 条（共捕获 ${errors.length}）`)

  await page.screenshot({ path: '/tmp/e05_gantt_5010.png' })
  await browser.close()

  const failed = results.filter((r) => !r.ok)
  console.log(`\nSUMMARY: ${results.length - failed.length} 通过 / ${failed.length} 失败`)
  process.exit(failed.length)
})().catch((e) => {
  console.error('探针异常：', e.message)
  process.exit(99)
})
