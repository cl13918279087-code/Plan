import { beforeEach, describe, expect, it, vi } from 'vitest'
import { PreviewExpiredError } from '@/api/client'
import { MAX_AUTO_RETRY, useReschedule } from '@/composables/useReschedule'
import type { PreviewResultVO } from '@/types'

/**
 * 重算两步流程（T-S3-10，A-10 / A-11，设计 §9.2）。
 *
 * <p>核心是预览过期（E30410）这条路径：令牌失效说明期间计划被改了，
 * 用户想要的改动并没有变，所以正确反应是用同一个种子自动重算一次，
 * 而不是弹个错让用户把整套操作重做一遍。这里同时钉住「重算必须有上限」，
 * 否则高频修改的场景会变成无限循环。
 */

const mockPreview = vi.fn()
const mockApply = vi.fn()

vi.mock('@/api/schedule', () => ({
  previewReschedule: (...args: unknown[]) => mockPreview(...args),
  applyReschedule: (...args: unknown[]) => mockApply(...args),
}))

function previewOf(token: string, changed = 2): PreviewResultVO {
  return {
    previewToken: token,
    expiresInSeconds: 300,
    summary: { changed, conflicts: 0, totalDurationDeltaMinutes: 60 },
    items: [],
    conflicts: [],
    warnings: [],
    metrics: { closureMs: 1, topoMs: 1, forwardMs: 1, serializeMs: 1, totalMs: 4 },
  }
}

const SEED = [{ taskPk: 1000, planStart: '2026-12-20T00:00:00.000Z' }]

function expired() {
  return new PreviewExpiredError('E30410', '预览已失效，请重新计算', 410, '')
}

describe('useReschedule', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('预览成功后面板打开，种子被记住', async () => {
    mockPreview.mockResolvedValue(previewOf('pv_1'))
    const rs = useReschedule(() => 1)

    await rs.run(SEED)

    expect(rs.preview.value?.previewToken).toBe('pv_1')
    expect(rs.seed.value).toEqual(SEED)
    expect(mockPreview).toHaveBeenCalledWith(1, SEED)
  })

  it('应用成功后关闭面板，返回 true 让调用方刷新数据', async () => {
    mockPreview.mockResolvedValue(previewOf('pv_1'))
    mockApply.mockResolvedValue({ changeSetId: 9 })
    const rs = useReschedule(() => 1)
    await rs.run(SEED)

    await expect(rs.confirm(false)).resolves.toBe(true)

    expect(mockApply).toHaveBeenCalledWith(1, 'pv_1', false)
    expect(rs.preview.value).toBeNull()
  })

  it('预览过期时用同一个种子自动重算，面板保持打开并给出说明', async () => {
    mockPreview.mockResolvedValueOnce(previewOf('pv_1'))
    mockApply.mockRejectedValueOnce(expired())
    const rs = useReschedule(() => 1)
    await rs.run(SEED)

    mockPreview.mockResolvedValueOnce(previewOf('pv_2', 3))
    await expect(rs.confirm(false)).resolves.toBe(false)

    // 重算用的还是原来那个种子：换一个算出来就是另一件事了
    expect(mockPreview).toHaveBeenLastCalledWith(1, SEED)
    expect(rs.preview.value?.previewToken).toBe('pv_2')
    expect(rs.notice.value).toContain('正在重新计算')
    expect(rs.error.value).toBe('')
  })

  it('自动重算有上限：连续失效后停下来把决定交回用户', async () => {
    mockPreview.mockResolvedValue(previewOf('pv_1'))
    mockApply.mockRejectedValue(expired())
    const rs = useReschedule(() => 1)
    await rs.run(SEED)

    // 前两次尝试各自触发一次自动重算
    for (let i = 0; i < MAX_AUTO_RETRY; i += 1) {
      await rs.confirm(false)
    }
    expect(rs.retries.value).toBe(MAX_AUTO_RETRY)

    // 第三次不再自动重算，而是明确报错
    await expect(rs.confirm(false)).resolves.toBe(false)
    expect(rs.error.value).toContain('频繁修改')
    expect(rs.retries.value).toBe(MAX_AUTO_RETRY)
  })

  it('别的错误不触发重算，直接显示原因', async () => {
    mockPreview.mockResolvedValue(previewOf('pv_1'))
    mockApply.mockRejectedValue(new Error('另有冲突未接受'))
    const rs = useReschedule(() => 1)
    await rs.run(SEED)

    await expect(rs.confirm(false)).resolves.toBe(false)

    expect(rs.error.value).toBe('另有冲突未接受')
    expect(mockPreview).toHaveBeenCalledTimes(1)
    expect(rs.preview.value?.previewToken).toBe('pv_1')
  })

  it('用户主动重开预览时重置重算计数', async () => {
    mockPreview.mockResolvedValue(previewOf('pv_1'))
    mockApply.mockRejectedValueOnce(expired())
    const rs = useReschedule(() => 1)
    await rs.run(SEED)
    await rs.confirm(false)
    expect(rs.retries.value).toBe(1)

    await rs.run(SEED)
    expect(rs.retries.value).toBe(0)
  })

  it('取消不发应用请求，只清状态', async () => {
    mockPreview.mockResolvedValue(previewOf('pv_1'))
    const rs = useReschedule(() => 1)
    await rs.run(SEED)

    rs.cancel()

    expect(mockApply).not.toHaveBeenCalled()
    expect(rs.preview.value).toBeNull()
    expect(rs.seed.value).toBeNull()
  })
})
