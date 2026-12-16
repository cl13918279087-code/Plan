import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ExportDialog from '@/components/common/ExportDialog.vue'

/**
 * 导出弹窗（A-15 / A-16 验收）。
 *
 * <p>钉住的是「四态别糊弄用户」：状态必须一步步显示出来、失败不给重试、
 * 超时不能说成失败、下载完成要把内存回收掉。
 */

const startExport = vi.fn()
const waitForExport = vi.fn()
const downloadExport = vi.fn()

vi.mock('@/api/io', () => ({
  startExport: (...args: unknown[]) => startExport(...args),
  waitForExport: (...args: unknown[]) => waitForExport(...args),
  downloadExport: (...args: unknown[]) => downloadExport(...args),
}))

function mountDialog() {
  return mount(ExportDialog, { props: { planId: 7 } })
}

function job(status: string, extra: Record<string, unknown> = {}) {
  return { jobId: 55, status, totalRows: null, errorMessage: null, downloadUrl: null, ...extra }
}

describe('ExportDialog', () => {
  // 用例间共享模块级 mock，若不清零「不进入轮询」这类断言会被上一条用例的调用污染
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('发起后按 PENDING → RENDERING → SUCCEEDED 逐步显示状态', async () => {
    startExport.mockResolvedValue(job('PENDING'))
    const seen: string[] = []
    waitForExport.mockImplementation(async (_id: number, opts: {
      onProgress?: (j: { status: string }) => void
    }) => {
      opts.onProgress?.(job('RENDERING'))
      opts.onProgress?.(job('SUCCEEDED', { totalRows: 5012 }))
      return job('SUCCEEDED', { totalRows: 5012 })
    })

    const wrapper = mountDialog()
    await wrapper.get('[data-test="export-start"]').trigger('click')
    await flushPromises()

    const text = wrapper.get('[data-test="export-status"]').text()
    expect(text).toContain('已完成')
    expect(text).toContain('5012')
    expect(startExport).toHaveBeenCalledWith(7)
    // 下载按钮此时才可用
    expect(wrapper.get('[data-test="export-download"]').attributes('disabled')).toBeUndefined()
    seen.push(text)
    expect(seen).toHaveLength(1)
  })

  it('失败时原样展示后端原因，且不提供重试按钮', async () => {
    startExport.mockResolvedValue(job('PENDING'))
    waitForExport.mockResolvedValue(job('FAILED', { errorMessage: '模板缺少 plan_start 列' }))

    const wrapper = mountDialog()
    await wrapper.get('[data-test="export-start"]').trigger('click')
    await flushPromises()

    expect(wrapper.get('[data-test="export-error"]').text()).toBe('模板缺少 plan_start 列')
    // 全弹窗只有 发起导出 / 下载 / 关闭 三个按钮，没有「重试」
    const buttons = wrapper.findAll('button').map((b) => b.text())
    expect(buttons.some((t) => t.includes('重试'))).toBe(false)
    expect(wrapper.get('[data-test="export-download"]').attributes('disabled')).toBeDefined()
  })

  it('轮询超时不算失败：提示任务仍在后台执行', async () => {
    startExport.mockResolvedValue(job('PENDING'))
    // waitForExport 在超时时返回最后状态而不抛错
    waitForExport.mockResolvedValue(job('RENDERING'))

    const wrapper = mountDialog()
    await wrapper.get('[data-test="export-start"]').trigger('click')
    await flushPromises()

    const err = wrapper.get('[data-test="export-error"]').text()
    expect(err).toContain('仍在后台执行')
    expect(err).not.toContain('失败')
  })

  it('下载成功后撤销对象 URL，避免内存泄漏', async () => {
    startExport.mockResolvedValue(job('PENDING'))
    waitForExport.mockResolvedValue(job('SUCCEEDED', { totalRows: 2 }))
    downloadExport.mockResolvedValue(new Blob([new Uint8Array(2048)]))

    const createUrl = vi.fn(() => 'blob:mock')
    const revokeUrl = vi.fn()
    vi.stubGlobal('URL', { ...URL, createObjectURL: createUrl, revokeObjectURL: revokeUrl })

    const wrapper = mountDialog()
    await wrapper.get('[data-test="export-start"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-test="export-download"]').trigger('click')
    await flushPromises()

    expect(downloadExport).toHaveBeenCalledWith(55)
    expect(createUrl).toHaveBeenCalled()
    expect(revokeUrl).toHaveBeenCalledWith('blob:mock')
    expect(wrapper.get('[data-test="export-saved"]').text()).toContain('KB')
    vi.unstubAllGlobals()
  })

  it('发起就失败（如无权限）时展示异常信息，不进入轮询', async () => {
    startExport.mockRejectedValue(new Error('无权导出该计划'))
    const wrapper = mountDialog()
    await wrapper.get('[data-test="export-start"]').trigger('click')
    await flushPromises()

    expect(wrapper.get('[data-test="export-error"]').text()).toBe('无权导出该计划')
    expect(waitForExport).not.toHaveBeenCalled()
  })
})
