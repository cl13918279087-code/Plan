/**
 * 变更集字段/成因的中文文案（S-69）。
 *
 * <p>服务端 `PreviewItem.field` 与 `UndoPreview.cause` 都是枚举落库值
 * （`plan_start` / `MANUAL` 这类英文），直接摆进界面就是静默错：不报错不空白，
 * 但读者看不出「回退的是哪一项、哪一类变更」。翻成中文集中在同一处，弹窗不再各写一份。
 *
 * <p>缺失一律 `—`，未知值原样返回不猜（与 `PlanListView`、`inspectorView` 同口径）。
 */

/** 变更字段（`ChangeField` / 落库列名）→ 中文。 */
const FIELD_LABEL: Record<string, string> = {
  plan_start: '开始时间',
  plan_finish: '完成时间',
  duration_minutes: '工期',
}

/** 变更成因（`ChangeCause`）→ 中文。 */
const CAUSE_LABEL: Record<string, string> = {
  MANUAL: '人工修改',
  CASCADE: '依赖连带',
  CONSTRAINT: '约束调整',
  IMPORT: '导入',
}

function labelOf(map: Record<string, string>, raw: string | null | undefined): string {
  const key = (raw ?? '').trim()
  if (!key) {
    return '—'
  }
  return map[key] ?? key
}

/** 一条变更项的「字段」列文案。 */
export function changeFieldLabel(field: string | null | undefined): string {
  return labelOf(FIELD_LABEL, field)
}

/** 撤销预览「将回退 {成因}」里的成因文案。 */
export function changeCauseLabel(cause: string | null | undefined): string {
  return labelOf(CAUSE_LABEL, cause)
}

/**
 * 摘要正文（S-69）。
 *
 * <p>服务端自动摘要的形态是 `{cause}：{N} 个任务、{M} 项变更`（`ChangeSet.summarize`），
 * 头部已经单独显过成因；不剥掉就会变成「将回退 人工修改：MANUAL：3 个任务、5 项变更」。
 * 自定义摘要（不以 `{cause}：` 开头）原样保留；空摘要返回空串。
 */
export function changeSummaryText(
  summary: string | null | undefined,
  cause: string | null | undefined,
): string {
  const text = (summary ?? '').trim()
  const key = (cause ?? '').trim()
  if (!text) {
    return ''
  }
  if (!key) {
    return text
  }
  const prefix = `${key}：`
  return text.startsWith(prefix) ? text.slice(prefix.length).trim() : text
}
