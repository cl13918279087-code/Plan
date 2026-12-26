import type {
  CriticalReport,
  CriticalRow,
  DeviationReason,
  DeviationReport,
  DeviationRow,
  OverdueReport,
  OverdueRow,
  ReportData,
  ReportKind,
  WeeklyReport,
  WeeklyRow,
} from '@/api/report'

/**
 * 内置报告的展示层纯函数（切片 S-17c）。
 *
 * <p>三条口径在这里钉死，组件只管渲染：
 * <ul>
 *   <li>汇总卡片的数字直接取响应字段（后端保证与明细表同源），不在前端重算；</li>
 *   <li>null 一律显示 `—`，绝不显示成 0——偏差/时差为 null 表示不可比或尚未重算；</li>
 *   <li>「点击穿透」只做**收窄**：卡片按各自的贡献者条件过滤明细行，
 *       不凭空制造行，也不因过滤后为空而回退成全表（否则用户以为筛选没生效）。</li>
 * </ul>
 */

export const REPORT_KINDS: Array<{ kind: ReportKind; label: string }> = [
  { kind: 'overdue', label: '逾期任务' },
  { kind: 'weekly', label: '本周工作' },
  { kind: 'critical', label: '关键任务' },
  { kind: 'deviation', label: '偏差看板' },
]

export interface ReportCard {
  key: string
  label: string
  value: string
  /** false 的卡片不可点（没有对应的明细口径），渲染成静态块而不是按钮。 */
  drill: boolean
}

/** 分钟数：null/undefined → `—`（不可比/未重算不是 0）。 */
export function formatMinutes(min: number | null | undefined): string {
  if (min === null || min === undefined) {
    return '—'
  }
  return `${min} 分钟`
}

/** 带方向的分钟差：正数=晚，负数=早，0 不带方向。 */
export function formatSignedMinutes(min: number | null | undefined): string {
  if (min === null || min === undefined) {
    return '—'
  }
  if (min === 0) {
    return '0 分钟'
  }
  return min > 0 ? `晚 ${min} 分钟` : `早 ${-min} 分钟`
}

/** 本地时区的 `YYYY-MM-DD HH:mm`；空值 `—`，脏串原样返回便于排查。 */
export function formatTime(iso: string | null | undefined): string {
  if (!iso) {
    return '—'
  }
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) {
    return iso
  }
  const p = (n: number): string => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} `
    + `${p(d.getHours())}:${p(d.getMinutes())}`
}

export function reasonLabel(reason: DeviationReason | null | undefined): string {
  switch (reason) {
    case 'PROPAGATED':
      return '上游传导'
    case 'SELF':
      return '自身偏差'
    case 'MIXED':
      return '传导+自身'
    case 'NONE':
      return '无正偏差'
    default:
      return '—'
  }
}

/** 汇总卡片。数字为空表时也是 0 条（不是空态）——空报告本身就是结论。 */
export function cardsFor(kind: ReportKind, data: ReportData): ReportCard[] {
  switch (kind) {
    case 'overdue': {
      const d = data as OverdueReport
      return [
        { key: 'count', label: '逾期任务', value: `${d.count} 条`, drill: true },
        {
          key: 'totalDelayMinutes',
          label: '累计延误',
          value: formatMinutes(d.totalDelayMinutes),
          drill: true,
        },
      ]
    }
    case 'weekly': {
      const d = data as WeeklyReport
      return [
        { key: 'starts', label: '本周开始', value: `${(d.starts ?? []).length} 条`, drill: true },
        { key: 'finishes', label: '本周完成', value: `${(d.finishes ?? []).length} 条`, drill: true },
        {
          key: 'milestones',
          label: '本周里程碑',
          value: `${(d.milestones ?? []).length} 条`,
          drill: true,
        },
      ]
    }
    case 'critical': {
      const d = data as CriticalReport
      const rows = d.rows ?? []
      const negative = rows.filter(
        (r) => r.totalFloatMinutes !== null && r.totalFloatMinutes < 0,
      ).length
      return [
        { key: 'count', label: '关键任务', value: `${d.count} 条`, drill: true },
        { key: 'negativeFloat', label: '时差为负（不可行）', value: `${negative} 条`, drill: true },
      ]
    }
    case 'deviation': {
      const d = data as DeviationReport
      const s = d.summary
      return [
        { key: 'affectedCount', label: '受影响任务', value: `${s.affectedCount} 条`, drill: true },
        {
          key: 'projectFinishDeviationMinutes',
          label: '项目完成偏差',
          value: formatSignedMinutes(s.projectFinishDeviationMinutes),
          // 没有「项目级」明细行可穿透，保持静态
          drill: false,
        },
        {
          key: 'propagatedMinutes',
          label: '传导偏差',
          value: formatMinutes(s.propagatedMinutes),
          drill: true,
        },
        { key: 'selfMinutes', label: '自身偏差', value: formatMinutes(s.selfMinutes), drill: true },
      ]
    }
  }
}

/** 再点同一张卡片 = 取消穿透（回到全表）。 */
export function nextCard(current: string, clicked: string): string {
  return current === clicked ? '' : clicked
}

export function filterOverdue(rows: OverdueRow[] | undefined, card: string): OverdueRow[] {
  const list = rows ?? []
  if (card === 'totalDelayMinutes') {
    return list.filter((r) => r.delayMinutes > 0)
  }
  return list
}

export function filterCritical(rows: CriticalRow[] | undefined, card: string): CriticalRow[] {
  const list = rows ?? []
  if (card === 'negativeFloat') {
    return list.filter((r) => r.totalFloatMinutes !== null && r.totalFloatMinutes < 0)
  }
  return list
}

export function filterDeviation(
  rows: DeviationRow[] | undefined,
  affectedTaskPks: number[] | undefined,
  card: string,
): DeviationRow[] {
  const list = rows ?? []
  if (card === 'affectedCount') {
    const affected = new Set(affectedTaskPks ?? [])
    return list.filter((r) => r.taskPk !== null && affected.has(r.taskPk))
  }
  if (card === 'propagatedMinutes') {
    return list.filter((r) => (r.propagatedMinutes ?? 0) > 0)
  }
  if (card === 'selfMinutes') {
    return list.filter((r) => (r.selfMinutes ?? 0) > 0)
  }
  return list
}

export interface WeeklySection {
  key: 'starts' | 'finishes' | 'milestones'
  title: string
  rows: WeeklyRow[]
}

/** 本周三张表：点某张卡片只留那一张表；不点三张都出。 */
export function weeklySections(report: WeeklyReport, card: string): WeeklySection[] {
  const all: WeeklySection[] = [
    { key: 'starts', title: '本周开始', rows: report.starts ?? [] },
    { key: 'finishes', title: '本周完成', rows: report.finishes ?? [] },
    { key: 'milestones', title: '本周里程碑', rows: report.milestones ?? [] },
  ]
  if (card === 'starts' || card === 'finishes' || card === 'milestones') {
    return all.filter((s) => s.key === card)
  }
  return all
}
