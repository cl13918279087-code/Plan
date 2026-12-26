import { beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, ref } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import BaselineDiffPanel from '@/components/gantt/BaselineDiffPanel.vue'
import { ApiError } from '@/api/client'
import type { BaselineDiffView } from '@/api/baseline'

/**
 * 基线偏差面板（S-12）。
 *
 * <p>三处会静默出错：后端无基线是报错（E30222），吞掉就变成一张全 0 的汇总卡片；
 * 不可比任务显示成「0」；拿其它错误（500/网络）当「尚无基线」糊弄过去。
 */

const mockFetch = vi.fn()

vi.mock('@/api/baseline', () => ({
  fetchBaselineDiff: (...args: unknown[]) => mockFetch(...args),
}))

function view(over: Partial<BaselineDiffView> = {}): BaselineDiffView {
  return {
    baselineId: 11,
    baselineNo: 3,
    tasks: [
      {
        taskPk: 1000,
        wbsCode: '1.1',
        name: '接口联调',
        kind: 'COMPARABLE',
        baseline: { start: '2026-12-01T09:00:00+08:00', finish: '2026-12-01T17:00:00+08:00', durationMinutes: 480 },
        current: { start: '2026-12-01T10:30:00+08:00', finish: '2026-12-01T18:00:00+08:00', durationMinutes: 450 },
        deviation: { startMinutes: 90, finishMinutes: 60, durationMinutes: -30, propagatedMinutes: 60, selfMinutes: 30 },
      },
      {
        taskPk: 1001,
        wbsCode: '1.2',
        name: '未排期任务',
        kind: 'UNCOMPARABLE',
        baseline: { start: null, finish: null, durationMinutes: null },
        current: { start: null, finish: null, durationMinutes: null },
      },
    ],
    summary: {
      comparableCount: 1,
      addedCount: 0,
      removedCount: 0,
      uncomparableCount: 1,
      projectStartDeviationMinutes: 90,
      projectFinishDeviationMinutes: 60,
      affectedCount: 1,
      propagatedMinutes: 60,
      selfMinutes: 30,
    },
    ...over,
  }
}

describe('BaselineDiffPanel', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('挂载即取对比：不传 baselineId（取生效基线），渲染汇总卡片与逐行偏差列', async () => {
    mockFetch.mockResolvedValue(view())
    const wrapper = mount(BaselineDiffPanel, { props: { planId: 7 } })
    await flushPromises()

    expect(mockFetch).toHaveBeenCalledWith(7)
    expect(wrapper.find('[data-test="diff-baseline-no"]').text()).toBe('基线 #3')

    const cards = wrapper.findAll('[data-test="diff-card"]')
    expect(cards).toHaveLength(9)
    const start = cards.find((c) => c.attributes('data-key') === 'projectStart')
    expect(start?.text()).toContain('+1h30m')
    expect(start?.attributes('data-tone')).toBe('late')

    const rows = wrapper.findAll('[data-test="diff-row"]')
    expect(rows).toHaveLength(2)
    expect(rows[0].attributes('data-kind')).toBe('COMPARABLE')
    expect(rows[0].find('[data-test="diff-start"]').text()).toBe('+1h30m')
    expect(rows[0].find('[data-test="diff-breakdown"]').text()).toBe('自身 +30m / 传导 +1h')
    // 不可比行：— 而不是 0，也不着色
    expect(rows[1].attributes('data-tone')).toBe('none')
    expect(rows[1].find('[data-test="diff-start"]').text()).toBe('—')
  })

  it('E30222（无生效基线）按业务空态显示指引，不渲染零值卡片', async () => {
    // 文案是通用的「任务不存在或已删除」（L-87），只能按 code 判
    mockFetch.mockRejectedValue(new ApiError('E30222', '任务不存在或已删除', 404, 'trace-1'))
    const wrapper = mount(BaselineDiffPanel, { props: { planId: 7 } })
    await flushPromises()

    expect(wrapper.find('[data-test="diff-empty"]').exists()).toBe(true)
    expect(wrapper.find('[data-test="diff-empty"]').text()).toContain('尚无生效基线')
    expect(wrapper.find('[data-test="diff-error"]').exists()).toBe(false)
    expect(wrapper.findAll('[data-test="diff-card"]')).toHaveLength(0)
  })

  it('其它错误必须报错，不得伪装成「尚无基线」（否则用户会去重发基线）', async () => {
    mockFetch.mockRejectedValue(new ApiError('E10006', '服务暂不可用', 503, 'trace-2'))
    const wrapper = mount(BaselineDiffPanel, { props: { planId: 7 } })
    await flushPromises()

    expect(wrapper.find('[data-test="diff-error"]').text()).toBe('服务暂不可用')
    expect(wrapper.find('[data-test="diff-empty"]').exists()).toBe(false)
  })

  it('非 ApiError 的异常也报错且不空态；空任务列表给出「无可比任务」提示', async () => {
    mockFetch.mockRejectedValueOnce(new Error(''))
    const first = mount(BaselineDiffPanel, { props: { planId: 7 } })
    await flushPromises()
    expect(first.find('[data-test="diff-error"]').text()).toBe('取基线对比失败')

    mockFetch.mockResolvedValueOnce(view({ tasks: [] }))
    const second = mount(BaselineDiffPanel, { props: { planId: 7 } })
    await flushPromises()
    expect(second.find('[data-test="diff-no-task"]').exists()).toBe(true)
    expect(second.findAll('[data-test="diff-row"]')).toHaveLength(0)
  })

  it('点关闭发 close（父级据此摘掉面板并重绘甘特）', async () => {
    mockFetch.mockResolvedValue(view())
    const wrapper = mount(BaselineDiffPanel, { props: { planId: 7 } })
    await flushPromises()
    await wrapper.find('[data-test="diff-close"]').trigger('click')
    expect(wrapper.emitted('close')).toHaveLength(1)
  })

  it('双层条开关：默认关，勾选只推送可比行的基线窗口（不可比的锤带会画到别人行上）', async () => {
    mockFetch.mockResolvedValue(view())
    const wrapper = mount(BaselineDiffPanel, { props: { planId: 7 } })
    await flushPromises()
    expect(wrapper.emitted('ghost')).toBeUndefined()

    const toggle = wrapper.find('[data-test="diff-ghost-toggle"]')
    await toggle.trigger('change')
    const first = wrapper.emitted('ghost')?.[0]?.[0] as Array<{ taskPk: number }>
    expect(first).toHaveLength(1)
    expect(first[0].taskPk).toBe(1000)

    await toggle.trigger('change')
    expect(wrapper.emitted('ghost')?.[1]).toEqual([[]])
  })

  it('开着双层条时关面板必须把锤带推空（否则旧基线带留在图上）', async () => {
    mockFetch.mockResolvedValue(view())
    const received: unknown[] = []
    const parent = mount(defineComponent({
      components: { BaselineDiffPanel },
      setup() {
        const show = ref(true)
        return { show }
      },
      methods: { onGhost(bars: unknown) { received.push(bars) } },
      template: '<BaselineDiffPanel v-if="show" :plan-id="7" @ghost="onGhost" @close="show = false" />',
    }))
    await flushPromises()
    await parent.find('[data-test="diff-ghost-toggle"]').trigger('change')
    expect(received[0]).toHaveLength(1)

    await parent.find('[data-test="diff-close"]').trigger('click')
    await flushPromises()
    expect(received[received.length - 1]).toEqual([])
  })

  it('无基线空态下勾选双层条也推空（没有对比结果就无锤带可画）', async () => {
    mockFetch.mockRejectedValue(new ApiError('E30222', '任务不存在或已删除', 404, 'trace-3'))
    const wrapper = mount(BaselineDiffPanel, { props: { planId: 7 } })
    await flushPromises()
    expect(wrapper.find('[data-test="diff-ghost-toggle"]').exists()).toBe(false)
  })
})