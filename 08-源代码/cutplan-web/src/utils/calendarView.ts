/**
 * 日历视图展示层（S-21，需求 4.7「日历视图：按日 / 周展示，小时级定位」）。
 *
 * <p>只用一次 `loadPlan` 的 `TaskVO` 全量算，不再请求新接口（与甘特同源）。
 * 三处容易做错、这里集中收口：
 * <ul>
 *   <li><b>归日按时区</b>：后端给 UTC，用户看的是计划时区（默认 Asia/Shanghai）。
 *       直接 `new Date().getDate()` 会把 00:30 的任务算到前一天</li>
 *   <li><b>起止日不重复计入「进行中」</b>：跨日任务只在中间那天算 ongoing，
 *       否则一个三天任务在 3 列里各出现三次，一天上百条时格子立刻塌</li>
 *   <li><b>同日完成</b>：`2027-01-05 08:00 ~ 10:00` 不是跨日任务，不该进 ongoing</li>
 * </ul>
 *
 * <p>口径：只排叶子任务（摘要任务的时间是聚合结果，排进去会与子任务重复）；
 * 停用任务（4.23）不参与排布——它的时间是历史值，摆在日历上会误导当班调度。
 */

import type { TaskVO } from '@/types'
import {
  DEFAULT_TIME_ZONE,
  startOfZonedDay,
  startOfZonedMonth,
  startOfZonedWeek,
  zonedParts,
} from './time'

const DAY_MS = 86_400_000
const HOUR_MS = 3_600_000

/** 每格默认最多直排几条；超出折叠成「+N 更多」。 */
export const MAX_PER_DAY = 3

/** 视图模式：月网格 / 周网格（周网格带小时条）。 */
export type CalendarMode = 'month' | 'week'

/** 一个任务在某一格里的一条展示项。 */
export interface CalendarItem {
  taskPk: number
  name: string
  wbsCode: string
  /** 里程碑画菱形，普通任务画条。 */
  kind: 'milestone' | 'span'
  startMs: number
  finishMs: number
  /** 是否当天开始 / 当天完成（两者可同时为真，如当日短任务）。 */
  startsToday: boolean
  finishesToday: boolean
  /** 当天应标记的占用小时（0-23，周视图用；跨日任务按时段裁剪）。 */
  busyHours: number[]
  /** 起止时刻文案（计划时区 HH:mm-HH:mm；里程碑只显示起点）。 */
  timeText: string
}

/** 一天（一格）。 */
export interface CalendarDay {
  /** 当日零点（计划时区）。 */
  date: number
  /** yyyy-MM-dd。 */
  key: string
  /** 是否属于当前月（月视图跨月首尾格为 false）。 */
  inMonth: boolean
  /** 当日开始 / 完成 / 进行中的任务（已按 MAX_PER_DAY 折叠）。 */
  starts: CalendarItem[]
  finishes: CalendarItem[]
  ongoing: CalendarItem[]
  /** 当天到截止日期的任务（截止红框；不受折叠上限影响）。 */
  deadlines: CalendarItem[]
  /** 当日被任何任务占用的整点（0-23，含被折叠的条；周视图画小时条）。 */
  busyHours: number[]
  /** 被折叠隐藏的条数（三类合计）。 */
  overflow: number
  /** 三类合计原始条数（未折叠）。 */
  total: number
}

/** 一个视图窗口。 */
export interface CalendarModel {
  mode: CalendarMode
  /** 窗口首日零点。 */
  from: number
  /** 窗口末日次日零点（右开）。 */
  to: number
  /** 标题：`2027 年 1 月` / `2027-01-04 那周`。 */
  title: string
  days: CalendarDay[]
  /** 整窗口任务条数（去重后）。 */
  taskCount: number
}

function pad2(n: number): string {
  return n < 10 ? `0${n}` : String(n)
}

/** 计划时区里的 yyyy-MM-dd。 */
export function dayKey(ms: number, timeZone: string = DEFAULT_TIME_ZONE): string {
  const p = zonedParts(ms, timeZone)
  return `${p.year}-${pad2(p.month)}-${pad2(p.day)}`
}

function timeText(ms: number, timeZone: string): string {
  const p = zonedParts(ms, timeZone)
  return `${pad2(p.hour)}:${pad2(p.minute)}`
}

/** 任务起止（毫秒）；任一为空或倒挂则返回 null（不可排布）。 */
function spanOf(task: TaskVO): { start: number; finish: number } | null {
  if (!task.planStart || !task.planFinish) {
    return null
  }
  const start = Date.parse(task.planStart)
  const finish = Date.parse(task.planFinish)
  if (Number.isNaN(start) || Number.isNaN(finish) || finish < start) {
    return null
  }
  return { start, finish }
}

/** 截止日期毫秒；未设置或非法返回 null。 */
function parseDeadline(task: TaskVO): number | null {
  if (!task.deadline) {
    return null
  }
  const ms = Date.parse(task.deadline)
  return Number.isNaN(ms) ? null : ms
}

/** 当日 0-23 小时里被 [start, finish) 覆盖的部分。 */
function busyHoursOn(dayStart: number, start: number, finish: number): number[] {
  const hours: number[] = []
  for (let h = 0; h < 24; h++) {
    const slotFrom = dayStart + h * HOUR_MS
    const slotTo = slotFrom + HOUR_MS
    // 区间相交按半开区间判：10:00 结束的任务不占第 10 小时
    if (start < slotTo && finish > slotFrom) {
      hours.push(h)
    }
  }
  return hours
}

/**
 * 生成视图窗口。
 *
 * @param anchorMs 窗口内的任意时刻（决定哪个月 / 哪一周）
 * @param tasks    已加载的任务（通常为 taskStore 全量）
 */
export function buildCalendar(
  anchorMs: number,
  tasks: TaskVO[],
  mode: CalendarMode = 'month',
  timeZone: string = DEFAULT_TIME_ZONE,
): CalendarModel {
  const monthStart = startOfZonedMonth(anchorMs, timeZone)
  const weekStart = startOfZonedWeek(anchorMs, timeZone)
  const from = mode === 'month' ? startOfZonedWeek(monthStart, timeZone) : weekStart
  const dayCount = mode === 'month' ? 42 : 7

  // 右开边界：第 dayCount 天的零点（逐日推进，DST 安全）
  const boundaries: number[] = [from]
  for (let i = 0; i < dayCount; i++) {
    const last = boundaries[boundaries.length - 1]!
    boundaries.push(startOfZonedDay(last + DAY_MS + HOUR_MS, timeZone))
  }

  const byDay = new Map<string, {
    starts: CalendarItem[]
    finishes: CalendarItem[]
    ongoing: CalendarItem[]
    deadlines: CalendarItem[]
  }>()
  const busyByDay = new Map<string, Set<number>>()
  for (let i = 0; i < dayCount; i++) {
    byDay.set(dayKey(boundaries[i]!, timeZone), { starts: [], finishes: [], ongoing: [], deadlines: [] })
    busyByDay.set(dayKey(boundaries[i]!, timeZone), new Set<number>())
  }

  // 只排叶子任务；停用任务不排（4.23）
  const leaves = tasks.filter((t) => !t.isSummary && t.active !== false)
  let taskCount = 0

  for (const task of leaves) {
    const span = spanOf(task)
    if (!span) {
      continue
    }
    const startKey = dayKey(span.start, timeZone)
    const finishKey = dayKey(span.finish, timeZone)
    if (finishKey < dayKey(from, timeZone)) {
      continue
    }
    const toKey = dayKey(boundaries[dayCount]! - 1, timeZone)
    if (startKey > toKey) {
      continue
    }
    // 截止日期按计划时区归日；与任务条分开记，避免同一条重复占折叠名额
    const deadlineMs = parseDeadline(task)
    if (deadlineMs !== null) {
      const slot = byDay.get(dayKey(deadlineMs, timeZone))
      if (slot) {
        slot.deadlines.push({
          taskPk: task.taskPk,
          name: task.name,
          wbsCode: task.wbsCode,
          kind: 'span',
          startMs: span.start,
          finishMs: span.finish,
          startsToday: false,
          finishesToday: false,
          busyHours: [],
          timeText: timeText(deadlineMs, timeZone),
        })
      }
    }
    let touched = false
    for (let i = 0; i < dayCount; i++) {
      const dayStart = boundaries[i]!
      const dayEnd = boundaries[i + 1]!
      const key = dayKey(dayStart, timeZone)
      const sameDay = startKey === finishKey
      const startsToday = key === startKey
      const finishesToday = key === finishKey
      const covers = span.start < dayEnd && span.finish >= dayStart
      if (!covers) {
        continue
      }
      const slot = byDay.get(key)
      if (!slot) {
        continue
      }
      const item: CalendarItem = {
        taskPk: task.taskPk,
        name: task.name,
        wbsCode: task.wbsCode,
        kind: task.isMilestone ? 'milestone' : 'span',
        startMs: span.start,
        finishMs: span.finish,
        startsToday,
        finishesToday,
        busyHours: busyHoursOn(dayStart, span.start, span.finish),
        timeText: task.isMilestone
          ? timeText(span.start, timeZone)
          : `${timeText(span.start, timeZone)}-${timeText(span.finish, timeZone)}`,
      }
      for (const h of item.busyHours) {
        busyByDay.get(key)!.add(h)
      }
      // 同日任务同时进开始与完成；跨日任务只有中间那天算「进行中」
      if (startsToday) {
        slot.starts.push(item)
      }
      if (finishesToday) {
        slot.finishes.push(item)
      }
      if (!startsToday && !finishesToday && !sameDay) {
        slot.ongoing.push(item)
      }
      touched = true
    }
    if (touched) {
      taskCount++
    }
  }

  const monthOf = zonedParts(monthStart, timeZone).month
  const days: CalendarDay[] = []
  for (let i = 0; i < dayCount; i++) {
    const dayStart = boundaries[i]!
    const key = dayKey(dayStart, timeZone)
    const slot = byDay.get(key)!
    const sortByStart = (a: CalendarItem, b: CalendarItem): number =>
      a.startMs - b.startMs || a.taskPk - b.taskPk
    const starts = [...slot.starts].sort(sortByStart)
    const finishes = [...slot.finishes].sort(sortByStart)
    const ongoing = [...slot.ongoing].sort(sortByStart)
    const total = starts.length + finishes.length + ongoing.length
    // 折叠按「开始 → 完成 → 进行中」优先级，先到先得
    let budget = MAX_PER_DAY
    const take = (list: CalendarItem[]): CalendarItem[] => {
      const kept = list.slice(0, Math.max(0, budget))
      budget -= kept.length
      return kept
    }
    const keptStarts = take(starts)
    const keptFinishes = take(finishes)
    const keptOngoing = take(ongoing)
    days.push({
      date: dayStart,
      key,
      inMonth: zonedParts(dayStart, timeZone).month === monthOf,
      starts: keptStarts,
      finishes: keptFinishes,
      ongoing: keptOngoing,
      deadlines: [...slot.deadlines].sort(sortByStart),
      busyHours: [...busyByDay.get(key)!].sort((a, b) => a - b),
      overflow: total - keptStarts.length - keptFinishes.length - keptOngoing.length,
      total,
    })
  }

  const p = zonedParts(monthStart, timeZone)
  const title = mode === 'month'
    ? `${p.year} 年 ${p.month} 月`
    : `${dayKey(from, timeZone)} 起一周`
  return {
    mode,
    from,
    to: boundaries[dayCount]!,
    title,
    days,
    taskCount,
  }
}

/** 相对当前窗口平移：月视图 ±1 月，周视图 ±7 天。 */
export function shiftWindow(anchorMs: number, mode: CalendarMode, delta: number,
                             timeZone: string = DEFAULT_TIME_ZONE): number {
  if (mode === 'month') {
    if (delta === 0) {
      return startOfZonedMonth(anchorMs, timeZone)
    }
    const monthStart = startOfZonedMonth(anchorMs, timeZone)
    // 用「当月 1 日 ± 若干天 → 再取月首」进退，避免 1-31 加一个月落到 3 月
    const probe = delta > 0 ? monthStart + 32 * DAY_MS : monthStart - 2 * DAY_MS
    return startOfZonedMonth(probe, timeZone)
  }
  // 先对齐到周首再平移，否则周中翻页会落到下一周的周四
  return startOfZonedWeek(startOfZonedWeek(anchorMs, timeZone) + delta * 7 * DAY_MS, timeZone)
}