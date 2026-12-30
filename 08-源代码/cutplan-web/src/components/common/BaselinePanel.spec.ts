import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import BaselinePanel from '@/components/common/BaselinePanel.vue'

/**
 * 基线面板（A-13 / A-13b，F-4.9.1）。
 *
 * <p>钉住：发布即「以现在为准」（自动撤销旧基线要说出来）、
 * 撤销必须有理由（没理由不发请求）、撤销后要通知调用方结构锁已解除。
 */

const listBaselines = vi.fn()
const publishBaseline = vi.fn()
const revokeBaseline = vi.fn()
const fetchUserNames = vi.fn()

vi.mock('@/api/baseline', () => ({
  listBaselines: (...args: unknown[]) => listBaselines(...args),
  publishBaseline: (...args: unknown[]) => publishBaseline(...args),
  revokeBaseline: (...args: unknown[]) => revokeBaseline(...args),
}))

vi.mock('@/api/user', () => ({
  fetchUserNames: (...args: unknown[]) => fetchUserNames(...args),
}))

function baseline(extra: Record<string, unknown> = {}) {
  return {
    baselineId: 11,
    baselineNo: 1,
    taskCount: 5010,
    status: 'ACTIVE',
    publishedBy: 5001,
    publishedAt: '2026-12-16T09:00:00+08:00',
    revokedBy: null,
    revokedAt: null,
    revokeReason: null,
    ...extra,
  }
}

async function mountPanel() {
  const wrapper = mount(BaselinePanel, { props: { planId: 7 } })
  await flushPromises()
  return wrapper
}

describe('BaselinePanel', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    fetchUserNames.mockResolvedValue({})
  })

  it('列出基线与状态，已撤销的显示撤销理由', async () => {
    listBaselines.mockResolvedValue([
      baseline({ baselineId: 12, baselineNo: 2 }),
      baseline({
        baselineId: 11, baselineNo: 1, status: 'REVOKED',
        revokedBy: 5002, revokedAt: '2026-12-16T10:00:00+08:00', revokeReason: '报批版作废',
      }),
    ])

    const wrapper = await mountPanel()

    expect(listBaselines).toHaveBeenCalledWith(7)
    const text = wrapper.get('[data-test="baseline-list"]').text()
    expect(text).toContain('B2')
    expect(text).toContain('生效中')
    expect(text).toContain('已撤销')
    expect(text).toContain('报批版作废')
    expect(text).toContain('5010')
  })

  it('发布人列显姓名，查不到姓名回落 #编号（不把这一格留空）', async () => {
    listBaselines.mockResolvedValue([
      baseline({ baselineId: 12, baselineNo: 2, publishedBy: 5001 }),
      baseline({ baselineId: 11, baselineNo: 1, status: 'REVOKED', publishedBy: 5002 }),
    ])
    fetchUserNames.mockResolvedValue({ 5001: '张三' })

    const wrapper = await mountPanel()

    expect(fetchUserNames).toHaveBeenCalledWith([5001, 5002])
    const cells = wrapper.findAll('[data-test="baseline-publisher"]').map((c) => c.text())
    expect(cells).toEqual(['张三', '#5002'])
  })

  it('取名接口挂了不能把基线列表整块报错（仍能撤销）', async () => {
    listBaselines.mockResolvedValue([baseline()])
    fetchUserNames.mockRejectedValue(new Error('姓名服务不可用'))

    const wrapper = await mountPanel()

    expect(wrapper.find('[data-test="baseline-error"]').exists()).toBe(false)
    expect(wrapper.get('[data-test="baseline-publisher"]').text()).toBe('#5001')
    expect(wrapper.find('[data-test="baseline-revoke"]').exists()).toBe(true)
  })

  it('重新取列表后，晚到的旧姓名响应被丢弃（不把上一份名单挂到新行）', async () => {
    listBaselines.mockResolvedValue([baseline({ publishedBy: 5001 })])
    let releaseOld: (v: Record<number, string>) => void = () => {}
    fetchUserNames.mockImplementationOnce(() => new Promise((resolve) => { releaseOld = resolve }))

    const wrapper = await mountPanel()
    // 第二次 load：换了发布人，且取名立刻返回
    listBaselines.mockResolvedValue([baseline({ publishedBy: 6001 })])
    fetchUserNames.mockResolvedValue({ 6001: '李四' })
    publishBaseline.mockResolvedValue({ baselineId: 13, baselineNo: 3, taskCount: 5010 })
    await wrapper.get('[data-test="baseline-publish"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-test="baseline-publisher"]').text()).toBe('李四')

    // 旧响应此刻才回来（带着上一份的 5001）——不能覆盖
    releaseOld({ 5001: '张三' })
    await flushPromises()
    expect(wrapper.get('[data-test="baseline-publisher"]').text()).toBe('李四')
  })

  it('无基线时给出空态，而不是一张空表', async () => {
    listBaselines.mockResolvedValue([])

    const wrapper = await mountPanel()

    expect(wrapper.get('[data-test="baseline-empty"]').text()).toContain('尚未发布')
    expect(wrapper.find('[data-test="baseline-list"]').exists()).toBe(false)
  })

  it('发布成功要说明顺带撤销了哪条旧基线，并刷新列表', async () => {
    listBaselines.mockResolvedValue([baseline()])
    publishBaseline.mockResolvedValue({
      baselineId: 12, baselineNo: 2, taskCount: 5010, revokedBaselineNo: 1,
    })

    const wrapper = await mountPanel()
    listBaselines.mockResolvedValue([
      baseline({ baselineId: 12, baselineNo: 2 }),
      baseline({ status: 'REVOKED', revokeReason: '发布新基线时自动撤销' }),
    ])
    await wrapper.get('[data-test="baseline-publish"]').trigger('click')
    await flushPromises()

    expect(publishBaseline).toHaveBeenCalledWith(7, undefined)
    const notice = wrapper.get('[data-test="baseline-notice"]').text()
    expect(notice).toContain('B2')
    expect(notice).toContain('同时撤销了 B1')
    expect(listBaselines).toHaveBeenCalledTimes(2)
    expect(wrapper.emitted('changed')).toHaveLength(1)
  })

  it('首次发布时后端不回 revokedBaselineNo，提示不能出现 undefined', async () => {
    // 真实响应：(non_null 序列化) 首次发布只有三个字段
    listBaselines.mockResolvedValue([])
    publishBaseline.mockResolvedValue({ baselineId: 1, baselineNo: 1, taskCount: 5012 })

    const wrapper = await mountPanel()
    await wrapper.get('[data-test="baseline-publish"]').trigger('click')
    await flushPromises()

    const notice = wrapper.get('[data-test="baseline-notice"]').text()
    expect(notice).toContain('B1')
    expect(notice).not.toContain('undefined')
    expect(notice).not.toContain('同时撤销')
  })

  it('发布失败原样展示后端原因（如计划下没有任务）', async () => {
    listBaselines.mockResolvedValue([])
    publishBaseline.mockRejectedValue(new Error('计划下没有任务，无法发布基线'))

    const wrapper = await mountPanel()
    await wrapper.get('[data-test="baseline-publish"]').trigger('click')
    await flushPromises()

    expect(wrapper.get('[data-test="baseline-error"]').text()).toBe('计划下没有任务，无法发布基线')
    expect(wrapper.emitted('changed')).toBeUndefined()
  })

  it('撤销不填理由不发请求', async () => {
    listBaselines.mockResolvedValue([baseline()])

    const wrapper = await mountPanel()
    await wrapper.get('[data-test="baseline-revoke"]').trigger('click')
    await wrapper.get('[data-test="baseline-revoke-confirm"]').trigger('click')
    await flushPromises()

    expect(wrapper.get('[data-test="baseline-error"]').text()).toContain('必须填写理由')
    expect(revokeBaseline).not.toHaveBeenCalled()
  })

  it('撤销成功带理由，提示结构锁解除并通知调用方', async () => {
    listBaselines.mockResolvedValue([baseline()])
    revokeBaseline.mockResolvedValue(null)

    const wrapper = await mountPanel()
    await wrapper.get('[data-test="baseline-revoke"]').trigger('click')
    await wrapper.get('[data-test="baseline-revoke-reason"]').setValue(' 业务要求回退到草案 ')
    await wrapper.get('[data-test="baseline-revoke-confirm"]').trigger('click')
    await flushPromises()

    expect(revokeBaseline).toHaveBeenCalledWith(7, 11, '业务要求回退到草案')
    expect(wrapper.get('[data-test="baseline-notice"]').text()).toContain('结构锁已解除')
    expect(wrapper.emitted('changed')).toHaveLength(1)
  })
})
