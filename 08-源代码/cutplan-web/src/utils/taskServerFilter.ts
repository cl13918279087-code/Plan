import type { TaskVO } from '@/types'
import { DEFAULT_TIME_ZONE, startOfZonedWeek, zoneOffsetMs } from '@/utils/time'

/**
 * 服务端筛选（切片 S-30b，需求 4.17.1）。
 *
 * <p>里程碑 / 关键任务两类条件**前端算不准**：关键标记只有单次重算后的落库结果（4.13.1），
 * 里程碑是计划层任务属性，前端只有当前页的行、看不到全量。这两类条件必须下推服务端
 * （`GET /plans/{planId}/tasks?milestone=true&critical=true`），不能再套一层前端谓词冒充。
 *
 * <p>关键词自 S-32b 起下推服务端（`keyword` 参数，按名称/编号/WBS 包含匹配）：
 * 只在本地滤会把「本页命中」当成「全计划命中」，翻到第 2 页时结果残缺（G-30b3-1）。
 * 服务端返回的是**扁平页**：父节点可能不在本页，父缺的行必须挂到虚拟根，否则整行不显示。
 */

/** 后端 `TaskListQueryParser` 对 keyword 的长度上限（超过判 E10001 把整页打成空表）。 */
export const MAX_KEYWORD_LENGTH = 100

/**
 * 能下推服务端的关键词：去空白、空串不限、超长不推。
 *
 * <p>超长不推而不是截断：截断会悄悄扩大命中范围（用户搜「A…B」变成只搜「A…」），
 * 这类静默多出行比明确地留在本地过滤更糟。调用方对超长关键词继续走本地过滤。
 */
export function serverKeyword(kw: string | undefined): string {
  const v = (kw ?? '').trim()
  return v.length > 0 && v.length <= MAX_KEYWORD_LENGTH ? v : ''
}

/**
 * 时间区间三类（S-30b2，需求 4.17.1，口径 Q30-2：本周按**计划时区**算）。
 *
 * <p>`overdue` 的基准是 now（陈黎未单独答复，暂取 now；改成计划基准日只调这一处）。
 */
export type TimeRangeKind = '' | 'dueThisWeek' | 'overdue' | 'startThisWeek'

/** 后端 `TaskListQueryParser.attachCustomField` 的上限：超了整页 E10001。 */
export const MAX_CF_KEY_LENGTH = 50
export const MAX_CF_VALUE_LENGTH = 100

/** 只看服务端才能判定的条件（里程碑 / 关键 / 时间区间三类 / 自定义字段）。 */
export interface ServerFilterFlags {
  milestoneOnly: boolean
  criticalOnly: boolean
  /** 时间区间；缺省视为不限（旧视图存储里没有该字段）。 */
  timeRange?: TimeRangeKind
  /** 关键词（S-32b）：可下推（1..100 字）时随其它条件一起走服务端，跨页命中才完整。 */
  keyword?: string
  /** 自定义字段列键 / 值（S-36b，4.17.1）：列值为库内 jsonb，前端行上没有，只能下推。 */
  cfKey?: string
  cfValue?: string
}

/**
 * 可下推的自定义字段条件（S-36b）。
 *
 * <p>列键为空 / 超 50 / 值超 100 一律返回 null——不截断、不猜列：截断列键会命中别的列，
 * 而把无效条件静默丢掉会让用户看到「筛了却没筛」的全部行。调用方用 {@link customFieldInvalid}
 * 把这种情况显式告诉用户。
 */
export function customFieldParam(f: ServerFilterFlags): { key: string, value: string } | null {
  const key = (f.cfKey ?? '').trim()
  if (!key || key.length > MAX_CF_KEY_LENGTH) {
    return null
  }
  const value = (f.cfValue ?? '').trim()
  if (value.length > MAX_CF_VALUE_LENGTH) {
    return null
  }
  return { key, value }
}

/** 用户填了值却填不出可用条件（列键过长 / 值过长），必须在界面上说明而不是静默忽略。 */
export function customFieldInvalid(f: ServerFilterFlags): boolean {
  const key = (f.cfKey ?? '').trim()
  return key !== '' && customFieldParam(f) === null
}

/** 是否必须走服务端筛选（任一服务端专属条件成立）。 */
export function needsServerQuery(f: ServerFilterFlags): boolean {
  return f.milestoneOnly === true || f.criticalOnly === true
    || (f.timeRange !== undefined && f.timeRange !== '')
    || customFieldParam(f) !== null
}

/*
 * 关键词**单独**不触发服务端态：本地态已经载入全量任务（`loadPlan`），本地过滤不存在翻页
 * 残缺问题；强行切服务端会多一次请求、且把「全量已经被筛选压成一行」的既有本地语义换掉。
 * 关键词只在已经走服务端的情况下（里程碑/关键/时间区间）跟着下推。
 */

const MS_DAY = 86_400_000

/**
 * 带偏移的 ISO 串（`2026-12-28T00:00:00.000+08:00`），按计划时区算。
 *
 * <p>后端 `TaskListQueryParser.parseInstant` 只认 ISO（Instant / 带偏移的 OffsetDateTime）：
 * 裸的本地时间串会报 E10001 把整页打成空表。偏移必须取自计划时区，
 * 不能取浏览器时区——否则纽约浏览器看北京计划，「本周」会整体错一天。
 */
export function isoWithOffset(ms: number, timeZone: string = DEFAULT_TIME_ZONE): string {
  const offset = zoneOffsetMs(ms, timeZone)
  const wall = new Date(ms + offset).toISOString().slice(0, 23)
  const minutes = Math.round(Math.abs(offset) / 60_000)
  const sign = offset < 0 ? '-' : '+'
  const hh = String(Math.floor(minutes / 60)).padStart(2, '0')
  const mm = String(minutes % 60).padStart(2, '0')
  return `${wall}${sign}${hh}:${mm}`
}

/** 计划时区里「本周」的闭区间 [起点, 终点]（周一起，终点为下周一零点前 1ms）。 */
export function zonedWeekRange(nowMs: number, timeZone: string = DEFAULT_TIME_ZONE): { from: number, to: number } {
  const from = startOfZonedWeek(nowMs, timeZone)
  // 下周一零点：先跳到本周起点 + 7 天 + 1 小时（落进下周一），再按该时区取整到零点
  const nextWeek = startOfZonedWeek(from + 7 * MS_DAY + 3_600_000, timeZone)
  return { from, to: nextWeek - 1 }
}

/** 数字型参数：只认纯数字，拼错的输入不发给服务端（否则整页报 E10001，用户查不到任何东西）。 */
function numericOrNull(raw: string): string | null {
  const v = raw.trim()
  return /^\d+$/.test(v) ? v : null
}

/**
 * 把前端筛选态翻成服务端查询参数（`TaskListQueryParser` 的已知参数名）。
 *
 * <p>只翻**能被服务端精确表达**的部分：status / ownerId / stageId / timeLocked / milestone / critical /
 * keyword（≤100 字）/ 时间区间。非法数字的 ownerId/stageId 与超长关键词由调用方留在本地过滤。
 */
export function toServerParams(f: ServerFilterFlags & {
  status?: string
  ownerId?: string
  stageId?: string
  lockedOnly?: boolean
  keyword?: string
}, opts: { nowMs?: number, timeZone?: string } = {}): Record<string, string> {
  const p: Record<string, string> = {}
  const kw = serverKeyword(f.keyword)
  if (kw) {
    p.keyword = kw
  }
  if (f.milestoneOnly) {
    p.milestone = 'true'
  }
  if (f.criticalOnly) {
    p.critical = 'true'
  }
  if (f.status) {
    p.status = f.status
  }
  const owner = numericOrNull(f.ownerId ?? '')
  if (owner) {
    p.ownerId = owner
  }
  const stage = numericOrNull(f.stageId ?? '')
  if (stage) {
    p.stageId = stage
  }
  if (f.lockedOnly) {
    p.timeLocked = 'true'
  }
  const cf = customFieldParam(f)
  if (cf) {
    p.cfKey = cf.key
    if (cf.value) {
      p.cfValue = cf.value
    }
  }
  Object.assign(p, timeRangeParams(f.timeRange, opts))
  return p
}

/** 时间区间三类 → startFrom/startTo 或 deadlineFrom/deadlineTo（均为带偏移 ISO）。 */
function timeRangeParams(range: TimeRangeKind | undefined,
                        opts: { nowMs?: number, timeZone?: string }): Record<string, string> {
  if (!range) {
    return {}
  }
  const tz = opts.timeZone ?? DEFAULT_TIME_ZONE
  const now = opts.nowMs ?? Date.now()
  if (range === 'overdue') {
    // 已逾期 = 截止时间早于此刻；只给上界（下界不限），含等号由服务端闭区间保证
    return { deadlineTo: isoWithOffset(now, tz) }
  }
  const { from, to } = zonedWeekRange(now, tz)
  const key = range === 'startThisWeek' ? 'start' : 'deadline'
  return { [`${key}From`]: isoWithOffset(from, tz), [`${key}To`]: isoWithOffset(to, tz) }
}

/**
 * 父缺的行挂到虚拟根（parentPk = 0）。
 *
 * <p>服务端按条件筛出的扁平页里，父节点常常不满足条件而不在结果里；若照原 parentPk 建索引，
 * 这些行会落在「父主键不在 byId」的桶里，界面上一条都看不见——筛选看起来"筛没了"而非"筛到了"。
 * 只有"父确实不在本批"才改挂，父在批内的仍需保持真实层级（否则子节点会跳到顶层）。
 */
export function attachOrphans(items: TaskVO[]): TaskVO[] {
  const present = new Set<number>()
  for (const t of items) {
    present.add(t.taskPk)
  }
  return items.map((t) => {
    const parent = t.parentPk
    if (parent === null || parent === undefined || parent === 0 || present.has(parent)) {
      return t
    }
    return { ...t, parentPk: 0 }
  })
}

/**
 * 本地残余过滤：服务端表达不了的条件（超长关键词，以及不合法数字的负责人/阶段）。
 *
 * <p>已下推的关键词不要把原串再传进来（传 `''`）：服务端在本页已按同一口径筛过，
 * 本地再判一次只会得到相同结果，反而在「服务端按名称命中而本地行缺字段」时误杀。
 *
 * <p>不重复判定服务端已负责的条件（status/milestone/critical/timeLocked）——本地行上的
 * `isCritical` 只在甘特 DTO 上，任务列表行未必带，重复判会误杀。
 */
export function residualFilter(kw: string, ownerId: string, stageId: string): ((t: TaskVO) => boolean) | null {
  const kwLow = kw.trim().toLowerCase()
  const owner = ownerId.trim()
  const ownerWant = /^\d+$/.test(owner) ? Number(owner) : null
  const ownerBad = owner !== '' && ownerWant === null
  const stage = stageId.trim()
  const stageWant = /^\d+$/.test(stage) ? Number(stage) : null
  const stageBad = stage !== '' && stageWant === null
  if (!kwLow && !ownerBad && !stageBad) {
    return null
  }
  return (t: TaskVO) => {
    if (kwLow) {
      const hay = `${t.name ?? ''}\n${t.taskId ?? ''}\n${t.wbsCode ?? ''}`.toLowerCase()
      if (!hay.includes(kwLow)) {
        return false
      }
    }
    if (ownerBad || (ownerWant !== null && t.ownerId !== ownerWant)) {
      return false
    }
    if (stageBad || (stageWant !== null && t.stageId !== stageWant)) {
      return false
    }
    return true
  }
}
