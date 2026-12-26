import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import TaskPathPanel from '@/components/gantt/TaskPathPanel.vue'
import type { TaskPathView } from '@/api/path'
import { useTaskStore } from '@/stores/taskStore'

/**
 * 链路面板（S-10c）。
 *
 * <p>三处会静默出错：切任务后旧请求晚到覆盖新任务；切任务时上一个任务的甘特高亮
 * 没关（图上亮着错的链）；空链却让用户勾了高亮开关（什么都不会发生但状态已变）。
 */

const mockFetch = vi.fn()

vi.mock('@/api/path', () => ({
  fetchTaskPath: (...args: unknown[]) => mockFetch(...args),
}))

function view(over: Partial<TaskPathView> = {}): TaskPathView {
  return {
    taskPk: 1000,
    ancestors: [900],
    descendants: [1100],
    chain: [900, 1000, 1100],
    drivingPath: [1000],
    critical: true,
    totalFloatMinutes: 0,
    ...over,
  }
}

function mountPanel(planId = 1, taskPk = 1000) {
  return mount(TaskPathPanel, { props: { planId, taskPk } })
}

describe('TaskPathPanel', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
  })

  it('挂载即取链路并渲染三行，关键任务带关键标记', async () => {
    mockFetch.mockResolvedValue(view())
    const wrapper = mountPanel()
    await flushPromises()

    expect(mockFetch).toHaveBeenCalledWith(1, 1000)
    const rows = wrapper.findAll('[data-test="path-row"]')
    expect(rows).toHaveLength(3)
    expect(rows.map(r => r.attributes('data-role'))).toEqual(['ancestor', 'self', 'descendant'])
    expect(rows.map(r => r.attributes('data-driving'))).toEqual(['false', 'true', 'false'])
    expect(wrapper.find('[data-test="path-driving"]').text()).toBe('关键驱动路径 1 个任务')
  })

  it('默认不高亮；勾选后把整条链推给甘特，取消推空数组', async () => {
    mockFetch.mockResolvedValue(view())
    const wrapper = mountPanel()
    await flushPromises()

    expect(wrapper.emitted('highlight')).toBeUndefined()
    const toggle = wrapper.find('[data-test="path-highlight"]')
    await toggle.trigger('change')
    expect(wrapper.emitted('highlight')?.[0]).toEqual([[900, 1000, 1100]])
    await toggle.trigger('change')
    expect(wrapper.emitted('highlight')?.[1]).toEqual([[]])
  })

  it('空链不给高亮开关（勾了也不会有任何变化）', async () => {
    mockFetch.mockResolvedValue(view({
      ancestors: [], descendants: [], chain: [], drivingPath: [], critical: false,
      totalFloatMinutes: null,
    }))
    const wrapper = mountPanel()
    await flushPromises()

    expect(wrapper.find('[data-test="path-empty"]').exists()).toBe(true)
    expect(wrapper.find('[data-test="path-highlight"]').exists()).toBe(false)
    expect(wrapper.find('[data-test="path-float"]').text()).toContain('未参与关键路径分析')
  })

  it('只有上下游能跳转，载荷是该节点主键而不是当前任务', async () => {
    mockFetch.mockResolvedValue(view())
    const wrapper = mountPanel()
    await flushPromises()

    const buttons = wrapper.findAll('[data-test="row-locate"]')
    expect(buttons).toHaveLength(2)
    await buttons[0].trigger('click')
    expect(wrapper.emitted('locate')?.[0]).toEqual([900])
  })

  it('切换任务即推空数组并复位开关：上一个任务的链不能在图上留着', async () => {
    mockFetch.mockResolvedValue(view())
    const wrapper = mountPanel(1, 1000)
    await flushPromises()

    await wrapper.find('[data-test="path-highlight"]').trigger('change')
    expect(wrapper.emitted('highlight')?.at(-1)).toEqual([[900, 1000, 1100]])

    mockFetch.mockResolvedValue(view({ taskPk: 2000, ancestors: [], descendants: [2100],
      chain: [2000, 2100], drivingPath: [] }))
    await wrapper.setProps({ taskPk: 2000 })
    await flushPromises()

    expect(wrapper.emitted('highlight')?.at(-1)).toEqual([[]])
    expect(wrapper.find('[data-test="path-summary"]').text()).toContain('上游 0 · 下游 1')
    expect((wrapper.find('[data-test="path-highlight"]').element as HTMLInputElement).checked)
      .toBe(false)
  })

  it('旧请求晚到不覆盖新任务的结果', async () => {
    let releaseOld: (v: TaskPathView) => void = () => {}
    mockFetch.mockReturnValueOnce(new Promise<TaskPathView>((res) => { releaseOld = res }))
    const wrapper = mountPanel(1, 1000)
    await flushPromises()

    mockFetch.mockResolvedValueOnce(view({ taskPk: 2000, ancestors: [], descendants: [2100],
      chain: [2000, 2100], drivingPath: [] }))
    await wrapper.setProps({ taskPk: 2000 })
    await flushPromises()
    expect(wrapper.find('[data-test="path-summary"]').text()).toContain('上游 0 · 下游 1')

    releaseOld(view())
    await flushPromises()
    expect(wrapper.find('[data-test="path-summary"]').text()).toContain('上游 0 · 下游 1')
    expect(wrapper.findAll('[data-test="path-row"]')).toHaveLength(2)
  })

  it('接口报错显示错误而不是空白面板', async () => {
    mockFetch.mockRejectedValue(new Error('路径分析失败'))
    const wrapper = mountPanel()
    await flushPromises()

    expect(wrapper.find('[data-test="path-error"]').text()).toBe('路径分析失败')
    expect(wrapper.find('[data-test="path-rows"]').exists()).toBe(false)
  })

  it('仅看链路的勾选把整条链推给外层，取消推空数组；高亮开关互不影响', async () => {
    mockFetch.mockResolvedValue(view())
    const wrapper = mountPanel()
    await flushPromises()

    const only = wrapper.find('[data-test="path-only-chain"]')
    expect(wrapper.emitted('onlyChain')).toBeUndefined()
    await only.trigger('change')
    expect(wrapper.emitted('onlyChain')?.[0]).toEqual([[900, 1000, 1100]])
    // 勾仅看链路不应同时打开高亮（两个动作各管各的）
    expect(wrapper.emitted('highlight')).toBeUndefined()

    await wrapper.find('[data-test="path-highlight"]').trigger('change')
    expect(wrapper.emitted('highlight')?.[0]).toEqual([[900, 1000, 1100]])

    await only.trigger('change')
    expect(wrapper.emitted('onlyChain')?.[1]).toEqual([[]])
  })

  it('空链时点仅看链路开关不翻转、不发事件（没有链可看）', async () => {
    mockFetch.mockResolvedValue(view({ ancestors: [], descendants: [], chain: [], drivingPath: [] }))
    const wrapper = mountPanel()
    await flushPromises()

    expect(wrapper.find('[data-test="path-only-chain"]').exists()).toBe(false)
  })

  it('切任务时关掉仅看链路，否则换任务后图里少一批行且说不清原因', async () => {
    mockFetch.mockResolvedValue(view())
    const wrapper = mountPanel()
    await flushPromises()
    await wrapper.find('[data-test="path-only-chain"]').trigger('change')
    expect(wrapper.emitted('onlyChain')?.[0]).toEqual([[900, 1000, 1100]])

    mockFetch.mockResolvedValue(view({ taskPk: 2000, chain: [2000] }))
    await wrapper.setProps({ taskPk: 2000 })
    await flushPromises()
    expect(wrapper.emitted('onlyChain')?.[1]).toEqual([[]])

    await wrapper.find('[data-test="path-only-chain"]').trigger('change')
    expect(wrapper.emitted('onlyChain')?.[2]).toEqual([[2000]])
    // 卸载时也调 clearOnlyChain（emit 在 VTU 卸载后不再记录，这里只断言不抛）
    wrapper.unmount()
  })

  it('行名取任务库的「编号 名称」', async () => {
    mockFetch.mockResolvedValue(view())
    const store = useTaskStore()
    store.merge([
      { taskPk: 900, taskId: '100001', name: '切换数据库' } as never,
    ])
    const wrapper = mountPanel()
    await flushPromises()

    expect(wrapper.findAll('[data-test="path-row"]')[0].text()).toContain('100001 切换数据库')
  })
})