/**
 * 任务树公式列列宽量测与汇总行定位（4.20，S-19c2c）。
 *
 * <p>为什么必须量测而不是写死：任务树有 1px 边框、竖向滚动条，且侧栏宽度可变；
 * 汇总行在树的上方另起一行，两处的右边界若各算一套，差 1px 就会「列名和数字对不上」。
 * 量测结果统一以「树容器左上角」为原点，汇总行容器按同一宽度绘制即可对齐。
 */

/** 单元格宽度未量到时的兜底宽（与 TreeNode 的固定公式列宽一致）。 */
export const FORMULA_COLUMN_WIDTH = 72

/** 一列在树容器里的位置（单位 px，原点 = 树容器左上角）。 */
export interface TreeColumnSpan {
  key: string
  left: number
  width: number
}

/** 任务树广播给汇总行的列布局。columns 为空表示「还没量到」，调用方走旧的自适应排列。 */
export interface TreeColumnLayout {
  treeWidth: number
  columns: TreeColumnSpan[]
}

/** 汇总行单元格的定位结果。 */
export interface SummaryCellSpan extends TreeColumnSpan {
  /** 该列布局里没有量到（刚新增/刚显隐），按兜底宽度排到末尾。 */
  fallback: boolean
}

export const EMPTY_TREE_LAYOUT: TreeColumnLayout = { treeWidth: 0, columns: [] }

function round(value: number): number {
  return Math.round(value * 100) / 100
}

/**
 * 量测第一行公式格的位置。
 *
 * <p>只取每个列键的第一次出现：TreeNode 的公式格是固定宽度（flex: 0 0 72px），
 * 所有行同列等宽；若将来改回内容自适应宽，则不同行宽度会不一致——那时必须回来改这里
 * （改为取最大宽度）并补「不同行同列宽不等式」的用例。
 */
export function measureFormulaColumns(root: HTMLElement | null | undefined): TreeColumnLayout {
  if (!root) {
    return { ...EMPTY_TREE_LAYOUT }
  }
  const rootRect = root.getBoundingClientRect()
  if (!(rootRect.width > 0)) {
    // jsdom / 尚未布局：宽为 0 时算出来的 left 全是 0，广播出去会让列叠在一起
    return { ...EMPTY_TREE_LAYOUT }
  }
  const byKey = new Map<string, TreeColumnSpan>()
  const cells = root.querySelectorAll<HTMLElement>('[data-test^="formula-"]')
  for (const el of Array.from(cells)) {
    const testId = el.dataset.test ?? ''
    const key = testId.slice('formula-'.length)
    if (!key || byKey.has(key)) {
      continue
    }
    const rect = el.getBoundingClientRect()
    if (!(rect.width > 0)) {
      continue
    }
    byKey.set(key, { key, left: round(rect.left - rootRect.left), width: round(rect.width) })
  }
  return { treeWidth: round(rootRect.width), columns: Array.from(byKey.values()) }
}

/**
 * 把汇总行的单元格按树列布局定位。
 *
 * <p>返回 null 表示布局不可用（未量到），调用方保留原来的自适应排列。
 * 布局里找不到的列键按兜底宽度排到「当前最靠右的列之后」，
 * 绝不从 left=0 起——否则新列会整块压在已有列上，数字互相遮挡。
 */
export function alignSummarySpans(
  layout: TreeColumnLayout | null | undefined,
  keys: string[],
): SummaryCellSpan[] | null {
  if (!layout || layout.columns.length === 0) {
    return null
  }
  const byKey = new Map(layout.columns.map((c) => [c.key, c]))
  let cursor = 0
  for (const span of layout.columns) {
    cursor = Math.max(cursor, span.left + span.width)
  }
  return keys.map((key) => {
    const hit = byKey.get(key)
    if (hit) {
      return { ...hit, fallback: false }
    }
    const span: SummaryCellSpan = {
      key,
      left: round(cursor),
      width: FORMULA_COLUMN_WIDTH,
      fallback: true,
    }
    cursor += FORMULA_COLUMN_WIDTH
    return span
  })
}
