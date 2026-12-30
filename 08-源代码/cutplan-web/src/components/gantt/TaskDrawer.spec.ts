import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import TaskDrawer from '@/components/gantt/TaskDrawer.vue'
import { ValidationError, VersionConflictError } from '@/api/client'
import { resetEditLockState } from '@/composables/useEditLock'
import { toLocalInput } from '@/utils/deadlineInput'
import { useTaskStore } from '@/stores/taskStore'
import type { TaskConflictPayload, TaskVO } from '@/types'

/**
 * 任务编辑抽屉（T-S3-09 验收：字段与 §7.3 一致、保存后回填 version）。
 *
 * <p>重点测三类「改错了才发现」的地方：
 * 保存时必须带 version（不带就绕过并发校验）、
 * 保存后必须回填服务端快照（拿本地值冒充会显示库里不存在的假时间）、
 * 汇总任务的工期必须锁死（否则用户改了也没用，只会白提交一次）。
 */

const mockUpdate = vi.fn()
const mockSetActive = vi.fn()
const mockClearDeadline = vi.fn()
const mockPatchActual = vi.fn()
const mockCreateDep = vi.fn()
const mockRemoveDep = vi.fn()
const mockAcquire = vi.fn()
const mockRelease = vi.fn()
const mockInspect = vi.fn()

vi.mock('@/api/lock', () => ({
  acquireLock: (...args: unknown[]) => mockAcquire(...args),
  releaseLock: (...args: unknown[]) => mockRelease(...args),
  fetchLockStatus: vi.fn(),
}))

vi.mock('@/api/task', () => ({
  updateTask: (...args: unknown[]) => mockUpdate(...args),
  patchActual: (...args: unknown[]) => mockPatchActual(...args),
  setActive: (...args: unknown[]) => mockSetActive(...args),
  clearDeadline: (...args: unknown[]) => mockClearDeadline(...args),
}))

vi.mock('@/api/schedule', () => ({
  createDependency: (...args: unknown[]) => mockCreateDep(...args),
  removeDependency: (...args: unknown[]) => mockRemoveDep(...args),
}))

vi.mock('@/api/inspection', () => ({
  fetchInspection: (...args: unknown[]) => mockInspect(...args),
}))

const mockPath = vi.fn()

vi.mock('@/api/path', () => ({
  fetchTaskPath: (...args: unknown[]) => mockPath(...args),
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
    resetEditLockState()
    // 默认能拿到锁：多数用例与锁无关，不该每个都先把锁 mock 一遍
    mockAcquire.mockResolvedValue({
      taskPk: 1000, ownerId: '1', expiresAt: '2026-12-20T00:00:30Z', ttlSeconds: 30,
    })
    mockRelease.mockResolvedValue({ taskPk: 1000, released: true })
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

  it('版本冲突时抛出 conflict 事件（带本地待提交值与载入基线），不清空用户输入', async () => {
    seed([task()])
    const payload: TaskConflictPayload = {
      baseVersion: 3,
      currentVersion: 9,
      current: {
        taskPk: 1000, taskId: '100001', wbsCode: '1', name: '切换数据库-他改的',
        planStart: T0, planFinish: '2026-12-20T02:00:00.000Z', durationMinutes: 120,
        ownerId: 8, stageId: null, systemId: null, timeLocked: false,
        status: 'NOT_STARTED', progress: 0,
      },
    }
    mockUpdate.mockRejectedValue(new VersionConflictError('E30220', '已被他人修改', 409, '', payload))
    const wrapper = mountDrawer()

    await wrapper.find('[data-test="name"]').setValue('改了一半')
    await wrapper.find('[data-test="save"]').trigger('click')
    await flushPromises()

    const conflicts = wrapper.emitted('conflict')
    expect(conflicts).toBeTruthy()
    // 弹窗要的三样东西：服务端载荷、我的值、我载入时的基线
    const [emittedPayload, mine, base] = conflicts?.[0] as [
      TaskConflictPayload, Record<string, unknown>, Record<string, unknown>]
    expect(emittedPayload.currentVersion).toBe(9)
    expect(mine.name).toBe('改了一半')
    expect(base.name).toBe('切换数据库')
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
    seed([task({ progress: 100, status: 'DONE' })])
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
    mockCreateDep.mockRejectedValue(
      new ValidationError('E30302', '该依赖会形成循环：100003 → 100001', 400, ''))
    const wrapper = mountDrawer()

    await wrapper.find('[data-test="dep-select"]').setValue('1002')
    await wrapper.find('[data-test="add-dep"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-test="error"]').text()).toContain('循环')
  })

  it('别人持有编辑锁时仍可打开查看，但保存被禁用并显示行级提示', async () => {
    seed([task()])
    const { EditLockError } = await import('@/api/client')
    mockAcquire.mockRejectedValue(new EditLockError('E30221', '张三 正在编辑该任务', 409, '',
      { holderName: '张三', holderId: '1002', remainingSeconds: 12 }))
    const wrapper = mountDrawer()
    await flushPromises()

    expect(wrapper.find('[data-test="lock-row"]').text()).toContain('张三')
    expect((wrapper.find('[data-test="save"]').element as HTMLButtonElement).disabled).toBe(true)
  })

  it('关闭抽屉时释放自己持有的锁', async () => {
    seed([task()])
    const wrapper = mountDrawer()
    await flushPromises()

    await wrapper.find('[data-test="close"]').trigger('click')
    await flushPromises()

    expect(mockRelease).toHaveBeenCalledWith(1000)
    expect(wrapper.emitted('close')).toBeTruthy()
  })

  it('切到「为什么排在这里」隐藏编辑表单，点驱动任务把 locate 透传给外层', async () => {
    seed([task()])
    mockInspect.mockResolvedValue({
      taskPk: 1000, plannedStart: T0, plannedFinish: '2026-12-20T01:00:00.000Z',
      scheduled: true, dominantSource: 'PREDECESSOR', totalDelayMinutes: 120,
      factors: [{
        kind: 'DRIVEN_PREDECESSOR', relatedTaskPk: 900, at: T0, gainMinutes: 60,
        wallDelayMinutes: 0, nonWorkingDates: [], detail: '前置 900 完成于 …', operatorId: null,
      }],
    })
    const wrapper = mountDrawer()
    await flushPromises()

    // 默认在编辑页，且未取检查结果（不在后台白跑一个只读接口）
    expect(wrapper.find('[data-test="inspect-panel"]').exists()).toBe(false)
    expect(mockInspect).not.toHaveBeenCalled()

    await wrapper.find('[data-test="tab-inspect"]').trigger('click')
    await flushPromises()

    expect(mockInspect).toHaveBeenCalledWith(1, 1000)
    expect(wrapper.find('[data-test="save"]').exists()).toBe(false)

    await wrapper.find('[data-test="factor-locate"]').trigger('click')
    expect(wrapper.emitted('locate')?.[0]).toEqual([900])

    // 点回编辑页：保存按钮回来，且不重复请求
    await wrapper.find('[data-test="tab-edit"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-test="save"]').exists()).toBe(true)
    expect(mockInspect).toHaveBeenCalledTimes(1)
  })
  it('第三标签页「链路」：打开链路面板并把高亮事件透传给外层', async () => {
    seed([task()])
    mockPath.mockResolvedValue({
      taskPk: 1000, ancestors: [900], descendants: [], chain: [900, 1000],
      drivingPath: [1000], critical: true, totalFloatMinutes: 0,
    })
    const wrapper = mountDrawer()

    await wrapper.find('[data-test="tab-path"]').trigger('click')
    await flushPromises()

    expect(mockPath).toHaveBeenCalledWith(1, 1000)
    expect(wrapper.find('[data-test="path-panel"]').exists()).toBe(true)
    await wrapper.find('[data-test="path-highlight"]').trigger('change')
    expect(wrapper.emitted('highlight')?.[0]).toEqual([[900, 1000]])

    // 切回编辑页：保存表单回来，链路面板卸载并关掉高亮
    await wrapper.find('[data-test="tab-edit"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-test="save"]').exists()).toBe(true)
    expect(wrapper.emitted('highlight')?.at(-1)).toEqual([[]])
  })

  it('点「开始」发自动打点（只带 version+action，不传时间）并通知外层刷新', async () => {
    seed([task()])
    mockPatchActual.mockResolvedValue({ taskPk: 1000, wbsCode: '1', version: 4, planId: 1 })
    const wrapper = mountDrawer()

    await wrapper.find('[data-test="actual-start"]').trigger('click')
    await flushPromises()

    expect(mockPatchActual).toHaveBeenCalledWith(1000, { version: 3, action: 'START' })
    expect(wrapper.emitted('saved')?.[0]).toEqual([1000])
    // 返回的 TaskUpdated 不是任务快照：store 里不能变成只有 4 个字段的半个任务
    expect(useTaskStore().get(1000)?.name).toBe('切换数据库')
  })

  it('已打点时间展示在按钮下方，修正弹窗预填现值（L-90 关闭）', async () => {
    const started = new Date('2026-12-20T01:30:00.000Z')
    const finished = new Date('2026-12-20T03:00:00.000Z')
    seed([task({
      status: 'DONE', progress: 100,
      actualStart: started.toISOString(), actualFinish: finished.toISOString(),
    })])
    const wrapper = mountDrawer()

    const startLocal = toLocalInput(started.toISOString())
    const finishLocal = toLocalInput(finished.toISOString())
    const record = wrapper.find('[data-test="actual-record"]').text()
    expect(record).toContain(startLocal.replace('T', ' '))
    expect(record).toContain(finishLocal.replace('T', ' '))
    expect(record).not.toContain('未打点')

    await wrapper.find('[data-test="actual-correct"]').trigger('click')
    expect((wrapper.find('[data-test="actual-start-input"]').element as HTMLInputElement).value)
      .toBe(startLocal)
    expect((wrapper.find('[data-test="actual-finish-input"]').element as HTMLInputElement).value)
      .toBe(finishLocal)
    // 原因不得预填：旧原因不能当新一次修正的理由静默带过去
    expect((wrapper.find('[data-test="actual-reason"]').element as HTMLTextAreaElement).value)
      .toBe('')
  })

  it('未打点时展示「未打点」且修正弹窗输入为空（不拿计划时间冒充）', async () => {
    seed([task({ status: 'NOT_STARTED', progress: 0 })])
    const wrapper = mountDrawer()

    expect(wrapper.find('[data-test="actual-record"]').text()).toBe('实际开始 未打点 · 实际完成 未打点')
    await wrapper.find('[data-test="actual-correct"]').trigger('click')
    expect((wrapper.find('[data-test="actual-start-input"]').element as HTMLInputElement).value)
      .toBe('')
    expect((wrapper.find('[data-test="actual-finish-input"]').element as HTMLInputElement).value)
      .toBe('')
  })

  it('状态 DONE 而进度未到 100：两个打点按钮同样禁用（S-70）', () => {
    seed([task({ status: 'DONE', progress: 40 })])
    const wrapper = mountDrawer()

    expect((wrapper.find('[data-test="actual-start"]').element as HTMLButtonElement).disabled)
      .toBe(true)
    expect((wrapper.find('[data-test="actual-finish"]').element as HTMLButtonElement).disabled)
      .toBe(true)
  })

  it('已完成任务两个打点按钮都禁用', () => {
    seed([task({ status: 'DONE', progress: 100 })])
    const wrapper = mountDrawer()

    expect((wrapper.find('[data-test="actual-start"]').element as HTMLButtonElement).disabled)
      .toBe(true)
    expect((wrapper.find('[data-test="actual-finish"]').element as HTMLButtonElement).disabled)
      .toBe(true)
    expect((wrapper.find('[data-test="actual-correct"]').element as HTMLButtonElement).disabled)
      .toBe(false)
  })

  it('修正弹窗：原因空白只报错不提交（4.14.2 原因必填）', async () => {
    seed([task({ status: 'IN_PROGRESS', progress: 50 })])
    const wrapper = mountDrawer()

    await wrapper.find('[data-test="actual-correct"]').trigger('click')
    await wrapper.find('[data-test="actual-start-input"]').setValue('2026-12-20T09:00')
    await wrapper.find('[data-test="actual-submit"]').trigger('click')
    await flushPromises()

    expect(mockPatchActual).not.toHaveBeenCalled()
    expect(wrapper.find('[data-test="actual-error"]').text()).toContain('修正原因不能为空')
    // 弹窗不关：关掉等于把用户填的两个时间丢了
    expect(wrapper.find('[data-test="actual-dialog"]').exists()).toBe(true)
  })

  it('修正提交带 reason 与 ISO 时间，成功后关弹窗；服务端拒绝时留在弹窗显示原因', async () => {
    seed([task({ status: 'IN_PROGRESS', progress: 50 })])
    mockPatchActual.mockRejectedValueOnce(new ValidationError('E30228', '服务端：开始晚于完成', 400, ''))
    const wrapper = mountDrawer()

    await wrapper.find('[data-test="actual-correct"]').trigger('click')
    await wrapper.find('[data-test="actual-start-input"]').setValue('2026-12-20T09:00')
    await wrapper.find('[data-test="actual-finish-input"]').setValue('2026-12-20T10:30')
    await wrapper.find('[data-test="actual-reason"]').setValue('  系统故障，补录  ')
    await wrapper.find('[data-test="actual-submit"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-test="actual-error"]').text()).toContain('服务端：开始晚于完成')
    expect(wrapper.find('[data-test="actual-dialog"]').exists()).toBe(true)
    // 原因前后空格不能进审计
    expect(mockPatchActual.mock.calls[0][1].reason).toBe('系统故障，补录')

    mockPatchActual.mockResolvedValueOnce({ taskPk: 1000, version: 5, planId: 1 })
    await wrapper.find('[data-test="actual-submit"]').trigger('click')
    await flushPromises()

    const payload = mockPatchActual.mock.calls[1][1]
    expect(payload.action).toBe('CORRECT')
    expect(payload.reason).toBe('系统故障，补录')
    // datetime-local 按浏览器本地时区转 ISO，不能把无时区的字串直接发给后端
    expect(payload.actualStart).toBe(new Date('2026-12-20T09:00').toISOString())
    expect(payload.actualFinish).toBe(new Date('2026-12-20T10:30').toISOString())
    expect(wrapper.find('[data-test="actual-dialog"]').exists()).toBe(false)
  })

  it('停用：带 version 且 active=false，不触发重算预览', async () => {
    seed([task()])
    mockSetActive.mockResolvedValue({
      taskPk: 1000, wbsCode: '1', version: 4, planId: 1, active: false, rescheduleRequired: false,
    })
    const wrapper = mountDrawer()

    expect(wrapper.find('[data-test="set-active"]').text()).toBe('停用')
    await wrapper.find('[data-test="set-active"]').trigger('click')
    await flushPromises()

    expect(mockSetActive).toHaveBeenCalledWith(1000, 3, false)
    expect(wrapper.emitted('saved')).toBeTruthy()
    // 停用不改排程：弹一次空的重算面板只会让人以为下游动了
    expect(wrapper.emitted('reactivated')).toBeFalsy()
  })

  it('激活：active=true 且服务端要求重算时发 reactivated，由外层跑预览', async () => {
    seed([task({ active: false })])
    mockSetActive.mockResolvedValue({
      taskPk: 1000, wbsCode: '1', version: 4, planId: 1, active: true, rescheduleRequired: true,
    })
    const wrapper = mountDrawer()

    expect(wrapper.find('[data-test="set-active"]').text()).toBe('激活')
    await wrapper.find('[data-test="set-active"]').trigger('click')
    await flushPromises()

    expect(mockSetActive).toHaveBeenCalledWith(1000, 3, true)
    expect(wrapper.emitted('reactivated')).toEqual([[1000]])
    // 抽屉不自己静默应用重算（E30413：冲突必须用户确认）
    expect(wrapper.emitted('saved')).toBeTruthy()
  })

  it('停用失败：服务端拒绝时显示原因，不把失败当成功发事件', async () => {
    seed([task()])
    mockSetActive.mockRejectedValueOnce(new ValidationError('E30212', '服务端：汇总任务不可停用', 400, ''))
    const wrapper = mountDrawer()

    await wrapper.find('[data-test="set-active"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-test="active-error"]').text()).toContain('服务端：汇总任务不可停用')
    expect(wrapper.emitted('saved')).toBeFalsy()
    expect(wrapper.emitted('reactivated')).toBeFalsy()
  })

  it('汇总任务：停用按钮禁用，不发请求', async () => {
    seed([task({ isSummary: true })])
    const wrapper = mountDrawer()

    const btn = wrapper.find('[data-test="set-active"]')
    expect((btn.element as HTMLButtonElement).disabled).toBe(true)
    await btn.trigger('click')
    await flushPromises()
    expect(mockSetActive).not.toHaveBeenCalled()
  })

  it('选中的前置比当前任务更晚时给出方向提示，但仍可直接添加（不拦截）', async () => {
    seed([
      task({ taskPk: 1000, name: '准备切换脚本' }),
      task({ taskPk: 1002, taskId: '100003', name: '回退数据库' }),
    ])
    const wrapper = mountDrawer()
    expect(wrapper.find('[data-test="dep-advice"]').exists()).toBe(false)

    await wrapper.find('[data-test="dep-select"]').setValue('1002')
    const advice = wrapper.find('[data-test="dep-advice"]')
    expect(advice.exists()).toBe(true)
    expect(advice.text()).toContain('回退数据库')
    expect((wrapper.find('[data-test="add-dep"]').element as HTMLButtonElement).disabled)
      .toBe(false)
  })

  it('点「关闭建议」后方向提示消失，名称输入退回普通输入框', async () => {
    seed([
      task({ taskPk: 1000, name: '准备切换脚本' }),
      task({ taskPk: 1002, taskId: '100003', name: '回退数据库' }),
    ])
    const wrapper = mountDrawer()
    await wrapper.find('[data-test="dep-select"]').setValue('1002')
    await wrapper.find('[data-test="dep-advice-off"]').trigger('click')

    expect(wrapper.find('[data-test="dep-advice"]').exists()).toBe(false)
    // 名称输入仍在（只是不再弹建议），不能因为关建议就没了输入框
    expect(wrapper.find('[data-test="name"]').exists()).toBe(true)
  })

  it('名称建议来自本计划已有任务，点选后写进表单', async () => {
    seed([
      task({ taskPk: 1000, name: '切换数据库' }),
      task({ taskPk: 1002, taskId: '100003', name: '切换应用' }),
    ])
    const wrapper = mountDrawer()
    const input = wrapper.find('[data-test="name"]')
    await input.setValue('切换')
    const items = wrapper.findAll('[data-test="name-suggestion"]')
    expect(items.map(i => i.text()).join('|')).toContain('切换应用')

    await items[0].trigger('mousedown')
    expect((wrapper.find('[data-test="name"]').element as HTMLInputElement).value)
      .toContain('切换')
    expect((wrapper.find('[data-test="name"]').element as HTMLInputElement).value)
      .not.toBe('切换')
  })

  it('检查器里清空截止日期：带任务 version 调接口，成功后 emit saved（S-31）', async () => {
    seed([task({ deadline: '2026-12-21T00:00:00.000Z' })])
    mockInspect.mockResolvedValue({
      taskPk: 1000, plannedStart: T0, plannedFinish: '2026-12-20T01:00:00.000Z',
      scheduled: true, dominantSource: null, totalDelayMinutes: 0, factors: [],
      deadlineWarnings: [],
    })
    mockClearDeadline.mockResolvedValue({})
    const wrapper = mountDrawer()
    await flushPromises()

    await wrapper.find('[data-test="tab-inspect"]').trigger('click')
    await flushPromises()
    await wrapper.find('[data-test="clear-deadline"]').trigger('click')
    await flushPromises()

    expect(mockClearDeadline).toHaveBeenCalledWith(1000, 3)
    expect(wrapper.emitted('saved')?.[0]).toEqual([1000])
  })

  it('检查器里设置截止日期：带任务 version 调 updateTask，成功后 emit saved（S-31b）', async () => {
    seed([task()])
    mockInspect.mockResolvedValue({
      taskPk: 1000, plannedStart: T0, plannedFinish: '2026-12-20T01:00:00.000Z',
      scheduled: true, dominantSource: null, totalDelayMinutes: 0, factors: [],
      deadlineWarnings: [],
    })
    mockUpdate.mockResolvedValue({})
    const wrapper = mountDrawer()
    await flushPromises()

    await wrapper.find('[data-test="tab-inspect"]').trigger('click')
    await flushPromises()
    await wrapper.find('[data-test="open-deadline"]').trigger('click')
    await wrapper.find('[data-test="deadline-input"]').setValue('2026-12-21T23:00')
    await wrapper.find('[data-test="save-deadline"]').trigger('click')
    await flushPromises()

    expect(mockUpdate).toHaveBeenCalledTimes(1)
    expect(mockUpdate.mock.calls[0][0]).toBe(1000)
    expect((mockUpdate.mock.calls[0][1] as Record<string, unknown>).version).toBe(3)
    expect(wrapper.emitted('saved')?.[0]).toEqual([1000])
  })
})
