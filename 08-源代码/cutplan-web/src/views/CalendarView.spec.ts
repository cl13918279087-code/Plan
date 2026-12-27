import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import CalendarView from '@/views/CalendarView.vue'
import { MAX_PER_DAY } from '@/utils/calendarView'
import type { TaskVO } from '@/types'

/**
 * 日历视图（S-21）。
 *
 * <p>钉住：只取一次全量、网格 42/7 格、超出折叠可展开、翻页标题变化、
 * 加载失败不白屏。日期用「上海今天」现算，不依赖运行机器时区。
 */

const api = vi.hoisted(() => ({ fetchPlanTasks: vi.fn() }))
vi.mock('@/api/task', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/task')>()
  return { ...actual, fetchPlanTasks: api.fetchPlanTasks }
})

const push = vi.fn()
vi.mock('vue-router', () => ({ useRouter: () => ({ push }) }))

/** 上海时区的今天 yyyy-MM-dd。 */
function shanghaiToday(): string {
  return new Date(Date.now() + 8 * 3_600_000).toISOString().slice(0, 10)
}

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

async function mountView(planId = '7') {
  const wrapper = mount(CalendarView, { props: { planId } })
  await flushPromises()
  return wrapper
}

beforeEach(() => {
  setActivePinia(createPinia())
  api.fetchPlanTasks.mockReset()
  push.mockReset()
})

describe('CalendarView', () => {
  it('月视图渲染 42 格与星期表头', async () => {
    api.fetchPlanTasks.mockResolvedValue([])
    const wrapper = await mountView()
    expect(wrapper.findAll('.cal-head')).toHaveLength(7)
    expect(wrapper.findAll('.cal-cell')).toHaveLength(42)
    expect(api.fetchPlanTasks).toHaveBeenCalledWith(7)
  })

  it('今天开始/完成的叶子任务进格，里程碑带菱形标记', async () => {
    const d = shanghaiToday()
    api.fetchPlanTasks.mockResolvedValue([
      task(1, '当日短任务', `${d}T08:00:00+08:00`, `${d}T09:00:00+08:00`),
      task(2, '上线里程碑', `${d}T10:00:00+08:00`, `${d}T10:00:00+08:00`, { isMilestone: true }),
    ])
    const wrapper = await mountView()
    const cell = wrapper.find(`[data-day="${d}"]`)
    expect(cell.exists()).toBe(true)
    expect(cell.text()).toContain('当日短任务')
    expect(cell.text()).toContain('◆ 上线里程碑')
    // 同日任务不会同时出现「进行中」色条
    expect(cell.findAll('.cal-item--ongoing')).toHaveLength(0)
  })

  it('超过上限折叠成「+N 更多」，点击就地展开', async () => {
    const d = shanghaiToday()
    const many: TaskVO[] = []
    for (let i = 0; i < MAX_PER_DAY + 2; i++) {
      many.push(task(100 + i, `任务-${i}`, `${d}T08:00:00+08:00`, `${d}T08:30:00+08:00`))
    }
    api.fetchPlanTasks.mockResolvedValue(many)
    const wrapper = await mountView()
    const cell = wrapper.find(`[data-day="${d}"]`)
    const total = cell.findAll('.cal-item').length
    expect(total).toBe(MAX_PER_DAY)
    const more = cell.find('[data-test="more"]')
    expect(more.text()).toBe('+7 更多')
    await more.trigger('click')
    await flushPromises()
    expect(cell.find('[data-test="more"]').exists()).toBe(false)
    expect(cell.find('[data-test="collapse"]').exists()).toBe(true)
  })

  it('当日有截止任务时该格标红并显示条数', async () => {
    const d = shanghaiToday()
    api.fetchPlanTasks.mockResolvedValue([
      task(9, '有截止', `${d}T08:00:00+08:00`, `${d}T09:00:00+08:00`, {
        deadline: `${d}T18:00:00+08:00`,
      }),
    ])
    const wrapper = await mountView()
    const cell = wrapper.find(`[data-day="${d}"]`)
    expect(cell.classes()).toContain('cal-cell--deadline')
    expect(cell.find('.cal-deadline').text()).toBe('截止 1')
  })

  it('切到周视图为 7 格，翻页改标题', async () => {
    api.fetchPlanTasks.mockResolvedValue([])
    const wrapper = await mountView()
    const title = wrapper.find('[data-test="title"]').text()
    await wrapper.find('[data-test="mode-week"]').trigger('click')
    expect(wrapper.findAll('.cal-cell')).toHaveLength(7)
    // 周视图每格有 24 小时条
    expect(wrapper.find('[data-test="hours"]').findAll('.cal-hour')).toHaveLength(24)
    expect(wrapper.find('[data-test="title"]').text()).not.toBe(title)
    await wrapper.find('[data-test="next"]').trigger('click')
    expect(wrapper.find('[data-test="title"]').text()).not.toBe(title)
  })

  it('加载失败显示错误文案，不渲染空网格混淆视听', async () => {
    api.fetchPlanTasks.mockRejectedValueOnce(new Error('接口超时'))
    const wrapper = await mountView()
    expect(wrapper.find('[data-test="error"]').text()).toContain('接口超时')
    expect(wrapper.find('.cal-grid').exists()).toBe(false)
  })
})