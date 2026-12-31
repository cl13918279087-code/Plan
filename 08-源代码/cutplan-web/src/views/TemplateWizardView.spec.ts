import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import TemplateWizardView from '@/views/TemplateWizardView.vue'
import type { PlanTemplateSummary } from '@/api/planTemplate'

/**
 * 套用模板建计划向导（S-20c2）。
 *
 * <p>钉住：模板为 0 时不给空表单（否则必撞 400）、校验不过不发请求、
 * 成功后跳新计划甘特、连点只发一次（第二次会撞号）、失败文案就地展示且不跳转。
 */

const push = vi.fn()
vi.mock('vue-router', () => ({
  useRouter: () => ({ push }),
}))

const fetchPlanTemplates = vi.fn()
const instantiateTemplate = vi.fn()
vi.mock('@/api/planTemplate', () => ({
  fetchPlanTemplates: (...args: unknown[]) => fetchPlanTemplates(...args),
  instantiateTemplate: (...args: unknown[]) => instantiateTemplate(...args),
}))

const TEMPLATES: PlanTemplateSummary[] = [
  {
    templateKey: 'cutover-std', templateName: '标准割接', version: 3,
    remark: '', taskCount: 12, dependencyCount: 9,
  },
]

async function mountView() {
  const wrapper = mount(TemplateWizardView)
  await flushPromises()
  return wrapper
}

async function fill(wrapper: Awaited<ReturnType<typeof mountView>>) {
  await wrapper.find('select').setValue('cutover-std')
  const inputs = wrapper.findAll('input')
  await inputs[0].setValue('CP-2027-001')
  await inputs[1].setValue('2027 年第一次投产')
  await inputs[2].setValue('B202701')
  await inputs[3].setValue('2027-01-04T20:00')
  await inputs[4].setValue('2027-01-05T06:00')
}

beforeEach(() => {
  push.mockReset()
  fetchPlanTemplates.mockReset()
  instantiateTemplate.mockReset()
  fetchPlanTemplates.mockResolvedValue(TEMPLATES)
})

describe('TemplateWizardView', () => {
  it('模板为 0 时显示空态，不渲染表单', async () => {
    fetchPlanTemplates.mockResolvedValue([])
    const wrapper = await mountView()
    expect(wrapper.text()).toContain('还没有可用模板')
    expect(wrapper.find('form').exists()).toBe(false)
  })

  it('空态「去计划列表存为模板」按钮跳回计划列表（入口接通，S-80）', async () => {
    fetchPlanTemplates.mockResolvedValue([])
    const wrapper = await mountView()
    await wrapper.find('[data-test="go-save-template"]').trigger('click')
    expect(push).toHaveBeenCalledWith({ name: 'plan-list' })
  })

  it('模板加载失败显示错误并可重试', async () => {
    fetchPlanTemplates.mockRejectedValueOnce(new Error('后端挂了'))
    const wrapper = await mountView()
    expect(wrapper.text()).toContain('后端挂了')
    fetchPlanTemplates.mockResolvedValue(TEMPLATES)
    await wrapper.find('button').trigger('click')
    await flushPromises()
    expect(wrapper.find('form').exists()).toBe(true)
  })

  it('校验不过不发请求，并就地报错', async () => {
    const wrapper = await mountView()
    await wrapper.find('form').trigger('submit')
    await flushPromises()
    expect(instantiateTemplate).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('请先选择模板')
    expect(wrapper.text()).toContain('计划编号必填')
  })

  it('成功后跳新计划的甘特', async () => {
    instantiateTemplate.mockResolvedValue({
      planPk: 88, calendarId: 5, templateKey: 'cutover-std', templateVersion: 3, taskCount: 12,
    })
    const wrapper = await mountView()
    await fill(wrapper)
    await wrapper.find('form').trigger('submit')
    await flushPromises()
    expect(instantiateTemplate).toHaveBeenCalledWith('cutover-std', {
      newPlanCode: 'CP-2027-001',
      newPlanName: '2027 年第一次投产',
      batchNo: 'B202701',
      start: new Date('2027-01-04T20:00').toISOString(),
      finish: new Date('2027-01-05T06:00').toISOString(),
    })
    expect(push).toHaveBeenCalledWith({ name: 'gantt', params: { planId: '88' } })
  })

  it('失败时就地展示后端文案且不跳转，按钮恢复可点', async () => {
    instantiateTemplate.mockRejectedValue(new Error('模板骨架解析失败'))
    const wrapper = await mountView()
    await fill(wrapper)
    await wrapper.find('form').trigger('submit')
    await flushPromises()
    expect(wrapper.text()).toContain('创建计划失败：模板骨架解析失败')
    expect(push).not.toHaveBeenCalled()
    const btn = wrapper.find('button[type="submit"]')
    expect(btn.attributes('disabled')).toBeUndefined()
  })

  it('提交中连点只发一次请求', async () => {
    let resolve!: (v: unknown) => void
    instantiateTemplate.mockReturnValue(new Promise((r) => { resolve = r }))
    const wrapper = await mountView()
    await fill(wrapper)
    const form = wrapper.find('form')
    await form.trigger('submit')
    await form.trigger('submit')
    expect(instantiateTemplate).toHaveBeenCalledTimes(1)
    resolve({ planPk: 88, calendarId: 5, templateKey: 'cutover-std', templateVersion: 3, taskCount: 12 })
    await flushPromises()
    expect(push).toHaveBeenCalledTimes(1)
  })
})
