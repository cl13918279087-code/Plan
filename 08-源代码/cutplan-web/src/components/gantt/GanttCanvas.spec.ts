import { describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import GanttCanvas from '@/components/gantt/GanttCanvas.vue'
import { useGanttStore } from '@/stores/ganttStore'
import { useTaskStore } from '@/stores/taskStore'
import { computeLayout, hitTest, type LayoutTask } from '@/utils/layout'
import { drawInteraction, type Canvas2D } from './draw'
import { drawBars } from './BarRenderer'

/**
 * 甘特画布验证（T-S3-03，验收：1000 任务渲染 <3s，仅重绘交互层 <1ms）。
 *
 * <p>两条性能指标都用**真实的绘制函数 + 计数用的假画布**来量：
 * jsdom 没有 canvas 实现，用真画布量的数才有意义，而假画布正好能回答
 * 「这一层到底画了多少东西」——重绘次数比耗时更能说明分层是否生效。
 */

/**
 * 计数用的假画布上下文：只统计调用，不真的画。
 */
const calls = vi.hoisted(() => ({
  background: 0,
  bars: 0,
  dependencies: 0,
  interaction: 0,
}))

// 模块级 mock：必须在组件被导入前生效（vi.doMock 只对后续的动态导入生效）
vi.mock('./draw', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./draw')>()
  return {
    ...actual,
    drawBackground: (...args: Parameters<typeof actual.drawBackground>) => {
      calls.background++
      return actual.drawBackground(...args)
    },
    drawInteraction: (...args: Parameters<typeof actual.drawInteraction>) => {
      calls.interaction++
      return actual.drawInteraction(...args)
    },
  }
})

// 依赖层在 T-S3-06 迁到了 DependencyLayer.ts，计数要挂在新模块上
vi.mock('./DependencyLayer', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./DependencyLayer')>()
  return {
    ...actual,
    drawDependencies: (...args: Parameters<typeof actual.drawDependencies>) => {
      calls.dependencies++
      return actual.drawDependencies(...args)
    },
  }
})

vi.mock('./BarRenderer', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./BarRenderer')>()
  return {
    ...actual,
    drawBars: (...args: Parameters<typeof actual.drawBars>) => {
      calls.bars++
      return actual.drawBars(...args)
    },
  }
})

function fakeContext(): Canvas2D & { calls: number } {
  const ctx = {
    calls: 0,
    save() { ctx.calls++ },
    restore() { ctx.calls++ },
    beginPath() { ctx.calls++ },
    closePath() { ctx.calls++ },
    moveTo() { ctx.calls++ },
    lineTo() { ctx.calls++ },
    stroke() { ctx.calls++ },
    fill() { ctx.calls++ },
    fillRect() { ctx.calls++ },
    clearRect() { ctx.calls++ },
    fillText() { ctx.calls++ },
    strokeRect() { ctx.calls++ },
    measureText(text: string) { return { width: text.length * 6 } },
    arc() { ctx.calls++ },
    setLineDash() { ctx.calls++ },
    translate() { ctx.calls++ },
    setTransform() { ctx.calls++ },
    fillStyle: '',
    strokeStyle: '',
    lineWidth: 1,
    font: '',
    textBaseline: 'middle',
  }
  return ctx as unknown as Canvas2D & { calls: number }
}

function makeTasks(count: number): LayoutTask[] {
  const base = Date.parse('2026-12-20T01:00:00Z')
  const tasks: LayoutTask[] = []
  for (let i = 0; i < count; i++) {
    tasks.push({
      pk: 1000 + i,
      start: base + i * 3600_000,
      finish: base + (i + 1) * 3600_000,
      isSummary: false,
      isMilestone: i % 20 === 0,
      progress: i % 3 === 0 ? 50 : 0,
      timeLocked: i % 7 === 0,
      hasConflict: i % 11 === 0,
    })
  }
  return tasks
}

/** 铺 1000 个任务进 store。 */
function seedStore(count: number): void {
  setActivePinia(createPinia())
  const taskStore = useTaskStore()
  const tasks = makeTasks(count).map((t) => ({
    taskPk: t.pk,
    taskId: String(t.pk).padStart(6, '0'),
    planId: 1,
    parentPk: null,
    wbsCode: String(t.pk),
    sortNo: t.pk,
    level: 1,
    isSummary: t.isSummary,
    name: `任务 ${t.pk}`,
    stageId: null,
    systemId: null,
    planStart: new Date(t.start as number).toISOString(),
    planFinish: new Date(t.finish as number).toISOString(),
    durationMinutes: 60,
    calendarId: null,
    isMilestone: t.isMilestone,
    timeLocked: t.timeLocked,
    constraintType: 'ASAP',
    constraintDate: null,
    status: 'NOT_STARTED',
    progress: t.progress,
    ownerId: null,
    executorIds: [],
    version: 0,
  }))
  taskStore.merge(tasks)
  taskStore.orderedPks = tasks.map((t) => t.taskPk)
  taskStore.rebuildIndex()
}

describe('甘特布局与绘制', () => {
  it('1000 任务的布局计算：远低于 3 秒预算', () => {
    const tasks = makeTasks(1000)
    const begin = performance.now()
    const result = computeLayout({
      tasks,
      rowHeight: 28,
      originTime: Date.parse('2026-12-20T00:00:00Z'),
      pixelsPerHour: 12,
    })
    const cost = performance.now() - begin

    expect(result.bars).toHaveLength(1000)
    expect(result.totalHeight).toBe(1000 * 28)
    expect(cost).toBeLessThan(3000)
  })

  it('只画可见区间：条层绘制次数与可见行数成正比，而不是总行数', () => {
    const layout = computeLayout({
      tasks: makeTasks(1000),
      rowHeight: 28,
      originTime: Date.parse('2026-12-20T00:00:00Z'),
      pixelsPerHour: 12,
    })
    const ctx = fakeContext()

    drawBars(ctx, layout.bars, {
      width: 1200,
      height: 600,
      scrollTop: 0,
      rowHeight: 28,
      startRow: 0,
      endRow: 40,
      offsetX: 0,
    })

    // 41 行 × 最多 3 次绘制（条 + 进度 + 角标/锁标记）
    expect(ctx.calls).toBeLessThan(200)
  })

  it('交互层重绘 < 1ms（鼠标移动只重绘这一层的前提）', () => {
    const layout = computeLayout({
      tasks: makeTasks(1000),
      rowHeight: 28,
      originTime: Date.parse('2026-12-20T00:00:00Z'),
      pixelsPerHour: 12,
    })
    const ctx = fakeContext()
    const begin = performance.now()
    for (let i = 0; i < 20; i++) {
      drawInteraction(ctx, {
        width: 1200,
        height: 600,
        selectedPk: 1001,
        hoverPk: 1002,
        dragPreview: null,
        scrollTop: 0,
        rowHeight: 28,
        offsetX: 0,
        byPk: layout.byPk,
      })
    }
    const perCall = (performance.now() - begin) / 20

    expect(perCall).toBeLessThan(1)
  })

  it('命中测试：条身/边缘/行 三分法', () => {
    const layout = computeLayout({
      tasks: makeTasks(3),
      rowHeight: 28,
      originTime: Date.parse('2026-12-20T00:00:00Z'),
      pixelsPerHour: 12,
    })
    const rows = [1000, 1001, 1002]
    const bar = layout.byPk.get(1000) as { x: number; width: number }

    expect(hitTest(bar.x + 1, 5, 28, rows, layout.byPk).edge).toBe('START')
    expect(hitTest(bar.x + bar.width / 2, 5, 28, rows, layout.byPk).edge).toBe('BODY')
    expect(hitTest(bar.x + bar.width - 1, 5, 28, rows, layout.byPk).edge).toBe('END')
    // 落在行上但不在条上
    expect(hitTest(bar.x - 50, 5, 28, rows, layout.byPk).type).toBe('row')
    // 超出所有行
    expect(hitTest(0, 5000, 28, rows, layout.byPk).type).toBe('none')
  })
})

describe('甘特画布分层', () => {
  it('鼠标移动只重绘交互层：条层与依赖层不动', async () => {
    seedStore(100)
    // jsdom 没有 canvas 实现：补一个假上下文，让绘制流程能跑起来
    vi.spyOn(HTMLCanvasElement.prototype, 'getContext')
      .mockImplementation(() => fakeContext() as unknown as CanvasRenderingContext2D)

    // 视窗左边界对齐到任务起点，鼠标才能落在条上（否则命中的是「行」而不是「条」）
    const ganttStore = useGanttStore()
    ganttStore.viewStart = Date.parse('2026-12-20T00:00:00Z')
    ganttStore.viewEnd = Date.parse('2026-12-21T00:00:00Z')

    const wrapper = mount(GanttCanvas, { props: { planId: 1 } })
    await wrapper.vm.$nextTick()

    const before = { ...calls }
    // 第 2 行的条起点 = 1 小时 × 12 像素/小时 = 12px，宽 12px → x=30 落在条身
    await wrapper.trigger('mousemove', { clientX: 30, clientY: 30 })
    await wrapper.vm.$nextTick()

    expect(calls.interaction).toBeGreaterThan(before.interaction)
    expect(calls.bars).toBe(before.bars)
    expect(calls.dependencies).toBe(before.dependencies)

    vi.restoreAllMocks()
  })

  it('切换缩放档位会重算布局（像素密度变了，条的位置跟着变）', async () => {
    seedStore(50)
    vi.spyOn(HTMLCanvasElement.prototype, 'getContext')
      .mockImplementation(() => fakeContext() as unknown as CanvasRenderingContext2D)

    const wrapper = mount(GanttCanvas, { props: { planId: 1 } })
    await wrapper.vm.$nextTick()
    const before = (wrapper.vm as unknown as { layout: { originTime: number } }).layout.originTime

    const ganttStore = useGanttStore()
    ganttStore.setScale('L5')
    await wrapper.vm.$nextTick()

    const after = (wrapper.vm as unknown as { layout: { originTime: number } }).layout.originTime
    expect(after).not.toBe(before)
    vi.restoreAllMocks()
  })
})

describe('任务条单击接线（T-S3-09）', () => {
  /** 挂一个画布：jsdom 没有 canvas 实现，补个假上下文让绘制跑得起来。 */
  async function mountCanvas() {
    seedStore(50)
    vi.spyOn(HTMLCanvasElement.prototype, 'getContext')
      .mockImplementation(() => fakeContext() as unknown as CanvasRenderingContext2D)

    // 视窗左边界对齐到任务起点：条的位置 = (任务起点 - 视窗起点) × 12 像素/小时
    const ganttStore = useGanttStore()
    ganttStore.viewStart = Date.parse('2026-12-20T00:00:00Z')
    ganttStore.viewEnd = Date.parse('2026-12-21T00:00:00Z')

    const wrapper = mount(GanttCanvas, { props: { planId: 1 } })
    await wrapper.vm.$nextTick()
    return wrapper
  }

  it('单击任务条触发 task-click（父级据此打开编辑抽屉）', async () => {
    const wrapper = await mountCanvas()
    const scroller = wrapper.find('.gantt__scroll')

    // 第 2 行（pk 1001）：起点 = 1 小时 × 12 像素/小时 = 24px，宽 12px → x=30 落在条身
    await scroller.trigger('mousedown', { clientX: 30, clientY: 40 })
    await scroller.trigger('click', { clientX: 30, clientY: 40 })

    const emitted = wrapper.emitted('task-click')
    expect(emitted).toBeTruthy()
    expect(emitted?.[0][0]).toBe(1001)

    // 收尾：拖拽的 window 监听挂在 window 上，不撤会漏到后面的用例
    window.dispatchEvent(new MouseEvent('mouseup'))
    vi.restoreAllMocks()
  })

  it('拖过之后松手不再触发 task-click（否则拖完会误开抽屉）', async () => {
    const wrapper = await mountCanvas()
    const scroller = wrapper.find('.gantt__scroll')

    await scroller.trigger('mousedown', { clientX: 30, clientY: 40 })
    window.dispatchEvent(new MouseEvent('mousemove', { clientX: 90, clientY: 40 }))
    await scroller.trigger('click', { clientX: 90, clientY: 40 })

    expect(wrapper.emitted('task-click')).toBeFalsy()

    window.dispatchEvent(new MouseEvent('mouseup'))
    vi.restoreAllMocks()
  })
})
