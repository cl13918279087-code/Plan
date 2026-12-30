/**
 * 导入结果展示层（需求 V2.0 · 4.19 / 导入，切片 S-71）。
 *
 * <p>服务端 `ImportRowError.column` 给的是**字段键**（`task_id` / `duration_minutes` /
 * `parent_task_id` / `plan_start` / `row`），不是人看的列名。同一弹窗里「缺失表头」
 * 走的是后端 `ImportHeaders.displayLabel` 出中文（缺「工期」），错误行的「列」却直接摆
 * 英文键：用户在 Excel 里看到的是「工期」，界面上写 `duration_minutes`，对不上。
 *
 * <p>本表中文名逐字对齐 `ImportHeaders.ALIASES` 的首个别名（后端 `displayLabel` 的取值），
 * 两处口径必须一致——改后端别名时这里一起改。未知值原样返回（后端新增字段时宁可显键名，
 * 也不猜成「工期」），空值给 `—`。
 */

const COLUMN_LABELS: Record<string, string> = {
  task_id: '编号',
  name: '名称',
  wbs_code: 'WBS',
  parent_task_id: '父任务编号',
  plan_start: '计划开始',
  plan_finish: '计划结束',
  duration_minutes: '工期',
  progress: '进度',
  is_milestone: '是否里程碑',
  time_locked: '锁定时间',
  /** 整行问题（解析阶段转不动单元格值时按行记），不是某一列。 */
  row: '整行',
}

/** 字段键 → 中文列名；空值 `—`、未知值原样。 */
export function importColumnLabel(column: string | null | undefined): string {
  const key = (column ?? '').trim()
  if (!key) {
    return '—'
  }
  return COLUMN_LABELS[key] ?? key
}
