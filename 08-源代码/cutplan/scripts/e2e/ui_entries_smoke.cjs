// A-07 前端入口浏览器彩排（Playwright + 系统 Chrome，经 nginx 18090 走真实后端）
//
// 用法（本机）：
//   1) 安装依赖（不下载浏览器，复用系统 Chrome）：
//        mkdir -p /tmp/cutplan-e2e && cd /tmp/cutplan-e2e && npm init -y
//        PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1 npm i playwright@1.49.1
//   2) 跑：
//        NODE_PATH=/tmp/cutplan-e2e/node_modules node \
//          scripts/e2e/ui_entries_smoke.cjs
//   3) 可选环境变量：E2E_BASE / E2E_USER / E2E_PLAN
//
// 前置：nginx 18090 在跑、后端 18080 在跑、前端当前版本已由 release_web.sh 发布。
// 为什么不用 Playwright 自带的 headless chromium：本机只需验「真实浏览器 + 真实后端」链路，
// 系统 Chrome 已足够，省一次 120MB 下载。
const { chromium } = require('playwright')

const BASE = process.env.E2E_BASE || 'http://127.0.0.1:18090'
const USER = process.env.E2E_USER || '5003' // EDITOR：有结构编辑权、无基线管理权——顺便验权限文案
const PLAN = process.env.E2E_PLAN || '1'

const results = []
function record(name, ok, detail) {
  results.push({ name, ok, detail })
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name} | ${detail}`)
}

;(async () => {
  const browser = await chromium.launch({ channel: 'chrome', headless: true, args: ['--no-proxy-server'] })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  // 身份：网关注入的头 + 前端 sessionStorage 两条腿都要给，否则 axios 仍发默认 userId=1
  await ctx.setExtraHTTPHeaders({ 'X-Gateway-User': USER })
  await ctx.addInitScript((uid) => {
    window.sessionStorage.setItem('cutplan.userId', uid)
  }, USER)

  const page = await ctx.newPage()
  const consoleErrors = []
  page.on('console', (m) => { if (m.type() === 'error') consoleErrors.push(m.text().slice(0, 300)) })
  page.on('pageerror', (e) => consoleErrors.push('pageerror:' + String(e).slice(0, 300)))

  await page.goto(`${BASE}/#/plans/${PLAN}/gantt`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(2500)

  // 1) 甘特与任务树渲染
  const rows = await page.locator('.tree-node').count()
  record('任务树渲染', rows > 0, `行数=${rows}`)

  // 2) 公式列值落到树表（plan 1 有 smoke_days「冒烟天数」）
  const formulaCells = page.locator('.tree-node__formula')
  const cellCount = await formulaCells.count()
  const firstVal = cellCount > 0 ? (await formulaCells.first().innerText()).trim() : ''
  record('公式列值渲染', cellCount > 0 && firstVal !== '', `格子数=${cellCount} 首格="${firstVal}"`)

  // 3) 撤销上一步：预览接口真实回包
  await page.locator('[data-test="open-undo"]').click()
  await page.waitForTimeout(1200)
  const undoOpen = await page.locator('[data-test="undo-dialog"]').count()
  const undoMeta = await page.locator('[data-test="undo-meta"]').count() > 0
    ? (await page.locator('[data-test="undo-meta"]').innerText()).replace(/\s+/g, ' ').slice(0, 120)
    : ''
  const undoErr = await page.locator('[data-test="undo-error"]').count() > 0
    ? (await page.locator('[data-test="undo-error"]').innerText()).slice(0, 120) : ''
  record('撤销弹窗', undoOpen > 0, `预览=${undoMeta || '无'} 错误=${undoErr || '无'}`)
  await page.locator('[data-test="undo-close"]').click()
  await page.waitForTimeout(300)

  // 4) 基线面板：EDITOR 应可看列表、不可发布（后端 E10003 兜底）
  await page.locator('[data-test="open-baseline"]').click()
  await page.waitForTimeout(1200)
  const baselineOpen = await page.locator('[data-test="baseline-panel"]').count()
  const baselineRows = await page.locator('[data-test="baseline-list"] tbody tr').count()
  const baselineErr = await page.locator('[data-test="baseline-error"]').count() > 0
    ? (await page.locator('[data-test="baseline-error"]').innerText()).slice(0, 120) : ''
  record('基线面板', baselineOpen > 0, `列表行=${baselineRows} 错误=${baselineErr || '无'}`)
  // 以 EDITOR 身份点发布：必须由后端拒绝且界面如实显示，不允许「静默成功」
  await page.locator('[data-test="baseline-publish"]').click()
  await page.waitForTimeout(1200)
  const publishErr = await page.locator('[data-test="baseline-error"]').count() > 0
    ? (await page.locator('[data-test="baseline-error"]').innerText()).slice(0, 120) : ''
  record('EDITOR 发布被拒', publishErr.includes('E10003') || publishErr.includes('权限'),
    `回显="${publishErr || '无'}"`)
  await page.keyboard.press('Escape')
  await page.waitForTimeout(300)
  if (await page.locator('[data-test="baseline-panel"]').count() > 0) {
    const closeBtn = page.locator('[data-test="baseline-panel"] button:has-text("关闭")')
    if (await closeBtn.count() > 0) await closeBtn.first().click()
  }
  await page.waitForTimeout(400)

  // 5) 公式列面板：读回真实配置
  await page.locator('[data-test="open-formula"]').click()
  await page.waitForTimeout(1200)
  const formulaOpen = await page.locator('[data-test="formula-panel"]').count()
  const panelText = formulaOpen > 0
    ? (await page.locator('[data-test="formula-panel"]').innerText()).replace(/\s+/g, ' ') : ''
  // 列名可能渲染在 input 的 value 里（innerText 看不到），两边都查
  const panelValues = formulaOpen > 0
    ? await page.locator('[data-test="formula-panel"] input').evaluateAll(
      (els) => els.map((e) => e.value).join(' ')) : ''
  record('公式列面板', formulaOpen > 0
      && (panelText.includes('冒烟天数') || panelValues.includes('冒烟天数')),
    `${panelText.slice(0, 90)} | inputs=${panelValues.slice(0, 60)}`)

  // 6) 控制台不应有未处理异常。
  //    注意：上面「EDITOR 点发布」是一次**故意**的越权请求，浏览器必然打一行 403，
  //    这是预期噪声，不能当成缺陷——把它排除后才能看出真正的问题。
  const unexpected = consoleErrors.filter((t) => !t.includes('403'))
  record('控制台无意外异常', unexpected.length === 0,
    unexpected.length ? unexpected[0]
      : `0 条（已排除故意越权产生的 403 共 ${consoleErrors.length} 条）`)

  await page.screenshot({ path: '/tmp/a07_gantt.png' })
  await browser.close()

  const failed = results.filter((r) => !r.ok)
  console.log(`\nSUMMARY: ${results.length - failed.length}/${results.length} 通过`)
  process.exit(failed.length === 0 ? 0 : 1)
})().catch((e) => {
  console.error('E2E 脚本异常:', e)
  process.exit(2)
})
