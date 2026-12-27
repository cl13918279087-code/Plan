import { describe, expect, it } from 'vitest'
import { projectSummary } from '@/utils/formulaView'
import type { FormulaColumnVO, FormulaSummaryVO } from '@/api/formula'

const column = (fieldKey: string, decimals: number): FormulaColumnVO => ({
  id: 1, fieldKey, fieldName: fieldKey, expression: '{progress}', decimals,
  sortNo: 1, formulaVersion: 1,
})

describe('formulaView.projectSummary', () => {
  it('按列定义顺序摊平，缺失列给空文本', () => {
    const summary: FormulaSummaryVO = {
      scope: 'ALL',
      totalRows: 5,
      columns: [
        { fieldKey: 'b', fieldName: 'b', function: 'SUM', value: 12.345, counted: 4, failed: 1, total: 5 },
      ],
    }
    const cells = projectSummary(summary, [column('a', 2), column('b', 2)])
    expect(cells.map((c) => c.key)).toEqual(['a', 'b'])
    expect(cells[0]).toEqual({ key: 'a', text: '', counted: 0, failed: 0 })
    expect(cells[1]).toEqual({ key: 'b', text: '12.35', counted: 4, failed: 1 })
  })

  it('空样本 SUM 的 null 显示为空串，COUNT 的 0 显示为 0', () => {
    const summary: FormulaSummaryVO = {
      scope: 'ALL',
      totalRows: 0,
      columns: [
        { fieldKey: 's', fieldName: 's', function: 'SUM', value: null, counted: 0, failed: 0, total: 0 },
        { fieldKey: 'c', fieldName: 'c', function: 'COUNT', value: 0, counted: 0, failed: 0, total: 0 },
      ],
    }
    const cells = projectSummary(summary, [column('s', 0), column('c', 0)])
    expect(cells[0].text).toBe('')
    expect(cells[1].text).toBe('0')
  })

  it('汇总为空时返回空数组（不渲染假数字）', () => {
    expect(projectSummary(null, [column('a', 0)])).toEqual([])
  })
})
