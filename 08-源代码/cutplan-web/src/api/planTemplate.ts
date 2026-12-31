import { request } from './client'

/**
 * 计划模板接口封装（需求 V2.0 · 4.22，切片 S-20c2）。
 *
 * <p>两个接口：列表（每个 templateKey 取最新未删版本，不分页）与套用建计划。
 * 套用是「整链同事务」的服务端动作，前端只发一次请求，不要自己拆成
 * 建计划 / 建任务 / 建依赖三次调用——拆开会留下半成品计划。
 */

/** 模板摘要（对应后端 `PlanTemplateService.TemplateSummary`）。 */
export interface PlanTemplateSummary {
  templateKey: string
  templateName: string
  version: number
  remark: string
  taskCount: number
  dependencyCount: number
}

/** 套用模板建计划的请求体（字段上限与后端 Bean Validation 对齐）。 */
export interface InstantiateRequest {
  newPlanCode: string
  newPlanName: string
  batchNo: string
  /** ISO 8601 UTC；不是 datetime-local 的 `YYYY-MM-DDTHH:mm`。 */
  start: string
  finish: string
}

/** 套用结果（对应后端 `TemplatePlanCreationService.CreationResult`）。 */
export interface CreationResult {
  planPk: number
  calendarId: number
  templateKey: string
  templateVersion: number
  taskCount: number
}

/** 模板列表：返回裸数组（后端不分页）。 */
export function fetchPlanTemplates(): Promise<PlanTemplateSummary[]> {
  return request<PlanTemplateSummary[]>({ url: '/plan-templates', method: 'GET' })
}

/**
 * 套用模板最新未删版本建计划。
 *
 * <p>templateKey 走 encodeURIComponent：模板编号是对外可见的自然键，
 * 带斜杠/空格时裸拼会把路径切成两段，后端报 404 而不是参数错。
 */
export function instantiateTemplate(
  templateKey: string,
  payload: InstantiateRequest,
): Promise<CreationResult> {
  return request<CreationResult>({
    url: `/plan-templates/${encodeURIComponent(templateKey)}/instantiate`,
    method: 'POST',
    data: payload,
  })
}

/**
 * 存为模板请求（S-80 / S-79）：源计划主键 + 模板标识/名称/备注。
 *
 * <p>**请求体不含 version**：版本号由服务端取库内 max+1 追加，前端给版本号会被拒（400）。
 */
export interface SaveTemplateRequest {
  planId: number
  templateKey: string
  templateName: string
  remark?: string | null
}

/** 保存结果（对应后端 `PlanTemplateService.SavedVersion`）。 */
export interface SavedVersion {
  id: number
  templateKey: string
  templateName: string
  version: number
}

/**
 * 把指定计划的当前结构存为模板（追加新版本，S-79 后端 / S-80 前端）。
 *
 * <p>模板标识/名称/备注的长度与字符集由后端领域层再校验一遍（非法报 E30509），
 * 前端校验只为少一次往返，不是安全边界。
 */
export function savePlanTemplate(payload: SaveTemplateRequest): Promise<SavedVersion> {
  return request<SavedVersion>({ url: '/plan-templates', method: 'POST', data: payload })
}
