import { request } from './client'

/**
 * 基线接口封装（A-13 / A-13b，F-4.9.1）。
 *
 * <p>基线是「以现在为准」的冻结凭证，任何时点只有一条 ACTIVE：
 * 发布新基线时后端会在同一个事务里撤销旧基线（并记一条自动撤销理由），
 * 所以界面不该让用户「先撤销再发布」——那只是多两次点击，还会让人以为系统坏了。
 *
 * <p>结构变更（移动/升降级/删任务）在 ACTIVE 基线存在时会被 E30212 拦住，
 * 这是基线的意义，不是缺陷；要改结构必须先显式撤销基线并写理由。
 */

/** 基线状态：ACTIVE 生效中，REVOKED 已撤销。 */
export type BaselineStatus = 'ACTIVE' | 'REVOKED'

/** 基线摘要（列表用，不含快照正文——快照是几十 MB 的 JSON）。
 *
 * <p>撤销类字段在未撤销时由后端 non_null 序列化省略，可能是 undefined，
 * 展示侧一律用 `?? '—'`，不要判 `=== null`。
 */
export interface BaselineSummary {
  baselineId: number
  baselineNo: number
  taskCount: number
  status: BaselineStatus
  publishedBy: number
  publishedAt: string
  revokedBy: number | null
  revokedAt: string | null
  revokeReason: string | null
}

/** 发布结果：revokedBaselineNo 有值表示这次发布顺带撤销了旧基线。
 *
 * <p>注意字段可能整个缺席（后端 non_null 序列化），所以既要判 null 也要判
 * undefined——只判 null 会把「没有旧基线」渲染成「同时撤销了 Bundefined」。 */
export interface BaselinePublished {
  baselineId: number
  baselineNo: number
  taskCount: number
  revokedBaselineNo?: number | null
}

/** A-13：发布基线（自动撤销旧基线）。 */
export function publishBaseline(planId: number, reason?: string): Promise<BaselinePublished> {
  return request<BaselinePublished>({
    url: `/plans/${planId}/baselines`,
    method: 'POST',
    data: { reason: reason ?? null },
  })
}

/** 基线列表（新→旧）。 */
export function listBaselines(planId: number): Promise<BaselineSummary[]> {
  return request<BaselineSummary[]>({
    url: `/plans/${planId}/baselines`,
    method: 'GET',
  })
}

/** 一侧的排期窗口（未排期时 start/finish 为 null，不能当 0）。 */
export interface DiffWindow {
  start: string | null
  finish: string | null
  durationMinutes: number | null
}

/** 偏差明细（分钟，正数＝比基线晚）；不可比时整个对象缺失。 */
export interface DiffDeviation {
  startMinutes: number | null
  finishMinutes: number | null
  durationMinutes: number | null
  propagatedMinutes: number | null
  selfMinutes: number | null
}

/** 对比行类别：可比 / 基线后新增 / 当前已删除 / 至少一侧未排期不可比。 */
export type DiffKind = 'COMPARABLE' | 'ADDED' | 'REMOVED' | 'UNCOMPARABLE'

export interface DiffTask {
  taskPk: number
  wbsCode: string
  name: string
  kind: DiffKind
  baseline?: DiffWindow | null
  current?: DiffWindow | null
  deviation?: DiffDeviation | null
}

export interface DiffSummary {
  comparableCount: number
  addedCount: number
  removedCount: number
  uncomparableCount: number
  projectStartDeviationMinutes: number | null
  projectFinishDeviationMinutes: number | null
  affectedCount: number
  propagatedMinutes: number
  selfMinutes: number
}

/** 基线对比结果（需求 V2.0 · 4.18.1~4.18.2，后端 S-11）。 */
export interface BaselineDiffView {
  baselineId: number
  baselineNo: number
  tasks: DiffTask[]
  summary: DiffSummary
}

/**
 * 基线对比：不传 baselineId 时后端取当前生效（ACTIVE）基线。
 *
 * <p>无基线时后端报错（不是回空列表）——前端必须显示「尚无基线」，
 * 不能把报错吞成「零偏差」。
 */
export function fetchBaselineDiff(planId: number, baselineId?: number): Promise<BaselineDiffView> {
  return request<BaselineDiffView>({
    url: `/plans/${planId}/baselines/diff`,
    method: 'GET',
    ...(baselineId === undefined ? {} : { params: { baselineId } }),
  })
}

/** A-13b：撤销基线。理由必填——撤销会解除结构锁，必须有据可查。 */
export function revokeBaseline(planId: number, baselineId: number,
                               reason: string): Promise<unknown> {
  return request<unknown>({
    url: `/plans/${planId}/baselines/${baselineId}/revoke`,
    method: 'POST',
    data: { reason },
  })
}
