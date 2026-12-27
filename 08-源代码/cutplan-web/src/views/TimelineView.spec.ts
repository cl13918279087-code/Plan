import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import TimelineView from '@/views/TimelineView.vue'
import type { TaskVO } from '@/types'

/**
 * 时间线视图（S-22）。
 *
 * <p>钉住：只取一次全量、只画里程碑与阶段、空态、加载失败不白屏、
 * 导出图片真的触发下载（Image/Canvas/URL 打桩），导出失败只提示不炸页。
 */

const api = vi.hoisted(() => ({ fetchPlanTasks: vi.fn() }))
vi.mock('@/api/task', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/task')>()
  return { ...actual, fetchPlanTasks: api.fetchPlanTasks }
})

function task(pk: number, name: string, start: string | null, finish: string | null,
  extra: Partial<TaskVO> = {}): TaskVO {
  return {
    taskPk: pk, taskId: `T-${pk}`, planId: 1, parentPk: null, wbsCode: `${pk}`,
    sortNo: pk, level: 1, isSummary: false, name, stageId: null, systemId: null,
    planStart: start, planFinish: finish, durationMinutes: 60, calendarId: null,
    isMilestone: false, timeLocked: false, constraintType: 'ASAP', constraintDate: null,
    status: 'NOT_STARTED', progress: 0, ownerId: null, executorIds: [], version: 0,
    ...extra,
  }
}

const PHASE = task(1, '割接阶段', '2026-12-01T00:00:00+08:00', '2026-12-10T00:00:00+08:00',
  { isSummary: true })
const MILE = task(2, '投产完成', '2026-12-10T00:00:00+08:00', '2026-12-10T00:00:00+08:00',
  { isMilestone: true })
const LEAF = task(3, '普通任务', '2026-12-02T00:00:00+08:00', '2026-12-03T00:00:00+08:00')

async function mountView(planId = '7') {
  const wrapper = mount(TimelineView, { props: { planId } })
  await flushPromises()
  return wrapper
}

beforeEach(() => {
  setActivePinia(createPinia())
  api.fetchPlanTasks.mockReset()
})

afterEach(() => {
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('TimelineView', () => {
  it('只画阶段与里程碑，普通任务不上线', async () => {
    api.fetchPlanTasks.mockResolvedValue([PHASE, MILE, LEAF])
    const wrapper = await mountView()
    expect(api.fetchPlanTasks).toHaveBeenCalledWith(7)
    expect(wrapper.findAll('[data-test="phase"]')).toHaveLength(1)
    expect(wrapper.findAll('[data-test="milestone"]')).toHaveLength(1)
    expect(wrapper.text()).not.toContain('普通任务')
    expect(wrapper.find('[data-test="phase"]').attributes('style')).toContain('width: 100%')
  })

  it('无已排期任务时显示空态且导出按钮禁用', async () => {
    api.fetchPlanTasks.mockResolvedValue([])
    const wrapper = await mountView()
    expect(wrapper.find('[data-test="empty"]').exists()).toBe(true)
    expect(wrapper.find('[data-test="export"]').attributes('disabled')).toBeDefined()
  })

  it('有任务但无阶段/无里程碑时各自提示，不白屏', async () => {
    api.fetchPlanTasks.mockResolvedValue([LEAF])
    const wrapper = await mountView()
    expect(wrapper.find('[data-test="no-phase"]').exists()).toBe(true)
    expect(wrapper.find('[data-test="no-milestone"]').exists()).toBe(true)
  })

  it('加载失败显示错误', async () => {
    api.fetchPlanTasks.mockRejectedValue(new Error('网络断了'))
    const wrapper = await mountView()
    expect(wrapper.find('[data-test="error"]').text()).toContain('网络断了')
  })

  it('导出图片触发 PNG 下载', async () => {
    api.fetchPlanTasks.mockResolvedValue([PHASE, MILE])
    const anchor = { href: '', download: '', click: vi.fn() }
    const ctx = { drawImage: vi.fn() }
    const canvas = {
      width: 0, height: 0, getContext: vi.fn(() => ctx), toDataURL: vi.fn(() => 'data:image/png;base64,XX'),
    }
    vi.stubGlobal('Image', class {
      width = 1200
      height = 400
      onload: (() => void) | null = null
      onerror: (() => void) | null = null
      set src(_v: string) {
        this.onload?.()
      }
    })
    const revoke = vi.fn()
    Object.assign(URL, { createObjectURL: vi.fn(() => 'blob:tl'), revokeObjectURL: revoke })
    const wrapper = await mountView()
    const realCreate = document.createElement.bind(document)
    vi.spyOn(document, 'createElement').mockImplementation((tag: string) => {
      if (tag === 'canvas') {
        return canvas as unknown as HTMLElement
      }
      if (tag === 'a') {
        return anchor as unknown as HTMLElement
      }
      return realCreate(tag)
    })
    await wrapper.find('[data-test="export"]').trigger('click')
    await flushPromises()

    expect(anchor.click).toHaveBeenCalled()
    expect(anchor.download).toMatch(/^timeline-plan7-\d{8}-\d{4}\.png$/)
    expect(ctx.drawImage).toHaveBeenCalled()
    expect(revoke).toHaveBeenCalledWith('blob:tl')
    expect(wrapper.find('[data-test="export-error"]').exists()).toBe(false)
  })

  it('画布不可用时报错但不崩页', async () => {
    api.fetchPlanTasks.mockResolvedValue([PHASE, MILE])
    vi.stubGlobal('Image', class {
      width = 1200
      height = 400
      onload: (() => void) | null = null
      onerror: (() => void) | null = null
      set src(_v: string) {
        this.onload?.()
      }
    })
    const revoke = vi.fn()
    Object.assign(URL, { createObjectURL: vi.fn(() => 'blob:tl'), revokeObjectURL: revoke })
    const wrapper = await mountView()
    const realCreate = document.createElement.bind(document)
    vi.spyOn(document, 'createElement').mockImplementation((tag: string) => {
      if (tag === 'canvas') {
        return { getContext: () => null } as unknown as HTMLElement
      }
      if (tag === 'a') {
        return { click: vi.fn() } as unknown as HTMLElement
      }
      return realCreate(tag)
    })
    await wrapper.find('[data-test="export"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-test="export-error"]').text()).toContain('画布不可用')
    expect(wrapper.findAll('[data-test="phase"]')).toHaveLength(1)
  })
})