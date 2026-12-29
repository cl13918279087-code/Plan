import type { DeadlineWarningView, FactorView, InspectionView } from '@/api/inspection'
import { operatorLabel, type NameMap } from '@/utils/userView'

/**
 * 检查器展示层转换（需求 V2.0 · 4.15，切片 S-09）。
 *
 * <p>只做「枚举 → 中文 / 分钟 → 可读时长」的翻译，不做任何计算：反事实提前量、
 * 非工作日清单都在服务端算好（S-08/S-08d），前端再算一遍就是第二套语义。
 */

/** 五类因素的中文名。未知值原样返回——版本不一致时宁可显示英文码也不显示空白。 */
const KIND_LABELS: Record<string, string> = {
  MANUAL_CONSTRAINT: '人工约束',
  DRIVEN_PREDECESSOR: '驱动前置',
  CALENDAR_SHIFT: '日历顺延',
  TIME_LOCK: '时间锁定',
  PROJECT_START: '项目起点',
}

/** 整体推后来源的中文名。 */
const SOURCE_LABELS: Record<string, string> = {
  MANUAL_CONSTRAINT: '人工约束',
  PREDECESSOR: '前置依赖',
  CALENDAR: '日历顺延',
  TIME_LOCK: '时间锁定',
  PROJECT_START: '项目起点',
}

export function kindLabel(kind: string | null | undefined): string {
  if (!kind) {
    return '未知因素'
  }
  return KIND_LABELS[kind] ?? kind
}

export function sourceLabel(source: string | null | undefined): string {
  if (!source) {
    return ''
  }
  return SOURCE_LABELS[source] ?? source
}

/** 分钟 → 可读时长：1440 以上给「天 + 小时」，60 以上给「小时 + 分」，否则「分」。 */
export function formatMinutes(minutes: number | null | undefined): string {
  const m = Math.max(0, Math.round(minutes ?? 0))
  if (m >= 1440) {
    const d = Math.floor(m / 1440)
    const h = Math.floor((m % 1440) / 60)
    return h ? `${d} 天 ${h} 小时` : `${d} 天`
  }
  if (m >= 60) {
    const h = Math.floor(m / 60)
    const rest = m % 60
    return rest ? `${h} 小时 ${rest} 分` : `${h} 小时`
  }
  return `${m} 分`
}

/** 时刻文案：本地时间 yyyy-MM-dd HH:mm；空或非法返回「—」，不抛错也不显示 NaN。 */
export function atText(iso: string | null | undefined): string {
  if (!iso) {
    return '—'
  }
  const t = Date.parse(iso)
  if (Number.isNaN(t)) {
    return iso
  }
  const d = new Date(t)
  const pad = (n: number): string => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} `
    + `${pad(d.getHours())}:${pad(d.getMinutes())}`
}

/** 一行因素的展示文案（模板直接渲染，不在模板里拼字符串）。 */
export interface FactorRow {
  kind: string
  kindText: string
  at: string
  detail: string
  /** 「可提前 X 分」，为 0 时留空：没有提前量就不摆一个 0 让人误以为是信息。 */
  gainText: string
  /** 日历因素跨过的非工作日（ISO 日期），非日历因素为空串。 */
  nonWorkingText: string
  /** 可跳转的驱动任务主键；非前置因素为 null。 */
  relatedTaskPk: number | null
  /** 约束/锁定因素的操作人（S-30d）；服务端未回填时为 null，不显示空壳文案。 */
  operatorText: string
}

/**
 * 因素行（S-39b：操作人可显示姓名）。
 *
 * <p>`names` 缺省/查不到时回落「操作人 #编号」——不能因为没取到姓名就不显示操作人。
 */
export function toFactorRows(view: InspectionView, names?: NameMap | null): FactorRow[] {
  const factors: FactorView[] = view.factors ?? []
  return factors.map((f) => ({
    kind: f.kind,
    kindText: kindLabel(f.kind),
    at: atText(f.at),
    detail: f.detail ?? '',
    gainText: f.gainMinutes > 0 ? `可提前 ${formatMinutes(f.gainMinutes)}` : '',
    nonWorkingText: (f.nonWorkingDates ?? []).length
      ? `跨过非工作日：${(f.nonWorkingDates ?? []).join('、')}`
      : '',
    relatedTaskPk: f.relatedTaskPk ?? null,
    operatorText: operatorLabel(f.operatorId, names),
  }))
}

/** 三级预警的中文名（需求 V2.0 · 4.24，S-14f）。未知级别原样返回，与因素标签同口径。 */
const WARNING_LABELS: Record<string, string> = {
  DEADLINE_EXCEEDED: '超出任务截止',
  CUTOVER_EXCEEDED: '超出投产窗口',
  FLOAT_EXHAUSTED: '时差耗尽',
}

export function warningLabel(level: string | null | undefined): string {
  if (!level) {
    return '未知预警'
  }
  return WARNING_LABELS[level] ?? level
}

/** 一行截止预警的展示文案；分钟数不在前端重算（message 已带数字）。 */
export interface WarningRow {
  level: string
  levelText: string
  message: string
}

export function toWarningRows(view: InspectionView): WarningRow[] {
  const warnings: DeadlineWarningView[] = view.deadlineWarnings ?? []
  return warnings.map((w) => ({
    level: w.level,
    levelText: warningLabel(w.level),
    message: w.message ?? '',
  }))
}

/** 顶部结论：来源 + 已推后分钟数；未排期返回空串（不编造「已推后 0 分」）。 */
export function summaryText(view: InspectionView): string {
  if (!view.scheduled) {
    return ''
  }
  const src = sourceLabel(view.dominantSource)
  const delay = formatMinutes(view.totalDelayMinutes)
  if (!src && view.totalDelayMinutes <= 0) {
    return '未受驱动因素影响'
  }
  return src
    ? `主要来自「${src}」，相对项目起点已推后 ${delay}`
    : `相对项目起点已推后 ${delay}`
}
