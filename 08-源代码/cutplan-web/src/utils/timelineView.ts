import { DEFAULT_TIME_ZONE, parseTime, zonedParts } from './time'

/**
 * 时间线视图模型（S-22，需求 4.7「里程碑视图：横向时间轴，突出关键节点」）。
 *
 * <p>口径：只取两类节点——**里程碑**（零工期关键节点）与**阶段**（摘要任务，画起止两端的条）。
 * 普通叶子任务一律不上时间线：领导视图要的是一屏看完全部投产窗口，塞进全部任务就退回甘特了。
 *
 * <p>窗口 = 全部带日期任务的最早开始 ~ 最晚完成，**不随筛选变化**，这样一屏的横向比例稳定，
 * 不会因为隐藏了某阶段就把时间轴拉伸重排。
 */

/** 时间线上的一个节点（里程碑点或阶段条）。 */
export interface TimelineMarker {
  taskPk: number
  kind: 'phase' | 'milestone'
  name: string
  wbsCode: string
  /** 左端位置（占整窗百分比 0–100）。 */
  leftPct: number
  /** 条宽（占整窗百分比）；里程碑为 0。 */
  widthPct: number
  /** 展示用时间文案（上海时区，MM-DD HH:mm）。 */
  timeText: string
}

/** 刻度。 */
export interface TimelineTick {
  key: string
  label: string
  leftPct: number
}

export interface TimelineModel {
  /** 没有任何带日期的任务时为 true（视图显示空态）。 */
  empty: boolean
  windowStart: number
  windowEnd: number
  ticks: TimelineTick[]
  phases: TimelineMarker[]
  milestones: TimelineMarker[]
}

/** 计算百分比，越界夹到 0–100（任务被手工改到窗口外也不出界）。 */
function pctOf(t: number, start: number, span: number): number {
  if (span <= 0) {
    return 0
  }
  const raw = ((t - start) / span) * 100
  return Math.min(100, Math.max(0, raw))
}

function round2(v: number): number {
  return Math.round(v * 100) / 100
}

/** 上海时区 MM-DD HH:mm。 */
export function formatMarkerTime(ms: number, timeZone: string = DEFAULT_TIME_ZONE): string {
  const p = zonedParts(ms, timeZone)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${pad(p.month)}-${pad(p.day)} ${pad(p.hour)}:${pad(p.minute)}`
}

function dayLabel(ms: number, timeZone: string): string {
  const p = zonedParts(ms, timeZone)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${pad(p.month)}-${pad(p.day)}`
}

function dayKeyOf(ms: number, timeZone: string): string {
  const p = zonedParts(ms, timeZone)
  return `${p.year}-${String(p.month).padStart(2, '0')}-${String(p.day).padStart(2, '0')}`
}

/** 时间线需要的最小任务形状（TaskVO / GanttTaskVO 都满足）。 */
export interface TimelineSource {
  taskPk: number
  name: string
  wbsCode: string
  isSummary: boolean
  isMilestone: boolean
  planStart: string | null
  planFinish: string | null
  active?: boolean
}

export const MAX_TICKS = 6

/**
 * 构建时间线模型。
 *
 * @param tasks 全量任务（含摘要与叶子）
 * @param maxTicks 刻度上限（默认 6）
 * @param timeZone 计划时区
 */
export function buildTimeline(tasks: TimelineSource[], maxTicks: number = MAX_TICKS,
  timeZone: string = DEFAULT_TIME_ZONE): TimelineModel {
  const dated = tasks
    .map((t) => ({ t, s: parseTime(t.planStart), f: parseTime(t.planFinish) }))
    .filter((x) => x.s !== null || x.f !== null)

  if (dated.length === 0) {
    return { empty: true, windowStart: 0, windowEnd: 0, ticks: [], phases: [], milestones: [] }
  }

  let windowStart = Number.POSITIVE_INFINITY
  let windowEnd = Number.NEGATIVE_INFINITY
  for (const d of dated) {
    // 里程碑只有一端日期时，用同一时刻作为两端，避免把窗口撑歪
    const s = d.s !== null ? d.s : (d.f as number)
    const f = d.f !== null ? d.f : (d.s as number)
    windowStart = Math.min(windowStart, s)
    windowEnd = Math.max(windowEnd, f)
  }
  const span = windowEnd - windowStart

  const phases: TimelineMarker[] = []
  const milestones: TimelineMarker[] = []
  for (const d of dated) {
    if (d.t.active === false) {
      continue
    }
    if (d.t.isMilestone && !d.t.isSummary) {
      const at = d.f !== null ? d.f : (d.s as number)
      milestones.push({
        taskPk: d.t.taskPk,
        kind: 'milestone',
        name: d.t.name,
        wbsCode: d.t.wbsCode,
        leftPct: round2(pctOf(at, windowStart, span)),
        widthPct: 0,
        timeText: formatMarkerTime(at, timeZone),
      })
      continue
    }
    if (d.t.isSummary && d.s !== null && d.f !== null) {
      const left = pctOf(d.s, windowStart, span)
      const right = pctOf(d.f, windowStart, span)
      phases.push({
        taskPk: d.t.taskPk,
        kind: 'phase',
        name: d.t.name,
        wbsCode: d.t.wbsCode,
        leftPct: round2(left),
        widthPct: round2(Math.max(0, right - left)),
        timeText: `${formatMarkerTime(d.s, timeZone)} ~ ${formatMarkerTime(d.f, timeZone)}`,
      })
    }
  }
  phases.sort((a, b) => a.leftPct - b.leftPct || a.taskPk - b.taskPk)
  milestones.sort((a, b) => a.leftPct - b.leftPct || a.taskPk - b.taskPk)

  return {
    empty: false,
    windowStart,
    windowEnd,
    ticks: buildTicks(windowStart, span, maxTicks, timeZone),
    phases,
    milestones,
  }
}

function buildTicks(windowStart: number, span: number, maxTicks: number,
  timeZone: string): TimelineTick[] {
  const n = Math.max(2, maxTicks)
  const ticks: TimelineTick[] = []
  const seen = new Set<string>()
  for (let i = 0; i < n; i += 1) {
    const frac = i / (n - 1)
    const at = windowStart + span * frac
    const key = dayKeyOf(at, timeZone)
    if (seen.has(key)) {
      continue
    }
    seen.add(key)
    ticks.push({ key, label: dayLabel(at, timeZone), leftPct: round2(frac * 100) })
  }
  return ticks
}

/** XML 文本转义（任务名可能含 & < >）。 */
export function escapeXml(text: string): string {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&apos;')
}

const SVG_WIDTH = 1200
const SVG_MARGIN = 24

/**
 * 生成可直接导出图片的 SVG 文本（S-22「可导出图片」）。
 *
 * <p>不引第三方画图库：时间线是纯线条 + 菱形 + 文字，手写 SVG 足够，
 * 视图侧把这段文本塞进 `Image` → canvas → PNG 下载。
 */
export function buildTimelineSvg(model: TimelineModel, title: string): string {
  const usable = SVG_WIDTH - SVG_MARGIN * 2
  const x = (pct: number) => SVG_MARGIN + (usable * pct) / 100
  const rows: string[] = []

  const phaseTop = 140
  model.phases.forEach((p, i) => {
    const y = phaseTop + i * 40
    const x1 = x(p.leftPct)
    const x2 = x(p.leftPct + p.widthPct)
    rows.push(`<line x1="${x1.toFixed(1)}" y1="${y}" x2="${x2.toFixed(1)}" y2="${y}" `
      + 'stroke="#1677ff" stroke-width="10" stroke-linecap="round" />')
    rows.push(`<text x="${(x1 + 6).toFixed(1)}" y="${y - 10}" font-size="13" fill="#222">`
      + `${escapeXml(p.wbsCode)} ${escapeXml(p.name)}</text>`)
  })

  const milestoneTop = phaseTop + Math.max(1, model.phases.length) * 40 + 40
  model.milestones.forEach((m, i) => {
    const cx = x(m.leftPct)
    const y = milestoneTop + i * 34
    const r = 7
    rows.push(`<polygon points="${cx.toFixed(1)},${y - r} ${(cx + r).toFixed(1)},${y} `
      + `${cx.toFixed(1)},${y + r} ${(cx - r).toFixed(1)},${y}" fill="#d4380d" />`)
    rows.push(`<text x="${(cx + 12).toFixed(1)}" y="${y + 4}" font-size="13" fill="#222">`
      + `${escapeXml(m.wbsCode)} ${escapeXml(m.name)} ${escapeXml(m.timeText)}</text>`)
  })

  const tickRows = model.ticks.map((t) => {
    const tx = x(t.leftPct)
    return `<line x1="${tx.toFixed(1)}" y1="86" x2="${tx.toFixed(1)}" y2="110" stroke="#999" />`
      + `<text x="${tx.toFixed(1)}" y="78" font-size="12" fill="#666" text-anchor="middle">`
      + `${escapeXml(t.label)}</text>`
  }).join('')

  const height = milestoneTop + Math.max(1, model.milestones.length) * 34 + 40

  return `<svg xmlns="http://www.w3.org/2000/svg" width="${SVG_WIDTH}" height="${height}" `
    + `viewBox="0 0 ${SVG_WIDTH} ${height}">`
    + '<rect width="100%" height="100%" fill="#ffffff" />'
    + `<text x="${SVG_MARGIN}" y="36" font-size="20" fill="#222">${escapeXml(title)}</text>`
    + tickRows + rows.join('') + '</svg>'
}

/** 导出图片的文件名（不含目录；调用方负责触发下载）。 */
export function timelineImageName(planId: string, stamp: number): string {
  const p = zonedParts(stamp, DEFAULT_TIME_ZONE)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `timeline-plan${planId}-${p.year}${pad(p.month)}${pad(p.day)}-${pad(p.hour)}${pad(p.minute)}.png`
}
