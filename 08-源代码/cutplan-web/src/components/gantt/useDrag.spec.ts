import { describe, expect, it, vi } from 'vitest'
import { useDrag, type DragCommand, type DragTaskInfo, type UseDragOptions } from './useDrag'
import { computeLayout, type LayoutTask } from '@/utils/layout'

/**
 * 拖拽状态机验证（T-S3-07，设计 §9.4）。
 *
 * <p>每条用例对应设计里一句验收：
 * 三类改时间走预览、结构拖拽不触发重算、平移不改工期、锁定任务拖不动。
 */

const ROW_HEIGHT = 28
const BASE = Date.parse('2026-12-20T00:00:00Z')
const PIXELS_PER_HOUR = 12

interface Fixture {
  tasks: LayoutTask[]
  infos: Map<number, DragTaskInfo>
}

function fixture(): Fixture {
  const layoutTasks: LayoutTask[] = []
  const infos = new Map<number, DragTaskInfo>()
  for (let i = 0; i < 4; i++) {
    const pk = 1000 + i
    const start = BASE + i * 2 * 3600_000
    // 每个任务 3 小时：留出足够区间，改开始/改完成才不会被夹到边界
    const finish = start + 3 * 3600_000
    layoutTasks.push({
      pk,
      start,
      finish,
      isSummary: false,
      isMilestone: false,
      progress: 0,
      timeLocked: false,
      hasConflict: false,
    })
    infos.set(pk, {
      pk,
      start,
      finish,
      isSummary: false,
      isMilestone: false,
      timeLocked: false,
      version: 3,
    })
  }
  return { tasks: layoutTasks, infos }
}

function harness(override?: Partial<DragTaskInfo>) {
  const data = fixture()
  if (override) {
    for (const [pk, info] of data.infos) {
      data.infos.set(pk, { ...info, ...override })
    }
  }
  const layout = computeLayout({
    tasks: data.tasks,
    rowHeight: ROW_HEIGHT,
    originTime: BASE,
    pixelsPerHour: PIXELS_PER_HOUR,
  })
  const committed: DragCommand[] = []
  const options: UseDragOptions = {
    getLayout: () => layout,
    getVisiblePks: () => data.tasks.map(t => t.pk),
    getTask: pk => data.infos.get(pk),
    getDescendants: () => new Set<number>(),
    rowHeight: ROW_HEIGHT,
    pixelsPerHour: () => PIXELS_PER_HOUR,
    snapTime: t => t,
    onPreview: vi.fn(),
    onCommit: cmd => {
      committed.push(cmd)
    },
    estimateAffected: () => 7,
  }
  const drag = useDrag(options)
  const bar = (pk: number) => layout.byPk.get(pk)!
  return { drag, committed, bar, options, data }
}

describe('状态迁移', () => {
  it('按下条左沿进入 RESIZING_START', () => {
    const h = harness()
    const b = h.bar(1000)
    expect(h.drag.start({ x: b.x + 1, y: b.y + 5 })).toBe(true)
    expect(h.drag.mode.value).toBe('RESIZING_START')
  })

  it('按下条右沿进入 RESIZING_END', () => {
    const h = harness()
    const b = h.bar(1000)
    h.drag.start({ x: b.x + b.width - 1, y: b.y + 5 })
    expect(h.drag.mode.value).toBe('RESIZING_END')
  })

  it('按下条身进入 MOVING', () => {
    const h = harness()
    const b = h.bar(1000)
    h.drag.start({ x: b.x + b.width / 2, y: b.y + 5 })
    expect(h.drag.mode.value).toBe('MOVING')
  })

  it('按下汇总条进入 STRUCTURE_DRAG（不改时间）', () => {
    const h = harness({ isSummary: true })
    const b = h.bar(1000)
    h.drag.start({ x: b.x + b.width / 2, y: b.y + 5 })
    expect(h.drag.mode.value).toBe('STRUCTURE_DRAG')
  })

  it('按下里程碑的条身也进入 RESIZING_START（工期恒 0，只能挪时间点）', () => {
    const h = harness({ isMilestone: true })
    const b = h.bar(1000)
    h.drag.start({ x: b.x + b.width / 2, y: b.y + 5 })
    expect(h.drag.mode.value).toBe('RESIZING_START')
  })

  it('按在空白处不进任何状态', () => {
    const h = harness()
    const b = h.bar(1000)
    // 落在行上但不在条上：不产生拖拽
    expect(h.drag.start({ x: b.x - 100, y: b.y + 5 })).toBe(false)
    expect(h.drag.mode.value).toBe('IDLE')
  })
})

describe('三类改时间', () => {
  it('改开始：只动 planStart，planFinish 不变', () => {
    const h = harness()
    const b = h.bar(1000)
    h.drag.start({ x: b.x + 1, y: b.y + 5 })
    // 往右拖 1 小时 = 12 像素
    h.drag.move({ x: b.x + 1 + PIXELS_PER_HOUR, y: b.y + 5 })
    const preview = h.drag.preview.value!
    expect(preview.start).toBe(BASE + 3600_000)
    expect(preview.finish).toBe(BASE + 3 * 3600_000)

    const cmd = h.drag.end() as Extract<DragCommand, { kind: 'RESCHEDULE' }>
    expect(cmd.kind).toBe('RESCHEDULE')
    expect(cmd.planStart).toBe(BASE + 3600_000)
    expect(cmd.planFinish).toBe(BASE + 3 * 3600_000)
  })

  it('改完成：只动 planFinish，duration 跟着变', () => {
    const h = harness()
    const b = h.bar(1000)
    h.drag.start({ x: b.x + b.width - 1, y: b.y + 5 })
    h.drag.move({ x: b.x + b.width - 1 + PIXELS_PER_HOUR, y: b.y + 5 })
    const cmd = h.drag.end() as Extract<DragCommand, { kind: 'RESCHEDULE' }>
    expect(cmd.planStart).toBe(BASE)
    expect(cmd.planFinish).toBe(BASE + 4 * 3600_000)
    expect(cmd.durationMinutes).toBe(240)
  })

  it('平移：start 与 finish 一起动，工期保持不变（拖一下不能把工作量改大）', () => {
    const h = harness()
    const b = h.bar(1000)
    h.drag.start({ x: b.x + b.width / 2, y: b.y + 5 })
    h.drag.move({ x: b.x + b.width / 2 + 3 * PIXELS_PER_HOUR, y: b.y + 5 })
    const cmd = h.drag.end() as Extract<DragCommand, { kind: 'RESCHEDULE' }>
    expect(cmd.planStart).toBe(BASE + 3 * 3600_000)
    expect(cmd.planFinish).toBe(BASE + 6 * 3600_000)
    expect(cmd.durationMinutes).toBe(180)
  })

  it('改开始越过完成时间：夹到完成时间为止，不产生负工期', () => {
    const h = harness()
    const b = h.bar(1000)
    h.drag.start({ x: b.x + 1, y: b.y + 5 })
    h.drag.move({ x: b.x + 1 + 50 * PIXELS_PER_HOUR, y: b.y + 5 })
    const preview = h.drag.preview.value!
    expect(preview.start).toBe(BASE + 3 * 3600_000)
    expect(preview.durationMinutes).toBe(0)
  })

  it('预热受影响条数：拖时间时给出下游预估', () => {
    const h = harness()
    const b = h.bar(1000)
    h.drag.start({ x: b.x + b.width / 2, y: b.y + 5 })
    h.drag.move({ x: b.x + b.width / 2 + PIXELS_PER_HOUR, y: b.y + 5 })
    expect(h.drag.preview.value!.affectedCount).toBe(7)
  })

  it('拖了但值没变：不发命令（避免无谓的预览与重算）', () => {
    const h = harness()
    const b = h.bar(1000)
    h.drag.start({ x: b.x + b.width / 2, y: b.y + 5 })
    h.drag.move({ x: b.x + b.width / 2, y: b.y + 5 })
    expect(h.drag.end()).toBeNull()
    expect(h.committed).toHaveLength(0)
  })
})

describe('结构拖拽', () => {
  it('汇总条松手发 MOVE 命令，不发 RESCHEDULE（结构变更不触发重算）', () => {
    const h = harness({ isSummary: true })
    const b = h.bar(1000)
    const target = h.bar(1002)
    h.drag.start({ x: b.x + b.width / 2, y: b.y + 5 })
    h.drag.move({ x: target.x + target.width / 2, y: target.y + 5 })
    const cmd = h.drag.end() as Extract<DragCommand, { kind: 'MOVE' }>
    expect(cmd.kind).toBe('MOVE')
    expect(cmd.newParentPk).toBe(1002)
    expect(cmd.expectedVersion).toBe(3)
  })

  it('拖进自己的子树被拦下，不发命令', () => {
    const data = fixture()
    data.infos.set(1000, { ...(data.infos.get(1000)!), isSummary: true })
    const layout = computeLayout({
      tasks: data.tasks,
      rowHeight: ROW_HEIGHT,
      originTime: BASE,
      pixelsPerHour: PIXELS_PER_HOUR,
    })
    const committed: DragCommand[] = []
    const drag = useDrag({
      getLayout: () => layout,
      getVisiblePks: () => data.tasks.map(t => t.pk),
      getTask: pk => data.infos.get(pk),
      getDescendants: () => new Set([1002]),
      rowHeight: ROW_HEIGHT,
      pixelsPerHour: () => PIXELS_PER_HOUR,
      snapTime: t => t,
      onPreview: vi.fn(),
      onCommit: cmd => {
        committed.push(cmd)
      },
    })
    const b = layout.byPk.get(1000)!
    const child = layout.byPk.get(1002)!
    drag.start({ x: b.x + b.width / 2, y: b.y + 5 })
    drag.move({ x: child.x + child.width / 2, y: child.y + 5 })
    expect(drag.preview.value!.blocked).toBeTruthy()
    expect(drag.end()).toBeNull()
    expect(committed).toHaveLength(0)
  })
})

describe('建依赖', () => {
  it('从依赖点拖到另一条上，发 LINK 命令', () => {
    const h = harness()
    const b = h.bar(1000)
    const target = h.bar(1002)
    // 依赖点在条右端外侧 8 像素
    h.drag.start({ x: b.x + b.width + 8, y: b.y + ROW_HEIGHT / 2 })
    expect(h.drag.mode.value).toBe('LINKING')
    h.drag.move({ x: target.x + target.width / 2, y: target.y + 5 })
    const cmd = h.drag.end() as Extract<DragCommand, { kind: 'LINK' }>
    expect(cmd.kind).toBe('LINK')
    expect(cmd.predecessorPk).toBe(1000)
    expect(cmd.successorPk).toBe(1002)
  })

  it('线松在空白处：不发命令', () => {
    const h = harness()
    const b = h.bar(1000)
    h.drag.start({ x: b.x + b.width + 8, y: b.y + ROW_HEIGHT / 2 })
    h.drag.move({ x: b.x - 200, y: b.y + 5 })
    expect(h.drag.end()).toBeNull()
    expect(h.committed).toHaveLength(0)
  })
})

describe('锁定与取消', () => {
  it('时间锁定的任务拖不动，并给出原因', () => {
    const h = harness({ timeLocked: true })
    const b = h.bar(1000)
    h.drag.start({ x: b.x + b.width / 2, y: b.y + 5 })
    expect(h.drag.preview.value!.blocked).toContain('锁定')
    expect(h.drag.end()).toBeNull()
    expect(h.committed).toHaveLength(0)
  })

  it('Esc 取消：状态回到 IDLE，不发命令', () => {
    const h = harness()
    const b = h.bar(1000)
    h.drag.start({ x: b.x + b.width / 2, y: b.y + 5 })
    h.drag.move({ x: b.x + b.width / 2 + PIXELS_PER_HOUR, y: b.y + 5 })
    h.drag.cancel()
    expect(h.drag.mode.value).toBe('IDLE')
    expect(h.drag.preview.value).toBeNull()
    expect(h.committed).toHaveLength(0)
  })
})
