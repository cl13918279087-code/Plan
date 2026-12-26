import type { TaskPathView } from '@/api/path'
import { formatMinutes } from '@/utils/inspectorView'

/**
 * 链路分析展示层转换（需求 V2.0 · 4.16，切片 S-10c）。
 *
 * <p>只做「主键 → 行」「计数 → 文案」，不重算链路：祖先/后代/驱动路径都由服务端
 * （S-10 的 PathAnalyzer）算好，前端再遍历一次图就是第二套语义。
 */

/** 行在链里的位置。'other' 是自检兜底：服务端返回了不属于祖先/后代/自身的 pk。 */
export type PathRole = 'ancestor' | 'self' | 'descendant' | 'other'

const ROLE_LABELS: Record<PathRole, string> = {
  ancestor: '上游',
  self: '本任务',
  descendant: '下游',
  other: '链路外',
}

export interface PathRow {
  pk: number
  /** `编号 名称`；查不到任务时退化为 `#主键`，不显示空白行。 */
  label: string
  role: PathRole
  roleText: string
  /** 是否落在关键驱动路径里（服务端给的，不重算）。 */
  driving: boolean
  /** 只有上下游节点能跳转：点自己只是原地重开抽屉。 */
  canLocate: boolean
}

/** 主键在链里的角色：先看是否自身，再看在不在祖先/后代表里。 */
export function roleOf(pk: number, view: TaskPathView): PathRole {
  if (pk === view.taskPk) {
    return 'self'
  }
  if ((view.ancestors ?? []).includes(pk)) {
    return 'ancestor'
  }
  if ((view.descendants ?? []).includes(pk)) {
    return 'descendant'
  }
  return 'other'
}

/** 链路行：顺序即服务端给的拓扑序，不得按角色重排（最上游在前才有意义）。 */
export function toPathRows(view: TaskPathView,
                           nameOf: (pk: number) => string | null | undefined): PathRow[] {
  const driving = new Set(view.drivingPath ?? [])
  return (view.chain ?? []).map((pk) => {
    const role = roleOf(pk, view)
    const name = nameOf(pk)
    return {
      pk,
      label: name ? name : `#${pk}`,
      role,
      roleText: ROLE_LABELS[role],
      driving: driving.has(pk),
      canLocate: role === 'ancestor' || role === 'descendant',
    }
  })
}

/** 链路规模文案：上游/下游分开说，避免「12 个任务」让人以为是整张计划。 */
export function chainSummaryText(view: TaskPathView): string {
  const up = (view.ancestors ?? []).length
  const down = (view.descendants ?? []).length
  return `链路 ${(view.chain ?? []).length} 个任务（上游 ${up} · 下游 ${down}）`
}

/** 驱动路径文案：空表不是错误，是「这条链上没有关键任务」。 */
export function drivingText(view: TaskPathView): string {
  const n = (view.drivingPath ?? []).length
  if (n === 0) {
    return '链内无关键任务：该任务未落在关键路径上'
  }
  return `关键驱动路径 ${n} 个任务`
}

/**
 * 时差文案：null 是「未参与关键路径分析」（如未排期），与 0（关键任务）必须分开显示。
 */
export function floatText(view: TaskPathView): string {
  if (view.totalFloatMinutes === null || view.totalFloatMinutes === undefined) {
    return '时差未知（未参与关键路径分析）'
  }
  if (view.totalFloatMinutes === 0) {
    return '关键任务（时差 0）'
  }
  return `时差 ${formatMinutes(view.totalFloatMinutes)}`
}
