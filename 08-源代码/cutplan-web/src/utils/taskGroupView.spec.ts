import { describe, expect, it } from 'vitest'
import type { TaskGroupVO } from '@/types'
import {
  GROUP_BY_OPTIONS,
  formatDurationSum,
  formatWeightedProgress,
  groupLabel,
  nullKeyLabel,
  sortGroups,
  toGroupHeaders,
} from '@/utils/taskGroupView'

/**
 * 分组展示层（S-06d3）。
 *
 * <p>钉的是会静默出错的分支：空键桶（未分阶段/未分配负责人）被当成普通键、
 * 未知状态被吞成「未开始」、非数字键参与数值比较把顺序打乱、Σ工期为 0 显示成 0%、
 * 空键桶 id 与真实键 `'null'` 撞车导致折叠串组。
 */

function g(over: Partial<TaskGroupVO> = {}): TaskGroupVO {
  return { groupBy: 'OWNER', key: '7', count: 1, durationSumMinutes: 60,
    progressWeightedPct: 50, ...over }
}

describe('taskGroupView 组序', () => {
  it('状态按流程顺序（不是字典序），空键排最后', () => {
    const rows = sortGroups([
      g({ groupBy: 'STATUS', key: null }),
      g({ groupBy: 'STATUS', key: 'DONE' }),
      g({ groupBy: 'STATUS', key: 'BLOCKED' }),
      g({ groupBy: 'STATUS', key: 'NOT_STARTED' }),
      g({ groupBy: 'STATUS', key: 'IN_PROGRESS' }),
    ], 'status')
    expect(rows.map((r) => r.key)).toEqual([
      'NOT_STARTED', 'IN_PROGRESS', 'DONE', 'BLOCKED', null])
  })

  it('负责人按主键数值升序（2 在 10 前），非数字键与空键排后且稳定', () => {
    const rows = sortGroups([
      g({ key: null }), g({ key: '10' }), g({ key: 'abc' }), g({ key: '2' }),
      g({ key: 'b' }),
    ], 'owner')
    expect(rows.map((r) => r.key)).toEqual(['2', '10', 'abc', 'b', null])
  })

  it('未知状态排在已知状态之后、空键之前（后端新增枚举不吞）', () => {
    const rows = sortGroups([
      g({ groupBy: 'STATUS', key: null }),
      g({ groupBy: 'STATUS', key: 'PAUSED' }),
      g({ groupBy: 'STATUS', key: 'DONE' }),
    ], 'status')
    expect(rows.map((r) => r.key)).toEqual(['DONE', 'PAUSED', null])
  })
})

describe('taskGroupView 文案', () => {
  it('空键按维度给专属文案', () => {
    expect(nullKeyLabel('stage')).toBe('未分阶段')
    expect(nullKeyLabel('owner')).toBe('未分配负责人')
    expect(nullKeyLabel('status')).toBe('未设置状态')
  })

  it('状态翻中文；未知状态原样显示；空串键按空键处理', () => {
    expect(groupLabel(g({ groupBy: 'STATUS', key: 'IN_PROGRESS' }), 'status')).toBe('进行中')
    expect(groupLabel(g({ groupBy: 'STATUS', key: 'PAUSED' }), 'status')).toBe('PAUSED')
    expect(groupLabel(g({ key: '' }), 'owner')).toBe('未分配负责人')
    expect(groupLabel(g({ key: '12' }), 'owner')).toBe('#12')
  })

  it('负责人组名显姓名，查不到回落 #编号；非数字键原样不猜', () => {
    expect(groupLabel(g({ groupBy: 'OWNER', key: '5001' }), 'owner', { 5001: '张三' })).toBe('张三')
    expect(groupLabel(g({ groupBy: 'OWNER', key: '5001' }), 'owner')).toBe('#5001')
    expect(groupLabel(g({ groupBy: 'OWNER', key: '某部门' }), 'owner', { 5001: '张三' }))
      .toBe('某部门')
    // 阶段键是主键文本，不参与姓名翻译
    expect(groupLabel(g({ groupBy: 'STAGE', key: '5001' }), 'stage', { 5001: '张三' }))
      .toBe('5001')
  })
})

describe('taskGroupView 数值格式', () => {
  it('工期和：0 是真实值显示 0 分钟，负数/非数给占位符', () => {
    expect(formatDurationSum(0)).toBe('0 分钟')
    expect(formatDurationSum(-5)).toBe('—')
    expect(formatDurationSum(Number.NaN)).toBe('—')
    expect(formatDurationSum(60)).toBe('1 小时')
    expect(formatDurationSum(1500)).toBe('1 天 1 小时')
    expect(formatDurationSum(1501)).toBe('1 天 1 小时 1 分钟')
  })

  it('加权进度：Σ工期 0 一律「—」，超界夹到 0~100', () => {
    expect(formatWeightedProgress(0, 0)).toBe('—')
    expect(formatWeightedProgress(60, 0)).toBe('—')
    expect(formatWeightedProgress(100, 120)).toBe('100%')
    expect(formatWeightedProgress(140, 120)).toBe('100%')
    expect(formatWeightedProgress(-3, 120)).toBe('0%')
    expect(formatWeightedProgress(Number.NaN, 120)).toBe('—')
  })
})

describe('taskGroupView 分组头', () => {
  it('空键桶 id 不与真实键 "null"/"∅:owner" 撞车', () => {
    const rows = toGroupHeaders([
      g({ key: null }), g({ key: 'null' }), g({ key: '∅:owner' }),
    ], 'owner')
    const ids = rows.map((r) => r.id)
    expect(new Set(ids).size).toBe(3)
  })

  it('头部字段齐全且顺序按组序', () => {
    const rows = toGroupHeaders([
      g({ key: '10', count: 2, durationSumMinutes: 0, progressWeightedPct: 0 }),
      g({ key: '2', count: 5, durationSumMinutes: 90, progressWeightedPct: 33 }),
    ], 'owner')
    expect(rows.map((r) => [r.label, r.count, r.durationText, r.progressText])).toEqual([
      ['#2', 5, '1 小时 30 分钟', '33%'],
      ['#10', 2, '0 分钟', '—'],
    ])
  })
})

describe('taskGroupView 自定义字段维度（S-40b）', () => {
  it('空键文案不是「未设置状态」，也不与其它维度撞', () => {
    const cf = nullKeyLabel('customField')
    expect(cf).toContain('未设置')
    expect(cf).not.toContain('状态')
    expect(cf).not.toBe(nullKeyLabel('stage'))
    expect(cf).not.toBe(nullKeyLabel('owner'))
  })

  it('文本键按文本升序（不是字典序翻转/数字档），空键永远最后', () => {
    const rows = toGroupHeaders([
      g({ groupBy: 'CUSTOM_FIELD', key: null }),
      g({ groupBy: 'CUSTOM_FIELD', key: '外围' }),
      g({ groupBy: 'CUSTOM_FIELD', key: '核心' }),
    ], 'customField')
    expect(rows[rows.length - 1].label).toBe(nullKeyLabel('customField'))
    expect(rows.map((r) => r.id)).toEqual([
      'customField:核心', 'customField:外围', `∅:customField`,
    ])
  })

  it('维度选项里有自定义字段', () => {
    expect(GROUP_BY_OPTIONS.map((o) => o.value)).toContain('customField')
  })
})