import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import TaskDrawer from '@/components/gantt/TaskDrawer.vue'
import { useTaskStore } from '@/stores/taskStore'
import type { TaskVO } from '@/types'

/**
 * 任务编辑抽屉（T-S3-09 验收：字段与 §7.3 一致、保存后回填 version）。
 *
 * <p>重点测三类「改错了才发现」的地方：
 * 保存时必须带 version（不带就绕过并发校验）、
 * 保存后必须回填服务端快照（拿本地值冒充会显示库里不存在的假时间）、
 * 汇总任务的工期必须锁死（否则用户改了也没用，只会白提交一次）。
 */

const mockUpdate = vi.fn()
const mockCreateDep = vi.fn()
const mockRemoveDep = vi.fn()

vi.mock('@/api/task', () => ({
  updateTask: (...args: unknown[]) => mockUpdate(...args),
}))

vi.mock('@/api/schedule', () => ({
  createDependency: (...args: unknown[]) => mockCreateDep(...args),
  removeDependency: (...args: unknown[]) => mockRemoveDep(...args),
}))

const T0 = '2026-12-20T00:00:00.000Z'

function task(over: Partial<TaskVO> = {}): TaskVO {
  return {
    taskPk: 1000,
    taskId: '100001',
    planId: 1,
    parentPk: null,
    wbsCode: '1',
    sortNo: 1,
    level: 1,
    isSummary: false,
    name: '切换数据库',
    stageId: null,
    systemId: null,
    planStart: T0,
    planFinish: '2026-12-20T01:00:00.000Z',
    durationMinutes: 60,
    calendarId: null,
    isMilestone: false,
    timeLocked: false,
    constraintType: 'ASAP',
    constraintDate: null,
    status: 'NOT_STARTED',
    progress: 0,
    ownerId: 7,
    executorIds: [],
    version: 3,
    ...over,
  }
}

function seed(tasks: TaskVO[], deps: [number, number[]][] = []): void {
  setActivePinia(createPinia())
  const store = useTaskStore()
  store.merge(tasks)
  store.orderedPks = tasks.map(t => t.taskPk)
  // store 收的是扁平的边表（前置→后继一条一条），按前置分组是画线时用的
  let depId = 1
  store.setDependencies(
    deps.flatMap(([succ, preds]) => preds.map(p => ({
      depId: depId++,
      predecessorId: p,
      successorId: succ,
      depType: 'FS',
      lagMinutes: 0,
    }))),
  )
}

function mountDrawer(taskPk: number | null = 1000) {
  return mount(TaskDrawer, { props: { taskPk, planId: 1 } })
}

describe('TaskDrawer', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('打开时用任务当前值填表（工期统一按分钟显示）', () => {
    seed([task()])
    const wrapper = mountDrawer()

    expect((wrapper.find('[data-test="name"]').element as HTMLInputElement).value)
      .toBe('切换数据库')
    expect((wrapper.find('[data-test="duration"]').element as HTMLInputElement).value)
      .toBe('60')
    expect((wrapper.find('[data-test="unit"]').element as HTMLSelectElement).value)
      .toBe('MINUTE')
  })

  it('保存时带 version 与表单值，成功后回填服务端快照并关闭', async () => {
    seed([task()])
    mockUpdate.mockResolvedValue(task({ name: '切换数据库-改', version: 4 }))
    const wrapper = mountDrawer()

    await wrapper.find('[data-test="name"]').setValue('切换数据库-改')
    await wrapper.find('[data-test="save"]').trigger('click')
    await flushPromises()

    expect(mockUpdate).toHaveBeenCalledTimes(1)
    const [pk, patch] = mockUpdate.mock.calls[0]
    expect(pk).toBe(1000)
    expect(patch.version).toBe(3)
    expect(patch.name).toBe('切换数据库-改')

    // 回填服务端快照：version 必须变成 4，否则下一次保存又被自己挡下
    expect(useTaskStore().get(1000)?.version).toBe(4)
    expect(wrapper.emitted('saved')).toBeTruthy()
    expect(wrapper.emitted('close')).toBeTruthy()
  })

  it('409 版本冲突时抛出 conflict 事件并提示重新载入，不清空用户输入', async () => {
    seed([task()])
    mockUpdate.mockRejectedValue({
      response: { status: 409, data: { code: 'E30220', data: { version: 9 } } },
    })
    const wrapper = mountDrawer()

    await wrapper.find('[data-test="name"]').setValue('改了一半')
    await wrapper.find('[data-test="save"]').trigger('click')
    await flushPromises()

    const conflicts = wrapper.emitted('conflict')
    expect(conflicts).toBeTruthy()
    expect(conflicts?.[0][2]).toBe(9)
    expect(wrapper.find('[data-test="conflict"]').exists()).toBe(true)
    // 没关抽屉：关掉等于把用户刚敲的内容丢了
    expect(wrapper.emitted('close')).toBeFalsy()
    expect((wrapper.find('[data-test="name"]').element as HTMLInputElement).value)
      .toBe('改了一半')
  })

  it('汇总任务的工期输入被禁用（工期由子任务汇总，E30204）', () => {
    seed([task({ isSummary: true })])
    const wrapper = mountDrawer()

    expect((wrapper.find('[data-test="duration"]').element as HTMLInputElement).disabled).toBe(true)
    expect(wrapper.text()).toContain('汇总任务')
  })

  it('已完成任务显示二次确认勾选框（改时间需确认，E30208）', () => {
    seed([task({ progress: 100, status: 'FINISHED' })])
    const wrapper = mountDrawer()

    expect(wrapper.find('[data-test="confirm-finished"]').exists()).toBe(true)
  })

  it('名称清空后不能保存', async () => {
    seed([task()])
    const wrapper = mountDrawer()

    await wrapper.find('[data-test="name"]').setValue('   ')
    expect((wrapper.find('[data-test="save"]').element as HTMLButtonElement).disabled).toBe(true)
  })

  it('依赖区列出前置与后继，添加与移除各自打对应接口', async () => {
    seed([task(), task({ taskPk: 1001, taskId: '100002', name: '停应用' }),
      task({ taskPk: 1002, taskId: '100003', name: '验证' })],
    [[1000, [1001]], [1002, [1000]]])
    mockCreateDep.mockResolvedValue({})
    mockRemoveDep.mockResolvedValue({})
    const wrapper = mountDrawer()

    expect(wrapper.text()).toContain('停应用')
    expect(wrapper.text()).toContain('验证')

    await wrapper.find('[data-test="drop-dep"]').trigger('click')
    await flushPromises()
    expect(mockRemoveDep).toHaveBeenCalledWith(1000, 1001)

    await wrapper.find('[data-test="dep-select"]').setValue('1002')
    await wrapper.find('[data-test="add-dep"]').trigger('click')
    await flushPromises()
    expect(mockCreateDep).toHaveBeenCalledWith(1000, 1002)
  })

  it('添加依赖失败（成环）时把错误显示出来，不静默吞掉', async () => {
    seed([task(), task({ taskPk: 1002, taskId: '100003', name: '验证' })])
    mockCreateDep.mockRejectedValue({
      response: { data: { message: '该依赖会形成循环：100003 → 100001' } },
    })
    const wrapper = mountDrawer()

    await wrapper.find('[data-test="dep-select"]').setValue('1002')
    await wrapper.find('[data-test="add-dep"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-test="error"]').text()).toContain('循环')
  })
})
