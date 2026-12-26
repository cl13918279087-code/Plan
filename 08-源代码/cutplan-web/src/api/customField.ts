import { request } from './client'

/**
 * 自定义字段接口封装（需求 4.19，S-18c / S-18c2 的浏览器侧）。
 *
 * <p>「定义」与「取值」分两组接口：定义是计划级配置（很少变、体量小），
 * 取值是任务级数据（每行一份）。合成一个接口会让配置页拖着全计划的值跑。
 *
 * <p>字段定义**没有 PUT**：改类型或改名会让存量值变成脏数据，服务端只提供
 * 「新建 / 软删」。前端同理，只做删旧建新。
 */

/** 字段类型（与后端 `CustomFieldType` 同名同序）。 */
export type CustomFieldType = 'TEXT' | 'NUMBER' | 'DATE' | 'ENUM'

/** 校验配置（JSON Schema 子集五项）。 */
export interface CustomFieldValidationVO {
  required: boolean
  minLength: number | null
  maxLength: number | null
  pattern: string | null
  minimum: number | null
  maximum: number | null
  options: string[]
}

export interface CustomFieldVO {
  id: number
  planId: number
  fieldKey: string
  fieldName: string
  fieldType: CustomFieldType
  validation: CustomFieldValidationVO
  sortNo: number
}

/** 新建时提交的定义（服务端分配 id / sortNo / planId）。 */
export interface CustomFieldInput {
  fieldKey: string
  fieldName: string
  fieldType: CustomFieldType
  validation?: Partial<CustomFieldValidationVO>
}

/** 任务级取值表：字段键 → 值；空对象表示从未录入。 */
export type CustomFieldValues = Record<string, unknown>

/** 查询计划的手工字段定义（按展示顺序）。 */
export function fetchCustomFields(planId: number): Promise<CustomFieldVO[]> {
  return request<CustomFieldVO[]>({
    url: `/plans/${planId}/custom-fields`,
    method: 'GET',
  })
}

/** 新建一个字段定义；重键 409 E30505。 */
export function createCustomField(planId: number, input: CustomFieldInput,
                                  userId?: number): Promise<CustomFieldVO> {
  return request<CustomFieldVO>({
    url: `/plans/${planId}/custom-fields`,
    method: 'POST',
    data: input,
    headers: userId == null ? undefined : { 'X-User-Id': String(userId) },
  })
}

/** 软删一个字段定义；被公式列引用时 409 E30507。 */
export function deleteCustomField(planId: number, fieldId: number,
                                  userId?: number): Promise<void> {
  return request<void>({
    url: `/plans/${planId}/custom-fields/${fieldId}`,
    method: 'DELETE',
    headers: userId == null ? undefined : { 'X-User-Id': String(userId) },
  })
}

/** 读某任务的全部取值。 */
export function fetchTaskCustomValues(planId: number,
                                      taskPk: number): Promise<CustomFieldValues> {
  return request<CustomFieldValues>({
    url: `/plans/${planId}/tasks/${taskPk}/custom-values`,
    method: 'GET',
  })
}

/**
 * 写入若干列的取值，返回合并后的完整取值。
 *
 * <p>未出现的键保持原值，显式 `null` 才清空——这层语义在服务端，
 * 前端只要把「用户改过的键」按原意提交（清空提交 null），不要自己拼全量。
 */
export function saveTaskCustomValues(planId: number, taskPk: number,
                                     values: CustomFieldValues,
                                     userId?: number): Promise<CustomFieldValues> {
  return request<CustomFieldValues>({
    url: `/plans/${planId}/tasks/${taskPk}/custom-values`,
    method: 'PUT',
    data: values,
    headers: userId == null ? undefined : { 'X-User-Id': String(userId) },
  })
}