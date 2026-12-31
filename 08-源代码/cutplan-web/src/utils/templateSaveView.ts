import { ApiError } from '@/api/client'
import type { SaveTemplateRequest } from '@/api/planTemplate'

/**
 * 「存为模板」表单展示层（需求 V2.0 · 4.22，切片 S-80）。
 *
 * <p>表单只有四个字段，但三类会静默出错的地方要钉住：
 * <ul>
 *   <li>模板标识的字符集（`[A-Za-z0-9_-]{1,64}`）：后端 domain 会拒，但报的是 E30509
 *       「模板标识只能含字母数字下划线短横」，用户填了中文标识时已经点了提交；</li>
 *   <li>首尾空格：`@NotBlank` 拦不住「  」，名称/标识 trim 后再判空与长度；</li>
 *   <li>备注留空：应发 null 而不是空串，库里备注列空串与未填是两回事。</li>
 * </ul>
 */

/** 存为模板表单。 */
export interface SaveTemplateForm {
  templateKey: string
  templateName: string
  remark: string
}

/** 字段级错误（键为字段名，值为中文提示）。 */
export type SaveTemplateErrors = Partial<Record<keyof SaveTemplateForm | 'planId', string>>

/** 与后端 PlanTemplate 的 KEY_PATTERN / NAME_MAX / REMARK_MAX 对齐。 */
export const SAVE_MAX = { templateKey: 64, templateName: 200, remark: 1000 } as const
const KEY_PATTERN = /^[A-Za-z0-9_-]{1,64}$/

export function emptySaveForm(): SaveTemplateForm {
  return { templateKey: '', templateName: '', remark: '' }
}

/** 逐字段校验；返回空对象表示可提交。 */
export function validateTemplateSave(planId: number, form: SaveTemplateForm): SaveTemplateErrors {
  const errors: SaveTemplateErrors = {}
  if (!Number.isFinite(planId) || planId <= 0) {
    errors.planId = '请选择要存为模板的计划'
  }
  const key = form.templateKey.trim()
  if (!key) {
    errors.templateKey = '模板标识必填'
  } else if (key.length > SAVE_MAX.templateKey) {
    errors.templateKey = `模板标识最多 ${SAVE_MAX.templateKey} 个字符`
  } else if (!KEY_PATTERN.test(key)) {
    errors.templateKey = '模板标识只能含字母数字下划线短横'
  }
  const name = form.templateName.trim()
  if (!name) {
    errors.templateName = '模板名称必填'
  } else if (name.length > SAVE_MAX.templateName) {
    errors.templateName = `模板名称最多 ${SAVE_MAX.templateName} 个字符`
  }
  if (form.remark.length > SAVE_MAX.remark) {
    errors.remark = `模板备注最多 ${SAVE_MAX.remark} 个字符`
  }
  return errors
}

/** 表单 → 请求体：标识/名称 trim，备注留空发 null；不含 version（服务端 max+1）。 */
export function toSavePayload(planId: number, form: SaveTemplateForm): SaveTemplateRequest {
  const remark = form.remark.trim()
  return {
    planId,
    templateKey: form.templateKey.trim(),
    templateName: form.templateName.trim(),
    remark: remark || null,
  }
}

/** 可原样展示给用户的后端业务码（消息本身就是中文操作提示）。 */
const BUSINESS_CODES = ['E30509', 'E10001', 'E20002']

/** 保存模板失败的文案。 */
export function describeSaveError(e: unknown): string {
  if (e instanceof ApiError) {
    if (e.code === 'E10005' && e.httpStatus === 0) {
      return '网络异常：模板可能已保存，请先返回向导刷新模板列表确认，再决定是否重试'
    }
    if (BUSINESS_CODES.includes(e.code)) {
      return e.message
    }
    return `保存模板失败：${e.message}`
  }
  if (e instanceof Error) {
    return `保存模板失败：${e.message}`
  }
  return `保存模板失败：${String(e)}`
}
