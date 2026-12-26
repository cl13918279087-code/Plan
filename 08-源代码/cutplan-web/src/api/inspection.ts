import { request } from './client'

/**
 * 任务检查器接口（需求 V2.0 · 4.15，后端 S-08b，前端 S-09）。
 *
 * <p>「这个任务为什么排在这里」：五类驱动因素 + 每条反事实提前量 + 整体推后来源。
 * 只读接口，不改任务；未排期任务返回 scheduled=false、factors 为空，不是错误。
 */

/** 五类驱动因素（与后端 TaskInspection.FactorKind 一致，顺序即优先级）。 */
export type FactorKind =
  | 'MANUAL_CONSTRAINT'
  | 'DRIVEN_PREDECESSOR'
  | 'CALENDAR_SHIFT'
  | 'TIME_LOCK'
  | 'PROJECT_START'

/** 整体推后来源（与后端 TaskInspection.DelaySource 一致）。 */
export type DelaySource =
  | 'MANUAL_CONSTRAINT'
  | 'PREDECESSOR'
  | 'CALENDAR'
  | 'TIME_LOCK'
  | 'PROJECT_START'

/** 单条驱动因素视图；后端可能返回未知 kind（版本不一致），故类型放宽为 string。 */
export interface FactorView {
  kind: FactorKind | string
  relatedTaskPk: number | null
  at: string | null
  gainMinutes: number
  wallDelayMinutes: number
  nonWorkingDates: string[]
  detail: string | null
  operatorId: number | null
}

/** 截止日期三级预警级别（与后端 DeadlineWarning.Level 一致，S-14f）。 */
export type DeadlineWarningLevel =
  | 'DEADLINE_EXCEEDED'
  | 'CUTOVER_EXCEEDED'
  | 'FLOAT_EXHAUSTED'

/**
 * 单条截止预警视图（需求 V2.0 · 4.24）。
 *
 * <p>message 是服务端已带数字的中文文案，minutes 只是数字口径（时差耗尽时为 0 或负数）；
 * 前端只做展示，不重算分钟差——重算就是第二套语义。
 */
export interface DeadlineWarningView {
  taskPk: number
  level: DeadlineWarningLevel | string
  message: string
  minutes: number
}

/** 检查结果视图；scheduled=false 时时刻为 null、因素为空。 */
export interface InspectionView {
  taskPk: number
  plannedStart: string | null
  plannedFinish: string | null
  scheduled: boolean
  dominantSource: DelaySource | string | null
  totalDelayMinutes: number
  factors: FactorView[]
  /** 截止三级预警（无预警为空表）；与排程无关，未排期任务也可能有时差预警。 */
  deadlineWarnings: DeadlineWarningView[]
}

/** 取某任务的驱动因素解释（GET /plans/{planId}/tasks/{taskPk}/inspection）。 */
export function fetchInspection(planId: number, taskPk: number): Promise<InspectionView> {
  return request<InspectionView>({
    url: `/plans/${planId}/tasks/${taskPk}/inspection`,
    method: 'GET',
  })
}
