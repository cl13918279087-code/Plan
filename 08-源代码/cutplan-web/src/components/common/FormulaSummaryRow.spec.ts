import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import FormulaSummaryRow from '@/components/common/FormulaSummaryRow.vue'
import type { FormulaColumnVO } from '@/api/formula'

const fetchFormulaSummary = vi.fn()

vi.mock('@/api/formula', () => ({
  fetchFormulaSummary: (...args: unknown[]) => fetchFormulaSummary(...args),
}))

const columns: FormulaColumnVO[] = [
  {
    id: 1, fieldKey: 'amount', fieldName: '金额', expression: '{progress}', decimals: 2,
    sortNo: 1, formulaVersion: 1, summaryRule: 'AGGREGATE', summaryAggregation: 'AVG',
  },
  {
    id: 2, fieldKey: 'flag', fieldName: '计数', expression: '{duration_minutes}', decimals: 0,
    sortNo: 2, formulaVersion: 1, summaryRule: 'SELF',
  },
]

const ok = {
  scope: 'ALL',
  totalRows: 8,
  columns: [
    { fieldKey: 'amount', fieldName: '金额', function: 'AVG', value: 3.5, counted: 6, failed: 2, total: 8 },
    { fieldKey: 'flag', fieldName: '计数', function: 'COUNT', value: 0, counted: 0, failed: 0, total: 8 },
  ],
}

async function mountRow(visible: number[] = [1, 2, 3]) {
  const wrapper = mount(FormulaSummaryRow, {
    props: { planId: 9, columns, visibleTaskPks: visible },
  })
  await flushPromises()
  return wrapper
}

describe('FormulaSummaryRow', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    fetchFormulaSummary.mockResolvedValue(ok)
  })

  it('默认 ALL：不带可见列表，按列配置提交聚合方式', async () => {
    const wrapper = await mountRow()
    expect(fetchFormulaSummary).toHaveBeenCalledWith(9, 'ALL', undefined, { amount: 'AVG' })
    expect(wrapper.find('[data-test="summary-value-amount"]').text()).toBe('3.50')
    expect(wrapper.find('[data-test="summary-counted-amount"]').text()).toContain('6')
    expect(wrapper.find('[data-test="summary-failed-amount"]').text()).toContain('2')
    expect(wrapper.find('[data-test="summary-failed-flag"]').exists()).toBe(false)
    expect(wrapper.find('[data-test="summary-value-flag"]').text()).toBe('0')
    expect(wrapper.find('[data-test="formula-summary-total"]').text()).toContain('8')
  })

  it('切到当前筛选：带上可见任务列表重新取数', async () => {
    const wrapper = await mountRow()
    fetchFormulaSummary.mockClear()
    await wrapper.find('[data-test="summary-scope-visible"]').trigger('click')
    await flushPromises()
    expect(fetchFormulaSummary).toHaveBeenCalledWith(9, 'VISIBLE', [1, 2, 3], { amount: 'AVG' })
  })

  it('ALL 范围下可见行变化不重复请求（避免筛选时白跑聚合）', async () => {
    const wrapper = await mountRow()
    fetchFormulaSummary.mockClear()
    await wrapper.setProps({ visibleTaskPks: [1, 2, 3, 4] })
    await flushPromises()
    expect(fetchFormulaSummary).not.toHaveBeenCalled()
  })

  it('失败时展示错误且不残留旧数字', async () => {
    fetchFormulaSummary.mockRejectedValue(new Error('E10001 范围必填'))
    const wrapper = await mountRow()
    expect(wrapper.find('[data-test="formula-summary-error"]').text()).toContain('范围必填')
    expect(wrapper.find('[data-test="summary-cell-amount"]').exists()).toBe(false)
  })

  it('没有公式列时不请求也不渲染', async () => {
    const wrapper = mount(FormulaSummaryRow, {
      props: { planId: 9, columns: [], visibleTaskPks: [1] },
    })
    await flushPromises()
    expect(fetchFormulaSummary).not.toHaveBeenCalled()
    expect(wrapper.find('[data-test="formula-summary"]').exists()).toBe(false)
  })

  it('晚到响应被丢弃（先 ALL 慢、后 VISIBLE 快，慢的不覆盖新的）', async () => {
    let resolveFirst: (v: unknown) => void = () => {}
    fetchFormulaSummary.mockImplementationOnce(
      () => new Promise((resolve) => { resolveFirst = resolve }),
    )
    const wrapper = await mountRow()
    fetchFormulaSummary.mockResolvedValueOnce({
      scope: 'VISIBLE', totalRows: 1, columns: [
        { fieldKey: 'amount', fieldName: '金额', function: 'SUM', value: 99, counted: 1, failed: 0, total: 1 },
      ],
    })
    await wrapper.find('[data-test="summary-scope-visible"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-test="summary-value-amount"]').text()).toBe('99.00')

    resolveFirst(ok)
    await flushPromises()
    expect(wrapper.find('[data-test="summary-value-amount"]').text()).toBe('99.00')
    expect(wrapper.find('[data-test="formula-summary-total"]').text()).toContain('1')
  })
  it('拿到树列布局时按列绝对定位（left/width 来自树），连不上布局就回退自适应', async () => {
    const wrapper = mount(FormulaSummaryRow, {
      props: {
        planId: 9,
        columns,
        visibleTaskPks: [1, 2, 3],
        columnLayout: {
          treeWidth: 340,
          columns: [
            { key: 'amount', left: 180, width: 72 },
            { key: 'flag', left: 258, width: 72 },
          ],
        },
      },
    })
    await flushPromises()
    const cells = wrapper.find('[data-test="summary-cells"]')
    expect(cells.classes()).toContain('cells--aligned')
    expect(cells.attributes('style')).toContain('width: 340px')
    const amount = wrapper.find('[data-test="summary-cell-amount"]')
    expect(amount.attributes('style')).toContain('left: 180px')
    expect(amount.attributes('style')).toContain('width: 72px')
    expect(wrapper.find('[data-test="summary-cell-flag"]').attributes('style')).toContain('left: 258px')

    // 布局还没量到（空列）：不许用 left=0 把格子叠在一起，回到 flex 排列
    const plain = await mountRow()
    expect(plain.find('[data-test="summary-cells"]').classes()).not.toContain('cells--aligned')
    expect(plain.find('[data-test="summary-cell-amount"]').attributes('style')).toBeUndefined()
  })
})
