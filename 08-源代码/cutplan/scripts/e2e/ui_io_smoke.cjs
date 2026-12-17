// E-02 导入 / 导出弹窗浏览器彩排（Playwright + 系统 Chrome，经 nginx 18090 走真实后端）
//
// 为什么单独一片：导出弹窗（A-01）与导入弹窗（A-15~A-18 / 346efab）此前只有
// 组件单测 + mock，没有任何一次「真实浏览器点开、真实后端出文件、再把文件导回去」的证据。
// 导入是批量改期的唯一通道，出问题就是整批数据，必须在真链路上演一遍。
//
// 用法：
//   NODE_PATH=/tmp/cutplan-e2e/node_modules node scripts/e2e/ui_io_smoke.cjs
// 可选：E2E_BASE / E2E_USER / E2E_PLAN / E2E_OUT
//
// 前置：nginx 18090、后端 18080/18081、web/current 已发布。
// 断言口径：导出 SUCCEEDED 且文件非空 → 回传导入 ignores>0 且 errorCount=0
//           （系统自己导出的文件必须自己读得回来，这是 D-26 修复的回归守卫）
const { chromium } = require('playwright')
const fs = require('fs')
const path = require('path')

const BASE = process.env.E2E_BASE || 'http://127.0.0.1:18090'
const USER = process.env.E2E_USER || '5003' // EDITOR：可导入导出，不可管基线
const PLAN = process.env.E2E_PLAN || '1'
const OUT = process.env.E2E_OUT || path.join('/tmp', `e2e_export_${Date.now()}.xlsx`)

const results = []
function record(name, ok, detail) {
  results.push({ name, ok, detail })
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name} | ${detail}`)
}

;(async () => {
  const browser = await chromium.launch({ channel: 'chrome', headless: true, args: ['--no-proxy-server'] })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, acceptDownloads: true })
  await ctx.setExtraHTTPHeaders({ 'X-Gateway-User': USER })
  await ctx.addInitScript((uid) => {
    window.sessionStorage.setItem('cutplan.userId', uid)
  }, USER)

  const page = await ctx.newPage()
  const errors = []
  page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text().slice(0, 200)) })
  page.on('pageerror', (e) => errors.push('pageerror:' + String(e).slice(0, 200)))

  await page.goto(`${BASE}/#/plans/${PLAN}/gantt`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(2000)

  // ---------- 1) 导出：点开 → 发起 → 轮询到 SUCCEEDED → 下载 ----------
  await page.locator('[data-test="open-export"]').click()
  await page.waitForTimeout(600)
  record('导出弹窗可打开', (await page.locator('[data-test="export-dialog"]').count()) === 1, '')

  await page.locator('[data-test="export-start"]').click()
  let status = ''
  for (let i = 0; i < 40; i++) {
    await page.waitForTimeout(500)
    const el = page.locator('[data-test="export-status"]')
    status = (await el.count()) ? (await el.innerText()).replace(/\s+/g, ' ').trim() : ''
    if (/成功|SUCCEEDED|完成/.test(status)) break
    if (await page.locator('[data-test="export-error"]').count()) {
      status = 'ERROR: ' + (await page.locator('[data-test="export-error"]').innerText())
      break
    }
  }
  record('导出任务完成', /SUCCEEDED|成功|完成/.test(status), `状态="${status}"`)

  let fileOk = false
  let fileSize = 0
  if (/SUCCEEDED|成功|完成/.test(status)) {
    try {
      const [dl] = await Promise.all([
        page.waitForEvent('download', { timeout: 20000 }),
        page.locator('[data-test="export-download"]').click(),
      ])
      await dl.saveAs(OUT)
      fileSize = fs.statSync(OUT).size
      fileOk = fileSize > 1024
    } catch (e) {
      status += ' / 下载异常: ' + String(e).slice(0, 120)
    }
  }
  record('导出文件落盘', fileOk, `path=${OUT} size=${fileSize}B`)

  // 关掉导出弹窗（Esc 或关闭按钮）
  const closeBtn = page.locator('[data-test="export-dialog"] button', { hasText: /关闭|取消|返回/ }).first()
  if (await closeBtn.count()) await closeBtn.click()
  await page.waitForTimeout(500)

  // ---------- 2) 导入：选同一个文件 → SKIP 策略 → 解析 → 应用 ----------
  await page.locator('[data-test="open-import"]').click()
  await page.waitForTimeout(600)
  record('导入弹窗可打开', (await page.locator('[data-test="import-dialog"]').count()) === 1, '')

  if (fileOk) {
    await page.locator('[data-test="import-file"]').setInputFiles(OUT)
    await page.locator('[data-test="import-strategy"]').selectOption('SKIP')
    await page.waitForTimeout(400)

    await page.locator('[data-test="import-upload"]').click()
    let previewText = ''
    for (let i = 0; i < 40; i++) {
      await page.waitForTimeout(500)
      if (await page.locator('[data-test="import-preview"]').count()) {
        previewText = (await page.locator('[data-test="import-preview"]').innerText()).replace(/\s+/g, ' ').trim()
        break
      }
    }
    const num = (label) => {
      const m = previewText.match(new RegExp(label + '[：:\\s]*(\\d+)'))
      return m ? Number(m[1]) : null
    }
    const creates = num('新增')
    const ignores = num('忽略')
    const errs = num('错误')
    record('导入预览返回', previewText !== '', previewText.slice(0, 140))
    record('导出文件可被自己读回（忽略数>0 且错误=0）',
      ignores !== null && ignores > 0 && (errs === 0 || errs === null),
      `creates=${creates} ignores=${ignores} errors=${errs}`)

    // SKIP 策略全忽略，应用后库应无变化——这是最安全的写路径验证
    if (await page.locator('[data-test="import-apply"]').isEnabled()) {
      await page.locator('[data-test="import-apply"]').click()
      let resultText = ''
      for (let i = 0; i < 20; i++) {
        await page.waitForTimeout(500)
        if (await page.locator('[data-test="import-result"]').count()) {
          resultText = (await page.locator('[data-test="import-result"]').innerText()).replace(/\s+/g, ' ').trim()
          break
        }
      }
      record('导入应用返回结果', resultText !== '', resultText.slice(0, 140))
    } else {
      record('导入应用按钮可用', false, 'apply 按钮为禁用态（SKIP 策略下应可点）')
    }
  } else {
    record('导入链路跳过', false, '导出文件未拿到，无法做回传导入')
  }

  const realErrors = errors.filter((e) => !/favicon|404 \(Not Found\)/.test(e))
  record('无前端控制台错误', realErrors.length === 0,
    realErrors.length ? realErrors.slice(0, 2).join(' || ') : '0 条')

  await browser.close()
  const failed = results.filter((r) => !r.ok)
  console.log(`\nSUMMARY: ${results.length - failed.length}/${results.length} 通过` +
    (failed.length ? `，失败: ${failed.map((f) => f.name).join(', ')}` : ''))
  process.exit(failed.length ? 1 : 0)
})().catch((e) => {
  console.error('脚本异常:', e && e.message ? e.message : e)
  process.exit(2)
})
