import { describe, expect, it } from 'vitest'
import type { FormulaColumnVO, FormulaRowVO } from '@/api/formula'
import { projectRows, visibleColumns } from '@/utils/formulaView'

/**
 * T-S5-02：公式列展示层性能回归（设计 §5.8.5）。
 *
 * <p>求值在服务端，前端热路径只有「摊平成单元格」这一件事：10 列 × 5000 行
 * 要摊出 5 万个单元格。这条路径挂在每次滚动/换页上，超过 300ms 用户就会觉得卡。
 *
 * <p>阈值留了明显余量：CI 机器性能参差不齐，卡着阈值断言只会收获随机红灯。
 */

function makeColumns(n: number): FormulaColumnVO[] {
  return Array.from({ length: n }, (_, i) => ({
    id: i + 1,
    fieldKey: `c${i}`,
    fieldName: `公式列${i}`,
    expression: '{duration_minutes} * 2',
    decimals: 2,
    sortNo: i,
    formulaVersion: 1,
  }))
}

function makeRows(rowCount: number, columnCount: number): FormulaRowVO[] {
  return Array.from({ length: rowCount }, (_, r) => {
    const values: Record<string, number> = {}
    for (let c = 0; c < columnCount; c++) {
      values[`c${c}`] = r * 1.5 + c
    }
    return { taskPk: r + 1, taskId: String(r + 1).padStart(6, '0'), values }
  })
}

describe('公式列展示层性能', () => {
  it('10 列 × 5000 行摊平 < 300ms', () => {
    const columns = makeColumns(10)
    const rows = makeRows(5000, 10)

    const started = performance.now()
    const display = projectRows(rows, columns)
    const elapsed = performance.now() - started

    expect(display).toHaveLength(5000)
    expect(display[0].cells).toHaveLength(10)
    expect(elapsed).toBeLessThan(300)
  })

  it('默认只展示前 3 列', () => {
    expect(visibleColumns(makeColumns(10), 3)).toHaveLength(3)
    expect(visibleColumns(makeColumns(10), 0)).toHaveLength(10)
  })

  it('缺失值留空而不是 0', () => {
    const columns = makeColumns(2)
    const rows: FormulaRowVO[] = [{ taskPk: 1, taskId: '000001', values: { c0: 1.234 } }]

    const [row] = projectRows(rows, columns)

    expect(row.cells[0].text).toBe('1.23')
    expect(row.cells[1]).toMatchObject({ text: '', missing: true })
  })
})