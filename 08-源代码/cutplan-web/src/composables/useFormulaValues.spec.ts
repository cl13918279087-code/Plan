import { describe, expect, it, vi } from 'vitest'
import { useFormulaValues, formatFormulaValue } from '@/composables/useFormulaValues'

const mockColumns = vi.fn()
const mockValues = vi.fn()

vi.mock('@/api/formula', () => ({
  fetchFormulaColumns: (...args: unknown[]) => mockColumns(...args),
  fetchFormulaValues: (...args: unknown[]) => mockValues(...args),
}))

/**
 * 公式列取值的三个约束（A-06）：
 * <ol>
 *   <li>没有公式列时**不发求值请求**——整计划求值一次 5000 任务约 300KB</li>
 *   <li>配置与值一起落地，且只保留仍然存在的列</li>
 *   <li>求值失败只降级为「没有值」，不能把异常抛给调用方拖垮甘特</li>
 * </ol>
 */

const COL_DAYS = {
  id: 1, fieldKey: 'float_days', fieldName: '浮动天数',
  expression: 'DAYS({plan_finish}, {plan_start})', decimals: 1, sortNo: 0, formulaVersion: 1,
}

describe('公式列取值', () => {
  it('没有公式列：只请求配置，不请求求值', async () => {
    mockColumns.mockResolvedValue([])
    mockValues.mockClear()

    const state = useFormulaValues()
    await state.load(1)

    expect(mockColumns).toHaveBeenCalledWith(1)
    expect(mockValues).not.toHaveBeenCalled()
    expect(state.columns.value).toEqual([])
    expect(state.values.value.size).toBe(0)
  })

  it('有公式列：取前 3 列的值并建 taskPk 索引', async () => {
    mockColumns.mockResolvedValue([COL_DAYS])
    mockValues.mockResolvedValue({
      columns: [COL_DAYS],
      rows: [
        { taskPk: 11, taskId: '000001', values: { float_days: 2.5 } },
        { taskPk: 12, taskId: '000002', values: { float_days: 0 } },
      ],
      failedCells: 1,
      truncated: false,
    })

    const state = useFormulaValues()
    await state.load(1)

    expect(mockValues).toHaveBeenCalledWith(1, 3)
    expect(state.columns.value).toHaveLength(1)
    expect(state.values.value.get(11)).toEqual({ float_days: 2.5 })
    expect(state.failedCells.value).toBe(1)
  })

  it('求值失败：值清空、错误记下，不向调用方抛异常', async () => {
    mockColumns.mockResolvedValue([COL_DAYS])
    mockValues.mockRejectedValue(new Error('E39999 求值超时'))

    const state = useFormulaValues()
    await expect(state.load(1)).resolves.toBeUndefined()

    expect(state.values.value.size).toBe(0)
    expect(state.error.value).toContain('求值超时')
    // 列配置仍在：界面显示列头，格子显示「—」
    expect(state.columns.value).toHaveLength(1)
  })

  it('失败原因：只留仍然存在的列，空串也算失败，无失败的行不入表', async () => {
    mockColumns.mockResolvedValue([COL_DAYS])
    mockValues.mockResolvedValue({
      columns: [COL_DAYS],
      rows: [
        { taskPk: 11, taskId: '000001', values: { float_days: null }, failures: { float_days: 'E30401 除零', gone_col: '已删列的旧原因' } },
        { taskPk: 12, taskId: '000002', values: { float_days: null }, failures: { float_days: '' } },
        { taskPk: 13, taskId: '000003', values: { float_days: 1 }, failures: { gone_col: '已删列的旧原因' } },
      ],
      failedCells: 2,
      truncated: false,
    })

    const state = useFormulaValues()
    await state.load(1)

    expect(state.failures.value.get(11)).toEqual({ float_days: 'E30401 除零' })
    expect(state.failures.value.get(12)).toEqual({ float_days: '' })
    // 行里只有已删列的失败原因：没有格子可挂，不该凭空多一条
    expect(state.failures.value.has(13)).toBe(false)
  })

  it('失败原因不残留：重新加载后上一次的原因被覆盖清空', async () => {
    mockColumns.mockResolvedValue([COL_DAYS])
    mockValues.mockResolvedValueOnce({
      columns: [COL_DAYS],
      rows: [{ taskPk: 11, taskId: '000001', values: { float_days: null }, failures: { float_days: 'E30401 除零' } }],
      failedCells: 1,
      truncated: false,
    })

    const state = useFormulaValues()
    await state.load(1)
    expect(state.failures.value.size).toBe(1)

    mockValues.mockResolvedValueOnce({
      columns: [COL_DAYS],
      rows: [{ taskPk: 11, taskId: '000001', values: { float_days: 2.5 } }],
      failedCells: 0,
      truncated: false,
    })
    await state.load(1)

    // 仍然挂着旧原因会让格子悬浮提示与当前值矛盾
    expect(state.failures.value.size).toBe(0)
  })

  it('格式化：按列小数位，空值给空串（由模板补「—」）', () => {
    expect(formatFormulaValue(3.14159, 2)).toBe('3.14')
    expect(formatFormulaValue(96, 0)).toBe('96')
    expect(formatFormulaValue(null, 1)).toBe('')
    expect(formatFormulaValue(undefined, 1)).toBe('')
    // 小数位越界不该让 toFixed 抛异常
    expect(formatFormulaValue(1.5, 9)).toBe('1.50')
  })
})
