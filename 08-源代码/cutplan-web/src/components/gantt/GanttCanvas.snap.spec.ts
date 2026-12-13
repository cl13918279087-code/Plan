import { describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import GanttCanvas from '@/components/gantt/GanttCanvas.vue'
import { useGanttStore } from '@/stores/ganttStore'
import { useTaskStore } from '@/stores/taskStore'
import type { DragCommand } from './useDrag'

/**
 * 拖拽吸附的集成验证（T-S3-08，验收：L5 吸附 15 分钟，Alt 取消吸附）。
 *
 * <p>为什么要在组件层测而不是只测 `snap.ts`：吸附值必须真的从**当前档位**
 * 流到状态机里。纯函数测得再绿，只要画布传了写死的常量，用户看到的行为还是错的。
 */

/** 铺两个任务：1000 从 T0 起 1 小时，1001 紧随其后。 */
const T0 = Date.parse('2026-12-20T00:00:00Z')

function seed(): void {
  setActivePinia(createPinia())
  const taskStore = useTaskStore()
  const rows = [0, 1].map((i) => ({
    taskPk: 1000 + i,
    taskId: String(1000 + i),
    planId: 1,
    parentPk: null,
    wbsCode: String(i + 1),
    sortNo: i + 1,
    level: 1,
    isSummary: false,
    name: `任务${1000 + i}`,
    stageId: null,
    systemId: null,
    planStart: new Date(T0 + i * 3_600_000).toISOString(),
    planFinish: new Date(T0 + (i + 1) * 3_600_000).toISOString(),
    durationMinutes: 60,
    calendarId: null,
    isMilestone: false,
    timeLocked: false,
    constraintType: 'ASAP',
    constraintDate: null,
    status: 'NOT_STARTED',
    progress: 0,
    ownerId: null,
    executorIds: [],
    version: 3,
  }))
  taskStore.merge(rows)
  taskStore.orderedPks = rows.map(r => r.taskPk)
  taskStore.rebuildIndex()

  const ganttStore = useGanttStore()
  ganttStore.viewStart = T0
  ganttStore.viewEnd = T0 + 24 * 3_600_000
  // L5：120 像素/小时，吸附 15 分钟（设计 §9.4）
  ganttStore.setScale('L5')
}

function fakeContext() {
  const ctx: Record<string, unknown> = {}
  for (const name of ['save', 'restore', 'beginPath', 'closePath', 'moveTo', 'lineTo',
    'stroke', 'fill', 'fillRect', 'clearRect', 'fillText', 'strokeRect', 'arc',
    'setLineDash', 'translate', 'setTransform', 'quadraticCurveTo', 'bezierCurveTo',
    'clip', 'rect']) {
    ctx[name] = () => undefined
  }
  ctx.measureText = (text: string) => ({ width: text.length * 6 })
  return ctx as unknown as CanvasRenderingContext2D
}

async function mountCanvas() {
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext')
    .mockImplementation(() => fakeContext())
  const wrapper = mount(GanttCanvas, { props: { planId: 1 } })
  await wrapper.vm.$nextTick()
  return wrapper
}

/**
 * 从画布真实布局里取条的位置。
 *
 * <p>不写死坐标：视窗进来时会按容器宽度重新对中，条的 x 会偏移几百像素，
 * 写死坐标的测试只在某个容器宽度下成立。
 */
function barOf(wrapper: ReturnType<typeof mount>, pk: number): { x: number; width: number } {
  const layout = (wrapper.vm as unknown as {
    layout: { byPk: Map<number, { x: number; width: number }> }
  }).layout
  const bar = layout.byPk.get(pk)
  if (!bar) {
    throw new Error(`布局里没有 ${pk}`)
  }
  return bar
}

/** 抗住 window 上的监听：在 scroller 上按下，再在 window 上移动/松开。 */
async function dragBar(wrapper: ReturnType<typeof mount>, pk: number,
                       dx: number, altKey = false, edge: 'START' | 'END' = 'END'): Promise<void> {
  const bar = barOf(wrapper, pk)
  const startX = edge === 'END' ? bar.x + bar.width - 2 : bar.x + 2
  const scroller = wrapper.find('.gantt__scroll')
  await scroller.trigger('mousedown', { button: 0, clientX: startX, clientY: 14, altKey })
  window.dispatchEvent(new MouseEvent('mousemove',
    { clientX: startX + dx, clientY: 14, altKey }))
  window.dispatchEvent(new MouseEvent('mouseup', { clientX: startX + dx, clientY: 14 }))
  await wrapper.vm.$nextTick()
}

function lastCommand(wrapper: ReturnType<typeof mount>): DragCommand {
  const events = wrapper.emitted('drag-command') ?? []
  expect(events).not.toHaveLength(0)
  return events[events.length - 1][0] as DragCommand
}

describe('拖拽吸附（L5 / Alt）', () => {
  it('L5 拖右边缘 +10 分钟，落点吸附到 15 分钟', async () => {
    seed()
    const wrapper = await mountCanvas()
    // 拖 20px：L5 是 120px/小时，即 10 分钟，吸附成 15 分钟
    await dragBar(wrapper, 1000, 20)

    const cmd = lastCommand(wrapper)
    expect(cmd.kind).toBe('RESCHEDULE')
    if (cmd.kind !== 'RESCHEDULE') {
      return
    }
    // 原完成时间 +1h，拖 10 分钟后吸附成 +1h15m
    expect(cmd.planFinish).toBe(T0 + 3_600_000 + 15 * 60_000)
  })

  it('按住 Alt 走精确模式：同样拖 10 分钟，落点就是 10 分钟', async () => {
    seed()
    const wrapper = await mountCanvas()
    await dragBar(wrapper, 1000, 20, true)

    const cmd = lastCommand(wrapper)
    if (cmd.kind !== 'RESCHEDULE') {
      throw new Error('期望 RESCHEDULE')
    }
    expect(cmd.planFinish).toBe(T0 + 3_600_000 + 10 * 60_000)
  })

  it('吸附粒度跟档位走：切到 L4（1 小时）后，6 分钟的拖动被吸附掉、不发命令', async () => {
    seed()
    const wrapper = await mountCanvas()
    useGanttStore().setScale('L4')
    await wrapper.vm.$nextTick()
    // L4 = 40 像素/小时：4px 只有 6 分钟，远小于 1 小时格
    await dragBar(wrapper, 1000, 4)

    // 吸附回原值 => 状态机认定「值没变」=> 不发命令（避免白跑一次预览与重算）
    expect(wrapper.emitted('drag-command')).toBeUndefined()
  })

  it('同一档位下拖过半格才生效：L4 拖 24 分钟仍吸附回原值，拖 36 分钟才前进 1 小时', async () => {
    seed()
    const wrapper = await mountCanvas()
    useGanttStore().setScale('L4')
    await wrapper.vm.$nextTick()
    // 40px/小时 => 24 分钟 = 16px，36 分钟 = 24px
    await dragBar(wrapper, 1000, 16)
    expect(wrapper.emitted('drag-command')).toBeUndefined()

    await dragBar(wrapper, 1000, 24)
    const cmd = lastCommand(wrapper)
    if (cmd.kind !== 'RESCHEDULE') {
      throw new Error('期望 RESCHEDULE')
    }
    expect(cmd.planFinish).toBe(T0 + 2 * 3_600_000)
  })

  it('拖拽结束后 window 上的监听已摘除，不会重复发命令', async () => {
    seed()
    const wrapper = await mountCanvas()
    await dragBar(wrapper, 1000, 20)
    const count = (wrapper.emitted('drag-command') ?? []).length

    window.dispatchEvent(new MouseEvent('mousemove', { clientX: 400, clientY: 14 }))
    window.dispatchEvent(new MouseEvent('mouseup', { clientX: 400, clientY: 14 }))
    await wrapper.vm.$nextTick()

    expect((wrapper.emitted('drag-command') ?? []).length).toBe(count)
  })
})