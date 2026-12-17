// E-05b：5010 任务 + 15000 依赖的甘特真机复核（依赖线绘制 / 公式列批量刷新）
//
// E-05 只造了任务、0 条依赖，所以 DependencyLayer（画布）在真机上没有证据；
// 公式列 `/values` 也没在 5010 行规模下验过。这一片补这两件。
//
// 前置：
//   python3 scripts/e2e/seed_gantt_bulk.py     # 5010 任务
//   python3 scripts/e2e/seed_gantt_deps.py     # 15000 依赖
//   curl -X PUT .../formula-columns            # 3 个公式列（见记录 §三）
// 用法：
//   NODE_PATH=/tmp/cutplan-e2e/node_modules node scripts/e2e/gantt_deps_formula_probe.cjs
//   可选：E2E_BASE / E2E_USER / E2E_PLAN / E2E_PK / E2E_VERSION
//
// 退出码 = 失败条数。
const { chromium } = require('playwright')

const BASE = process.env.E2E_BASE || 'http://127.0.0.1:18090'
const API = process.env.E2E_API || 'http://127.0.0.1:18080'
const USER = process.env.E2E_USER || '5001'
const PLAN = process.env.E2E_PLAN || '19'
const PK = process.env.E2E_PK || ''          // 用来验公式刷新的一行（叶子任务 pk）
const VERSION = process.env.E2E_VERSION || '0'
const TOTAL = 5010

const results = []
function record (name, ok, detail) {
  results.push({ name, ok, detail })
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name} | ${detail}`)
}

// 依赖层是 <canvas>，DOM 里数不到线——直接读像素里有没有画东西。
// 采样步长 4px：15000 条依赖画在 1440×900 上，任一非透明像素即可证明「画了」。
const depPixels = (page) => page.evaluate(() => {
  const c = document.querySelector('.gantt__layer--dep')
  if (!c || !c.width || !c.height) return { w: 0, h: 0, ink: 0 }
  const ctx = c.getContext('2d')
  const { data } = ctx.getImageData(0, 0, c.width, c.height)
  let ink = 0
  for (let i = 3; i < data.length; i += 4 * 4) {
    if (data[i] > 0) ink++
  }
  return { w: c.width, h: c.height, ink }
})

;(async () => {
  const browser = await chromium.launch({ channel: 'chrome', headless: true, args: ['--no-proxy-server'] })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  await ctx.setExtraHTTPHeaders({ 'X-Gateway-User': USER })
  await ctx.addInitScript((uid) => window.sessionStorage.setItem('cutplan.userId', uid), USER)
  const page = await ctx.newPage()

  const errors = []
  page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text().slice(0, 300)) })
  page.on('pageerror', (e) => errors.push('pageerror:' + String(e).slice(0, 300)))

  let depTotal = 0
  let ganttCalls = 0
  page.on('response', async (r) => {
    if (!r.url().includes('/gantt?')) return
    ganttCalls++
    try {
      const body = await r.json()
      depTotal += (body.data && body.data.dependencies ? body.data.dependencies.length : 0)
    } catch (_) { /* 非 JSON 或已关闭 */ }
  })

  // 1) 首屏
  const t0 = Date.now()
  await page.goto(`${BASE}/#/plans/${PLAN}/gantt`, { waitUntil: 'domcontentloaded' })
  let rows = 0
  for (let i = 0; i < 60; i++) {
    rows = await page.locator('.tree-node').count()
    if (rows > 0) break
    await page.waitForTimeout(500)
  }
  record('首屏出现任务行', rows > 0, `耗时=${Date.now() - t0}ms 行数=${rows}`)
  await page.waitForTimeout(2500)

  // 2) 依赖线绘制（首屏）
  const px0 = await depPixels(page)
  record('依赖层画出来了（首屏）', px0.ink > 0, `画布=${px0.w}x${px0.h} 非透明采样点=${px0.ink}`)
  record('前端拿到依赖数据', ganttCalls >= 1 && depTotal > 0,
    `/gantt 请求=${ganttCalls} 依赖合计=${depTotal}`)

  // 2b) 后端分页口径：视窗覆盖全量时 11 页 × 500，页内依赖只回两端同页的
  const pageStats = []
  const tPage = Date.now()
  for (let p = 1; p <= 11; p++) {
    const r = await ctx.request.get(
      `${API}/api/v1/plans/${PLAN}/gantt?viewStart=2026-12-01T00:00:00%2B08:00` +
      `&viewEnd=2027-06-01T00:00:00%2B08:00&page=${p}&size=500`,
      { headers: { 'X-User-Id': USER } })
    const body = await r.json()
    pageStats.push({ p, status: r.status(), tasks: body.data.tasks.length, deps: body.data.dependencies.length })
  }
  const pageMs = Date.now() - tPage
  const sumTasks = pageStats.reduce((a, b) => a + b.tasks, 0)
  const sumDeps = pageStats.reduce((a, b) => a + b.deps, 0)
  record('11 页合计 5010 行', sumTasks === TOTAL, `任务=${sumTasks} 耗时=${pageMs}ms`)
  record('分页带出依赖（15000 条中两端同页的）', sumDeps > 0,
    `依赖=${sumDeps} 单页最大=${Math.max(...pageStats.map((x) => x.deps))}`)

  // 3) 滚动重绘：滚一屏，测「滚完到重绘完成」的耗时（双 rAF = 一帧画完）
  const scrollMs = await page.evaluate(async () => {
    const el = Array.from(document.querySelectorAll('.virtual-list')).find((e) => e.querySelector('.tree-node'))
    if (!el) return -1
    const t = performance.now()
    el.scrollTop = el.scrollTop + el.clientHeight
    el.dispatchEvent(new Event('scroll'))
    await new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)))
    return performance.now() - t
  })
  const px1 = await depPixels(page)
  record('滚动后依赖层仍有线', px1.ink > 0, `非透明采样点=${px1.ink}`)
  record('滚动重绘 < 300ms', scrollMs >= 0 && scrollMs < 300, `耗时=${Math.round(scrollMs)}ms`)

  // 4) 公式列：树里没有表头行，列名在格子的 title 上；只查格子数与首格值
  const cellCount = await page.locator('.tree-node').first().locator('[data-test^="formula-"]').count()
  const firstFormula = await page.locator('.tree-node [data-test^="formula-"]').first()
    .innerText().catch(() => '')
  const title = await page.locator('.tree-node [data-test^="formula-"]').first()
    .getAttribute('title').catch(() => '')
  record('首行 3 个公式格', cellCount === 3, `格子数=${cellCount}`)
  record('公式格带列名提示', /：/.test(title || ''), `title="${title}"`)
  record('公式单元格有值', firstFormula.trim().length > 0 && firstFormula.trim() !== '—',
    `首格="${firstFormula.trim()}"`)

  // 4b) 表格底部（第 5010 行）也要有值：批量刷新不能只刷首屏
  await page.evaluate(() => {
    const el = Array.from(document.querySelectorAll('.virtual-list')).find((e) => e.querySelector('.tree-node'))
    if (el) { el.scrollTop = el.scrollHeight; el.dispatchEvent(new Event('scroll')) }
  })
  await page.waitForTimeout(800)
  const lastFormula = await page.locator('.tree-node [data-test^="formula-"]').last()
    .innerText().catch(() => '')
  record('末行公式格有值', lastFormula.trim().length > 0 && lastFormula.trim() !== '—',
    `末格="${lastFormula.trim()}"`)
  await page.evaluate(() => {
    const el = Array.from(document.querySelectorAll('.virtual-list')).find((e) => e.querySelector('.tree-node'))
    if (el) { el.scrollTop = 0; el.dispatchEvent(new Event('scroll')) }
  })

  // 5) 全展开到 5010 行（沿用 E-05 的扫描式展开）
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
    await scroller.evaluate((el) => { el.scrollTop = 0 })
    await page.waitForTimeout(120)
    for (let step = 0; step < 120; step++) {
      const toggles = page.locator('.tree-node__toggle[title="展开"]')
      if (await toggles.count() > 0) {
        await toggles.first().click()
        clicks++
        clickedInSweep++
        await page.waitForTimeout(100)
      } else {
        await scroller.evaluate((el) => { el.scrollTop = el.scrollTop + el.clientHeight - 64 })
        await page.waitForTimeout(100)
        const atBottom = await scroller.evaluate((el) => el.scrollTop + el.clientHeight >= el.scrollHeight - 2)
        if (atBottom) break
      }
    }
    if (clickedInSweep === 0) break
  }
  await page.waitForTimeout(1500)
  const expanded = await totalRows()
  record('全展开总行数=5010', expanded === TOTAL,
    `总行=${expanded} 点击=${clicks} 耗时=${Date.now() - tExpand}ms`)

  // 6) 全展开 + 滚到底：依赖线仍然画得出来（这才是 15000 条的真实场景）
  await page.evaluate(() => {
    const el = Array.from(document.querySelectorAll('.virtual-list')).find((e) => e.querySelector('.tree-node'))
    if (el) { el.scrollTop = el.scrollHeight; el.dispatchEvent(new Event('scroll')) }
  })
  await page.waitForTimeout(1500)
  const px2 = await depPixels(page)
  record('滚到底依赖层仍有线', px2.ink > 0, `非透明采样点=${px2.ink}`)
  const lastWbs = await page.locator('.tree-node__code').last().innerText().catch(() => '')
  record('末行为 10.10.49', lastWbs.trim() === '10.10.49', `末行="${lastWbs.trim()}"`)

  // 7) 公式批量刷新（API 口径）：改工期 → /values 里该行的值必须跟着变
  //    界面上的「批量刷新」本质就是重取这个接口，接口对了界面才对。
  if (PK) {
    const getValues = async () => {
      const r = await ctx.request.get(
        `${API}/api/v1/plans/${PLAN}/formula-columns/values?limit=3`,
        { headers: { 'X-User-Id': USER } })
      return { status: r.status(), body: await r.json() }
    }
    // 版本号自己取，别让人手填：这一行在上次跑里已经被改过，写死就会 409。
    // 没有单任务查询接口（GET /tasks/{pk} 是 405），版本从整棵树里找。
    let version = Number(VERSION)
    try {
      const cur = await ctx.request.get(`${API}/api/v1/plans/${PLAN}/tasks`, { headers: { 'X-User-Id': USER } })
      const body = await cur.json()
      const hit = cur.status() === 200 && body.data && body.data.items
        ? body.data.items.find((x) => String(x.taskPk) === String(PK))
        : null
      if (hit && hit.version !== undefined) version = hit.version
    } catch (_) { /* 取不到就用环境变量 */ }
    const before = await getValues()
    const rowBefore = before.body.data.rows.find((x) => String(x.taskPk) === String(PK))
    const patch = await ctx.request.patch(`${API}/api/v1/tasks/${PK}`, {
      headers: { 'X-User-Id': USER },
      data: { version: version, durationValue: 120, durationUnit: 'MINUTE' }
    })
    const patchBody = await patch.json().catch(() => ({}))
    const v2 = patchBody.data && patchBody.data.version !== undefined ? patchBody.data.version : version + 1
    const after = await getValues()
    const rowAfter = after.body.data.rows.find((x) => String(x.taskPk) === String(PK))
    const v0 = rowBefore && rowBefore.values.fc_hours
    const v1 = rowAfter && rowAfter.values.fc_hours
    record('改工期后公式值跟着变', patch.status() === 200 && v1 === 2 && v0 !== v1,
      `PATCH=${patch.status()} fc_hours ${v0} → ${v1}`)
    record('/values 5010 行 0 失败格', after.body.data.rows.length === TOTAL && after.body.data.failedCells === 0,
      `行=${after.body.data.rows.length} 失败格=${after.body.data.failedCells}`)
    // 还原，别把一次性数据集改成另一个样子（下次跑还要对得上）
    const back = await ctx.request.patch(`${API}/api/v1/tasks/${PK}`, {
      headers: { 'X-User-Id': USER },
      data: { version: v2, durationValue: 60, durationUnit: 'MINUTE' }
    })
    record('改回原工期', back.status() === 200, `PATCH=${back.status()}`)
  } else {
    console.log('SKIP | 公式刷新（未给 E2E_PK/E2E_VERSION）')
  }

  // 8) 控制台
  const unexpected = errors.filter((t) => !t.includes('403'))
  record('控制台无意外异常', unexpected.length === 0,
    unexpected.length ? unexpected[0] : `0 条（共捕获 ${errors.length}）`)

  await page.screenshot({ path: '/tmp/e05b_deps_formula.png' })
  await browser.close()

  const failed = results.filter((r) => !r.ok)
  console.log(`\nSUMMARY: ${results.length - failed.length} 通过 / ${failed.length} 失败`)
  process.exit(failed.length)
})().catch((e) => {
  console.error('探针异常：', e.message)
  process.exit(99)
})
