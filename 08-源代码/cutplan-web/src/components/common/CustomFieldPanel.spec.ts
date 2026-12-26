import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import CustomFieldPanel from '@/components/common/CustomFieldPanel.vue'

/**
 * 自定义字段配置面板（S-18d）。
 *
 * <p>钉住：列表渲染与校验摘要、按类型只提交相关校验项、空键/空名称本地拦下、
 * 删除被公式引用（E30507）原样展示且行保留。
 */

const fetchCustomFields = vi.fn()
const createCustomField = vi.fn()
const deleteCustomField = vi.fn()

vi.mock('@/api/customField', () => ({
  fetchCustomFields: (...args: unknown[]) => fetchCustomFields(...args),
  createCustomField: (...args: unknown[]) => createCustomField(...args),
  deleteCustomField: (...args: unknown[]) => deleteCustomField(...args),
}))

async function mountPanel() {
  const wrapper = mount(CustomFieldPanel, { props: { planId: 7 } })
  await flushPromises()
  return wrapper
}

const EXISTING = [{
  id: 5, planId: 7, fieldKey: 'cost_center', fieldName: '成本中心', fieldType: 'ENUM',
  validation: { required: true, minLength: null, maxLength: null, pattern: null, minimum: null, maximum: null, options: ['研发', '运维'] },
  sortNo: 1,
}]

describe('CustomFieldPanel', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    fetchCustomFields.mockResolvedValue(EXISTING)
  })

  it('加载定义并展示类型与校验摘要', async () => {
    const wrapper = await mountPanel()
    const row = wrapper.find('[data-test="custom-field-row-cost_center"]')
    expect(row.exists()).toBe(true)
    expect(row.text()).toContain('枚举')
    expect(row.text()).toContain('必填')
    expect(row.text()).toContain('研发 / 运维')
  })

  it('无定义时显示空态', async () => {
    fetchCustomFields.mockResolvedValue([])
    const wrapper = await mountPanel()
    expect(wrapper.find('[data-test="custom-field-empty"]').exists()).toBe(true)
  })

  it('新建 ENUM 只提交 required 与 options（逗号分隔，去空项）', async () => {
    createCustomField.mockResolvedValue({
      id: 6, planId: 7, fieldKey: 'level', fieldName: '等级', fieldType: 'ENUM',
      validation: { required: false, minLength: null, maxLength: null, pattern: null, minimum: null, maximum: null, options: ['高', '低'] },
      sortNo: 2,
    })
    const wrapper = await mountPanel()
    await wrapper.find('[data-test="cf-key"]').setValue('level')
    await wrapper.find('[data-test="cf-name"]').setValue('等级')
    await wrapper.find('[data-test="cf-type"]').setValue('ENUM')
    await wrapper.find('[data-test="cf-options"]').setValue('高，低,')
    await wrapper.find('[data-test="cf-submit"]').trigger('click')
    await flushPromises()
    expect(createCustomField).toHaveBeenCalledWith(7, {
      fieldKey: 'level',
      fieldName: '等级',
      fieldType: 'ENUM',
      validation: { required: false, options: ['高', '低'] },
    })
    expect(wrapper.find('[data-test="cf-notice"]').text()).toBe('已新建字段「等级」')
    expect(wrapper.find('[data-test="custom-field-row-level"]').exists()).toBe(true)
  })

  it('新建 NUMBER 提交范围且不带长度/选项', async () => {
    createCustomField.mockResolvedValue({
      id: 7, planId: 7, fieldKey: 'budget', fieldName: '预算', fieldType: 'NUMBER',
      validation: { required: true, minLength: null, maxLength: null, pattern: null, minimum: 0, maximum: 1000, options: [] },
      sortNo: 2,
    })
    const wrapper = await mountPanel()
    await wrapper.find('[data-test="cf-key"]').setValue('budget')
    await wrapper.find('[data-test="cf-name"]').setValue('预算')
    await wrapper.find('[data-test="cf-type"]').setValue('NUMBER')
    await wrapper.find('[data-test="cf-required"]').setValue(true)
    await wrapper.find('[data-test="cf-minimum"]').setValue('0')
    await wrapper.find('[data-test="cf-maximum"]').setValue('1000')
    await wrapper.find('[data-test="cf-submit"]').trigger('click')
    await flushPromises()
    expect(createCustomField).toHaveBeenCalledWith(7, {
      fieldKey: 'budget',
      fieldName: '预算',
      fieldType: 'NUMBER',
      validation: { required: true, minimum: 0, maximum: 1000 },
    })
  })

  it('空键或空名称本地拦下不发请求', async () => {
    const wrapper = await mountPanel()
    await wrapper.find('[data-test="cf-key"]').setValue('  ')
    await wrapper.find('[data-test="cf-submit"]').trigger('click')
    await flushPromises()
    expect(createCustomField).not.toHaveBeenCalled()
    expect(wrapper.find('[data-test="cf-error"]').text()).toBe('字段键与字段名称不能为空')
  })

  it('枚举无选项本地拦下不发请求', async () => {
    const wrapper = await mountPanel()
    await wrapper.find('[data-test="cf-key"]').setValue('level')
    await wrapper.find('[data-test="cf-name"]').setValue('等级')
    await wrapper.find('[data-test="cf-type"]').setValue('ENUM')
    await wrapper.find('[data-test="cf-options"]').setValue(' , ')
    await wrapper.find('[data-test="cf-submit"]').trigger('click')
    await flushPromises()
    expect(createCustomField).not.toHaveBeenCalled()
    expect(wrapper.find('[data-test="cf-error"]').text()).toBe('枚举字段至少要有一个选项')
  })

  it('删除被公式引用时展示服务端 E30507 文案且行保留', async () => {
    deleteCustomField.mockRejectedValue(new Error('字段 cost_center 被公式列「成本差」引用，不能删除'))
    const wrapper = await mountPanel()
    await wrapper.find('[data-test="custom-field-delete"]').trigger('click')
    await flushPromises()
    expect(deleteCustomField).toHaveBeenCalledWith(7, 5)
    expect(wrapper.find('[data-test="cf-error"]').text()).toBe('字段 cost_center 被公式列「成本差」引用，不能删除')
    expect(wrapper.find('[data-test="custom-field-row-cost_center"]').exists()).toBe(true)
  })

  it('删除成功后从列表移除并通知外层', async () => {
    deleteCustomField.mockResolvedValue(undefined)
    const wrapper = await mountPanel()
    await wrapper.find('[data-test="custom-field-delete"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-test="custom-field-row-cost_center"]').exists()).toBe(false)
    expect(wrapper.emitted('changed')).toHaveLength(1)
  })
})