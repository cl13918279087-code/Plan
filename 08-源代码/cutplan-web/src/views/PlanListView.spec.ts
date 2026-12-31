import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import PlanListView from '@/views/PlanListView.vue'
import type { PlanVO } from '@/types'

/**
 * 计划列表页（S-64）。
 *
 * <p>只钉会静默出错的分支：四种计划角色只翻中两个（OWNER/AUDITOR 露英文，
 * 同一列中英混排，用户以为那是另一种东西）、割接窗口时间按 UTC 原样摆出来（差 8 小时，
 * 用户照错时间集合）、取列表失败仍显示「暂无计划」（把「取不到」说成「没你的计划」）。
 */

const loadPlans = vi.fn()
const select = vi.fn()
const push = vi.fn()
const savePlanTemplate = vi.fn()

vi.mock('@/api/planTemplate', () => ({
  savePlanTemplate: (...args: unknown[]) => savePlanTemplate(...args),
}))
const state: { plans: PlanVO[]; total: number } = { plans: [], total: 0 }

vi.mock('@/stores/planStore', () => ({
  usePlanStore: () => ({
    get plans() {
      return state.plans
    },
    get total() {
      return state.total
    },
    loadPlans,
    select,
  }),
}))

vi.mock('vue-router', () => ({
  useRouter: () => ({ push }),
}))

function plan(over: Partial<PlanVO> = {}): PlanVO {
  return {
    id: 7,
    planCode: 'P2027-01',
    planName: '核心系统切换',
    batchNo: '2027-01',
    cutoverStart: '2027-01-04T12:00:00Z',
    cutoverFinish: '2027-01-04T22:00:00Z',
    calendarId: null,
    status: 'DRAFT',
    planVersion: 1,
    role: 'OWNER',
    ...over,
  }
}

async function mountView() {
  const wrapper = mount(PlanListView)
  await flushPromises()
  return wrapper
}

beforeEach(() => {
  loadPlans.mockReset()
  select.mockReset()
  push.mockReset()
  savePlanTemplate.mockReset()
  state.plans = []
  state.total = 0
})

describe('PlanListView 我的角色', () => {
  it('四种计划角色都翻成中文，不留英文枚举名', async () => {
    state.plans = [
      plan({ id: 1, role: 'OWNER' }),
      plan({ id: 2, role: 'EDITOR' }),
      plan({ id: 3, role: 'VIEWER' }),
      plan({ id: 4, role: 'AUDITOR' }),
    ]
    state.total = 4
    const wrapper = await mountView()
    const cells = wrapper.findAll('tbody tr').map((tr) => tr.findAll('td')[4].text())
    expect(cells).toEqual(['所有者', '编辑', '查看', '审计'])
  })

  it('角色缺失显破折号、未知值原样显示（不猜成查看）', async () => {
    state.plans = [plan({ id: 1, role: undefined }), plan({ id: 2, role: 'GUEST' })]
    state.total = 2
    const wrapper = await mountView()
    const cells = wrapper.findAll('tbody tr').map((tr) => tr.findAll('td')[4].text())
    expect(cells).toEqual(['—', 'GUEST'])
  })
})

describe('PlanListView 计划状态', () => {
  it('四种生命周期状态翻成中文，不留英文枚举名', async () => {
    state.plans = [
      plan({ id: 1, status: 'DRAFT' }),
      plan({ id: 2, status: 'REVIEW' }),
      plan({ id: 3, status: 'APPROVED' }),
      plan({ id: 4, status: 'ARCHIVED' }),
    ]
    state.total = 4
    const wrapper = await mountView()
    const cells = wrapper.findAll('tbody tr').map((tr) => tr.findAll('td')[3].text())
    expect(cells).toEqual(['草稿', '评审中', '已审批', '已归档'])
  })

  it('状态缺失显破折号、未知值原样显示（不猜成草稿）', async () => {
    state.plans = [plan({ id: 1, status: '' }), plan({ id: 2, status: 'CANCELLED' })]
    state.total = 2
    const wrapper = await mountView()
    const cells = wrapper.findAll('tbody tr').map((tr) => tr.findAll('td')[3].text())
    expect(cells).toEqual(['—', 'CANCELLED'])
  })
})

describe('PlanListView 割接窗口与状态', () => {
  it('割接窗口按本地时区显示到分钟，空值留空不显 Invalid Date', async () => {
    state.plans = [plan({ id: 1, cutoverStart: '', cutoverFinish: '' })]
    state.total = 1
    const wrapper = await mountView()
    expect(wrapper.findAll('tbody tr')[0].findAll('td')[5].text()).toBe('~')

    state.plans = [plan({ id: 2 })]
    state.total = 1
    const w2 = await mountView()
    const text = w2.findAll('tbody tr')[0].findAll('td')[5].text()
    // 同一条时间：本地时区渲染，且起止都在同一行「A ~ B」
    const local = new Date('2027-01-04T12:00:00Z')
    const p = (n: number) => String(n).padStart(2, '0')
    const expectStart = `${local.getFullYear()}-${p(local.getMonth() + 1)}-${p(local.getDate())} ${p(local.getHours())}:${p(local.getMinutes())}`
    expect(text.startsWith(expectStart)).toBe(true)
    expect(text).toContain(' ~ ')
    expect(text).not.toContain('Invalid')
  })

  it('取列表失败显红字且不落「暂无计划」空态', async () => {
    loadPlans.mockRejectedValue(new Error('网络异常'))
    const wrapper = await mountView()
    expect(wrapper.text()).toContain('网络异常')
    expect(wrapper.text()).not.toContain('暂无计划')
    expect(wrapper.find('table').exists()).toBe(false)
  })

  it('空计划显示空态与共 0 个', async () => {
    const wrapper = await mountView()
    expect(wrapper.text()).toContain('共 0 个计划')
    expect(wrapper.text()).toContain('暂无计划')
  })
})

describe('PlanListView 跳转', () => {
  it('打开甘特先 select 再跳路由；模板向导与用户姓名各走自己的路由名', async () => {
    state.plans = [plan({ id: 9 })]
    state.total = 1
    select.mockResolvedValue(undefined)
    push.mockResolvedValue(undefined)
    const wrapper = await mountView()

    await wrapper.findAll('tbody tr')[0].findAll('button')[0].trigger('click')
    await flushPromises()
    expect(select).toHaveBeenCalledWith(9)
    expect(push).toHaveBeenCalledWith({ name: 'gantt', params: { planId: '9' } })

    const top = wrapper.findAll('section > p > button')
    await top[0].trigger('click')
    await top[1].trigger('click')
    expect(push).toHaveBeenCalledWith({ name: 'template-wizard' })
    expect(push).toHaveBeenCalledWith({ name: 'users' })
  })
})

describe('PlanListView 存为模板（S-80）', () => {
  it('行上入口打开弹窗，保存成功后提示含模板名与版本', async () => {
    state.plans = [plan({ id: 9 })]
    state.total = 1
    savePlanTemplate.mockResolvedValue({ id: 3, templateKey: 'cutover-std', templateName: '标准割接', version: 2 })
    const wrapper = await mountView()
    expect(wrapper.find('[data-test="save-template-dialog"]').exists()).toBe(false)
    await wrapper.find('[data-test="save-template"]').trigger('click')
    expect(wrapper.find('[data-test="save-template-dialog"]').exists()).toBe(true)
    await wrapper.find('[data-test="st-key"]').setValue('cutover-std')
    await wrapper.find('[data-test="st-name"]').setValue('标准割接')
    await wrapper.find('[data-test="save-template-dialog"] form').trigger('submit')
    await flushPromises()
    expect(savePlanTemplate).toHaveBeenCalledWith({
      planId: 9, templateKey: 'cutover-std', templateName: '标准割接', remark: null,
    })
    expect(wrapper.find('[data-test="save-template-dialog"]').exists()).toBe(false)
    expect(wrapper.find('[data-test="template-saved"]').text()).toContain('标准割接')
    expect(wrapper.find('[data-test="template-saved"]').text()).toContain('第 2 版')
  })
})
