import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import TaskCustomFieldsPanel from '@/components/gantt/TaskCustomFieldsPanel.vue'
import type { CustomFieldVO } from '@/api/customField'

/**
 * 任务级自定义字段录入面板（S-18d）。
 *
 * <p>钉住：只提交改过的键、清空提交 null、必填空白不发请求、服务端错误原样展示、
 * 切任务时旧响应被丢弃。
 */

const fetchCustomFields = vi.fn()
const fetchTaskCustomValues = vi.fn()
const saveTaskCustomValues = vi.fn()

vi.mock('@/api/customField', () => ({
  fetchCustomFields: (...args: unknown[]) => fetchCustomFields(...args),
  fetchTaskCustomValues: (...args: unknown[]) => fetchTaskCustomValues(...args),
  saveTaskCustomValues: (...args: unknown[]) => saveTaskCustomValues(...args),
}))

const DEFS: CustomFieldVO[] = [
  {
    id: 1, planId: 7, fieldKey: 'cost_center', fieldName: '成本中心', fieldType: 'TEXT',
    validation: { required: true, minLength: null, maxLength: null, pattern: null, minimum: null, maximum: null, options: [] },
    sortNo: 1,
  },
  {
    id: 2, planId: 7, fieldKey: 'level', fieldName: '等级', fieldType: 'ENUM',
    validation: { required: false, minLength: null, maxLength: null, pattern: null, minimum: null, maximum: null, options: ['高', '中', '低'] },
    sortNo: 2,
  },
]

async function mountPanel(props = { planId: 7, taskPk: 11 }) {
  const wrapper = mount(TaskCustomFieldsPanel, { props })
  await flushPromises()
  return wrapper
}

describe('TaskCustomFieldsPanel', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    fetchCustomFields.mockResolvedValue(DEFS)
    fetchTaskCustomValues.mockResolvedValue({ cost_center: '研发部', level: '中' })
    saveTaskCustomValues.mockResolvedValue({ cost_center: '研发部', level: '高' })
  })

  it('加载定义与当前值并按定义渲染输入框', async () => {
    const wrapper = await mountPanel()
    expect(fetchCustomFields).toHaveBeenCalledWith(7)
    expect(fetchTaskCustomValues).toHaveBeenCalledWith(7, 11)
    const text = wrapper.find('[data-test="cf-input-cost_center"]')
    expect((text.element as HTMLInputElement).value).toBe('研发部')
    const select = wrapper.find('[data-test="cf-input-level"]')
    expect((select.element as HTMLSelectElement).value).toBe('中')
    expect(select.findAll('option').map((o) => o.text())).toEqual(['（未填）', '高', '中', '低'])
  })

  it('无字段定义时给空态，不渲染保存按钮', async () => {
    fetchCustomFields.mockResolvedValue([])
    fetchTaskCustomValues.mockResolvedValue({})
    const wrapper = await mountPanel()
    expect(wrapper.find('[data-test="cf-none"]').exists()).toBe(true)
    expect(wrapper.find('[data-test="cf-save"]').exists()).toBe(false)
  })

  it('只提交改过的键，未改的键不出现在请求体', async () => {
    const wrapper = await mountPanel()
    await wrapper.find('[data-test="cf-input-level"]').setValue('高')
    await wrapper.find('[data-test="cf-save"]').trigger('click')
    await flushPromises()
    expect(saveTaskCustomValues).toHaveBeenCalledWith(7, 11, { level: '高' })
    expect(wrapper.find('[data-test="cf-notice"]').text()).toBe('已保存')
  })

  it('清空非必填字段提交 null，返回合并值后回填', async () => {
    fetchTaskCustomValues.mockResolvedValue({ cost_center: '研发部', level: '中' })
    saveTaskCustomValues.mockResolvedValue({ cost_center: '研发部', level: null })
    const wrapper = await mountPanel()
    await wrapper.find('[data-test="cf-input-level"]').setValue('')
    await wrapper.find('[data-test="cf-save"]').trigger('click')
    await flushPromises()
    expect(saveTaskCustomValues).toHaveBeenCalledWith(7, 11, { level: null })
  })

  it('必填清空本地拦下不发请求', async () => {
    const wrapper = await mountPanel()
    await wrapper.find('[data-test="cf-input-cost_center"]').setValue('  ')
    await wrapper.find('[data-test="cf-save"]').trigger('click')
    await flushPromises()
    expect(saveTaskCustomValues).not.toHaveBeenCalled()
    expect(wrapper.find('[data-test="cf-error"]').text()).toBe('成本中心为必填')
  })

  it('没有改动时不发请求，提示没有改动', async () => {
    const wrapper = await mountPanel()
    await wrapper.find('[data-test="cf-save"]').trigger('click')
    await flushPromises()
    expect(saveTaskCustomValues).not.toHaveBeenCalled()
    expect(wrapper.find('[data-test="cf-notice"]').text()).toBe('没有改动')
  })

  it('服务端 E30506 文案原样展示', async () => {
    saveTaskCustomValues.mockRejectedValue(new Error('cost_center：长度不能超过 10'))
    const wrapper = await mountPanel()
    await wrapper.find('[data-test="cf-input-cost_center"]').setValue('很长的部门名称超出限制')
    await wrapper.find('[data-test="cf-save"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-test="cf-error"]').text()).toBe('cost_center：长度不能超过 10')
  })

  it('切任务时旧请求的晚到响应被丢弃', async () => {
    let resolveOld: (v: Record<string, unknown>) => void = () => {}
    fetchTaskCustomValues.mockReturnValueOnce(new Promise((resolve) => { resolveOld = resolve }))
    const wrapper = await mountPanel({ planId: 7, taskPk: 11 })
    fetchTaskCustomValues.mockResolvedValue({ cost_center: '新任务', level: '低' })
    await wrapper.setProps({ taskPk: 12 })
    await flushPromises()
    resolveOld({ cost_center: '旧任务', level: '高' })
    await flushPromises()
    const input = wrapper.find('[data-test="cf-input-cost_center"]')
    expect((input.element as HTMLInputElement).value).toBe('新任务')
  })
})