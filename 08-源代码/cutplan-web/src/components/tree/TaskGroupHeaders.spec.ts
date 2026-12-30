import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import TaskGroupHeaders from '@/components/tree/TaskGroupHeaders.vue'
import type { TaskGroupVO } from '@/types'

/**
 * 任务列表分组头与小计（S-06d3，需求 4.17.3）。
 *
 * <p>只钉会静默出错的分支：`groups` 缺失（旧服务端）与 `[]`（筛选后无任务）必须
 * 分成两种提示；Σ工期为 0 的组不能显示成 0%；晚到的响应不能覆盖新维度的小计；
 * 换维度后旧维度的折叠状态不能沿用。
 */

const fetchTaskGroups = vi.fn()
const fetchUserNames = vi.fn()
vi.mock('@/api/task', () => ({
  fetchTaskGroups: (...args: unknown[]) => fetchTaskGroups(...args),
}))
vi.mock('@/api/user', () => ({
  fetchUserNames: (...args: unknown[]) => fetchUserNames(...args),
}))

function group(over: Partial<TaskGroupVO> = {}): TaskGroupVO {
  return {
    groupBy: 'OWNER',
    key: '7',
    count: 3,
    durationSumMinutes: 480,
    progressWeightedPct: 50,
    ...over,
  }
}

function deferred<T>() {
  let resolve!: (v: T) => void
  let reject!: (e: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

afterEach(() => {
  fetchTaskGroups.mockReset()
  fetchUserNames.mockReset()
  fetchUserNames.mockResolvedValue({})
  vi.restoreAllMocks()
})

async function pick(wrapper: ReturnType<typeof mount>, value: string) {
  await wrapper.find('[data-test="group-by-select"]').setValue(value)
  await flushPromises()
}

describe('TaskGroupHeaders', () => {
  it('未选维度时不请求，选了才对当前计划按维度取小计', async () => {
    fetchTaskGroups.mockResolvedValue([group()])
    const wrapper = mount(TaskGroupHeaders, { props: { planId: 7 } })
    expect(fetchTaskGroups).not.toHaveBeenCalled()

    await pick(wrapper, 'owner')
    expect(fetchTaskGroups).toHaveBeenCalledWith(7, 'owner')
    expect(wrapper.findAll('[data-test="group-item"]')).toHaveLength(1)
    expect(wrapper.find('[data-test="group-count"]').text()).toBe('3 条')
  })

  it('groups 缺失提示「不支持」，空数组提示「筛选结果为空」，两者不混', async () => {
    fetchTaskGroups.mockResolvedValueOnce(null)
    const wrapper = mount(TaskGroupHeaders, { props: { planId: 7 } })
    await pick(wrapper, 'status')
    expect(wrapper.find('[data-test="group-unsupported"]').exists()).toBe(true)
    expect(wrapper.find('[data-test="group-empty"]').exists()).toBe(false)

    fetchTaskGroups.mockResolvedValueOnce([])
    await pick(wrapper, '')
    await pick(wrapper, 'status')
    expect(wrapper.find('[data-test="group-empty"]').exists()).toBe(true)
    expect(wrapper.find('[data-test="group-unsupported"]').exists()).toBe(false)
  })

  it('Σ工期为 0 的组进度显示「—」而不是 0%', async () => {
    fetchTaskGroups.mockResolvedValue([group({ key: null, durationSumMinutes: 0,
      progressWeightedPct: 0 })])
    const wrapper = mount(TaskGroupHeaders, { props: { planId: 7 } })
    await pick(wrapper, 'owner')
    expect(wrapper.find('[data-test="group-label"]').text()).toBe('未分配负责人')
    expect(wrapper.find('[data-test="group-duration"]').text()).toBe('工期和 0 分钟')
    expect(wrapper.find('[data-test="group-progress"]').text()).toBe('加权进度 —')
  })

  it('折叠只隐藏明细，条数仍在；换维度后折叠状态作废', async () => {
    fetchTaskGroups.mockResolvedValue([group({ key: '7', count: 5 })])
    const wrapper = mount(TaskGroupHeaders, { props: { planId: 7 } })
    await pick(wrapper, 'owner')

    await wrapper.find('.group-headers__toggle').trigger('click')
    expect(wrapper.find('[data-test="group-detail"]').exists()).toBe(false)
    expect(wrapper.find('[data-test="group-count"]').text()).toBe('5 条')

    await pick(wrapper, 'stage')
    expect(wrapper.find('[data-test="group-detail"]').exists()).toBe(true)
  })

  it('晚到的旧请求不覆盖新维度的小计', async () => {
    const slow = deferred<TaskGroupVO[] | null>()
    fetchTaskGroups.mockReturnValueOnce(slow.promise)
    const wrapper = mount(TaskGroupHeaders, { props: { planId: 7 } })

    await pick(wrapper, 'owner')
    fetchTaskGroups.mockResolvedValueOnce([group({ groupBy: 'STATUS', key: 'DONE', count: 2 })])
    await pick(wrapper, 'status')

    slow.resolve([group({ key: '7', count: 99 })])
    await flushPromises()
    expect(wrapper.find('[data-test="group-count"]').text()).toBe('2 条')
  })

  it('请求失败给错误文案，不留上一维度的小计', async () => {
    fetchTaskGroups.mockResolvedValueOnce([group()])
    const wrapper = mount(TaskGroupHeaders, { props: { planId: 7 } })
    await pick(wrapper, 'owner')

    fetchTaskGroups.mockRejectedValueOnce(new Error('E10001 参数 groupBy 不合法'))
    await pick(wrapper, 'stage')
    expect(wrapper.find('[data-test="group-error"]').text()).toContain('E10001')
    expect(wrapper.findAll('[data-test="group-item"]')).toHaveLength(0)
  })
})

describe('TaskGroupHeaders 负责人组显姓名（S-73）', () => {
  it('负责人组名显姓名并只带这些编号取名；取名挂了回落 #编号不把整行变错误态', async () => {
    fetchTaskGroups.mockResolvedValue([group({ key: '5001', count: 2 })])
    fetchUserNames.mockResolvedValueOnce({ 5001: '张三' })
    const wrapper = mount(TaskGroupHeaders, { props: { planId: 7 } })
    await pick(wrapper, 'owner')

    expect(fetchUserNames).toHaveBeenCalledWith([5001])
    expect(wrapper.find('[data-test="group-label"]').text()).toBe('张三')

    fetchUserNames.mockRejectedValueOnce(new Error('E10001 参数 userIds 非法'))
    await pick(wrapper, 'status')
    fetchTaskGroups.mockResolvedValue([group({ key: '5001', count: 2 })])
    await pick(wrapper, 'owner')
    expect(wrapper.find('[data-test="group-error"]').exists()).toBe(false)
    expect(wrapper.find('[data-test="group-label"]').text()).toBe('#5001')
    expect(wrapper.find('[data-test="group-count"]').text()).toBe('2 条')
  })
})

describe('TaskGroupHeaders 自定义字段维度（S-40b）', () => {
  // vue-tsc 会检查 spec：列定义只要 fieldKey/fieldName 两个字段，直接宽松声明免得造全量 VO
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  const fields: any[] = [
    { fieldKey: 'priority', fieldName: '优先级' },
    { fieldKey: 'zone', fieldName: '区域' },
  ]

  it('选自定义字段维度：自动取第一个列键并带 groupFieldKey 请求，空键桶显「未设置」', async () => {
    fetchTaskGroups.mockResolvedValue([group({ groupBy: 'CUSTOM_FIELD', key: null, count: 4 })])
    const wrapper = mount(TaskGroupHeaders, { props: { planId: 7, customFields: fields } })
    await pick(wrapper, 'customField')

    expect(fetchTaskGroups).toHaveBeenCalledTimes(1)
    expect(fetchTaskGroups).toHaveBeenCalledWith(7, 'customField', 'priority')
    expect(wrapper.find('[data-test="group-field-select"]').exists()).toBe(true)
    const label = wrapper.find('[data-test="group-label"]').text()
    expect(label).toContain('未设置')
    expect(label).not.toContain('状态')
  })

  it('换列键重新取数并清掉旧列键的折叠状态', async () => {
    fetchTaskGroups.mockResolvedValue([group({ groupBy: 'CUSTOM_FIELD', key: '高' })])
    const wrapper = mount(TaskGroupHeaders, { props: { planId: 7, customFields: fields } })
    await pick(wrapper, 'customField')
    // 折叠当前组，换列键后不应再是折叠的
    await wrapper.find('.group-headers__toggle').trigger('click')
    expect(wrapper.find('[data-test="group-detail"]').exists()).toBe(false)

    await wrapper.find('[data-test="group-field-select"]').setValue('zone')
    await flushPromises()
    expect(fetchTaskGroups).toHaveBeenLastCalledWith(7, 'customField', 'zone')
    expect(wrapper.find('[data-test="group-detail"]').exists()).toBe(true)
  })

  it('计划无自定义字段：不请求、不报「筛选结果为空」', async () => {
    const wrapper = mount(TaskGroupHeaders, { props: { planId: 7 } })
    await pick(wrapper, 'customField')

    expect(fetchTaskGroups).not.toHaveBeenCalled()
    expect(wrapper.find('[data-test="group-no-fields"]').exists()).toBe(true)
    expect(wrapper.find('[data-test="group-empty"]').exists()).toBe(false)
    expect(wrapper.find('[data-test="group-error"]').exists()).toBe(false)
  })

  it('其它维度不带列键（多传会被后端当多余参数）', async () => {
    fetchTaskGroups.mockResolvedValue([group()])
    const wrapper = mount(TaskGroupHeaders, { props: { planId: 7, customFields: fields } })
    await pick(wrapper, 'customField')
    fetchTaskGroups.mockClear()
    await pick(wrapper, 'owner')
    expect(fetchTaskGroups).toHaveBeenCalledWith(7, 'owner')
  })
})