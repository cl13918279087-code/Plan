import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { nextTick } from 'vue'
import FilterToolbar from '@/components/common/FilterToolbar.vue'
import { __resetTaskFilterRegistry } from '@/composables/useTaskFilter'
import { useTaskStore } from '@/stores/taskStore'
import type { TaskVO } from '@/types'

/**
 * 视图接口替身（S-30c3：视图改存服务端）：按后端语义做同名覆盖 upsert，
 * 主键由服务端定——本地自己造 id 会让「同名覆盖主键不变」这条在测试里假绿。
 */
const viewApi = vi.hoisted(() => {
  const rows: { id: number; name: string; criteria: Record<string, unknown> }[] = []
  return {
    rows,
    fetchPlanViews: vi.fn(async () => rows.map((r) => ({ ...r }))),
    savePlanView: vi.fn(async (_p: number, name: string, criteria: Record<string, unknown>) => {
      const same = rows.find((r) => r.name === name)
      if (same) {
        same.criteria = criteria
        return { ...same }
      }
      const created = { id: 100 + rows.length, name, criteria }
      rows.push(created)
      return { ...created }
    }),
    deletePlanView: vi.fn(async (_p: number, id: number) => {
      const i = rows.findIndex((r) => r.id === id)
      if (i >= 0) {
        rows.splice(i, 1)
      }
    }),
  }
})
vi.mock('@/api/planView', () => viewApi)

/**
 * 筛选工具栏（需求 4.17.4，切片 S-07）。
 *
 * <p>钉的是「界面控件 → 行数据」这条链路：改了条件树里的可见行必须跟着变，
 * 每页条数要真的把行切短，列显隐要能落成隐藏状态。只看控件状态不看行数，
 * 会出现「条件选上了但列表没动」这种最难被发现的假实现。
 */

function task(over: Partial<TaskVO> = {}): TaskVO {
  return {
    taskPk: 1, taskId: 'T-1', planId: 7, parentPk: null, wbsCode: '1', sortNo: 1, level: 1,
    isSummary: false, name: '主机切换', stageId: null, systemId: null, planStart: null,
    planFinish: null, durationMinutes: 60, calendarId: null, isMilestone: false,
    timeLocked: false, constraintType: 'ASAP', constraintDate: null, status: 'IN_PROGRESS',
    progress: 0, ownerId: 1, executorIds: [], version: 1, ...over,
  }
}

beforeEach(() => {
  setActivePinia(createPinia())
  sessionStorage.clear()
  __resetTaskFilterRegistry()
  viewApi.rows.length = 0
})

function seed() {
  const store = useTaskStore()
  const tasks = [
    task({ taskPk: 1, name: '主机切换', status: 'IN_PROGRESS' }),
    task({ taskPk: 2, name: '网络割接', status: 'DONE' }),
    task({ taskPk: 3, name: '数据迁移', status: 'DONE' }),
  ]
  store.orderedPks = [1, 2, 3]
  store.merge(tasks)
  return store
}

describe('FilterToolbar', () => {
  it('关键词输入把行过滤掉，命中数与总数分开显示', async () => {
    const store = seed()
    const wrapper = mount(FilterToolbar, { props: { planId: 7 } })
    await wrapper.find('[data-test="filter-keyword"]').setValue('网络')
    await nextTick()
    expect(store.flatRows).toEqual([2])
    expect(wrapper.find('[data-test="filter-count"]').text()).toContain('命中 1 条')
    expect(wrapper.find('[data-test="filter-count"]').text()).toContain('共 3 条')
  })

  it('每页条数切成两页，翻页按钮在两端禁用', async () => {
    const store = useTaskStore()
    const tasks = Array.from({ length: 60 }, (_, i) =>
      task({ taskPk: i + 1, taskId: `T-${i + 1}`, wbsCode: `${i + 1}`, sortNo: i + 1, name: `任务${i + 1}` }))
    store.orderedPks = tasks.map((t) => t.taskPk)
    store.merge(tasks)

    const wrapper = mount(FilterToolbar, { props: { planId: 7 } })
    await wrapper.find('[data-test="filter-page-size"]').setValue('50')
    await nextTick()
    expect(store.flatRows).toHaveLength(50)
    expect(wrapper.find('[data-test="page-info"]').text()).toBe('第 1 / 2 页')
    expect(wrapper.find('[data-test="page-prev"]').attributes('disabled')).toBeDefined()

    await wrapper.find('[data-test="page-next"]').trigger('click')
    await nextTick()
    expect(store.flatRows).toHaveLength(10)
    expect(wrapper.find('[data-test="page-next"]').attributes('disabled')).toBeDefined()
  })

  it('保存视图后可从下拉切换回来，条件整体恢复', async () => {
    seed()
    const wrapper = mount(FilterToolbar, { props: { planId: 7 } })
    await wrapper.find('[data-test="filter-status"]').setValue('DONE')
    await wrapper.find('[data-test="view-name"]').setValue('已完成')
    await wrapper.find('[data-test="view-save"]').trigger('click')
    await flushPromises()
    await nextTick()
    expect(wrapper.find('[data-test="filter-notice"]').text()).toContain('已完成')
    expect(viewApi.savePlanView).toHaveBeenCalledTimes(1)

    await wrapper.find('[data-test="filter-reset"]').trigger('click')
    await nextTick()
    const options = wrapper.findAll('[data-test="view-select"] option')
    expect(options.length).toBe(2)
    const id = options[1].attributes('value')!
    await wrapper.find('[data-test="view-select"]').setValue(id)
    await flushPromises()
    await nextTick()
    expect((wrapper.find('[data-test="filter-status"]').element as HTMLSelectElement).value)
      .toBe('DONE')
  })

  it('刷新按钮重拉服务端视图清单：新增的出现在下拉，失败给可见提示', async () => {
    seed()
    const wrapper = mount(FilterToolbar, { props: { planId: 7 } })
    await flushPromises()
    expect(wrapper.findAll('[data-test="view-select"] option')).toHaveLength(1)

    // 别处（另一台机器/同事）保存了一条视图
    viewApi.rows.push({ id: 55, name: '本周到期', criteria: { timeRange: 'dueThisWeek' } })
    await wrapper.find('[data-test="view-reload"]').trigger('click')
    await flushPromises()
    const options = wrapper.findAll('[data-test="view-select"] option')
    expect(options).toHaveLength(2)
    expect(options[1].text()).toBe('本周到期')

    viewApi.fetchPlanViews.mockRejectedValueOnce(new Error('断网'))
    await wrapper.find('[data-test="view-reload"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-test="filter-notice"]').text()).toContain('刷新视图清单失败')
    // 失败不清空已有条目
    expect(wrapper.findAll('[data-test="view-select"] option')).toHaveLength(2)
  })

  it('列显隐：勾选状态反映隐藏位，取消勾选后变为隐藏', async () => {
    seed()
    const wrapper = mount(FilterToolbar, {
      props: {
        planId: 7,
        formulaColumns: [
          { id: 1, fieldKey: 'f_cost', fieldName: '成本', expression: '', decimals: 2, sortNo: 1, formulaVersion: 1 },
        ],
      },
    })
    const box = wrapper.find('[data-test="col-f_cost"]')
    expect((box.element as HTMLInputElement).checked).toBe(true)
    await box.setValue(false)
    await nextTick()
    expect(wrapper.vm.$.props.formulaColumns).toHaveLength(1)
    const hidden = wrapper.find('[data-test="col-f_cost"]')
    expect((hidden.element as HTMLInputElement).checked).toBe(false)
  })

  it('时间范围下拉选「本周到期」时下推服务端并提示，选回不限后恢复本地过滤', async () => {
    const store = seed()
    const server = vi.spyOn(store, 'loadPlanServer').mockResolvedValue(undefined)
    const full = vi.spyOn(store, 'loadPlan').mockResolvedValue(undefined)
    const wrapper = mount(FilterToolbar, { props: { planId: 7 } })
    expect(wrapper.find('[data-test="filter-server-hint"]').exists()).toBe(false)

    await wrapper.find('[data-test="filter-time-range"]').setValue('dueThisWeek')
    await nextTick()
    expect(server).toHaveBeenCalledTimes(1)
    const params = server.mock.calls[0]![1]
    expect(Object.keys(params)).toEqual(['deadlineFrom', 'deadlineTo'])
    expect(wrapper.find('[data-test="filter-server-hint"]').exists()).toBe(true)

    await wrapper.find('[data-test="filter-time-range"]').setValue('')
    await nextTick()
    expect(full).toHaveBeenCalled()
    expect(wrapper.find('[data-test="filter-server-hint"]').exists()).toBe(false)
  })

  it('自定义字段有列定义时给下拉（选项为列键），选上后下推服务端', async () => {
    const store = seed()
    const server = vi.spyOn(store, 'loadPlanServer').mockResolvedValue(undefined)
    const wrapper = mount(FilterToolbar, {
      props: {
        planId: 7,
        customFields: [{
          id: 1, planId: 7, fieldKey: 'cutover_window', fieldName: '割接窗口',
          fieldType: 'TEXT',
          validation: { required: false, minLength: null, maxLength: null,
            pattern: null, minimum: null, maximum: null, options: [] },
          sortNo: 1,
        }],
      },
    })
    const select = wrapper.find('[data-test="filter-cf-key"]')
    expect(select.element.tagName).toBe('SELECT')
    const optionValues = select.findAll('option').map((o) => (o.element as HTMLOptionElement).value)
    expect(optionValues).toEqual(['', 'cutover_window'])

    await select.setValue('cutover_window')
    await nextTick()
    expect(server).toHaveBeenCalledTimes(1)
    expect(server.mock.calls[0]![1]).toEqual({ cfKey: 'cutover_window' })
  })

  it('状态下拉只列 TaskStatus 枚举五值：选受阻/已取消真的命中，不再有枚举外的「暂停」', async () => {
    const store = useTaskStore()
    const tasks = [
      task({ taskPk: 1, name: '卡住的任务', status: 'BLOCKED' }),
      task({ taskPk: 2, name: '撤掉的任务', status: 'CANCELLED' }),
      task({ taskPk: 3, name: '正常任务', status: 'IN_PROGRESS' }),
    ]
    store.orderedPks = [1, 2, 3]
    store.merge(tasks)
    const wrapper = mount(FilterToolbar, { props: { planId: 7 } })
    const select = wrapper.find('[data-test="filter-status"]')
    const optionValues = select.findAll('option').map((o) => (o.element as HTMLOptionElement).value)
    expect(optionValues).toEqual(['', 'NOT_STARTED', 'IN_PROGRESS', 'DONE', 'BLOCKED', 'CANCELLED'])
    // 取值必须在后端 TaskStatus 里，否则服务端 TaskListQueryParser 直接报 E10001（选「暂停」必报）
    expect(optionValues).not.toContain('PAUSED')

    await select.setValue('BLOCKED')
    await nextTick()
    expect(store.flatRows).toEqual([1])

    await select.setValue('CANCELLED')
    await nextTick()
    expect(store.flatRows).toEqual([2])
  })

  it('自定义字段没有列定义时退回手填输入框', () => {
    seed()
    const wrapper = mount(FilterToolbar, { props: { planId: 7 } })
    expect(wrapper.find('[data-test="filter-cf-key"]').element.tagName).toBe('INPUT')
  })
})