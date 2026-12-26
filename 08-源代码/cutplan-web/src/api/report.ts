import { request } from './client'

/**
 * 内置报告接口封装（需求 V2.0 · 4.21.1，切片 S-17c）。
 *
 * <p>四张报告共用一个只读端点 `GET /plans/{planId}/reports/{kind}`，
 * `kind` 区分大小写（后端未知 kind 回 400 E10001，不会回落成某张报告）。
 * `baselineId` 只对 `deviation` 有意义，其余三张传了也被忽略——所以这里
 * 只在显式传入时才带 query，避免把「没选基线」表达成 `baselineId=undefined`。
 *
 * <p>响应里每个计数都对应各自明细表的大小（后端保证），前端直接展示，
 * 不另算一遍——两处口径必然漂移。
 */

export type ReportKind = 'overdue' | 'weekly' | 'critical' | 'deviation'

export interface OverdueRow {
  taskPk: number
  taskId: string
  wbsCode: string | null
  name: string
  planFinish: string | null
  progress: number
  delayMinutes: number
}

export interface OverdueReport {
  count: number
  totalDelayMinutes: number
  rows: OverdueRow[]
}

export interface WeeklyRow {
  taskPk: number
  taskId: string
  wbsCode: string | null
  name: string
  time: string
  progress: number
  milestone: boolean
}

export interface WeeklyReport {
  weekStart: string
  weekEnd: string
  starts: WeeklyRow[]
  finishes: WeeklyRow[]
  milestones: WeeklyRow[]
}

export interface CriticalRow {
  taskPk: number
  taskId: string
  wbsCode: string | null
  name: string
  planStart: string | null
  planFinish: string | null
  /** null = 尚未重算，不能当 0（当 0 会凭空多出一条关键任务）。 */
  totalFloatMinutes: number | null
}

export interface CriticalReport {
  count: number
  rows: CriticalRow[]
}

export type DeviationReason = 'PROPAGATED' | 'SELF' | 'MIXED' | 'NONE'

export interface DeviationRow {
  taskPk: number | null
  wbsCode: string | null
  name: string
  finishMinutes: number | null
  propagatedMinutes: number | null
  selfMinutes: number | null
  reason: DeviationReason
}

export interface DeviationSummary {
  comparableCount: number
  addedCount: number
  removedCount: number
  uncomparableCount: number
  projectStartDeviationMinutes: number | null
  projectFinishDeviationMinutes: number | null
  affectedCount: number
  propagatedMinutes: number
  selfMinutes: number
}

export interface DeviationReport {
  baselineId: number | null
  baselineNo: number
  summary: DeviationSummary
  /** 只列完成偏差最大的前 10 条（4.21.1 ④）。 */
  top: DeviationRow[]
  /** 汇总「受影响 N 条」的穿透入口。 */
  affectedTaskPks: number[]
}

export type ReportData = OverdueReport | WeeklyReport | CriticalReport | DeviationReport

/** 取一张内置报告：数字与明细同一响应。 */
export function fetchReport(
  planId: number,
  kind: ReportKind,
  baselineId?: number | null,
): Promise<ReportData> {
  return request<ReportData>({
    url: `/plans/${planId}/reports/${kind}`,
    method: 'GET',
    params: baselineId === undefined || baselineId === null ? undefined : { baselineId },
  })
}
