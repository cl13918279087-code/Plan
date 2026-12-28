import type {
  BaselineDiffView,
  DiffKind,
  DiffSummary,
  DiffTask,
  DiffWindow,
} from '@/api/baseline'

/**
 * 基线对比展示层（需求 V2.0 · 4.18，切片 S-12）。
 *
 * <p>三件容易做错的事在这里一次做对：
 * <ul>
 *   <li><b>缺失不等于零</b>：偏差为 null（不可比/未排期）一律显示「—」，
 *       显示成「+0」会让一条根本没排期的任务看起来「准时」。</li>
 *   <li><b>正负号要显式</b>：正数＝比基线晚（红），负数＝提前（绿），
 *       共用绝对值格式会让提前 2 小时和晚了 2 小时长得一样。</li>
 *   <li><b>类别要说人话</b>：ADDED/REMOVED/UNCOMPARABLE 不是「零偏差」，
 *       是「这一侧没有对照物」。</li>
 * </ul>
 */

/** 偏差色阶：none（不可比）/ early（提前）/ ontime（0）/ late（≤1 天）/ severe（>1 天）。 */
export type DeviationTone = 'none' | 'early' | 'ontime' | 'late' | 'severe'

/** 一分钟天数阈值：超过 1440 分钟按「严重」着色。 */
const SEVERE_MINUTES = 1440

/** 偏差色阶（只吃开始偏差：分解轴与卡片主指标都是开始偏差）。 */
export function deviationTone(minutes: number | null | undefined): DeviationTone {
  if (minutes === null || minutes === undefined) {
    return 'none'
  }
  if (minutes === 0) {
    return 'ontime'
  }
  if (minutes < 0) {
    return 'early'
  }
  return minutes > SEVERE_MINUTES ? 'severe' : 'late'
}

/** 分钟数格式化为「+2h30m / −45m / —」。 */
export function minutesText(minutes: number | null | undefined): string {
  if (minutes === null || minutes === undefined) {
    return '—'
  }
  if (minutes === 0) {
    return '0'
  }
  const sign = minutes > 0 ? '+' : '−'
  const abs = Math.abs(minutes)
  const days = Math.floor(abs / 1440)
  const hours = Math.floor((abs % 1440) / 60)
  const mins = abs % 60
  const parts: string[] = []
  if (days > 0) {
    parts.push(`${days}d`)
  }
  if (hours > 0) {
    parts.push(`${hours}h`)
  }
  if (mins > 0) {
    parts.push(`${mins}m`)
  }
  return `${sign}${parts.join('')}`
}

/** 类别显示文案。 */
export function kindLabel(kind: DiffKind): string {
  switch (kind) {
    case 'COMPARABLE':
      return '可比'
    case 'ADDED':
      return '新增'
    case 'REMOVED':
      return '已删除'
    case 'UNCOMPARABLE':
      return '不可比'
    default:
      return String(kind)
  }
}

/** 侧窗口文本：「开始 → 完成」；未排期说「未排期」，缺一侧说「—」。 */
export function windowText(w: DiffWindow | null | undefined): string {
  if (!w) {
    return '—'
  }
  if (!w.start && !w.finish) {
    return '未排期'
  }
  return `${shortTime(w.start)} → ${shortTime(w.finish)}`
}

function shortTime(raw: string | null | undefined): string {
  if (!raw) {
    return '—'
  }
  const ms = Date.parse(raw)
  if (Number.isNaN(ms)) {
    return '—'
  }
  const d = new Date(ms)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

/** 汇总卡片（顺序固定，模板直接 v-for）。 */
export interface SummaryCard {
  key: string
  label: string
  value: string
  tone: DeviationTone
}

export function summaryCards(summary: DiffSummary): SummaryCard[] {
  return [
    {
      key: 'projectStart',
      label: '项目开始偏差',
      value: minutesText(summary.projectStartDeviationMinutes),
      tone: deviationTone(summary.projectStartDeviationMinutes),
    },
    {
      key: 'projectFinish',
      label: '项目完成偏差',
      value: minutesText(summary.projectFinishDeviationMinutes),
      tone: deviationTone(summary.projectFinishDeviationMinutes),
    },
    {
      key: 'affected',
      label: '受影响任务',
      value: `${summary.affectedCount}`,
      tone: summary.affectedCount > 0 ? 'late' : 'ontime',
    },
    {
      key: 'propagated',
      label: '传导偏差合计',
      value: minutesText(summary.propagatedMinutes),
      tone: summary.propagatedMinutes > 0 ? 'late' : 'ontime',
    },
    {
      key: 'self',
      label: '自身偏差合计',
      value: minutesText(summary.selfMinutes),
      tone: deviationTone(summary.selfMinutes),
    },
    {
      key: 'comparable',
      label: '可比任务',
      value: `${summary.comparableCount}`,
      tone: 'none',
    },
    {
      key: 'added',
      label: '新增任务',
      value: `${summary.addedCount}`,
      tone: summary.addedCount > 0 ? 'late' : 'none',
    },
    {
      key: 'removed',
      label: '已删除任务',
      value: `${summary.removedCount}`,
      tone: summary.removedCount > 0 ? 'late' : 'none',
    },
    {
      key: 'uncomparable',
      label: '不可比任务',
      value: `${summary.uncomparableCount}`,
      tone: summary.uncomparableCount > 0 ? 'late' : 'none',
    },
  ]
}

/** 清单一行（偏差列）。 */
export interface DiffRow {
  taskPk: number
  wbs: string
  name: string
  kind: DiffKind
  kindText: string
  baselineText: string
  currentText: string
  /** 开始偏差（分解主轴）；不可比时为「—」。 */
  start: string
  finish: string
  duration: string
  /** 自身 vs 传导：可比且有传导分量才写，否则「—」。 */
  breakdown: string
  tone: DeviationTone
}

export function toDiffRows(tasks: DiffTask[]): DiffRow[] {
  return tasks.map((t) => {
    const dev = t.kind === 'COMPARABLE' ? t.deviation ?? null : null
    return {
      taskPk: t.taskPk,
      wbs: t.wbsCode || '—',
      name: t.name || '—',
      kind: t.kind,
      kindText: kindLabel(t.kind),
      baselineText: windowText(t.baseline),
      currentText: windowText(t.current),
      start: minutesText(dev?.startMinutes),
      finish: minutesText(dev?.finishMinutes),
      duration: minutesText(dev?.durationMinutes),
      breakdown: breakdownText(dev),
      tone: deviationTone(dev?.startMinutes),
    }
  })
}

/** 「自身 / 传导」分解文本：两个都缺时说「—」，不能写成「0 / 0」。 */
function breakdownText(dev: DiffTask['deviation']): string {
  if (!dev || dev.selfMinutes === null || dev.selfMinutes === undefined
    || dev.propagatedMinutes === null || dev.propagatedMinutes === undefined) {
    return '—'
  }
  return `自身 ${minutesText(dev.selfMinutes)} / 传导 ${minutesText(dev.propagatedMinutes)}`
}

/**
 * 任务树行内偏差徽标（需求 4.18.2，切片 S-34）。
 *
 * <p>三条口径：不可比/新增/删除没有对照物 → 返回 null（树上不挂徽标，
 * 而不是挂一个「—」让人以为偏差算出来是空值）；三项偏差全缺 → 同样 null；
 * 文本只取开始偏差（与偏差面板的分解主轴、汇总结论同一口径），完成/工期
 * 与自身传导分解放进悬浮提示，避免把一行任务撑爆。
 */
export interface DeviationBadge {
  /** 徽标文本：开始偏差（如「+2h30m」）。 */
  text: string
  /** 悬浮提示：开始/完成/工期，可比且有分解时再拼自身/传导。 */
  tooltip: string
  tone: DeviationTone
}

export function deviationBadge(row: DiffRow | null | undefined): DeviationBadge | null {
  if (!row || row.kind !== 'COMPARABLE') {
    return null
  }
  const missing = (s: string): boolean => s === '—'
  if (missing(row.start) && missing(row.finish) && missing(row.duration)) {
    return null
  }
  const parts = [`开始偏差 ${row.start}`, `完成偏差 ${row.finish}`, `工期偏差 ${row.duration}`]
  if (row.breakdown && row.breakdown !== '—') {
    parts.push(row.breakdown)
  }
  return { text: row.start, tooltip: parts.join(' / '), tone: row.tone }
}

/** 无对照物（不可比/新增/删除）行不进双层条：幽灵条只画 COMPARABLE 且基线有窗口的。 */
export function ghostCandidates(diff: BaselineDiffView): Array<{ taskPk: number; start: number; finish: number }> {
  const out: Array<{ taskPk: number; start: number; finish: number }> = []
  for (const t of diff.tasks) {
    if (t.kind !== 'COMPARABLE' || !t.baseline) {
      continue
    }
    const start = t.baseline.start ? Date.parse(t.baseline.start) : Number.NaN
    const finish = t.baseline.finish ? Date.parse(t.baseline.finish) : Number.NaN
    if (Number.isNaN(start) || Number.isNaN(finish)) {
      continue
    }
    out.push({ taskPk: t.taskPk, start, finish })
  }
  return out
}
