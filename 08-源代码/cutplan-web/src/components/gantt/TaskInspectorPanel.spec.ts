import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import TaskInspectorPanel from '@/components/gantt/TaskInspectorPanel.vue'
import type { InspectionView } from '@/api/inspection'
import { toLocalInput } from '@/utils/deadlineInput'

/**
 * 「为什么排在这里」面板（需求 V2.0 · 4.15，S-09）。
 *
 * <p>重点测三种会静默出错的场景：未排期被当报错、跳转主键串到别的任务、
 * 切换任务后旧请求的晚到响应覆盖新任务（用户看到的是上一个任务的解释）。
 */

const mockFetch = vi.fn()
const mockClearDeadline = vi.fn()
const mockUpdateTask = vi.fn()

vi.mock('@/api/inspection', () => ({
  fetchInspection: (...args: unknown[]) => mockFetch(...args),
}))

vi.mock('@/api/task', () => ({
  clearDeadline: (...args: unknown[]) => mockClearDeadline(...args),
  updateTask: (...args: unknown[]) => mockUpdateTask(...args),
}))

const T0 = '2026-12-20T00:00:00.000Z'

function view(over: Partial<InspectionView> = {}): InspectionView {
  return {
    taskPk: 1000,
    plannedStart: T0,
    plannedFinish: '2026-12-20T01:00:00.000Z',
    scheduled: true,
    dominantSource: 'PREDECESSOR',
    totalDelayMinutes: 60,
    factors: [{
      kind: 'DRIVEN_PREDECESSOR', relatedTaskPk: 900, at: T0, gainMinutes: 60,
      wallDelayMinutes: 0, nonWorkingDates: [], detail: '前置任务 900 完成后才能开始',
      operatorId: null,
    }],
    deadlineWarnings: [],
    ...over,
  }
}

function mountPanel(planId = 1, taskPk = 1000, deadline: string | null = null) {
  return mount(TaskInspectorPanel, { props: { planId, taskPk, version: 3, deadline } })
}

describe('TaskInspectorPanel', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('挂载即按 planId/taskPk 取检查结果并渲染因素与结论', async () => {
    mockFetch.mockResolvedValue(view())
    const wrapper = mountPanel()
    await flushPromises()

    expect(mockFetch).toHaveBeenCalledWith(1, 1000)
    expect(wrapper.find('[data-test="inspect-summary"]').text()).toContain('前置依赖')
    expect(wrapper.findAll('[data-test="inspect-factor"]')).toHaveLength(1)
    expect(wrapper.find('[data-test="factor-kind"]').text()).toBe('驱动前置')
    expect(wrapper.find('[data-test="factor-gain"]').text()).toContain('可提前 1 小时')
    expect(wrapper.find('[data-test="factor-detail"]').text()).toContain('900')
  })

  it('点「查看驱动任务」抛出 locate，载荷是前置任务主键而不是当前任务', async () => {
    mockFetch.mockResolvedValue(view())
    const wrapper = mountPanel()
    await flushPromises()

    await wrapper.find('[data-test="factor-locate"]').trigger('click')
    expect(wrapper.emitted('locate')?.[0]).toEqual([900])
  })

  it('未排期任务显示说明而不是错误（scheduled=false）', async () => {
    mockFetch.mockResolvedValue(view({
      scheduled: false, plannedStart: null, plannedFinish: null,
      dominantSource: null, totalDelayMinutes: 0, factors: [],
    }))
    const wrapper = mountPanel()
    await flushPromises()

    expect(wrapper.find('[data-test="inspect-unscheduled"]').exists()).toBe(true)
    expect(wrapper.find('[data-test="inspect-error"]').exists()).toBe(false)
    expect(wrapper.find('[data-test="inspect-factors"]').exists()).toBe(false)
  })

  it('已排期但无因素时给出空态说明，不显示空列表', async () => {
    mockFetch.mockResolvedValue(view({ dominantSource: null, totalDelayMinutes: 0, factors: [] }))
    const wrapper = mountPanel()
    await flushPromises()

    expect(wrapper.find('[data-test="inspect-empty"]').exists()).toBe(true)
    expect(wrapper.find('[data-test="inspect-factors"]').exists()).toBe(false)
  })

  it('接口失败显示后端消息，不留下上一次的旧结果', async () => {
    mockFetch.mockRejectedValueOnce(new Error('任务不存在'))
    const wrapper = mountPanel()
    await flushPromises()

    expect(wrapper.find('[data-test="inspect-error"]').text()).toBe('任务不存在')

    mockFetch.mockResolvedValueOnce(view())
    await wrapper.setProps({ taskPk: 1001 })
    await flushPromises()

    expect(wrapper.find('[data-test="inspect-error"]').exists()).toBe(false)
    expect(mockFetch).toHaveBeenLastCalledWith(1, 1001)
  })

  it('切换任务后先前的晚到响应被丢弃，不覆盖新任务的结果', async () => {
    let resolveOld: (v: InspectionView) => void = () => {}
    mockFetch.mockImplementationOnce(() => new Promise<InspectionView>((res) => {
      resolveOld = res
    }))
    const wrapper = mountPanel()
    await flushPromises()
    expect(wrapper.find('[data-test="inspect-loading"]').exists()).toBe(true)

    mockFetch.mockResolvedValueOnce(view({
      taskPk: 1001,
      factors: [{
        kind: 'TIME_LOCK', relatedTaskPk: null, at: T0, gainMinutes: 0,
        wallDelayMinutes: 0, nonWorkingDates: [], detail: '时间锁定到 2026-12-20',
        operatorId: 7,
      }],
    }))
    await wrapper.setProps({ taskPk: 1001 })
    await flushPromises()
    expect(wrapper.find('[data-test="factor-detail"]').text()).toContain('时间锁定')

    // 旧请求此时才返回：必须被丢弃
    resolveOld(view({ factors: [{
      kind: 'MANUAL_CONSTRAINT', relatedTaskPk: null, at: T0, gainMinutes: 30,
      wallDelayMinutes: 0, nonWorkingDates: [], detail: '人工约束不得早于某日', operatorId: 7,
    }] }))
    await flushPromises()

    expect(wrapper.find('[data-test="factor-detail"]').text()).toContain('时间锁定')
    expect(wrapper.text()).not.toContain('人工约束不得早于某日')
  })

  it('截止预警区按服务端顺序渲染级别与文案（S-14f）', async () => {
    mockFetch.mockResolvedValue(view({
      deadlineWarnings: [
        { taskPk: 1000, level: 'DEADLINE_EXCEEDED', message: '最早完成晚于截止日期 90 分', minutes: 90 },
        { taskPk: 1000, level: 'FLOAT_EXHAUSTED', message: '总时差 -30 分，已耗尽', minutes: -30 },
      ],
    }))
    const wrapper = mountPanel()
    await flushPromises()

    const items = wrapper.findAll('[data-test="inspect-warning"]')
    expect(items).toHaveLength(2)
    expect(items[0].attributes('data-level')).toBe('DEADLINE_EXCEEDED')
    expect(items[0].find('[data-test="warning-level"]').text()).toBe('超出任务截止')
    expect(items[0].find('[data-test="warning-message"]').text()).toContain('90 分')
    expect(items[1].find('[data-test="warning-level"]').text()).toBe('时差耗尽')
    expect(wrapper.find('[data-test="inspect-factors"]').exists()).toBe(true)
  })

  it('无预警时不渲染预警区；未排期仍渲染服务端给出的预警', async () => {
    mockFetch.mockResolvedValueOnce(view())
    const wrapper = mountPanel()
    await flushPromises()
    expect(wrapper.find('[data-test="inspect-warnings"]').exists()).toBe(false)

    mockFetch.mockResolvedValueOnce(view({
      scheduled: false, plannedStart: null, plannedFinish: null,
      dominantSource: null, totalDelayMinutes: 0, factors: [],
      deadlineWarnings: [
        { taskPk: 1000, level: 'CUTOVER_EXCEEDED', message: '最早完成晚于投产窗口 120 分', minutes: 120 },
      ],
    }))
    await wrapper.setProps({ taskPk: 1001 })
    await flushPromises()
    expect(wrapper.find('[data-test="inspect-unscheduled"]').exists()).toBe(true)
    expect(wrapper.findAll('[data-test="inspect-warning"]')).toHaveLength(1)
  })

  it('约束因素展示操作人，未回填时不渲染（S-30d）', async () => {
    mockFetch.mockResolvedValue(view({
      factors: [
        {
          kind: 'MANUAL_CONSTRAINT', relatedTaskPk: null, at: T0, gainMinutes: 0,
          wallDelayMinutes: 0, nonWorkingDates: [], detail: '人工约束不得早于 2026-12-20',
          operatorId: 5001,
        },
        {
          kind: 'CALENDAR_SHIFT', relatedTaskPk: null, at: null, gainMinutes: 0,
          wallDelayMinutes: 60, nonWorkingDates: ['2026-12-19'], detail: '周末顺延',
          operatorId: null,
        },
      ],
    }))
    const wrapper = mountPanel()
    await flushPromises()

    const items = wrapper.findAll('[data-test="inspect-factor"]')
    expect(items).toHaveLength(2)
    expect(items[0].find('[data-test="factor-operator"]').text()).toBe('操作人 #5001')
    expect(items[1].find('[data-test="factor-operator"]').exists()).toBe(false)
  })

  it('有截止日期时渲染清空按钮，点击带 version 调接口并抛 cleared（S-31）', async () => {
    mockFetch.mockResolvedValue(view())
    mockClearDeadline.mockResolvedValue({})
    const wrapper = mountPanel(1, 1000, '2026-12-21T00:00:00.000Z')
    await flushPromises()

    expect(wrapper.find('[data-test="inspect-deadline"]').text()).toContain('截止日期')
    await wrapper.find('[data-test="clear-deadline"]').trigger('click')
    await flushPromises()

    expect(mockClearDeadline).toHaveBeenCalledWith(1000, 3)
    expect(wrapper.emitted('cleared')).toHaveLength(1)
  })

  it('未设截止日期不渲染清空按钮（避免点了没反应的假按钮）', async () => {
    mockFetch.mockResolvedValue(view())
    const wrapper = mountPanel()
    await flushPromises()

    expect(wrapper.find('[data-test="clear-deadline"]').exists()).toBe(false)
    expect(mockClearDeadline).not.toHaveBeenCalled()
  })

  it('清空成功后按钮消失且不重复提交（旧 version 二次提交必撞乐观锁）', async () => {
    mockFetch.mockResolvedValue(view())
    mockClearDeadline.mockResolvedValue({})
    const wrapper = mountPanel(1, 1000, '2026-12-21T00:00:00.000Z')
    await flushPromises()

    await wrapper.find('[data-test="clear-deadline"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-test="clear-deadline"]').exists()).toBe(false)
    expect(mockClearDeadline).toHaveBeenCalledTimes(1)
    // 预警是服务端按截止日期算的，清空后须重取
    expect(mockFetch).toHaveBeenCalledTimes(2)
  })

  it('清空失败显示后端消息且按钮保留（可重试）', async () => {
    mockFetch.mockResolvedValue(view())
    mockClearDeadline.mockRejectedValueOnce(new Error('版本冲突，请刷新后重试'))
    const wrapper = mountPanel(1, 1000, '2026-12-21T00:00:00.000Z')
    await flushPromises()

    await wrapper.find('[data-test="clear-deadline"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-test="clear-error"]').text()).toBe('版本冲突，请刷新后重试')
    expect(wrapper.find('[data-test="clear-deadline"]').exists()).toBe(true)
    expect(wrapper.emitted('cleared')).toBeUndefined()
  })

  it('未设截止日期时可设置：提交 {version, deadline}（ISO）并抛 deadline-set（S-31b）', async () => {
    mockFetch.mockResolvedValue(view())
    mockUpdateTask.mockResolvedValue({})
    const wrapper = mountPanel()
    await flushPromises()

    await wrapper.find('[data-test="open-deadline"]').trigger('click')
    await wrapper.find('[data-test="deadline-input"]').setValue('2026-12-21T23:00')
    await wrapper.find('[data-test="save-deadline"]').trigger('click')
    await flushPromises()

    expect(mockUpdateTask).toHaveBeenCalledTimes(1)
    const [pk, patch] = mockUpdateTask.mock.calls[0] as [number, Record<string, unknown>]
    expect(pk).toBe(1000)
    expect(patch.version).toBe(3)
    // 只发 version + deadline：少传字段不会动到时间/工期（A-03 null＝本次不改）
    expect(Object.keys(patch).sort()).toEqual(['deadline', 'version'])
    expect(new Date(patch.deadline as string).getHours()).toBe(23)
    expect(wrapper.emitted('deadline-set')).toHaveLength(1)
    expect(wrapper.find('[data-test="deadline-input"]').exists()).toBe(false)
    // 预警由服务端按截止日期算，保存后须重取
    expect(mockFetch).toHaveBeenCalledTimes(2)
  })

  it('未选时间不发请求并提示（空提交不会把空串当截止日期写库）', async () => {
    mockFetch.mockResolvedValue(view())
    const wrapper = mountPanel()
    await flushPromises()

    await wrapper.find('[data-test="open-deadline"]').trigger('click')
    await wrapper.find('[data-test="save-deadline"]').trigger('click')
    await flushPromises()

    expect(mockUpdateTask).not.toHaveBeenCalled()
    expect(wrapper.find('[data-test="deadline-error"]').text()).toBe('请选择截止日期与时间')
    expect(wrapper.emitted('deadline-set')).toBeUndefined()
  })

  it('保存失败显示后端消息且表单保留（可改后重试，不误报成功）', async () => {
    mockFetch.mockResolvedValue(view())
    mockUpdateTask.mockRejectedValueOnce(new Error('版本冲突，请刷新后重试'))
    const wrapper = mountPanel(1, 1000, '2026-12-21T00:00:00.000Z')
    await flushPromises()

    await wrapper.find('[data-test="edit-deadline"]').trigger('click')
    await wrapper.find('[data-test="deadline-input"]').setValue('2026-12-22T23:00')
    await wrapper.find('[data-test="save-deadline"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-test="deadline-error"]').text()).toBe('版本冲突，请刷新后重试')
    expect(wrapper.find('[data-test="deadline-input"]').exists()).toBe(true)
    expect(wrapper.emitted('deadline-set')).toBeUndefined()
  })

  it('已有截止日期时展示「修改」而非「设置」并预填当前值（防覆盖成空）', async () => {
    mockFetch.mockResolvedValue(view())
    const wrapper = mountPanel(1, 1000, '2026-12-21T00:00:00.000Z')
    await flushPromises()

    expect(wrapper.find('[data-test="open-deadline"]').exists()).toBe(false)
    await wrapper.find('[data-test="edit-deadline"]').trigger('click')
    const input = wrapper.find('[data-test="deadline-input"]')
    expect((input.element as HTMLInputElement).value).toBe(toLocalInput('2026-12-21T00:00:00.000Z'))
  })
})
