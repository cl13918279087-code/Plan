import { describe, expect, it } from 'vitest'
import {
  attachOrphans, needsServerQuery, residualFilter, toServerParams,
} from '@/utils/taskServerFilter'
import type { TaskVO } from '@/types'

function task(overrides: Partial<TaskVO> = {}): TaskVO {
  return {
    taskPk: 1,
    taskId: '000001',
    parentPk: null,
    wbsCode: '1',
    level: 1,
    isSummary: false,
    isMilestone: false,
    timeLocked: false,
    name: '任务 1',
    durationMinutes: 60,
    progress: 0,
    status: 'NOT_STARTED',
    version: 1,
    ...overrides,
  } as TaskVO
}

const base = { milestoneOnly: false, criticalOnly: false }

describe('taskServerFilter', () => {
  it('只有里程碑/关键两类条件需要下推服务端，状态/负责人等仍走本地', () => {
    expect(needsServerQuery(base)).toBe(false)
    expect(needsServerQuery({ ...base, milestoneOnly: true })).toBe(true)
    expect(needsServerQuery({ ...base, criticalOnly: true })).toBe(true)
  })

  it('参数名与后端 TaskListQueryParser 对齐，非法数字不发给服务端', () => {
    expect(toServerParams({ ...base, milestoneOnly: true })).toEqual({ milestone: 'true' })
    expect(toServerParams({ ...base, criticalOnly: true, status: 'IN_PROGRESS' }))
      .toEqual({ critical: 'true', status: 'IN_PROGRESS' })
    expect(toServerParams({ ...base, criticalOnly: true, ownerId: ' 12 ', stageId: '3', lockedOnly: true }))
      .toEqual({ critical: 'true', ownerId: '12', stageId: '3', timeLocked: 'true' })
    // 拼错的数字发出去会让整页报 E10001；这里丢掉，交由本地残余过滤出 0 条
    expect(toServerParams({ ...base, criticalOnly: true, ownerId: 'abc', stageId: '-1' }))
      .toEqual({ critical: 'true' })
  })

  it('父不在本页的行挂虚拟根，父在页内的保持真实层级', () => {
    const rows = [
      task({ taskPk: 10, parentPk: 9 }),
      task({ taskPk: 11, parentPk: 10 }),
      task({ taskPk: 12, parentPk: null }),
    ]
    const out = attachOrphans(rows)
    expect(out.map((t) => t.parentPk)).toEqual([0, 10, null])
    // 不改原数组元素（store 里按新对象建索引）
    expect(rows[0].parentPk).toBe(9)
  })

  it('残余过滤只管服务端表达不了的：关键词 + 非法数字，合法数字与空条件不重复判', () => {
    expect(residualFilter('', '', '')).toBeNull()
    expect(residualFilter('', '12', '3')).toBeNull()
    const kw = residualFilter('验收', '', '')!
    expect(kw(task({ name: '上线验收' }))).toBe(true)
    expect(kw(task({ name: '需求评审' }))).toBe(false)
    const bad = residualFilter('', 'abc', '')!
    expect(bad(task({ name: '任意' }))).toBe(false)
  })
})
