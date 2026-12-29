import { describe, expect, it } from 'vitest'
import {
  atText, formatMinutes, kindLabel, sourceLabel, summaryText, toFactorRows, toWarningRows, warningLabel,
} from '@/utils/inspectorView'
import type { InspectionView } from '@/api/inspection'

/**
 * 检查器展示层（S-09）。
 *
 * <p>只测两类会静默出错的地方：
 * 未知枚举值必须原样显示（否则后端加了因素类型，界面变成空白标签）；
 * 未排期不得编造「已推后 0 分 / 未受影响」（那会让未排期任务看起来像排好了）。
 */

function view(over: Partial<InspectionView> = {}): InspectionView {
  return {
    taskPk: 1000,
    plannedStart: '2026-12-20T00:00:00.000Z',
    plannedFinish: '2026-12-20T01:00:00.000Z',
    scheduled: true,
    dominantSource: 'PREDECESSOR',
    totalDelayMinutes: 120,
    factors: [],
    deadlineWarnings: [],
    ...over,
  }
}

describe('kindLabel / sourceLabel', () => {
  it('五类因素翻译成中文', () => {
    expect(kindLabel('MANUAL_CONSTRAINT')).toBe('人工约束')
    expect(kindLabel('DRIVEN_PREDECESSOR')).toBe('驱动前置')
    expect(kindLabel('CALENDAR_SHIFT')).toBe('日历顺延')
    expect(kindLabel('TIME_LOCK')).toBe('时间锁定')
    expect(kindLabel('PROJECT_START')).toBe('项目起点')
    expect(sourceLabel('CALENDAR')).toBe('日历顺延')
  })

  it('未知枚举原样返回，空值为可读占位而不是空白', () => {
    expect(kindLabel('SOMETHING_NEW')).toBe('SOMETHING_NEW')
    expect(kindLabel(null)).toBe('未知因素')
    expect(sourceLabel(null)).toBe('')
  })
})

describe('formatMinutes', () => {
  it('按量级切换单位', () => {
    expect(formatMinutes(0)).toBe('0 分')
    expect(formatMinutes(45)).toBe('45 分')
    expect(formatMinutes(60)).toBe('1 小时')
    expect(formatMinutes(150)).toBe('2 小时 30 分')
    expect(formatMinutes(1440)).toBe('1 天')
    expect(formatMinutes(1500)).toBe('1 天 1 小时')
  })

  it('负值与空值当 0（时间差算错时不要显示「-30 分」）', () => {
    expect(formatMinutes(-30)).toBe('0 分')
    expect(formatMinutes(null)).toBe('0 分')
  })
})

describe('atText', () => {
  it('空值与非日期返回占位/原串，不出现 NaN', () => {
    expect(atText(null)).toBe('—')
    expect(atText('not-a-date')).toBe('not-a-date')
  })

  it('ISO 串按本地时间格式化到分钟', () => {
    expect(atText('2026-12-20T00:00:00.000Z')).toMatch(/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}$/)
  })
})

describe('toFactorRows', () => {
  it('前置因素带跳转主键，增益为 0 时不显示提前量', () => {
    const rows = toFactorRows(view({
      factors: [
        {
          kind: 'DRIVEN_PREDECESSOR', relatedTaskPk: 900, at: '2026-12-20T00:00:00.000Z',
          gainMinutes: 60, wallDelayMinutes: 0, nonWorkingDates: [], detail: '后', operatorId: null,
        },
        {
          kind: 'PROJECT_START', relatedTaskPk: null, at: '2026-12-19T00:00:00.000Z',
          gainMinutes: 0, wallDelayMinutes: 0, nonWorkingDates: [], detail: null, operatorId: null,
        },
      ],
    }))

    expect(rows[0].kindText).toBe('驱动前置')
    expect(rows[0].relatedTaskPk).toBe(900)
    expect(rows[0].gainText).toBe('可提前 1 小时')
    // 项目起点不是可跳转对象：跳过去只会跳到自己
    expect(rows[1].relatedTaskPk).toBeNull()
    expect(rows[1].gainText).toBe('')
    expect(rows[1].detail).toBe('')
  })

  it('日历因素把非工作日清单摊成一句话，其他因素为空', () => {
    const rows = toFactorRows(view({
      factors: [{
        kind: 'CALENDAR_SHIFT', relatedTaskPk: null, at: null, gainMinutes: 0,
        wallDelayMinutes: 3780, nonWorkingDates: ['2026-12-19', '2026-12-20'],
        detail: '周末顺延', operatorId: null,
      }],
    }))
    expect(rows[0].nonWorkingText).toBe('跨过非工作日：2026-12-19、2026-12-20')
    expect(rows[0].at).toBe('—')
  })

  it('操作人仅在有回填时给文案（S-30d）：null 不渲染空壳', () => {
    const rows = toFactorRows(view({
      factors: [
        {
          kind: 'MANUAL_CONSTRAINT', relatedTaskPk: null, at: null, gainMinutes: 0,
          wallDelayMinutes: 0, nonWorkingDates: [], detail: '人工约束', operatorId: 5001,
        },
        {
          kind: 'TIME_LOCK', relatedTaskPk: null, at: null, gainMinutes: 0,
          wallDelayMinutes: 0, nonWorkingDates: [], detail: '锁定', operatorId: null,
        },
      ],
    }))

    expect(rows[0].operatorText).toBe('操作人 #5001')
    // 未回填时留空串而不是「操作人 #null」
    expect(rows[1].operatorText).toBe('')
  })

  it('给了姓名映射就显姓名，缺一个回落编号（S-39b）', () => {
    const rows = toFactorRows(view({
      factors: [
        {
          kind: 'MANUAL_CONSTRAINT', relatedTaskPk: null, at: null, gainMinutes: 0,
          wallDelayMinutes: 0, nonWorkingDates: [], detail: '人工约束', operatorId: 5001,
        },
        {
          kind: 'TIME_LOCK', relatedTaskPk: null, at: null, gainMinutes: 0,
          wallDelayMinutes: 0, nonWorkingDates: [], detail: '锁定', operatorId: 5002,
        },
      ],
    }), { 5001: '张三' })

    expect(rows[0].operatorText).toBe('操作人 张三')
    // 没取到姓名不能留空：编号才是真正的标识
    expect(rows[1].operatorText).toBe('操作人 #5002')
  })
})

describe('summaryText', () => {
  it('已排期给出来源与推后量', () => {
    expect(summaryText(view())).toBe('主要来自「前置依赖」，相对项目起点已推后 2 小时')
  })

  it('无来源但有推后量时只报推后量', () => {
    expect(summaryText(view({ dominantSource: null, totalDelayMinutes: 60 })))
      .toBe('相对项目起点已推后 1 小时')
  })

  it('无来源无推后量时说明未受影响', () => {
    expect(summaryText(view({ dominantSource: null, totalDelayMinutes: 0 })))
      .toBe('未受驱动因素影响')
  })

  it('未排期返回空串：不得编造「未受驱动因素影响」', () => {
    expect(summaryText(view({ scheduled: false, plannedStart: null, plannedFinish: null })))
      .toBe('')
  })
})
describe('toWarningRows / warningLabel（S-14f，4.24 三级预警）', () => {
  it('三级预警翻译成中文，未知级别原样返回', () => {
    expect(warningLabel('DEADLINE_EXCEEDED')).toBe('超出任务截止')
    expect(warningLabel('CUTOVER_EXCEEDED')).toBe('超出投产窗口')
    expect(warningLabel('FLOAT_EXHAUSTED')).toBe('时差耗尽')
    expect(warningLabel('SOMETHING_NEW')).toBe('SOMETHING_NEW')
    expect(warningLabel(null)).toBe('未知预警')
  })

  it('无预警返回空表，文案直接取服务端 message（含负时差不重算）', () => {
    expect(toWarningRows(view())).toEqual([])
    const rows = toWarningRows(view({
      deadlineWarnings: [
        { taskPk: 1000, level: 'DEADLINE_EXCEEDED', message: '最早完成晚于截止日期 90 分', minutes: 90 },
        { taskPk: 1000, level: 'FLOAT_EXHAUSTED', message: '总时差 -30 分，已耗尽', minutes: -30 },
        { taskPk: 1000, level: 'NEW_LEVEL', message: '', minutes: 0 },
      ],
    }))
    expect(rows).toHaveLength(3)
    expect(rows[0].levelText).toBe('超出任务截止')
    expect(rows[1].message).toContain('-30')
    expect(rows[2].levelText).toBe('NEW_LEVEL')
    expect(rows[2].message).toBe('')
  })

  it('后端未给 deadlineWarnings 字段时当空表，不抛错', () => {
    const bare = view()
    // 模拟旧后端（S-14d 之前的响应）缺字段
    delete (bare as Partial<InspectionView>).deadlineWarnings
    expect(toWarningRows(bare)).toEqual([])
  })
})
