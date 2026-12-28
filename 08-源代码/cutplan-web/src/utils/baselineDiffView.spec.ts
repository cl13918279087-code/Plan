import { describe, expect, it } from 'vitest'
import {
  deviationBadge,
  deviationTone,
  ghostCandidates,
  kindLabel,
  minutesText,
  summaryCards,
  toDiffRows,
  windowText,
} from '@/utils/baselineDiffView'
import type { BaselineDiffView, DiffSummary, DiffTask } from '@/api/baseline'

/**
 * 基线对比展示层（S-12）。
 *
 * <p>只钉「看起来没错、结论全错」的几处：null 被当 0、正负号丢失、
 * 不可比行被着色成准时、无窗口被当未排期。
 */

function summary(over: Partial<DiffSummary> = {}): DiffSummary {
  return {
    comparableCount: 2,
    addedCount: 1,
    removedCount: 0,
    uncomparableCount: 1,
    projectStartDeviationMinutes: 90,
    projectFinishDeviationMinutes: 120,
    affectedCount: 1,
    propagatedMinutes: 60,
    selfMinutes: 30,
    ...over,
  }
}

function task(over: Partial<DiffTask> = {}): DiffTask {
  return {
    taskPk: 1000,
    wbsCode: '1.2',
    name: '接口联调',
    kind: 'COMPARABLE',
    baseline: { start: '2026-12-01T09:00:00+08:00', finish: '2026-12-01T17:00:00+08:00', durationMinutes: 480 },
    current: { start: '2026-12-01T10:30:00+08:00', finish: '2026-12-01T18:00:00+08:00', durationMinutes: 450 },
    deviation: { startMinutes: 90, finishMinutes: 60, durationMinutes: -30, propagatedMinutes: 60, selfMinutes: 30 },
    ...over,
  }
}

describe('minutesText', () => {
  it('null/undefined 输出「—」而不是 0（未排期不得显示成就准时）', () => {
    expect(minutesText(null)).toBe('—')
    expect(minutesText(undefined)).toBe('—')
  })

  it('正负号显式，0 不带号，天/时/分组合', () => {
    expect(minutesText(0)).toBe('0')
    expect(minutesText(-45)).toBe('−45m')
    expect(minutesText(150)).toBe('+2h30m')
    expect(minutesText(1500)).toBe('+1d1h')
    expect(minutesText(-1440)).toBe('−1d')
  })
})

describe('deviationTone', () => {
  it('不可比不着色，提前为绿，超过一天为严重', () => {
    expect(deviationTone(null)).toBe('none')
    expect(deviationTone(0)).toBe('ontime')
    expect(deviationTone(-1)).toBe('early')
    expect(deviationTone(1440)).toBe('late')
    expect(deviationTone(1441)).toBe('severe')
  })
})

describe('windowText', () => {
  it('两侧都缺＝未排期；缺一侧＝「— → 时间」而不是整行消失', () => {
    expect(windowText(null)).toBe('—')
    expect(windowText({ start: null, finish: null, durationMinutes: 0 })).toBe('未排期')
    const half = windowText({ start: '2026-12-01T09:00:00+08:00', finish: null, durationMinutes: 480 })
    expect(half).toContain('12-01 09:00')
    expect(half.endsWith('—')).toBe(true)
  })

  it('后端给的坏时间不崩，退成「—」（不然一条脏数据能白屏整个面板）', () => {
    expect(windowText({ start: 'not-a-date', finish: null, durationMinutes: 1 })).toBe('— → —')
  })
})

describe('summaryCards', () => {
  it('九张卡片顺序固定，偏差为 null 显示「—」', () => {
    const cards = summaryCards(summary({ projectStartDeviationMinutes: null, selfMinutes: 0 }))
    expect(cards.map((c) => c.key)).toEqual([
      'projectStart', 'projectFinish', 'affected', 'propagated', 'self',
      'comparable', 'added', 'removed', 'uncomparable',
    ])
    expect(cards[0].value).toBe('—')
    expect(cards[0].tone).toBe('none')
    expect(cards[1].value).toBe('+2h')
    expect(cards[1].tone).toBe('late')
    expect(cards[2].value).toBe('1')
    expect(cards[4].tone).toBe('ontime')
  })

  it('新增/删除/不可比 >0 时提示色，为 0 时不着色（0 不是问题）', () => {
    const cards = summaryCards(summary({ addedCount: 0, removedCount: 2, uncomparableCount: 0 }))
    const byKey = Object.fromEntries(cards.map((c) => [c.key, c]))
    expect(byKey.added.tone).toBe('none')
    expect(byKey.removed.tone).toBe('late')
    expect(byKey.uncomparable.tone).toBe('none')
  })
})

describe('toDiffRows', () => {
  it('可比行给出偏差与自身/传导分解', () => {
    const [row] = toDiffRows([task()])
    expect(row.kindText).toBe('可比')
    expect(row.start).toBe('+1h30m')
    expect(row.finish).toBe('+1h')
    expect(row.duration).toBe('−30m')
    expect(row.breakdown).toBe('自身 +30m / 传导 +1h')
    expect(row.tone).toBe('late')
  })

  it('不可比行即便带了偏差数值也不展示（后端不该给，给了也不能信）', () => {
    const [row] = toDiffRows([task({
      kind: 'UNCOMPARABLE',
      current: { start: null, finish: null, durationMinutes: null },
    })])
    expect(row.kindText).toBe('不可比')
    expect(row.start).toBe('—')
    expect(row.finish).toBe('—')
    expect(row.breakdown).toBe('—')
    expect(row.tone).toBe('none')
    expect(row.currentText).toBe('未排期')
  })

  it('已删除行只有基线侧；新增行只有当前侧', () => {
    const rows = toDiffRows([
      task({ taskPk: 1, kind: 'REMOVED', current: null, deviation: null }),
      task({ taskPk: 2, kind: 'ADDED', baseline: null, deviation: null }),
    ])
    expect(rows[0].currentText).toBe('—')
    expect(rows[0].baselineText).toContain('12-01')
    expect(rows[1].baselineText).toBe('—')
    expect(rows[1].currentText).toContain('12-01')
  })

  it('空 WBS / 空名称退成「—」，分解缺一侧不写成「0 / 0」', () => {
    const [row] = toDiffRows([task({
      wbsCode: '',
      name: '',
      deviation: { startMinutes: 10, finishMinutes: 10, durationMinutes: 0, propagatedMinutes: null, selfMinutes: 10 },
    })])
    expect(row.wbs).toBe('—')
    expect(row.name).toBe('—')
    expect(row.breakdown).toBe('—')
  })

  it('类别文案全覆盖', () => {
    expect(['COMPARABLE', 'ADDED', 'REMOVED', 'UNCOMPARABLE'].map((k) => kindLabel(k as never)))
      .toEqual(['可比', '新增', '已删除', '不可比'])
  })
})

describe('ghostCandidates', () => {
  it('只挑可比且基线窗口可解析的行（幽灵条画在别人行上比不画更糟）', () => {
    const diff = {
      baselineId: 1,
      baselineNo: 3,
      summary: summary(),
      tasks: [
        task({ taskPk: 1 }),
        task({ taskPk: 2, kind: 'ADDED', baseline: null }),
        task({ taskPk: 3, baseline: { start: null, finish: null, durationMinutes: 0 } }),
        task({ taskPk: 4, baseline: { start: 'bad', finish: 'bad', durationMinutes: 1 } }),
      ],
    } as BaselineDiffView
    const ghosts = ghostCandidates(diff)
    expect(ghosts.map((g) => g.taskPk)).toEqual([1])
    expect(ghosts[0].finish - ghosts[0].start).toBe(8 * 3600_000)
  })
})

describe('deviationBadge（S-34 树行偏差徽标）', () => {
  function row(over: Partial<ReturnType<typeof toDiffRows>[number]> = {}) {
    return {
      taskPk: 1, wbs: '1', name: 'A', kind: 'COMPARABLE' as const, kindText: '可比',
      baselineText: '', currentText: '', start: '+2h', finish: '+1h', duration: '0',
      breakdown: '自身 30m / 传导 1h30m', tone: 'late' as const, ...over,
    }
  }

  it('不可比/新增/删除没有对照物 → 不挂徽标（不显示成「—」偏差）', () => {
    expect(deviationBadge(row({ kind: 'ADDED', kindText: '新增' }))).toBeNull()
    expect(deviationBadge(row({ kind: 'UNCOMPARABLE' }))).toBeNull()
    expect(deviationBadge(undefined)).toBeNull()
  })

  it('三项偏差全缺 → 不挂徽标（否则会出现空文本的气泡）', () => {
    expect(deviationBadge(row({ start: '—', finish: '—', duration: '—' }))).toBeNull()
  })

  it('文本取开始偏差，完成/工期与自身传导只进悬浮提示', () => {
    const badge = deviationBadge(row())!
    expect(badge.text).toBe('+2h')
    expect(badge.tone).toBe('late')
    expect(badge.tooltip).toBe('开始偏差 +2h / 完成偏差 +1h / 工期偏差 0 / 自身 30m / 传导 1h30m')
  })

  it('只有开始偏差也可显示；分解缺失时提示不拼空段', () => {
    const badge = deviationBadge(row({ finish: '—', duration: '—', breakdown: '—' }))!
    expect(badge.text).toBe('+2h')
    expect(badge.tooltip).toBe('开始偏差 +2h / 完成偏差 — / 工期偏差 —')
  })
})
