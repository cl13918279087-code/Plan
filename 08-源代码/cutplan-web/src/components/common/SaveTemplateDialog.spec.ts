import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import SaveTemplateDialog from '@/components/common/SaveTemplateDialog.vue'
import { ApiError } from '@/api/client'

const savePlanTemplate = vi.fn()
vi.mock('@/api/planTemplate', () => ({
  savePlanTemplate: (...args: unknown[]) => savePlanTemplate(...args),
}))

async function mountDialog() {
  const wrapper = mount(SaveTemplateDialog, { props: { planId: 7, planLabel: 'P2027-01 核心系统切换' } })
  return wrapper
}

beforeEach(() => {
  savePlanTemplate.mockReset()
})

describe('SaveTemplateDialog', () => {
  it('空表单不发请求并逐字段报错', async () => {
    const wrapper = await mountDialog()
    await wrapper.find('form').trigger('submit')
    await flushPromises()
    expect(savePlanTemplate).not.toHaveBeenCalled()
    expect(wrapper.find('[data-test="st-key-error"]').text()).toBe('模板标识必填')
    expect(wrapper.find('[data-test="st-name-error"]').text()).toBe('模板名称必填')
  })

  it('合法提交发 planId/trim 后载荷并向上抛 saved', async () => {
    savePlanTemplate.mockResolvedValue({ id: 3, templateKey: 'cutover-std', templateName: '标准割接', version: 2 })
    const wrapper = await mountDialog()
    await wrapper.find('[data-test="st-key"]').setValue(' cutover-std ')
    await wrapper.find('[data-test="st-name"]').setValue(' 标准割接 ')
    await wrapper.find('[data-test="st-remark"]').setValue('  第一次投产  ')
    await wrapper.find('form').trigger('submit')
    await flushPromises()
    expect(savePlanTemplate).toHaveBeenCalledWith({
      planId: 7, templateKey: 'cutover-std', templateName: '标准割接', remark: '第一次投产',
    })
    expect(wrapper.emitted('saved')![0][0]).toEqual({
      id: 3, templateKey: 'cutover-std', templateName: '标准割接', version: 2,
    })
  })

  it('后端 E30509 就地显中文提示、不抛 saved，可再次提交', async () => {
    savePlanTemplate.mockRejectedValueOnce(new ApiError('E30509', '模板标识只能含字母数字下划线短横', 409, 't1'))
    const wrapper = await mountDialog()
    await wrapper.find('[data-test="st-key"]').setValue('cutover-std')
    await wrapper.find('[data-test="st-name"]').setValue('标准')
    await wrapper.find('form').trigger('submit')
    await flushPromises()
    expect(wrapper.find('[data-test="st-submit-error"]').text()).toBe('模板标识只能含字母数字下划线短横')
    expect(wrapper.emitted('saved')).toBeUndefined()
    expect(wrapper.find('button[type="submit"]').attributes('disabled')).toBeUndefined()
  })

  it('连点只发一次请求', async () => {
    let resolve!: (v: unknown) => void
    savePlanTemplate.mockReturnValue(new Promise((r) => { resolve = r }))
    const wrapper = await mountDialog()
    await wrapper.find('[data-test="st-key"]').setValue('k')
    await wrapper.find('[data-test="st-name"]').setValue('n')
    await wrapper.find('form').trigger('submit')
    await wrapper.find('form').trigger('submit')
    expect(savePlanTemplate).toHaveBeenCalledTimes(1)
    resolve({ id: 1, templateKey: 'k', templateName: 'n', version: 1 })
    await flushPromises()
  })
})
