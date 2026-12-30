import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import UndoDialog from '@/components/common/UndoDialog.vue'
import { PreviewExpiredError } from '@/api/client'

/**
 * 撤销弹窗（A-12 / A-12b，验收 AC-21）。
 *
 * <p>钉住的是「回退前必须看见代价」：谁的哪一步、影响多少任务、
 * 之后还有几次他人修订；令牌过期不自动重试。
 */

const previewUndo = vi.fn()
const executeUndo = vi.fn()
const fetchUserNames = vi.fn()

vi.mock('@/api/schedule', () => ({
  previewUndo: (...args: unknown[]) => previewUndo(...args),
  executeUndo: (...args: unknown[]) => executeUndo(...args),
}))

vi.mock('@/api/user', () => ({
  fetchUserNames: (...args: unknown[]) => fetchUserNames(...args),
}))

function preview(extra: Record<string, unknown> = {}) {
  return {
    changeSetId: 91,
    previewToken: 'tok-undo',
    expiresInSeconds: 180,
    operatorId: 5001,
    operatedAt: '2026-12-16T10:30:00+08:00',
    cause: 'MANUAL',
    summary: 'MANUAL：4 个任务、1 项变更',
    items: [{ taskPk: 7, taskId: 'T-0007', field: 'plan_start', before: null, after: null }],
    affectedCount: 4,
    interveningCount: 0,
    ...extra,
  }
}

async function mountDialog() {
  const wrapper = mount(UndoDialog, { props: { planId: 7 } })
  await flushPromises()
  return wrapper
}

describe('UndoDialog', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    // 默认：查不到姓名 → 回落 `操作人 #编号`（各用例需要显姓名时自行覆写）
    fetchUserNames.mockResolvedValue({})
  })

  it('打开即展示操作人、摘要与影响范围', async () => {
    previewUndo.mockResolvedValue(preview())

    const wrapper = await mountDialog()

    expect(previewUndo).toHaveBeenCalledWith(7)
    const text = wrapper.get('[data-test="undo-preview"]').text()
    expect(text).toContain('人工修改')
    expect(text).toContain('4 个任务、1 项变更')
    expect(wrapper.get('[data-test="undo-meta"]').text()).toContain('5001')
    expect(wrapper.get('[data-test="undo-meta"]').text()).toContain('4 个任务')
    expect(wrapper.find('[data-test="undo-intervening"]').exists()).toBe(false)
    expect(wrapper.get('[data-test="undo-confirm"]').attributes('disabled')).toBeUndefined()
  })

  it('确认时带预览令牌与 changeSetId，并二次确认置真', async () => {
    previewUndo.mockResolvedValue(preview())
    executeUndo.mockResolvedValue({
      undoChangeSetId: 92, undoneChangeSetId: 91, affectedTaskCount: 4, affectedItemCount: 1,
    })

    const wrapper = await mountDialog()
    await wrapper.get('[data-test="undo-confirm"]').trigger('click')
    await flushPromises()

    expect(executeUndo).toHaveBeenCalledWith(7, 'tok-undo', 91, true)
    expect(wrapper.get('[data-test="undo-result"]').text()).toContain('4 个任务')
    expect(wrapper.emitted('undone')?.[0]?.[0]).toMatchObject({ undoneChangeSetId: 91 })
    // 回退后不再允许再次点确认
    expect(wrapper.get('[data-test="undo-confirm"]').attributes('disabled')).toBeDefined()
  })

  it('该步之后有他人修订时明确警示', async () => {
    previewUndo.mockResolvedValue(preview({ interveningCount: 3 }))

    const wrapper = await mountDialog()

    expect(wrapper.get('[data-test="undo-intervening"]').text()).toContain('3 次他人修订')
  })

  it('无可撤销变更时展示后端原话，确认按钮不可用', async () => {
    previewUndo.mockRejectedValue(new Error('没有可撤销的变更'))

    const wrapper = await mountDialog()

    expect(wrapper.get('[data-test="undo-error"]').text()).toBe('没有可撤销的变更')
    expect(wrapper.get('[data-test="undo-confirm"]').attributes('disabled')).toBeDefined()
    expect(executeUndo).not.toHaveBeenCalled()
  })

  it('预览过期不自动重取，提示重新打开', async () => {
    previewUndo.mockResolvedValue(preview())
    executeUndo.mockRejectedValue(
      new PreviewExpiredError('E30410', '预览已过期，请重新确认', 410, 'trace-1'),
    )

    const wrapper = await mountDialog()
    await wrapper.get('[data-test="undo-confirm"]').trigger('click')
    await flushPromises()

    expect(wrapper.get('[data-test="undo-error"]').text()).toContain('已过期')
    expect(previewUndo).toHaveBeenCalledTimes(1)
    expect(wrapper.get('[data-test="undo-confirm"]').attributes('disabled')).toBeDefined()
    expect(wrapper.emitted('undone')).toBeUndefined()
  })

  it('查得到姓名时元信息行显姓名而不是裸编号（并只拿这一个编号去取）', async () => {
    previewUndo.mockResolvedValue(preview())
    fetchUserNames.mockResolvedValue({ 5001: '张三' })

    const wrapper = await mountDialog()

    const meta = wrapper.get('[data-test="undo-meta"]').text()
    expect(meta).toContain('操作人 张三')
    expect(meta).not.toContain('5001')
    // 取一次、只带这一个编号（多带就白查，带脏编号会让整批 E10001）
    expect(fetchUserNames).toHaveBeenCalledTimes(1)
    expect(fetchUserNames).toHaveBeenCalledWith([5001])
  })

  it('取名接口挂了静默回落 `操作人 #编号`，回退照常可确认', async () => {
    previewUndo.mockResolvedValue(preview())
    fetchUserNames.mockRejectedValue(new Error('E10004 服务暂不可用'))
    executeUndo.mockResolvedValue({
      undoChangeSetId: 92, undoneChangeSetId: 91, affectedTaskCount: 4, affectedItemCount: 1,
    })

    const wrapper = await mountDialog()

    // 不能让取名失败把整个预览变成错误态（那样「谁的哪一步」就看不见了）
    expect(wrapper.find('[data-test="undo-error"]').exists()).toBe(false)
    expect(wrapper.get('[data-test="undo-meta"]').text()).toContain('操作人 #5001')
    expect(wrapper.get('[data-test="undo-confirm"]').attributes('disabled')).toBeUndefined()

    await wrapper.get('[data-test="undo-confirm"]').trigger('click')
    await flushPromises()
    expect(executeUndo).toHaveBeenCalledWith(7, 'tok-undo', 91, true)
    expect(wrapper.get('[data-test="undo-result"]').text()).toContain('4 个任务')
  })

  it('取名还没返回时预览与确认已就绪（不被取名接口拖住）', async () => {
    previewUndo.mockResolvedValue(preview())
    fetchUserNames.mockReturnValue(new Promise(() => {}))

    const wrapper = await mountDialog()

    expect(wrapper.get('[data-test="undo-meta"]').text()).toContain('操作人 #5001')
    expect(wrapper.get('[data-test="undo-confirm"]').attributes('disabled')).toBeUndefined()
    expect(wrapper.find('[data-test="undo-preview"]').exists()).toBe(true)
  })

  it('成因翻中文、摘要剥掉重复前缀、字段列显中文（S-69）', async () => {
    previewUndo.mockResolvedValue(preview({
      cause: 'CASCADE',
      summary: 'CASCADE：2 个任务、3 项变更',
      items: [
        { taskPk: 7, taskId: 'T-0007', field: 'plan_start', before: 'a', after: 'b' },
        { taskPk: 7, taskId: 'T-0007', field: 'duration_minutes', before: '60', after: '120' },
      ],
    }))

    const wrapper = await mountDialog()

    const text = wrapper.get('[data-test="undo-preview"]').text()
    expect(text).toContain('依赖连带')
    // 剥前缀：不出现「依赖连带：CASCADE：」，也不出现英文枚举
    expect(text).not.toContain('CASCADE')
    expect(text).toContain('2 个任务、3 项变更')
    const fields = wrapper.findAll('[data-test="undo-item-field"]').map((c) => c.text())
    expect(fields).toEqual(['开始时间', '工期'])
  })

  it('自定义摘要原样保留；未知/缺失的成因与字段不猜', async () => {
    previewUndo.mockResolvedValue(preview({
      cause: 'SOMETHING_NEW',
      summary: '移动任务 T-0007 至 3.2 下',
      items: [{ taskPk: 7, taskId: 'T-0007', field: '', before: null, after: null }],
    }))

    const wrapper = await mountDialog()

    const text = wrapper.get('[data-test="undo-preview"]').text()
    expect(text).toContain('SOMETHING_NEW')
    expect(text).toContain('移动任务 T-0007 至 3.2 下')
    expect(wrapper.get('[data-test="undo-item-field"]').text()).toBe('—')
  })
})
