/**
 * 与后端约定的通用类型（设计 §7.1）。
 *
 * <p>响应包装固定为 `{ code, message, data, traceId }`：前端只认 `code` 前缀分流，
 * 不解析 `message` 文本——文案会改，解析文案等于把文案变成接口。
 */

/** 统一响应包装。 */
export interface ApiEnvelope<T> {
  code: string
  message: string
  data: T
  traceId: string
}

/** 任务（后端 TaskQueryService 的视图对象）。 */
export interface TaskVO {
  taskPk: number
  taskId: string
  planId: number
  parentPk: number | null
  wbsCode: string
  sortNo: number
  level: number
  isSummary: boolean
  name: string
  stageId: number | null
  systemId: number | null
  planStart: string | null
  planFinish: string | null
  durationMinutes: number
  calendarId: number | null
  isMilestone: boolean
  timeLocked: boolean
  constraintType: string
  constraintDate: string | null
  status: string
  progress: number
  ownerId: number | null
  executorIds: number[]
  version: number
}

/** 计划。 */
export interface PlanVO {
  id: number
  planCode: string
  planName: string
  batchNo: string
  cutoverStart: string
  cutoverFinish: string
  calendarId: number | null
  status: string
  planVersion: number
}

/** 甘特视窗数据（A-14）。 */
export interface GanttWindowVO {
  planId: number
  tasks: GanttTaskVO[]
  dependencies: GanttDependencyVO[]
  total: number
  page: number
  size: number
}

/** 视窗内的一个任务。 */
export interface GanttTaskVO {
  taskPk: number
  taskId: string
  parentPk: number | null
  wbsCode: string
  level: number
  isSummary: boolean
  isMilestone: boolean
  timeLocked: boolean
  name: string
  planStart: string | null
  planFinish: string | null
  durationMinutes: number
  progress: number
  status: string
  version: number
}

/** 视窗内的一条依赖。 */
export interface GanttDependencyVO {
  depId: number
  predecessorId: number
  successorId: number
  depType: string
  lagMinutes: number
}

/** 重算预览（A-10）。 */
export interface PreviewItemVO {
  taskPk: number
  taskId: string
  field: 'plan_start' | 'plan_finish' | 'duration_minutes'
  before: string | null
  after: string | null
}

export interface PreviewSummaryVO {
  changed: number
  conflicts: number
  totalDurationDeltaMinutes: number
}

export interface PreviewResultVO {
  previewToken: string
  expiresInSeconds: number
  summary: PreviewSummaryVO
  items: PreviewItemVO[]
  conflicts: Array<{ taskPk: number; taskId: string; type: string; message: string }>
  warnings: Array<{ taskPk: number; code: string; detail: string }>
  metrics: {
    closureMs: number
    topoMs: number
    forwardMs: number
    serializeMs: number
    totalMs: number
  }
}

/** 应用重算（A-11）。 */
export interface ApplyResultVO {
  changeSetId: number
  summary: string
  changedTaskCount: number
  changedItemCount: number
}

/** 撤销预览（A-12）。 */
export interface UndoPreviewVO {
  changeSetId: number
  previewToken: string
  expiresInSeconds: number
  operatorId: number
  operatedAt: string
  cause: string
  summary: string
  items: PreviewItemVO[]
  affectedCount: number
  interveningCount: number
}

/** 执行回退（A-12b）。 */
export interface UndoResultVO {
  undoChangeSetId: number
  undoneChangeSetId: number
  affectedTaskCount: number
  affectedItemCount: number
}
