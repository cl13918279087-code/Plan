import { ApiError } from '@/api/client'
import type { InstantiateRequest, PlanTemplateSummary } from '@/api/planTemplate'

/**
 * 「套用模板建计划」向导的展示层（需求 V2.0 · 4.22，切片 S-20c2）。
 *
 * <p>把表单校验、时间换算与错误文案拆成纯函数，钉住三类会静默出错的点：
 * <ul>
 *   <li>datetime-local 给的是「本地墙钟时间」，裸传给后端会被当 UTC，窗口整段偏 8 小时；</li>
 *   <li>编号/名称首尾空格：{@code @NotBlank} 拦不住「 」，会建出一个名字带空格的计划；</li>
 *   <li>网络超时（E10005）时计划可能已经建好了，不能只说「失败了，重试」——重试会撞号。</li>
 * </ul>
 */

/** 向导表单（模板 + 新计划信息 + 投产窗口）。 */
export interface WizardForm {
  templateKey: string
  newPlanCode: string
  newPlanName: string
  batchNo: string
  /** datetime-local 的值：`YYYY-MM-DDTHH:mm`（本地时区，无时区后缀）。 */
  startLocal: string
  finishLocal: string
}

/** 字段级错误（键为字段名，值为中文提示）。 */
export type WizardErrors = Partial<Record<keyof WizardForm, string>>

/** 后端字段上限（与 PlanTemplateController.InstantiateRequest 的 @Size 一致）。 */
export const MAX_LEN = { newPlanCode: 32, newPlanName: 200, batchNo: 64 } as const

export function emptyForm(): WizardForm {
  return {
    templateKey: '',
    newPlanCode: '',
    newPlanName: '',
    batchNo: '',
    startLocal: '',
    finishLocal: '',
  }
}

/**
 * datetime-local 值 → ISO 8601 UTC 串。
 *
 * <p>空串或非法值返回空串（由校验层拦下），绝不返回 `new Date('')` 的
 * `Invalid Date` 传给后端（那会变成 400 而不是「没填」）。
 */
export function toIso(local: string): string {
  const raw = local.trim()
  if (!raw) {
    return ''
  }
  const d = new Date(raw)
  if (Number.isNaN(d.getTime())) {
    return ''
  }
  return d.toISOString()
}

/** 模板下拉项文案：名称 + 版本 + 规模，便于在向导里直接分辨套路。 */
export function templateOptionLabel(t: PlanTemplateSummary): string {
  return `${t.templateName}（v${t.version} · ${t.taskCount} 个任务 / ${t.dependencyCount} 条依赖）`
}

/** 逐字段校验；返回空对象表示可提交。 */
export function validateWizard(form: WizardForm): WizardErrors {
  const errors: WizardErrors = {}
  if (!form.templateKey.trim()) {
    errors.templateKey = '请先选择模板'
  }
  if (!form.newPlanCode.trim()) {
    errors.newPlanCode = '计划编号必填'
  } else if (form.newPlanCode.trim().length > MAX_LEN.newPlanCode) {
    errors.newPlanCode = `计划编号最多 ${MAX_LEN.newPlanCode} 个字符`
  }
  if (!form.newPlanName.trim()) {
    errors.newPlanName = '计划名称必填'
  } else if (form.newPlanName.trim().length > MAX_LEN.newPlanName) {
    errors.newPlanName = `计划名称最多 ${MAX_LEN.newPlanName} 个字符`
  }
  if (!form.batchNo.trim()) {
    errors.batchNo = '批次必填'
  } else if (form.batchNo.trim().length > MAX_LEN.batchNo) {
    errors.batchNo = `批次最多 ${MAX_LEN.batchNo} 个字符`
  }
  const start = toIso(form.startLocal)
  const finish = toIso(form.finishLocal)
  if (!form.startLocal.trim()) {
    errors.startLocal = '投产窗口起点必填'
  } else if (!start) {
    errors.startLocal = '投产窗口起点格式不正确'
  }
  if (!form.finishLocal.trim()) {
    errors.finishLocal = '投产窗口终点必填'
  } else if (!finish) {
    errors.finishLocal = '投产窗口终点格式不正确'
  }
  // 仅在两值都合法时比较：避免「格式错」被再盖一条「起点晚于终点」
  if (start && finish && Date.parse(start) > Date.parse(finish)) {
    errors.finishLocal = '投产窗口起点不能晚于终点'
  }
  return errors
}

/** 表单 → 请求体：三处文本一律 trim，时间转 ISO。调用前须先过 validateWizard。 */
export function toInstantiatePayload(form: WizardForm): InstantiateRequest {
  return {
    newPlanCode: form.newPlanCode.trim(),
    newPlanName: form.newPlanName.trim(),
    batchNo: form.batchNo.trim(),
    start: toIso(form.startLocal),
    finish: toIso(form.finishLocal),
  }
}

/** 可原样展示给用户的后端业务码（消息本身就是中文操作提示）。 */
const BUSINESS_CODES = ['E20005', 'E30226', 'E30509', 'E10001']

/**
 * 建计划失败的文案。
 *
 * <p>E10005 且 httpStatus=0 是网络层错误：请求可能已被服务端执行（超时不等于没建），
 * 文案必须提示「先刷新列表确认」，否则用户连点两次就会撞上 E20005。
 */
export function describeCreateError(e: unknown): string {
  if (e instanceof ApiError) {
    if (e.code === 'E10005' && e.httpStatus === 0) {
      return '网络异常：创建结果未知，请先刷新计划列表确认，再决定是否重试'
    }
    if (BUSINESS_CODES.includes(e.code)) {
      return e.message
    }
    return `创建计划失败：${e.message}`
  }
  if (e instanceof Error) {
    return `创建计划失败：${e.message}`
  }
  return `创建计划失败：${String(e)}`
}
