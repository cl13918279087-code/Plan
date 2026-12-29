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
  /** 是否活动（4.23）：停用任务置灰显示，仍留在树与甘特里。缺省按活动处理。 */
  active?: boolean
  /**
   * 截止日期（4.24，独立于排程约束）。后端 `TaskNode.deadline` 一直有下发，
   * 前端此前没声明；日历视图要用它画「截止红框」。
   */
  deadline?: string | null
  /**
   * 实际打点（4.14.2，S-33 关闭 L-90）：后端 `TaskNode.actualStart/actualFinish`。
   * 未打点为空；抽屉据此显示「已打点」并在修正弹窗预填现值（否则用户只能盲填）。
   */
  actualStart?: string | null
  actualFinish?: string | null
  /** 关键路径标记（4.13.3，S-30a）：仅甘特视窗下发，`loadGantt` 合并回填；任务列表接口不带此字段。 */
  isCritical?: boolean
  /** 总时差（分钟，S-30a）：null 表示尚未计算，负值表示不可行（不混入关键路径）。 */
  totalFloatMinutes?: number | null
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
  /** 我在该计划的角色（仅列表接口返回；详情接口无此字段）。前端据此决定按钮可点性。 */
  role?: string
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
  /** 是否活动（4.23）：与 TaskVO 同源，停用任务条置灰。 */
  active?: boolean
  /** 关键路径标红（4.13.3，S-30a）：只认落库值；缺省按非关键处理。 */
  isCritical?: boolean
  /** 总时差（分钟）：null/缺省表示尚未计算。 */
  totalFloatMinutes?: number | null
}

/** 视窗内的一条依赖。 */
export interface GanttDependencyVO {
  depId: number
  predecessorId: number
  successorId: number
  depType: string
  lagMinutes: number
  /** 关键依赖（4.13.3，S-30a）：两端都在关键路径上时为 true；缺省按非关键处理。 */
  isCritical?: boolean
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

/**
 * 任务快照（冲突载荷里的「服务端当前值」）。
 *
 * <p>字段与后端 {@code TaskConflictPayload.Snapshot} 一一对应；
 * 前端拿它直接渲染三列对比表的「他的值」，不需要再发一次查询——
 * 再查一次可能查到更晚的版本，用户选完才发现又变了。
 */
export interface TaskConflictSnapshot {
  taskPk: number
  taskId: string
  wbsCode: string
  name: string
  planStart: string | null
  planFinish: string | null
  durationMinutes: number
  ownerId: number | null
  stageId: number | null
  systemId: number | null
  timeLocked: boolean
  status: string
  progress: number
}

/** 版本冲突载荷（E30220 的 data）。 */
export interface TaskConflictPayload {
  /** 客户端提交时基于的版本（= 用户载入时的基线）。 */
  baseVersion: number
  /** 服务端当前版本。 */
  currentVersion: number
  /** 服务端当前完整快照。 */
  current: TaskConflictSnapshot
}

/** 编辑锁冲突载荷（E30221 的 data）。 */
export interface EditLockConflictPayload {
  holderName: string
  holderId: string | null
  remainingSeconds: number
}

/** 获取编辑锁的结果（A-19）。 */
export interface EditLockVO {
  taskPk: number
  ownerId: string
  /** ISO 时间串。 */
  expiresAt: string
  ttlSeconds: number
}

/** 编辑锁状态（行级提示用）。 */
export interface LockStatusVO {
  taskPk: number
  locked: boolean
  holderName?: string
  holderId?: string
  expiresAt?: string
  mine?: boolean
}

/** 释放编辑锁的结果（A-20）。 */
export interface ReleaseLockVO {
  taskPk: number
  released: boolean
}

/** 批量锁状态的一行（只回被占用的任务）。 */
export interface LockBatchRowVO {
  taskPk: number
  holderName?: string
  holderId?: string
  expiresAt?: string
  mine?: boolean
}

/**
 * 任务列表分组小计（4.17.3，S-06d1/S-06d2 后端 `TaskGroup`）。
 *
 * <p>`key` 未填为 null（未分阶段/未分配负责人/状态为空）；`progressWeightedPct`
 * 在 `durationSumMinutes === 0`（全是里程碑或未估工期）时后端给 0，**不是**真实进度，
 * 展示层必须按「—」画，否则会把里程碑组显示成 0% 已完成。
 */
export interface TaskGroupVO {
  groupBy: 'STAGE' | 'OWNER' | 'STATUS' | 'CUSTOM_FIELD'
  key: string | null
  count: number
  durationSumMinutes: number
  progressWeightedPct: number
}
