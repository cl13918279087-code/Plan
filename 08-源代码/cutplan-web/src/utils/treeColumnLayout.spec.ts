import { describe, expect, it } from 'vitest'
import {
  FORMULA_COLUMN_WIDTH,
  alignSummarySpans,
  measureFormulaColumns,
  type TreeColumnLayout,
} from '@/utils/treeColumnLayout'

/** 造一个带公式格的假树容器：rect 由 map 指定（jsdom 没有布局，必须打桩）。 */
function makeTree(
  rootRect: { left: number; width: number },
  cells: Array<{ key: string; left: number; width: number }>,
): HTMLElement {
  const root = document.createElement('div')
  const stub = (left: number, width: number) => () =>
    ({ left, width, top: 0, height: 32, right: left + width, bottom: 32, x: left, y: 0, toJSON: () => ({}) }) as DOMRect
  root.getBoundingClientRect = stub(rootRect.left, rootRect.width)
  for (const cell of cells) {
    const el = document.createElement('span')
    el.dataset.test = `formula-${cell.key}`
    el.getBoundingClientRect = stub(cell.left, cell.width)
    root.appendChild(el)
  }
  return root
}

const layout: TreeColumnLayout = {
  treeWidth: 340,
  columns: [
    { key: 'amount', left: 180, width: 72 },
    { key: 'flag', left: 258, width: 72 },
  ],
}

describe('treeColumnLayout', () => {
  it('量测：坐标换算到树容器原点，同列只取第一次出现', () => {
    // 树容器 left=100，第一行 amount 在 280、第二行又在 280（不应被后来的覆盖或重复）
    const root = makeTree({ left: 100, width: 340 }, [
      { key: 'amount', left: 280, width: 72 },
      { key: 'flag', left: 358, width: 72 },
      { key: 'amount', left: 280, width: 72 },
    ])
    expect(measureFormulaColumns(root)).toEqual(layout)
  })

  it('未布局（宽为 0）不广播坐标，否则列会叠成一堆 left=0', () => {
    const root = makeTree({ left: 0, width: 0 }, [{ key: 'amount', left: 0, width: 0 }])
    expect(measureFormulaColumns(root)).toEqual({ treeWidth: 0, columns: [] })
    expect(measureFormulaColumns(null)).toEqual({ treeWidth: 0, columns: [] })
  })

  it('宽为 0 的格子被跳过，其余列照常量到', () => {
    const root = makeTree({ left: 0, width: 340 }, [
      { key: 'amount', left: 0, width: 0 },
      { key: 'flag', left: 258, width: 72 },
    ])
    expect(measureFormulaColumns(root).columns).toEqual([{ key: 'flag', left: 258, width: 72 }])
  })

  it('按树列布局定位汇总格；布局里缺的列排到最右端，不压在已有列上', () => {
    const spans = alignSummarySpans(layout, ['amount', 'flag', 'extra'])
    expect(spans).toEqual([
      { key: 'amount', left: 180, width: 72, fallback: false },
      { key: 'flag', left: 258, width: 72, fallback: false },
      { key: 'extra', left: 330, width: FORMULA_COLUMN_WIDTH, fallback: true },
    ])
    // 相邻两列不重叠
    expect(spans![1].left).toBeGreaterThanOrEqual(spans![0].left + spans![0].width)
    expect(spans![2].left).toBeGreaterThanOrEqual(spans![1].left + spans![1].width)
  })

  it('无布局（未量到）返回 null，调用方回退自适应排列', () => {
    expect(alignSummarySpans(null, ['amount'])).toBeNull()
    expect(alignSummarySpans({ treeWidth: 0, columns: [] }, ['amount'])).toBeNull()
  })
})
