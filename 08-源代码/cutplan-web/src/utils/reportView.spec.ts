import { describe, expect, it } from 'vitest'
import type {
  CriticalReport,
  DeviationReport,
  OverdueReport,
  WeeklyReport,
} from '@/api/report'
import {
  cardsFor,
  filterCritical,
  filterDeviation,
  filterOverdue,
  formatMinutes,
  formatSignedMinutes,
  formatTime,
  nextCard,
  reasonLabel,
  weeklySections,
} from '@/utils/reportView'

/**
 * 报告展示层（S-17c）。
 *
 * <p>只钉会静默出错的分支：null 显示成 0（不可比/未重算被当成「零偏差/零时差」）、
 * 穿透条件写宽（把不该出现的行也留着）、再点同一卡片不取消。
 */

describe('reportView 格式化', () => {
  it('null 显示为占位符而不是 0', () => {
    expect(formatMinutes(null)).toBe('—')
    expect(formatMinutes(undefined)).toBe('—')
    expect(formatSignedMinutes(null)).toBe('—')
    expect(formatMinutes(0)).toBe('0 分钟')
    expect(formatSignedMinutes(0)).toBe('0 分钟')
  })

  it('偏差带方向：正=晚，负=早，不把负数渲染成「晚 -30 分钟」', () => {
    expect(formatSignedMinutes(45)).toBe('晚 45 分钟')
    expect(formatSignedMinutes(-30)).toBe('早 30 分钟')
  })

  it('时间：空值占位、脏串原样返回、合法串按分钟输出', () => {
    expect(formatTime(null)).toBe('—')
    expect(formatTime('not-a-date')).toBe('not-a-date')
    expect(formatTime('2026-12-21T00:00:00Z')).toMatch(/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}$/)
  })

  it('偏差原因四值 + 未知兜底', () => {
    expect(reasonLabel('PROPAGATED')).toBe('上游传导')
    expect(reasonLabel('SELF')).toBe('自身偏差')
    expect(reasonLabel('MIXED')).toBe('传导+自身')
    expect(reasonLabel('NONE')).toBe('无正偏差')
    expect(reasonLabel(null)).toBe('—')
  })
})

describe('reportView 卡片与穿透', () => {
  it('逾期：卡片数字取响应字段；点「累计延误」只留贡献者（0 分钟行被收窄掉）', () => {
    const report: OverdueReport = {
      count: 2,
      totalDelayMinutes: 90,
      rows: [
        { taskPk: 1, taskId: 'T1', wbsCode: '1', name: '刚超时', planFinish: '2026-12-20T00:00:00Z', progress: 50, delayMinutes: 0 },
        { taskPk: 2, taskId: 'T2', wbsCode: '2', name: '拖很久', planFinish: '2026-12-18T00:00:00Z', progress: 10, delayMinutes: 90 },
      ],
    }
    const cards = cardsFor('overdue', report)
    expect(cards.map((c) => c.key)).toEqual(['count', 'totalDelayMinutes'])
    expect(cards.every((c) => c.drill)).toBe(true)
    expect(filterOverdue(report.rows, 'totalDelayMinutes').map((r) => r.taskPk)).toEqual([2])
    expect(filterOverdue(report.rows, 'count')).toHaveLength(2)
    expect(filterOverdue(undefined, 'count')).toEqual([])
  })

  it('关键：时差为空不当 0，不计入「时差为负」', () => {
    const report: CriticalReport = {
      count: 3,
      rows: [
        { taskPk: 1, taskId: 'T1', wbsCode: null, name: '负时差', planStart: null, planFinish: null, totalFloatMinutes: -30 },
        { taskPk: 2, taskId: 'T2', wbsCode: null, name: '未重算', planStart: null, planFinish: null, totalFloatMinutes: null },
        { taskPk: 3, taskId: 'T3', wbsCode: null, name: '零时差', planStart: null, planFinish: null, totalFloatMinutes: 0 },
      ],
    }
    const cards = cardsFor('critical', report)
    expect(cards.find((c) => c.key === 'negativeFloat')?.value).toBe('1 条')
    expect(filterCritical(report.rows, 'negativeFloat').map((r) => r.taskPk)).toEqual([1])
    expect(filterCritical(report.rows, '')).toHaveLength(3)
  })

  it('偏差：受影响穿透按 affectedTaskPks；项目完成偏差卡不可点；null 显示占位', () => {
    const report: DeviationReport = {
      baselineId: 5,
      baselineNo: 2,
      summary: {
        comparableCount: 3,
        addedCount: 0,
        removedCount: 0,
        uncomparableCount: 1,
        projectStartDeviationMinutes: null,
        projectFinishDeviationMinutes: null,
        affectedCount: 1,
        propagatedMinutes: 0,
        selfMinutes: 30,
      },
      top: [
        { taskPk: 10, wbsCode: '1', name: '受影响', finishMinutes: 60, propagatedMinutes: 0, selfMinutes: 30, reason: 'SELF' },
        { taskPk: 11, wbsCode: '2', name: '提前', finishMinutes: -60, propagatedMinutes: 0, selfMinutes: 0, reason: 'NONE' },
        { taskPk: null, wbsCode: null, name: '已删除', finishMinutes: 5, propagatedMinutes: 5, selfMinutes: 0, reason: 'PROPAGATED' },
      ],
      affectedTaskPks: [10],
    }
    const cards = cardsFor('deviation', report)
    expect(cards.find((c) => c.key === 'projectFinishDeviationMinutes'))
      .toMatchObject({ value: '—', drill: false })
    expect(cards.find((c) => c.key === 'affectedCount')?.drill).toBe(true)
    expect(filterDeviation(report.top, report.affectedTaskPks, 'affectedCount').map((r) => r.taskPk))
      .toEqual([10])
    expect(filterDeviation(report.top, report.affectedTaskPks, 'propagatedMinutes').map((r) => r.taskPk))
      .toEqual([null])
    expect(filterDeviation(report.top, report.affectedTaskPks, 'selfMinutes').map((r) => r.taskPk))
      .toEqual([10])
    expect(filterDeviation(report.top, undefined, 'affectedCount')).toEqual([])
    expect(filterDeviation(report.top, report.affectedTaskPks, '')).toHaveLength(3)
  })

  it('本周：不点三张表都出；点某卡片只剩那一张；未知 key 不误伤', () => {
    const report: WeeklyReport = {
      weekStart: '2026-12-21T00:00:00+08:00',
      weekEnd: '2026-12-28T00:00:00+08:00',
      starts: [{ taskPk: 1, taskId: 'T1', wbsCode: '1', name: '甲', time: '2026-12-22T09:00:00+08:00', progress: 0, milestone: false }],
      finishes: [],
      milestones: [{ taskPk: 2, taskId: 'T2', wbsCode: '2', name: '乙', time: '2026-12-23T09:00:00+08:00', progress: 100, milestone: true }],
    }
    const cards = cardsFor('weekly', report)
    expect(cards.map((c) => c.key)).toEqual(['starts', 'finishes', 'milestones'])
    expect(cards.find((c) => c.key === 'finishes')?.value).toBe('0 条')
    expect(weeklySections(report, '').map((s) => s.key)).toEqual(['starts', 'finishes', 'milestones'])
    expect(weeklySections(report, 'milestones').map((s) => s.key)).toEqual(['milestones'])
    expect(weeklySections(report, 'unknown')).toHaveLength(3)
  })

  it('再点同一卡片取消穿透', () => {
    expect(nextCard('', 'count')).toBe('count')
    expect(nextCard('count', 'count')).toBe('')
    expect(nextCard('count', 'selfMinutes')).toBe('selfMinutes')
  })
})
