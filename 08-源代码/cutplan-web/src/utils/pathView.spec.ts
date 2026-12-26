import { describe, expect, it } from 'vitest'
import type { TaskPathView } from '@/api/path'
import { chainSummaryText, drivingText, floatText, roleOf, toPathRows } from './pathView'

/**
 * 链路展示层（S-10c）。
 *
 * <p>重点：角色判定不得把自身算成上游（点「查看」会原地重开抽屉）、
 * 时差 null 不得显示成「时差 0」（未排期任务被说成关键任务）、
 * 驱动路径空表要给说明而不是编造。
 */

function view(over: Partial<TaskPathView> = {}): TaskPathView {
  return {
    taskPk: 1000,
    ancestors: [900],
    descendants: [1100],
    chain: [900, 1000, 1100],
    drivingPath: [1000, 1100],
    critical: true,
    totalFloatMinutes: 0,
    ...over,
  }
}

describe('roleOf', () => {
  it('自身优先于祖先/后代：即使服务端把自身混进祖先表也判 self', () => {
    expect(roleOf(1000, view({ ancestors: [900, 1000] }))).toBe('self')
  })

  it('祖先/后代/链路外三分', () => {
    expect(roleOf(900, view())).toBe('ancestor')
    expect(roleOf(1100, view())).toBe('descendant')
    expect(roleOf(777, view())).toBe('other')
  })
})

describe('toPathRows', () => {
  it('顺序照抄服务端拓扑序，不按角色重排', () => {
    const rows = toPathRows(view(), pk => `T${pk}`)
    expect(rows.map(r => r.pk)).toEqual([900, 1000, 1100])
  })

  it('查不到任务名时退化为 #主键，不留空行', () => {
    const rows = toPathRows(view(), () => null)
    expect(rows[0].label).toBe('#900')
  })

  it('只有上下游能跳转；关键标记取自服务端 drivingPath', () => {
    const rows = toPathRows(view(), pk => `T${pk}`)
    expect(rows.map(r => r.canLocate)).toEqual([true, false, true])
    expect(rows.map(r => r.driving)).toEqual([false, true, true])
    expect(rows[0].roleText).toBe('上游')
    expect(rows[1].roleText).toBe('本任务')
  })
})

describe('文案', () => {
  it('链路规模分上下游计数', () => {
    expect(chainSummaryText(view())).toBe('链路 3 个任务（上游 1 · 下游 1）')
  })

  it('驱动路径为空时说明未落在关键路径上', () => {
    expect(drivingText(view({ drivingPath: [] }))).toContain('未落在关键路径上')
    expect(drivingText(view())).toBe('关键驱动路径 2 个任务')
  })

  it('时差 null 与 0 必须分开显示', () => {
    expect(floatText(view({ totalFloatMinutes: null }))).toContain('未参与关键路径分析')
    expect(floatText(view({ totalFloatMinutes: 0 }))).toBe('关键任务（时差 0）')
    expect(floatText(view({ totalFloatMinutes: 90 }))).toBe('时差 1 小时 30 分')
  })
})
