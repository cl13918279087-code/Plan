import { request } from './client'

/**
 * 自定义公式列接口封装（T-S5-02，A-18 / A-19）。
 *
 * <p>配置与求值分开：配置页只要列定义（小），数据页要每行每列的算好的值（大）。
 * 合一个接口会让配置页拖着一屏数据跑，也没法给求值单独限流。
 */

/** 一列公式配置。 */
export interface FormulaColumnVO {
  id: number | null
  fieldKey: string
  fieldName: string
  expression: string
  decimals: number
  sortNo: number
  formulaVersion: number
  /** 摘要任务取值规则：SELF（按自身字段算，缺省）/ AGGREGATE（聚合直接子任务） */
  summaryRule?: SummaryRule
  /** 摘要任务聚合方式（仅 AGGREGATE 生效） */
  summaryAggregation?: AggregationFunction
}

export type SummaryRule = 'SELF' | 'AGGREGATE'
export type AggregationFunction = 'SUM' | 'AVG' | 'MIN' | 'MAX' | 'COUNT'

/** 保存时提交的单列（不含服务端生成的字段）。 */
export interface FormulaColumnInput {
  fieldKey: string
  fieldName: string
  expression: string
  decimals: number
  summaryRule?: SummaryRule
  summaryAggregation?: AggregationFunction
}

/** 保存结果：warning 非空表示超过 10 列的性能告警（不阻断）。 */
export interface FormulaColumnSaveVO {
  columns: FormulaColumnVO[]
  warning: string | null
}

/** 一行求值结果。 */
export interface FormulaRowVO {
  taskPk: number
  taskId: string
  values: Record<string, number>
  /** 列键→失败原因（求值失败，前端原样展示，不重算） */
  failures?: Record<string, string>
}

/** 求值结果。 */
export interface FormulaValuesVO {
  columns: FormulaColumnVO[]
  rows: FormulaRowVO[]
  failedCells: number
  truncated: boolean
}

/** A-18：查询公式列配置。 */
export function fetchFormulaColumns(planId: number): Promise<FormulaColumnVO[]> {
  return request<FormulaColumnVO[]>({ url: `/plans/${planId}/formula-columns`, method: 'GET' })
}

/** A-18：整表保存（顺序即展示顺序）。 */
export function saveFormulaColumns(planId: number, columns: FormulaColumnInput[],
                                   userId?: number): Promise<FormulaColumnSaveVO> {
  return request<FormulaColumnSaveVO>({
    url: `/plans/${planId}/formula-columns`,
    method: 'PUT',
    data: { columns },
    headers: userId == null ? undefined : { 'X-User-Id': String(userId) },
  })
}

/**
 * A-19：批量求值。
 *
 * @param limit 只取前几列；列表页传 3（设计 §5.8.5），导出/调试传 undefined 并置 all
 * @param all   true 表示忽略 limit
 */
export function fetchFormulaValues(planId: number, limit?: number,
                                   all = false): Promise<FormulaValuesVO> {
  return request<FormulaValuesVO>({
    url: `/plans/${planId}/formula-columns/values`,
    method: 'GET',
    params: { limit, all: all || undefined },
  })
}

/** 汇总范围：ALL 全计划 / VISIBLE 仅传入的可见任务。 */
export type SummaryScope = 'ALL' | 'VISIBLE'

/** 单列汇总：value 为 null 表示无有效样本（COUNT 例外，空样本为 0）。 */
export interface FormulaSummaryItemVO {
  fieldKey: string
  fieldName: string
  function: AggregationFunction
  value: number | null
  /** 计入样本的行数（COUNT 的基数） */
  counted: number
  /** 求和失败的格数 */
  failed: number
  /** 范围内总行数 */
  total: number
}

/** A-20：汇总行。 */
export interface FormulaSummaryVO {
  scope: SummaryScope
  totalRows: number
  columns: FormulaSummaryItemVO[]
}

/** A-20：汇总行聚合（scope 必填，不默认）。 */
export function fetchFormulaSummary(
  planId: number,
  scope: SummaryScope,
  visibleTaskPks?: number[],
  aggregations?: Record<string, AggregationFunction>,
): Promise<FormulaSummaryVO> {
  return request<FormulaSummaryVO>({
    url: `/plans/${planId}/formula-columns/summary`,
    method: 'POST',
    data: { scope, visibleTaskPks, aggregations },
  })
}
