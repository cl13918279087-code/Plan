import type {
  FormulaColumnVO,
  FormulaRowVO,
  FormulaSummaryVO,
} from '@/api/formula'

/**
 * 公式列展示层转换（T-S5-02）。
 *
 * <p>求值在服务端做（一次批量、10 列 5000 行也不到一个往返的开销），
 * 前端只负责把「列定义 + 行值」摊平成表格要的单元格数组。
 * 这层不重算公式：TS 再实现一遍解析器，等于让两套语义各自演化，
 * 迟早出现「页面算出来和导出不一样」的问题。
 */

/** 表格单元格：值 + 是否缺失（缺失显示为空，不显示 0）。 */
export interface FormulaCell {
  key: string
  text: string
  missing: boolean
}

/** 摊平后的一行。 */
export interface FormulaDisplayRow {
  taskPk: number
  taskId: string
  cells: FormulaCell[]
}

/**
 * 按列定义把行值摊平成单元格数组。
 *
 * <p>按 {@code columns} 顺序取值而不是遍历 {@code values}：
 * 后端只回非空列，直接遍历会让不同行的列顺序不一致，表格会错位。
 */
export function projectRows(rows: FormulaRowVO[], columns: FormulaColumnVO[]): FormulaDisplayRow[] {
  return rows.map((row) => ({
    taskPk: row.taskPk,
    taskId: row.taskId,
    cells: columns.map((column) => {
      const value = row.values[column.fieldKey]
      if (value == null) {
        return { key: column.fieldKey, text: '', missing: true }
      }
      return { key: column.fieldKey, text: value.toFixed(column.decimals), missing: false }
    }),
  }))
}

/**
 * 只保留前 N 列。
 *
 * <p>列表页默认 3 列（设计 §5.8.5）：列越多行越宽、横向滚动越频繁，
 * 而首屏真正要看的往往就是最靠前的几列。
 */
export function visibleColumns(columns: FormulaColumnVO[], limit: number): FormulaColumnVO[] {
  if (limit < 1) {
    return columns
  }
  return columns.slice(0, limit)
}

/** 汇总行单元格（4.20）：数值 + 基数 + 失败数，三者一起展示避免「看着像 0」。 */
export interface FormulaSummaryCell {
  key: string
  /** 数值文本；无有效样本时为空串（模板显示「—」） */
  text: string
  /** 计入样本数（COUNT 的基数） */
  counted: number
  /** 求和失败格数 */
  failed: number
}

/**
 * 按列定义顺序摊平汇总行。
 *
 * <p>数值缺失（无有效样本）不显示 0：SUM/AVG 等空样本语义是「没有」而不是零，
 * 只有后端回的 value 非 null 才格式化。列顺序按配置而不是响应顺序，与行投影同口径。
 */
export function projectSummary(
  summary: FormulaSummaryVO | null | undefined,
  columns: FormulaColumnVO[],
): FormulaSummaryCell[] {
  if (!summary) {
    return []
  }
  const byKey = new Map(summary.columns.map((c) => [c.fieldKey, c]))
  return columns.map((column) => {
    const item = byKey.get(column.fieldKey)
    if (!item) {
      return { key: column.fieldKey, text: '', counted: 0, failed: 0 }
    }
    return {
      key: column.fieldKey,
      text: item.value == null ? '' : item.value.toFixed(column.decimals),
      counted: item.counted,
      failed: item.failed,
    }
  })
}
