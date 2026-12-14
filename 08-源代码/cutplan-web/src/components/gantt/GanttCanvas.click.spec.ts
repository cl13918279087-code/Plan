import { describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import GanttCanvas from '@/components/gantt/GanttCanvas.vue'
import { useGanttStore } from '@/stores/ganttStore'
import { useTaskStore } from '@/stores/taskStore'

/**
 * 单击任务条打开编辑抽屉的接线（T-S3-09）。
 *
 * <p>要证明两件事：没拖动就是单击（发 task-click），拖过就不是单击
 * （只发 drag-command）——浏览器在拖拽松手后照样会派发 click，
 * 只看 click 事件本身会把「拖完」误判成「点了」。
 */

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

describe('单击任务条（打开抽屉）', () => {
  it('条身按下后原地松开：发出 task-click 且参数是任务主键', async () => {
    seed()
    const wrapper = await mountCanvas()
    const bar = barOf(wrapper, 1000)
    const x = bar.x + bar.width / 2

    const scroller = wrapper.find('.gantt__scroll')
    await scroller.trigger('mousedown', { button: 0, clientX: x, clientY: 14 })
    window.dispatchEvent(new MouseEvent('mouseup', { clientX: x, clientY: 14 }))
    await scroller.trigger('click', { clientX: x, clientY: 14 })

    const clicks = wrapper.emitted('task-click')
    expect(clicks).toBeTruthy()
    expect(clicks?.[0][0]).toBe(1000)
  })

  it('拖过再松手：只有 drag-command，没有 task-click', async () => {
    seed()
    const wrapper = await mountCanvas()
    const bar = barOf(wrapper, 1000)
    const x = bar.x + bar.width - 2

    const scroller = wrapper.find('.gantt__scroll')
    await scroller.trigger('mousedown', { button: 0, clientX: x, clientY: 14 })
    window.dispatchEvent(new MouseEvent('mousemove', { clientX: x + 40, clientY: 14 }))
    window.dispatchEvent(new MouseEvent('mouseup', { clientX: x + 40, clientY: 14 }))
    // 浏览器在拖拽松手后仍会派发 click，这正是要挡住的那一次
    await scroller.trigger('click', { clientX: x + 40, clientY: 14 })

    expect(wrapper.emitted('task-click')).toBeFalsy()
  })

  it('点空白行：没有 task-click（只有命中条身才算）', async () => {
    seed()
    const wrapper = await mountCanvas()
    const bar = barOf(wrapper, 1000)
    // 条右侧很远的位置：同一行内但没有条
    const x = bar.x + bar.width + 400

    const scroller = wrapper.find('.gantt__scroll')
    await scroller.trigger('mousedown', { button: 0, clientX: x, clientY: 14 })
    await scroller.trigger('click', { clientX: x, clientY: 14 })

    expect(wrapper.emitted('task-click')).toBeFalsy()
  })
})
