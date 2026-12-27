import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import FormulaPanel from '@/components/common/FormulaPanel.vue'

/**
 * 公式列配置（A-18，F-4.5.3）。
 *
 * <p>钉住：整表保存（顺序即展示顺序）、保存前只做保守清理（trim/默认小数位）、
 * 校验一律交给后端原话（前端不复制一套会漂移的规则）。
 */

const fetchFormulaColumns = vi.fn()
const saveFormulaColumns = vi.fn()

vi.mock('@/api/formula', () => ({
  fetchFormulaColumns: (...args: unknown[]) => fetchFormulaColumns(...args),
  saveFormulaColumns: (...args: unknown[]) => saveFormulaColumns(...args),
}))

async function mountPanel() {
  const wrapper = mount(FormulaPanel, { props: { planId: 7 } })
  await flushPromises()
  return wrapper
}

describe('FormulaPanel', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('加载已有公式列并按顺序渲染', async () => {
    fetchFormulaColumns.mockResolvedValue([
      { id: 1, fieldKey: 'float_days', fieldName: '浮动天数', expression: 'DAYS({plan_finish}, {plan_start})', decimals: 0, sortNo: 1, formulaVersion: 1 },
      { id: 2, fieldKey: 'progress_pct', fieldName: '完成率', expression: '{progress}', decimals: 1, sortNo: 2, formulaVersion: 1 },
    ])

    const wrapper = await mountPanel()

    expect(fetchFormulaColumns).toHaveBeenCalledWith(7)
    const keys = wrapper.findAll('[data-test="formula-key"]')
      .map((input) => (input.element as HTMLInputElement).value)
    expect(keys).toEqual(['float_days', 'progress_pct'])
    expect(wrapper.find('[data-test="formula-empty"]').exists()).toBe(false)
  })

  it('新增一列后保存，提交的是整张表且字段已 trim', async () => {
    fetchFormulaColumns.mockResolvedValue([])
    saveFormulaColumns.mockResolvedValue({ columns: [], warning: null })

    const wrapper = await mountPanel()
    expect(wrapper.get('[data-test="formula-empty"]').text()).toContain('暂无公式列')

    await wrapper.get('[data-test="formula-add"]').trigger('click')
    await wrapper.get('[data-test="formula-key"]').setValue(' float_days ')
    await wrapper.get('[data-test="formula-name"]').setValue(' 浮动天数 ')
    await wrapper.get('[data-test="formula-expression"]').setValue(' DAYS({plan_finish}, {plan_start}) ')
    await wrapper.get('[data-test="formula-save"]').trigger('click')
    await flushPromises()

    expect(saveFormulaColumns).toHaveBeenCalledWith(7, [{
      fieldKey: 'float_days',
      fieldName: '浮动天数',
      expression: 'DAYS({plan_finish}, {plan_start})',
      decimals: 0,
      summaryRule: 'SELF',
      summaryAggregation: 'SUM',
    }])
    expect(wrapper.get('[data-test="formula-notice"]').text()).toContain('已保存')
    expect(wrapper.emitted('saved')).toHaveLength(1)
  })

  it('下移只改顺序，保存顺序随之变化', async () => {
    fetchFormulaColumns.mockResolvedValue([
      { id: 1, fieldKey: 'a_col', fieldName: 'A', expression: '{progress}', decimals: 0, sortNo: 1, formulaVersion: 1 },
      { id: 2, fieldKey: 'b_col', fieldName: 'B', expression: '{progress}', decimals: 0, sortNo: 2, formulaVersion: 1 },
    ])
    saveFormulaColumns.mockResolvedValue({ columns: [], warning: null })

    const wrapper = await mountPanel()
    await wrapper.findAll('[data-test="formula-down"]')[0].trigger('click')
    await wrapper.get('[data-test="formula-save"]').trigger('click')
    await flushPromises()

    const sent = saveFormulaColumns.mock.calls[0][1] as Array<{ fieldKey: string }>
    expect(sent.map((c) => c.fieldKey)).toEqual(['b_col', 'a_col'])
  })

  it('超过 10 列的告警照实展示，不当成失败', async () => {
    fetchFormulaColumns.mockResolvedValue([])
    saveFormulaColumns.mockResolvedValue({
      columns: [], warning: '公式列超过 10 列，列表页求值可能变慢',
    })

    const wrapper = await mountPanel()
    await wrapper.get('[data-test="formula-save"]').trigger('click')
    await flushPromises()

    expect(wrapper.get('[data-test="formula-warning"]').text()).toContain('超过 10 列')
    expect(wrapper.find('[data-test="formula-error"]').exists()).toBe(false)
    expect(wrapper.emitted('saved')).toHaveLength(1)
  })

  it('保存失败原样展示后端原因（如公式成环）', async () => {
    fetchFormulaColumns.mockResolvedValue([])
    saveFormulaColumns.mockRejectedValue(new Error('公式列存在循环引用：a_col → b_col → a_col'))

    const wrapper = await mountPanel()
    await wrapper.get('[data-test="formula-save"]').trigger('click')
    await flushPromises()

    expect(wrapper.get('[data-test="formula-error"]').text()).toContain('循环引用')
    expect(wrapper.emitted('saved')).toBeUndefined()
  })

  it('删除一行后保存的是剩下的列', async () => {
    fetchFormulaColumns.mockResolvedValue([
      { id: 1, fieldKey: 'a_col', fieldName: 'A', expression: '{progress}', decimals: 0, sortNo: 1, formulaVersion: 1 },
      { id: 2, fieldKey: 'b_col', fieldName: 'B', expression: '{progress}', decimals: 0, sortNo: 2, formulaVersion: 1 },
    ])
    saveFormulaColumns.mockResolvedValue({ columns: [], warning: null })

    const wrapper = await mountPanel()
    await wrapper.findAll('[data-test="formula-remove"]')[0].trigger('click')
    await wrapper.get('[data-test="formula-save"]').trigger('click')
    await flushPromises()

    const sent = saveFormulaColumns.mock.calls[0][1] as Array<{ fieldKey: string }>
    expect(sent.map((c) => c.fieldKey)).toEqual(['b_col'])
  })

  it('摘要规则默认 SELF 且聚合方式禁用；改 AGGREGATE 后可选并随保存提交', async () => {
    fetchFormulaColumns.mockResolvedValue([
      { id: 1, fieldKey: 'a_col', fieldName: 'A', expression: '{progress}', decimals: 0, sortNo: 1, formulaVersion: 1 },
    ])
    saveFormulaColumns.mockResolvedValue({ columns: [], warning: null })

    const wrapper = await mountPanel()
    const agg = wrapper.get('[data-test="formula-agg"]').element as HTMLSelectElement
    expect((wrapper.get('[data-test="formula-rule"]').element as HTMLSelectElement).value).toBe('SELF')
    expect(agg.disabled).toBe(true)

    await wrapper.get('[data-test="formula-rule"]').setValue('AGGREGATE')
    expect((wrapper.get('[data-test="formula-agg"]').element as HTMLSelectElement).disabled).toBe(false)
    await wrapper.get('[data-test="formula-agg"]').setValue('AVG')
    await wrapper.get('[data-test="formula-save"]').trigger('click')
    await flushPromises()

    expect(saveFormulaColumns.mock.calls[0][1][0]).toMatchObject({
      fieldKey: 'a_col', summaryRule: 'AGGREGATE', summaryAggregation: 'AVG',
    })
  })

  it('读回已有列的摘要规则与聚合方式，不回落默认值', async () => {
    fetchFormulaColumns.mockResolvedValue([
      {
        id: 1, fieldKey: 'a_col', fieldName: 'A', expression: '{progress}', decimals: 0,
        sortNo: 1, formulaVersion: 1, summaryRule: 'AGGREGATE', summaryAggregation: 'COUNT',
      },
    ])
    const wrapper = await mountPanel()
    expect((wrapper.get('[data-test="formula-rule"]').element as HTMLSelectElement).value).toBe('AGGREGATE')
    expect((wrapper.get('[data-test="formula-agg"]').element as HTMLSelectElement).value).toBe('COUNT')
  })
})
