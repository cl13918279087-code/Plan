import { describe, expect, it } from 'vitest'
import { NETWORK_NODE_SIZE, buildNetwork, compareWbs } from '@/utils/networkView'
import type { TaskVO } from '@/types'

/**
 * 网络图模型（S-23）。
 *
 * <p>钉住：最长路径分层、边去重与关键合并、自环/越界边丢弃、超阈值两级聚合、
 * 有环不死循环且给出提示、WBS 自然序。
 */

function t(pk: number, extra: Partial<TaskVO> = {}): TaskVO {
  return {
    taskPk: pk, taskId: `T-${pk}`, planId: 1, parentPk: null, wbsCode: `${pk}`,
    sortNo: pk, level: 1, isSummary: false, name: `任务${pk}`, stageId: null, systemId: null,
    planStart: null, planFinish: null, durationMinutes: 60, calendarId: null,
    isMilestone: false, timeLocked: false, constraintType: 'ASAP', constraintDate: null,
    status: 'NOT_STARTED', progress: 0, ownerId: null, executorIds: [], version: 0,
    ...extra,
  }
}

function e(from: number, to: number, critical = false) {
  return { from, to, critical }
}

function layerOf(m: ReturnType<typeof buildNetwork>, id: number): number | undefined {
  return m.nodes.find((n) => n.id === id)?.layer
}

describe('buildNetwork', () => {
  it('空任务返回空态', () => {
    const m = buildNetwork([], [])
    expect(m.empty).toBe(true)
    expect(m.nodes).toHaveLength(0)
  })

  it('链式依赖按最长路径分层，跨层边取最长', () => {
    // 1→2→3 且 1→3：3 必须在第 2 层
    const m = buildNetwork([t(1), t(2), t(3), t(4)], [e(1, 2), e(2, 3), e(1, 3)])
    expect(m.empty).toBe(false)
    expect(layerOf(m, 1)).toBe(0)
    expect(layerOf(m, 2)).toBe(1)
    expect(layerOf(m, 3)).toBe(2)
    // 孤立节点落在第 0 层
    expect(layerOf(m, 4)).toBe(0)
    expect(m.layerCount).toBe(3)
    expect(m.cycleBroken).toBe(false)
  })

  it('重复边去重，任一条关键即关键；自环与越界边丢弃', () => {
    const m = buildNetwork([t(1), t(2)], [
      e(1, 2, false), e(1, 2, true), e(1, 1), e(1, 99), e(99, 2),
    ])
    expect(m.edges).toHaveLength(1)
    expect(m.edges[0].critical).toBe(true)
    expect(m.cycleBroken).toBe(false)
  })

  it('节点关键标记取自任务 isCritical', () => {
    const m = buildNetwork([t(1, { isCritical: true }), t(2)], [e(1, 2, true)])
    expect(m.nodes.find((n) => n.id === 1)?.critical).toBe(true)
    expect(m.nodes.find((n) => n.id === 2)?.critical).toBe(false)
    expect(m.edges[0].critical).toBe(true)
  })

  it('摘要任务不画成节点，依赖归到所属叶子', () => {
    // 1 是摘要，2/3 是它的子任务；依赖 1→4 应落到 2 或 3 之外的单元？
    // 摘要不是节点，其依赖端点无归属 → 丢弃；4→2 正常保留。
    const m = buildNetwork([
      t(1, { isSummary: true }),
      t(2, { parentPk: 1, level: 2 }),
      t(3, { parentPk: 1, level: 2 }),
      t(4),
    ], [e(1, 4), e(4, 2)])
    expect(m.nodes.map((n) => n.id).sort()).toEqual([2, 3, 4].sort())
    expect(m.edges).toHaveLength(1)
    expect(m.edges[0]).toMatchObject({ from: 4, to: 2 })
  })

  it('超阈值按顶层阶段聚合，聚合节点带成员数与任关键', () => {
    const tasks = [
      t(1, { isSummary: true }),
      t(10, { parentPk: 1, level: 2, isCritical: true }),
      t(11, { parentPk: 1, level: 2 }),
      t(2, { isSummary: true }),
      t(20, { parentPk: 2, level: 2 }),
      t(21, { parentPk: 2, level: 2 }),
    ]
    const m = buildNetwork(tasks, [e(10, 20), e(11, 20), e(10, 21)], { maxNodes: 3 })
    expect(m.aggregated).toBe(true)
    expect(m.nodes).toHaveLength(2)
    const first = m.nodes.find((n) => n.id === 1)
    expect(first?.memberCount).toBe(2)
    expect(first?.critical).toBe(true)
    expect(first?.isSummary).toBe(true)
    // 两条跨组边去重为一条：1→2
    expect(m.edges).toHaveLength(1)
    expect(m.edges[0]).toMatchObject({ from: 1, to: 2, critical: false })
    expect(layerOf(m, 1)).toBe(0)
    expect(layerOf(m, 2)).toBe(1)
    expect(m.warning).toContain('聚合')
  })

  it('顶层聚合仍超限时再按 stageId 聚合成负键节点', () => {
    const tasks = [
      t(1, { isSummary: true }), t(10, { parentPk: 1, stageId: 5 }), t(11, { parentPk: 1, stageId: 5 }),
      t(2, { isSummary: true }), t(20, { parentPk: 2, stageId: 5 }), t(21, { parentPk: 2, stageId: 6 }),
      t(50, { stageId: null }),
    ]
    // leaves=5：顶层组=3（1/2/50），maxNodes=2 → 只能按 stageId
    const m = buildNetwork(tasks, [e(10, 21)], { maxNodes: 2 })
    expect(m.aggregated).toBe(true)
    expect(m.nodes).toHaveLength(3) // stage 5 / stage 6 / 未分期
    const unassigned = m.nodes.find((n) => n.name === '未分期')
    expect(unassigned?.id).toBe(-1)
    expect(unassigned?.taskPk).toBeNull()
    const stage6 = m.nodes.find((n) => n.name === '阶段#6')
    expect(stage6?.id).toBe(-8)
  })

  it('有环时不死循环、层号夹到上限并给出提示', () => {
    const m = buildNetwork([t(1), t(2), t(3)], [e(1, 2), e(2, 3), e(3, 1)])
    expect(m.cycleBroken).toBe(true)
    expect(m.warning).toContain('环')
    expect(m.nodes.every((n) => n.layer <= 2)).toBe(true)
  })

  it('同层节点按 WBS 自然序纵向排列，坐标不越界', () => {
    const m = buildNetwork([
      t(1, { wbsCode: '10' }), t(2, { wbsCode: '2' }), t(3, { wbsCode: '1.10' }), t(4, { wbsCode: '1.2' }),
    ], [])
    const ys = [...m.nodes].sort((a, b) => a.y - b.y).map((n) => n.wbsCode)
    expect(ys).toEqual(['1.2', '1.10', '2', '10'])
    for (const n of m.nodes) {
      expect(n.x + NETWORK_NODE_SIZE.width).toBeLessThanOrEqual(m.width)
      expect(n.y + NETWORK_NODE_SIZE.height).toBeLessThanOrEqual(m.height)
    }
  })
})

describe('compareWbs', () => {
  it('数字段按数值比，非数字段按字典序', () => {
    expect(compareWbs('1.2', '1.10')).toBeLessThan(0)
    expect(compareWbs('A', 'B')).toBeLessThan(0)
    expect(compareWbs('1.2', '1.2')).toBe(0)
  })
})
