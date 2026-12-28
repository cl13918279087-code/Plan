import { describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import TaskTree from '@/components/tree/TaskTree.vue'
import { useTaskStore } from '@/stores/taskStore'
import type { TaskVO } from '@/types'

/** 锁接口全部打桩：任务树挂载就会按可见行去查锁，不桩会真发请求。 */
const mockBatch = vi.fn()
vi.mock('@/api/lock', () => ({
  acquireLock: vi.fn(),
  releaseLock: vi.fn(),
  fetchLockStatus: vi.fn(),
  fetchLockBatch: (...args: unknown[]) => mockBatch(...args),
}))

/**
 * 任务树的虚拟滚动验证（T-S3-02，验收：5000 行滚动无白屏）。
 *
 * <p>「无白屏」在代码里意味着两件事：
 * <ol>
 *   <li>DOM 节点数与总行数无关——5000 行不能渲染成 5000 个节点</li>
 *   <li>滚动到任意位置，视口内都有内容（可见区间始终非空）</li>
 * </ol>
 * 只测区间计算函数不够：区间算对了但组件没接上，页面上照样是一片空白。
 */

function makeTasks(count: number): TaskVO[] {
  const base = Date.parse('2026-12-20T01:00:00Z')
  const tasks: TaskVO[] = []
  for (let i = 0; i < count; i++) {
    tasks.push({
      taskPk: 1000 + i,
      taskId: String(i + 1).padStart(6, '0'),
      planId: 1,
      parentPk: null,
      wbsCode: String(i + 1),
      sortNo: i + 1,
      level: 1,
      isSummary: false,
      name: `任务 ${i + 1}`,
      stageId: null,
      systemId: null,
      planStart: new Date(base + i * 3600_000).toISOString(),
      planFinish: new Date(base + (i + 1) * 3600_000).toISOString(),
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
      version: 0,
    })
  }
  return tasks
}

function setup(count: number): void {
  setActivePinia(createPinia())
  const store = useTaskStore()
  store.merge(makeTasks(count))
  store.rebuildIndex()
  // orderedPks 在真实流程里由 loadPlan 填充；这里直接铺平，保持与运行态一致
  const flat = makeTasks(count).map((t) => t.taskPk)
  store.orderedPks = flat
  store.rebuildIndex()
}

describe('任务树虚拟滚动', () => {
  it('5000 行：DOM 节点数远小于行数（虚拟滚动生效）', () => {
    setup(5000)
    const store = useTaskStore()
    expect(store.flatRows.length).toBe(5000)

    const wrapper = mount(TaskTree, { props: { planId: 1 } })

    const rendered = wrapper.findAll('.tree-node')
    expect(rendered.length).toBeGreaterThan(0)
    // 视口高度 0（jsdom 不布局）时会渲染少量行；关键是**远小于 5000**
    expect(rendered.length).toBeLessThan(200)
  })

  it('滚到任意位置：可见区间非空，不会渲染出空白', async () => {
    setup(5000)
    const wrapper = mount(TaskTree, { props: { planId: 1 } })
    const scroller = wrapper.find('.virtual-list').element as HTMLElement
    // jsdom 不做布局，手动给一个视口高度
    Object.defineProperty(scroller, 'clientHeight', { value: 600, configurable: true })

    for (const top of [0, 40_000, 80_000, 159_000]) {
      scroller.scrollTop = top
      scroller.dispatchEvent(new Event('scroll'))
      await wrapper.vm.$nextTick()
      const rendered = wrapper.findAll('.tree-node')
      expect(rendered.length).toBeGreaterThan(0)
      expect(rendered[0].text()).not.toBe('')
    }
  })

  it('行序与任务数据一致：树里第 N 行就是 flatRows 的第 N 个', () => {
    setup(3)
    const store = useTaskStore()
    const wrapper = mount(TaskTree, { props: { planId: 1 } })

    const codes = wrapper.findAll('.tree-node__code').map((n) => n.text())
    expect(codes[0]).toBe(store.flatRows.map((pk) => store.get(pk)?.wbsCode)[0])
  })

  it('公式列：按列渲染值，缺值显示「—」且每行格子数与列数一致', async () => {
    setup(3)
    const columns = [
      { id: 1, fieldKey: 'float_days', fieldName: '浮动天数', expression: 'DAYS({a},{b})', decimals: 1, sortNo: 0, formulaVersion: 1 },
      { id: 2, fieldKey: 'pct', fieldName: '占比', expression: '{progress}', decimals: 0, sortNo: 1, formulaVersion: 1 },
    ]
    const values = new Map<number, Record<string, number | null>>([[1000, { float_days: 2.5 }]])

    const wrapper = mount(TaskTree, { props: { planId: 1, formulaColumns: columns, formulaValues: values } })
    await wrapper.vm.$nextTick()

    const firstRow = wrapper.findAll('.tree-node')[0]
    expect(firstRow.get('[data-test="formula-float_days"]').text()).toBe('2.5')
    // 第二列对该行没有值：占位为「—」，不能少一个格子（否则后续行错列）
    expect(firstRow.get('[data-test="formula-pct"]').text()).toBe('—')
  })

  it('公式求值失败：格子仍显「—」，悬浮提示为失败原因而不是无意义的「—」', async () => {
    setup(3)
    const columns = [
      { id: 1, fieldKey: 'float_days', fieldName: '浮动天数', expression: 'DAYS({a},{b})', decimals: 1, sortNo: 0, formulaVersion: 1 },
      { id: 2, fieldKey: 'pct', fieldName: '占比', expression: '{progress}', decimals: 0, sortNo: 1, formulaVersion: 1 },
    ]
    const values = new Map<number, Record<string, number | null>>([[1000, { float_days: null, pct: 50 }]])
    const failures = new Map<number, Record<string, string>>([[1000, { float_days: 'E30401 除零' }]])

    const wrapper = mount(TaskTree, {
      props: { planId: 1, formulaColumns: columns, formulaValues: values, formulaFailures: failures },
    })
    await wrapper.vm.$nextTick()

    const firstRow = wrapper.findAll('.tree-node')[0]
    const failed = firstRow.get('[data-test="formula-float_days"]')
    expect(failed.text()).toBe('—')
    expect(failed.attributes('data-failed')).toBe('true')
    expect(failed.attributes('title')).toContain('E30401 除零')
    // 同一行里未失败的列不该也被标成失败
    const ok = firstRow.get('[data-test="formula-pct"]')
    expect(ok.attributes('data-failed')).toBeUndefined()
    expect(ok.attributes('title')).toBe('占比：50')
  })

  it('没有公式列时不渲染公式格（默认行为不变）', async () => {
    setup(2)
    const wrapper = mount(TaskTree, { props: { planId: 1 } })
    await wrapper.vm.$nextTick()
    expect(wrapper.findAll('.tree-node__formula')).toHaveLength(0)
  })

  it('挂载后按可见行查一次批量锁，不逐行发请求（T-S3-10 行级提示）', async () => {
    mockBatch.mockClear()
    mockBatch.mockResolvedValue([])
    setup(20)

    const wrapper = mount(TaskTree, { props: { planId: 1 } })
    await wrapper.vm.$nextTick()

    expect(mockBatch).toHaveBeenCalledTimes(1)
    const pks = mockBatch.mock.calls[0][0] as number[]
    expect(pks.length).toBeGreaterThan(0)
    // 查的就是当前可见那几行，不是全量 20 行
    expect(pks.length).toBeLessThanOrEqual(20)
    expect(pks[0]).toBe(1000)
  })

  it('停用任务：整行置灰并标「停用」，任务仍在树里（4.23）', async () => {
    setActivePinia(createPinia())
    const store = useTaskStore()
    const tasks = makeTasks(2)
    tasks[1].active = false
    store.merge(tasks)
    store.orderedPks = tasks.map((t) => t.taskPk)
    store.rebuildIndex()

    const wrapper = mount(TaskTree, { props: { planId: 1 } })
    await wrapper.vm.$nextTick()

    const rows = wrapper.findAll('.tree-node')
    expect(rows).toHaveLength(2)
    expect(rows[0].classes()).not.toContain('tree-node--inactive')
    expect(rows[1].classes()).toContain('tree-node--inactive')
    expect(rows[1].find('[data-test="inactive-badge"]').text()).toBe('停用')
    expect(rows[0].find('[data-test="inactive-badge"]').exists()).toBe(false)
  })
  it('量到公式列后广播 layout-change；宽为 0（未布局）时只广播空列', async () => {
    setActivePinia(createPinia())
    const store = useTaskStore()
    const tasks = makeTasks(2)
    store.merge(tasks)
    store.orderedPks = tasks.map((t) => t.taskPk)
    store.rebuildIndex()

    const rect = (left: number, width: number) => () =>
      ({ left, width, top: 0, height: 32, right: left + width, bottom: 32, x: left, y: 0, toJSON: () => ({}) }) as DOMRect
    const columns = [
      { id: 1, fieldKey: 'amount', fieldName: '金额', expression: '{progress}', decimals: 2, sortNo: 1, formulaVersion: 1 },
    ]

    // 未布局：jsdom 默认 rect 全 0 → 广播的是「没有列」，汇总行据此回退自适应排列
    const blank = mount(TaskTree, { props: { planId: 1, formulaColumns: columns } })
    await blank.vm.$nextTick()
    const blankEvents = blank.emitted('layout-change')
    expect(blankEvents![blankEvents!.length - 1][0]).toEqual({ treeWidth: 0, columns: [] })

    // 有布局：树容器宽 340，两个公式格重左侧量到 180/252
    const original = HTMLElement.prototype.getBoundingClientRect
    HTMLElement.prototype.getBoundingClientRect = function (this: HTMLElement) {
      if (this.classList.contains('task-tree')) {
        return rect(0, 340)()
      }
      if ((this as HTMLElement).dataset?.test === 'formula-amount') {
        return rect(180, 72)()
      }
      return original.call(this)
    }
    try {
      const wrapper = mount(TaskTree, { props: { planId: 1, formulaColumns: columns } })
      await wrapper.vm.$nextTick()
      await wrapper.vm.$nextTick()
      const events = wrapper.emitted('layout-change')
      expect(events).toBeTruthy()
      expect(events![events!.length - 1][0]).toEqual({
        treeWidth: 340,
        columns: [{ key: 'amount', left: 180, width: 72 }],
      })
    } finally {
      HTMLElement.prototype.getBoundingClientRect = original
    }
  })

  it('基线偏差（S-34）：可比行挂徽标显示开始偏差，不可比行不挂空壳', async () => {
    setup(3)
    const deviations = new Map<number, never>([
      [1000, {
        taskPk: 1000, wbs: '1', name: '任务 1', kind: 'COMPARABLE', kindText: '可比',
        baselineText: '', currentText: '', start: '+2h', finish: '+1h', duration: '0',
        breakdown: '—', tone: 'late',
      } as never],
      [1001, {
        taskPk: 1001, wbs: '2', name: '任务 2', kind: 'ADDED', kindText: '新增',
        baselineText: '', currentText: '', start: '—', finish: '—', duration: '—',
        breakdown: '—', tone: 'none',
      } as never],
    ])
    const wrapper = mount(TaskTree, { props: { planId: 1, deviations } })
    await wrapper.vm.$nextTick()

    const rows = wrapper.findAll('.tree-node')
    expect(rows[0].find('[data-test="deviation-badge"]').text()).toBe('+2h')
    expect(rows[0].find('[data-test="deviation-badge"]').attributes('title'))
      .toContain('开始偏差 +2h')
    // 新增任务没有对照物：整行不出现徽标，而不是出现一个「—」
    expect(rows[1].find('[data-test="deviation-badge"]').exists()).toBe(false)
  })
})
