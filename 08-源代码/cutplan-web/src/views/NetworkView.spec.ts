import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import NetworkView from '@/views/NetworkView.vue'
import type { TaskVO } from '@/types'

/**
 * 网络图视图（S-23）。
 *
 * <p>钉住：任务+依赖各取一次、依赖取数失败仍画节点只给提示、关键节点/关键边标红、
 * 聚合提示、加载失败不白屏。
 */

const api = vi.hoisted(() => ({ fetchPlanTasks: vi.fn(), fetchGantt: vi.fn() }))
vi.mock('@/api/task', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/task')>()
  return { ...actual, fetchPlanTasks: api.fetchPlanTasks, fetchGantt: api.fetchGantt }
})

const push = vi.fn()
vi.mock('vue-router', () => ({ useRouter: () => ({ push }) }))

function task(pk: number, extra: Partial<TaskVO> = {}): TaskVO {
  return {
    taskPk: pk, taskId: `T-${pk}`, planId: 1, parentPk: null, wbsCode: `${pk}`,
    sortNo: pk, level: 1, isSummary: false, name: `任务${pk}`, stageId: null, systemId: null,
    planStart: '2026-12-01T00:00:00+08:00', planFinish: '2026-12-02T00:00:00+08:00',
    durationMinutes: 60, calendarId: null, isMilestone: false, timeLocked: false,
    constraintType: 'ASAP', constraintDate: null, status: 'NOT_STARTED', progress: 0,
    ownerId: null, executorIds: [], version: 0, ...extra,
  }
}

function window(dependencies: Array<{ predecessorId: number; successorId: number; isCritical?: boolean }>) {
  return {
    tasks: [],
    dependencies: dependencies.map((d, i) => ({ depId: i + 1, depType: 'FS', lagMinutes: 0, ...d })),
  }
}

async function mountView(planId = '7') {
  const wrapper = mount(NetworkView, { props: { planId } })
  await flushPromises()
  return wrapper
}

beforeEach(() => {
  setActivePinia(createPinia())
  api.fetchPlanTasks.mockReset()
  api.fetchGantt.mockReset()
  push.mockReset()
})

describe('NetworkView', () => {
  it('取任务与依赖并渲染节点和连线，关键标红', async () => {
    api.fetchPlanTasks.mockResolvedValue([task(1, { isCritical: true }), task(2)])
    api.fetchGantt.mockResolvedValue(window([{ predecessorId: 1, successorId: 2, isCritical: true }]))
    const wrapper = await mountView()
    expect(api.fetchPlanTasks).toHaveBeenCalledWith(7)
    expect(api.fetchGantt).toHaveBeenCalledTimes(1)
    expect(wrapper.findAll('[data-test="node-critical"]')).toHaveLength(1)
    expect(wrapper.findAll('[data-test="node"]')).toHaveLength(1)
    expect(wrapper.findAll('[data-test="edge"]')).toHaveLength(1)
    expect(wrapper.find('[data-test="edge"]').classes()).toContain('net-edge--critical')
    expect(wrapper.find('[data-test="node-count"]').text()).toContain('节点 2')
  })

  it('依赖取数失败仍画节点，只提示依赖未加载', async () => {
    api.fetchPlanTasks.mockResolvedValue([task(1), task(2)])
    api.fetchGantt.mockRejectedValue(new Error('网关超时'))
    const wrapper = await mountView()
    expect(wrapper.findAll('[data-test="node"]')).toHaveLength(2)
    expect(wrapper.find('[data-test="dep-warning"]').text()).toContain('网关超时')
    expect(wrapper.find('[data-test="error"]').exists()).toBe(false)
  })

  it('忽略晚到/越界依赖端点', async () => {
    api.fetchPlanTasks.mockResolvedValue([task(1)])
    api.fetchGantt.mockResolvedValue(window([{ predecessorId: 1, successorId: 99 }]))
    const wrapper = await mountView()
    expect(wrapper.findAll('[data-test="node"]')).toHaveLength(1)
    expect(wrapper.findAll('[data-test="edge"]')).toHaveLength(0)
  })

  it('任务为空显示空态', async () => {
    api.fetchPlanTasks.mockResolvedValue([])
    const wrapper = await mountView()
    expect(api.fetchGantt).not.toHaveBeenCalled()
    expect(wrapper.find('[data-test="empty"]').exists()).toBe(true)
  })

  it('任务加载失败显示错误不白屏', async () => {
    api.fetchPlanTasks.mockRejectedValue(new Error('E10005 网络异常'))
    const wrapper = await mountView()
    expect(wrapper.find('[data-test="error"]').text()).toContain('E10005')
  })
})
