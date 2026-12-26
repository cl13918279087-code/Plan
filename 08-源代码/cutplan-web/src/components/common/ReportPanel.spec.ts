import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ReportPanel from '@/components/common/ReportPanel.vue'
import { ApiError } from '@/api/client'
import type {
  CriticalReport,
  DeviationReport,
  OverdueReport,
  WeeklyReport,
} from '@/api/report'

/**
 * 内置报告面板（S-17c）。
 *
 * <p>只钉静默出错分支：切页签晚到响应覆盖新页签、无基线 E30222 被当成通用错误
 * （或反过来其它错误被当成空态）、不可点卡片也能收窄、再点不取消。
 */

const mockFetch = vi.fn()

vi.mock('@/api/report', () => ({
  fetchReport: (...args: unknown[]) => mockFetch(...args),
}))

function overdue(): OverdueReport {
  return {
    count: 2,
    totalDelayMinutes: 90,
    rows: [
      { taskPk: 1, taskId: 'T1', wbsCode: '1.1', name: '刚超时', planFinish: '2026-12-20T00:00:00Z', progress: 50, delayMinutes: 0 },
      { taskPk: 2, taskId: 'T2', wbsCode: '1.2', name: '拖很久', planFinish: '2026-12-18T00:00:00Z', progress: 10, delayMinutes: 90 },
    ],
  }
}

function weekly(): WeeklyReport {
  return {
    weekStart: '2026-12-21T00:00:00+08:00',
    weekEnd: '2026-12-28T00:00:00+08:00',
    starts: [{ taskPk: 11, taskId: 'T11', wbsCode: '2.1', name: '开始甲', time: '2026-12-22T09:00:00+08:00', progress: 0, milestone: false }],
    finishes: [{ taskPk: 12, taskId: 'T12', wbsCode: '2.2', name: '完成乙', time: '2026-12-23T09:00:00+08:00', progress: 100, milestone: false }],
    milestones: [],
  }
}

function critical(): CriticalReport {
  return {
    count: 2,
    rows: [
      { taskPk: 21, taskId: 'T21', wbsCode: '3.1', name: '负时差', planStart: null, planFinish: null, totalFloatMinutes: -30 },
      { taskPk: 22, taskId: 'T22', wbsCode: '3.2', name: '未重算', planStart: null, planFinish: null, totalFloatMinutes: null },
    ],
  }
}

function deviation(): DeviationReport {
  return {
    baselineId: 5,
    baselineNo: 4,
    summary: {
      comparableCount: 2,
      addedCount: 0,
      removedCount: 0,
      uncomparableCount: 0,
      projectStartDeviationMinutes: 0,
      projectFinishDeviationMinutes: null,
      affectedCount: 1,
      propagatedMinutes: 0,
      selfMinutes: 30,
    },
    top: [
      { taskPk: 31, wbsCode: '4.1', name: '受影响', finishMinutes: 60, propagatedMinutes: 0, selfMinutes: 30, reason: 'SELF' },
      { taskPk: 32, wbsCode: '4.2', name: '提前', finishMinutes: -60, propagatedMinutes: 0, selfMinutes: 0, reason: 'NONE' },
    ],
    affectedTaskPks: [31],
  }
}

function rowNames(wrapper: ReturnType<typeof mount>): string[] {
  return wrapper.findAll('[data-test="report-row"]').map((tr) => tr.findAll('td')[1].text())
}

describe('ReportPanel', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('挂载即取逾期报告；点「累计延误」收窄明细，再点取消', async () => {
    mockFetch.mockResolvedValue(overdue())
    const wrapper = mount(ReportPanel, { props: { planId: 7 } })
    await flushPromises()

    expect(mockFetch).toHaveBeenCalledWith(7, 'overdue')
    expect(rowNames(wrapper)).toEqual(['刚超时', '拖很久'])

    const total = wrapper.find('[data-test="report-card"][data-key="totalDelayMinutes"]')
    await total.trigger('click')
    expect(rowNames(wrapper)).toEqual(['拖很久'])
    expect(total.attributes('data-active')).toBe('1')

    await total.trigger('click')
    expect(rowNames(wrapper)).toEqual(['刚超时', '拖很久'])
    expect(total.attributes('data-active')).toBe('0')
  })

  it('切到本周：重置已选卡片、渲染三张表，点里程碑只留该表', async () => {
    mockFetch.mockImplementation((_plan: number, kind: string) =>
      Promise.resolve(kind === 'weekly' ? weekly() : overdue()),
    )
    const wrapper = mount(ReportPanel, { props: { planId: 7 } })
    await flushPromises()
    await wrapper.find('[data-test="report-card"][data-key="totalDelayMinutes"]').trigger('click')

    await wrapper.find('[data-test="report-tab-weekly"]').trigger('click')
    await flushPromises()

    expect(mockFetch).toHaveBeenLastCalledWith(7, 'weekly')
    expect(wrapper.find('[data-test="report-drill-hint"]').exists()).toBe(false)
    expect(wrapper.findAll('[data-test="weekly-section"]').map((s) => s.attributes('data-key')))
      .toEqual(['starts', 'finishes', 'milestones'])

    await wrapper.find('[data-test="report-card"][data-key="finishes"]').trigger('click')
    expect(wrapper.findAll('[data-test="weekly-section"]').map((s) => s.attributes('data-key')))
      .toEqual(['finishes'])
    expect(rowNames(wrapper)).toEqual(['完成乙'])
  })

  it('晚到响应必须丢弃：先发的逾期请求回来时不能覆盖已切换的关键页签', async () => {
    let resolveOverdue: (v: OverdueReport) => void = () => {}
    mockFetch.mockImplementation((_plan: number, kind: string) => {
      if (kind === 'overdue') {
        return new Promise<OverdueReport>((resolve) => {
          resolveOverdue = resolve
        })
      }
      return Promise.resolve(critical())
    })
    const wrapper = mount(ReportPanel, { props: { planId: 7 } })
    await flushPromises()
    expect(wrapper.find('[data-test="report-loading"]').exists()).toBe(true)

    await wrapper.find('[data-test="report-tab-critical"]').trigger('click')
    await flushPromises()
    expect(rowNames(wrapper)).toEqual(['负时差', '未重算'])

    resolveOverdue(overdue())
    await flushPromises()
    expect(rowNames(wrapper)).toEqual(['负时差', '未重算'])
    expect(wrapper.find('[data-test="report-loading"]').exists()).toBe(false)
  })

  it('偏差看板无基线（E30222）是空态而不是错误；其它错误照常报错', async () => {
    mockFetch.mockRejectedValue(new ApiError('E30222', '任务不存在或已删除', 400, 't'))
    const wrapper = mount(ReportPanel, { props: { planId: 7 } })
    await flushPromises()
    // 逾期页签上的 E30222 不是「无基线」语义，必须报错
    expect(wrapper.find('[data-test="report-error"]').exists()).toBe(true)
    expect(wrapper.find('[data-test="report-empty"]').exists()).toBe(false)

    await wrapper.find('[data-test="report-tab-deviation"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-test="report-empty"]').exists()).toBe(true)
    expect(wrapper.find('[data-test="report-error"]').exists()).toBe(false)
  })

  it('偏差看板：不可点的项目完成偏差卡不设穿透，null 显示占位', async () => {
    mockFetch.mockResolvedValue(deviation())
    const wrapper = mount(ReportPanel, { props: { planId: 7 } })
    await flushPromises()

    await wrapper.find('[data-test="report-tab-deviation"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-test="report-baseline-no"]').text()).toContain('基线 #4')

    const staticCard = wrapper.find('[data-test="report-card"][data-key="projectFinishDeviationMinutes"]')
    expect(staticCard.element.tagName).toBe('DIV')
    expect(staticCard.attributes('data-drill')).toBe('0')
    expect(staticCard.text()).toContain('—')

    const affected = wrapper.find('[data-test="report-card"][data-key="affectedCount"]')
    await affected.trigger('click')
    expect(rowNames(wrapper)).toEqual(['受影响'])
  })

  it('关闭按钮 emit close', async () => {
    mockFetch.mockResolvedValue(overdue())
    const wrapper = mount(ReportPanel, { props: { planId: 7 } })
    await flushPromises()
    await wrapper.find('[data-test="report-close"]').trigger('click')
    expect(wrapper.emitted('close')).toHaveLength(1)
  })
})
