import type {
  CustomFieldType,
  CustomFieldValidationVO,
  CustomFieldValues,
  CustomFieldVO,
} from '@/api/customField'

/**
 * 自定义字段录入的纯展示/转换层（需求 4.19.3，S-18d）。
 *
 * <p>只做前端必须做的事：把库里的值摆进输入框、把输入框里的字符串还原成
 * 服务端要的类型、以及与「原始值」比对决定提交哪些键（未改的不提交、清空提交 null）。
 *
 * <p>完整的校验（长度/范围/正则/选项）一律交给服务端：前端只做两件保守拦截——
 * 必填为空、NUMBER 不是数字——避免明知会 400 的请求白跑一趟。
 */

export interface FieldDraft {
  fieldKey: string
  fieldName: string
  fieldType: CustomFieldType
  required: boolean
  options: string[]
  /** 输入框里的字符串形态。 */
  raw: string
}

export interface PayloadResult {
  payload: CustomFieldValues
  errors: string[]
}

/** 输入框类型：日期必须是 date 才能拿到 YYYY-MM-DD，数值用 number 收敛键盘。 */
export function inputTypeOf(type: CustomFieldType): 'text' | 'number' | 'date' {
  if (type === 'NUMBER') {
    return 'number'
  }
  if (type === 'DATE') {
    return 'date'
  }
  return 'text'
}

function validationOf(field: CustomFieldVO): CustomFieldValidationVO {
  const v = field.validation
  return {
    required: !!v?.required,
    minLength: v?.minLength ?? null,
    maxLength: v?.maxLength ?? null,
    pattern: v?.pattern ?? null,
    minimum: v?.minimum ?? null,
    maximum: v?.maximum ?? null,
    options: Array.isArray(v?.options) ? v.options : [],
  }
}

/** 服务端值 → 输入框字符串。空值为空串；日期只取前 10 位（时间部分 date 输入框不认）。 */
export function toInputValue(field: CustomFieldVO, value: unknown): string {
  if (value === null || value === undefined) {
    return ''
  }
  const raw = String(value).trim()
  if (raw === '') {
    return ''
  }
  if (field.fieldType === 'DATE') {
    return /^\d{4}-\d{2}-\d{2}/.test(raw) ? raw.slice(0, 10) : raw
  }
  return raw
}

/** 按定义顺序把「定义 + 当前值」摊成可编辑草稿。 */
export function toDrafts(fields: CustomFieldVO[], values: CustomFieldValues): FieldDraft[] {
  const sorted = [...fields].sort((a, b) => a.sortNo - b.sortNo || a.id - b.id)
  return sorted.map((field) => {
    const validation = validationOf(field)
    return {
      fieldKey: field.fieldKey,
      fieldName: field.fieldName,
      fieldType: field.fieldType,
      required: validation.required,
      options: validation.options,
      raw: toInputValue(field, values?.[field.fieldKey]),
    }
  })
}

/**
 * 下拉可选项。库里值不在选项集中（选项配置被改过）时把它补进去：
 * 否则下拉会把当前值静默显示成第一项，用户点保存就把原值改掉了。
 */
export function enumOptionsOf(options: string[], current: unknown): string[] {
  const list = [...options]
  const cur = current === null || current === undefined ? '' : String(current).trim()
  if (cur !== '' && !list.includes(cur)) {
    list.push(cur)
  }
  return list
}

function normalize(value: unknown): string {
  return value === null || value === undefined ? '' : String(value).trim()
}

/**
 * 草稿 → 提交体。
 *
 * <p>三条口径：
 * <ul>
 *   <li>与原始值相同的键**不提交**（服务端未提交的键保原值，少传少错）；</li>
 *   <li>原来是空、现在仍空 → 不提交（没有可清空的东西，传 null 会多写一次审计）；</li>
 *   <li>原来有值、现在清空 → 提交 `null`（显式清空），必填字段则拦下报错。</li>
 * </ul>
 */
export function buildPayload(drafts: FieldDraft[],
                             original: CustomFieldValues): PayloadResult {
  const payload: CustomFieldValues = {}
  const errors: string[] = []
  for (const draft of drafts) {
    const beforeNorm = normalize(original?.[draft.fieldKey])
    // 日期比较按输入框形态（前 10 位）比，否则带时间部分的服务端值会被当成「改过」
    const beforeText = draft.fieldType === 'DATE' && /^\d{4}-\d{2}-\d{2}/.test(beforeNorm)
      ? beforeNorm.slice(0, 10) : beforeNorm
    const hadValue = beforeText !== ''
    const trimmed = draft.raw.trim()
    if (trimmed === beforeText && trimmed !== '') {
      continue
    }
    if (trimmed === '') {
      if (draft.required) {
        errors.push(`${draft.fieldName}为必填`)
      } else if (hadValue) {
        payload[draft.fieldKey] = null
      }
      continue
    }
    if (draft.fieldType === 'NUMBER') {
      const num = Number(trimmed)
      if (!Number.isFinite(num)) {
        errors.push(`${draft.fieldName}必须是数字`)
        continue
      }
      payload[draft.fieldKey] = num
    } else {
      payload[draft.fieldKey] = trimmed
    }
  }
  return { payload, errors }
}

/** 取值表 → 展示文本（列表/只读处用，空值给空串）。 */
export function displayValue(value: unknown): string {
  if (value === null || value === undefined) {
    return ''
  }
  return String(value)
}