import { describe, expect, it } from 'vitest'
import { buildCalendar, dayKey, MAX_PER_DAY, shiftWindow } from './calendarView'
import type { TaskVO } from '@/types'

/**
 * 日历视图展示层（S-21）。
 *
 * <p>钉住的是「可能静默算错」的四处：按计划时区归日、跨日任务不重复计入进行中、
 * 同日完成不算进行中、折叠优先级。断言全部用 Asia/Shanghai 墙上时间。
 */

function task(pk: number, name: string, start: string | null, finish: string | null,
              extra: Partial<TaskVO> = {}): TaskVO {
  return {
    taskPk: pk, taskId: `T-${pk}`, planId: 1, parentPk: null, wbsCode: `${pk}`,
    sortNo: pk, level: 1, isSummary: false, name, stageId: null, systemId: null,
    planStart: start, planFinish: finish, durationMinutes: 0, calendarId: null,
    isMilestone: false, timeLocked: false, constraintType: 'ASAP', constraintDate: null,
    status: 'NOT_STARTED', progress: 0, ownerId: null, executorIds: [], version: 0,
    ...extra,
  }
}

// 2027-01-04 是周一（Asia/Shanghai）
const ANCHOR = Date.parse('2027-01-04T10:00:00+08:00')

describe('calendarView 月网格', () => {
  it('月视图固定 6×7=42 格，跨月首尾 inMonth=false', () => {
    const m = buildCalendar(ANCHOR, [], 'month')
    expect(m.days).toHaveLength(42)
    expect(m.title).toBe('2027 年 1 月')
    // 2027-01-01 是周五 → 网格首日是 2026-12-28（周一）
    expect(m.days[0]!.key).toBe('2026-12-28')
    expect(m.days[0]!.inMonth).toBe(false)
    expect(m.days[4]!.key).toBe('2027-01-01')
    expect(m.days[4]!.inMonth).toBe(true)
    expect(m.days[41]!.key).toBe('2027-02-07')
    expect(m.days[41]!.inMonth).toBe(false)
  })

  it('UTC 时刻按计划时区（Asia/Shanghai）归日，不落到前一天', () => {
    // 2027-01-04T16:30Z = 2027-01-05 00:30 北京时间
    const t = task(1, '跨零点', '2027-01-04T16:30:00Z', '2027-01-04T17:00:00Z')
    const m = buildCalendar(ANCHOR, [t], 'month')
    const jan4 = m.days.find((d) => d.key === '2027-01-04')!
    const jan5 = m.days.find((d) => d.key === '2027-01-05')!
    expect(jan4.starts).toHaveLength(0)
    expect(jan5.starts).toHaveLength(1)
    expect(jan5.starts[0]!.timeText).toBe('00:30-01:00')
    expect(jan5.finishes).toHaveLength(1)
    // 同日短任务不进「进行中」
    expect(jan5.ongoing).toHaveLength(0)
  })

  it('跨日三天任务：首日进开始、末日进完成、中间日进进行中', () => {
    const t = task(2, '割接', '2027-01-05T20:00:00+08:00', '2027-01-07T06:00:00+08:00')
    const m = buildCalendar(ANCHOR, [t], 'month')
    const d5 = m.days.find((d) => d.key === '2027-01-05')!
    const d6 = m.days.find((d) => d.key === '2027-01-06')!
    const d7 = m.days.find((d) => d.key === '2027-01-07')!
    expect(d5.starts.map((i) => i.taskPk)).toEqual([2])
    expect(d5.ongoing).toHaveLength(0)
    expect(d6.starts).toHaveLength(0)
    expect(d6.ongoing.map((i) => i.taskPk)).toEqual([2])
    expect(d7.finishes.map((i) => i.taskPk)).toEqual([2])
    expect(d7.ongoing).toHaveLength(0)
    expect(m.taskCount).toBe(1)
    // 占用小时：首日 20-23，末日 0-5（6:00 结束不占第 6 小时）
    expect(d5.starts[0]!.busyHours).toEqual([20, 21, 22, 23])
    expect(d7.finishes[0]!.busyHours).toEqual([0, 1, 2, 3, 4, 5])
  })

  it('里程碑画菱形只显示起点时刻；摘要任务与停用任务不排', () => {
    const ms = task(3, '上线', '2027-01-08T09:00:00+08:00', '2027-01-08T09:00:00+08:00',
      { isMilestone: true })
    const sum = task(4, '汇总', '2027-01-05T00:00:00+08:00', '2027-01-09T00:00:00+08:00',
      { isSummary: true })
    const off = task(5, '停用', '2027-01-05T00:00:00+08:00', '2027-01-06T00:00:00+08:00',
      { active: false })
    const m = buildCalendar(ANCHOR, [ms, sum, off], 'month')
    const d8 = m.days.find((d) => d.key === '2027-01-08')!
    expect(d8.starts).toHaveLength(1)
    expect(d8.starts[0]!.kind).toBe('milestone')
    expect(d8.starts[0]!.timeText).toBe('09:00')
    const d5 = m.days.find((d) => d.key === '2027-01-05')!
    expect(d5.total).toBe(0)
    expect(m.taskCount).toBe(1)
  })

  it('超出一格上限折叠为「+N 更多」，优先保留开始项', () => {
    const tasks: TaskVO[] = []
    for (let i = 0; i < MAX_PER_DAY + 2; i++) {
      tasks.push(task(10 + i, `当日-${i}`, '2027-01-12T08:00:00+08:00',
        '2027-01-12T09:00:00+08:00'))
    }
    tasks.push(task(99, '跨日', '2027-01-11T08:00:00+08:00', '2027-01-13T08:00:00+08:00'))
    const m = buildCalendar(ANCHOR, tasks, 'month')
    const d12 = m.days.find((d) => d.key === '2027-01-12')!
    expect(d12.starts).toHaveLength(MAX_PER_DAY)
    expect(d12.finishes).toHaveLength(0)
    expect(d12.ongoing).toHaveLength(0)
    // 5 条当日任务各进开始+完成(=10) + 1 条跨日进行中 = 11，直排 3 后全部折叠
    expect(d12.total).toBe(11)
    expect(d12.overflow).toBe(8)
  })

  it('无排期（起止为空或倒挂）的任务跳过不入格', () => {
    const m = buildCalendar(ANCHOR, [
      task(20, '未排期', null, null),
      task(21, '倒挂', '2027-01-06T08:00:00+08:00', '2027-01-05T08:00:00+08:00'),
    ], 'month')
    expect(m.taskCount).toBe(0)
    expect(m.days.every((d) => d.total === 0)).toBe(true)
  })
})

describe('calendarView 截止红框', () => {
  it('截止日期按计划时区归日，不受每格折叠上限影响', () => {
    // 截止 2027-01-09T16:30Z = 2027-01-10 00:30 北京时间 → 落在 1-10
    const t = task(40, '带截止', '2027-01-05T08:00:00+08:00', '2027-01-08T18:00:00+08:00',
      { deadline: '2027-01-09T16:30:00Z' })
    const noDl = task(41, '无截止', '2027-01-05T08:00:00+08:00', '2027-01-08T18:00:00+08:00',
      { deadline: null })
    const m = buildCalendar(ANCHOR, [t, noDl], 'month')
    const d10 = m.days.find((d) => d.key === '2027-01-10')!
    expect(d10.deadlines.map((d) => d.taskPk)).toEqual([40])
    expect(d10.deadlines[0]!.timeText).toBe('00:30')
    const d9 = m.days.find((d) => d.key === '2027-01-09')!
    expect(d9.deadlines).toHaveLength(0)
    // 截止标记不计入当日条数与折叠
    expect(d10.total).toBe(0)
    expect(d10.overflow).toBe(0)
    // 非法截止日期字符串忽略而不是把任务丢掉
    const bad = buildCalendar(ANCHOR,
      [task(42, '坏截止', '2027-01-05T08:00:00+08:00', '2027-01-05T09:00:00+08:00',
        { deadline: 'not-a-date' })], 'month')
    expect(bad.days.find((d) => d.key === '2027-01-05')!.starts).toHaveLength(1)
    expect(bad.days.every((d) => d.deadlines.length === 0)).toBe(true)
  })
})

describe('calendarView 周网格与翻页', () => {
  it('周视图 7 格且带小时占用', () => {
    const t = task(30, '窗口', '2027-01-06T22:00:00+08:00', '2027-01-07T02:00:00+08:00')
    const m = buildCalendar(ANCHOR, [t], 'week')
    expect(m.days).toHaveLength(7)
    expect(m.days[0]!.key).toBe('2027-01-04')
    expect(m.title).toBe('2027-01-04 起一周')
    const d7 = m.days.find((d) => d.key === '2027-01-07')!
    expect(d7.finishes[0]!.busyHours).toEqual([0, 1])
  })

  it('当日占用小时是全部任务（含被折叠的）的并集', () => {
    const tasks: TaskVO[] = []
    for (let i = 0; i < MAX_PER_DAY + 1; i++) {
      tasks.push(task(50 + i, `占时-${i}`, '2027-01-12T08:00:00+08:00',
        '2027-01-12T09:00:00+08:00'))
    }
    tasks.push(task(80, '晚间', '2027-01-12T22:00:00+08:00', '2027-01-12T23:00:00+08:00'))
    const m = buildCalendar(ANCHOR, tasks, 'month')
    const d12 = m.days.find((d) => d.key === '2027-01-12')!
    // 折叠只影响直排条数，小时条不能漏掉被折叠任务的 22 点
    expect(d12.starts).toHaveLength(MAX_PER_DAY)
    expect(d12.busyHours).toEqual([8, 22])
  })

  it('月视图翻页跨年正确，不会把 1-31 加成 3 月', () => {
    const dec = shiftWindow(Date.parse('2027-01-31T12:00:00+08:00'), 'month', -1)
    expect(dayKey(dec)).toBe('2026-12-01')
    const feb = shiftWindow(Date.parse('2027-01-31T12:00:00+08:00'), 'month', 1)
    expect(dayKey(feb)).toBe('2027-02-01')
    const same = shiftWindow(ANCHOR, 'month', 0)
    expect(dayKey(same)).toBe('2027-01-01')
  })

  it('周视图翻页按 7 天推进', () => {
    const next = shiftWindow(Date.parse('2027-01-07T12:00:00+08:00'), 'week', 1)
    expect(dayKey(next)).toBe('2027-01-11')
    const prev = shiftWindow(Date.parse('2027-01-07T12:00:00+08:00'), 'week', -1)
    expect(dayKey(prev)).toBe('2026-12-28')
  })
})