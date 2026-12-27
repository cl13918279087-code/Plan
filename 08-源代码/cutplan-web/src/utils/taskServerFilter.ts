import type { TaskVO } from '@/types'

/**
 * 服务端筛选（切片 S-30b，需求 4.17.1）。
 *
 * <p>里程碑 / 关键任务两类条件**前端算不准**：关键标记只有单次重算后的落库结果（4.13.1），
 * 里程碑是计划层任务属性，前端只有当前页的行、看不到全量。这两类条件必须下推服务端
 * （`GET /plans/{planId}/tasks?milestone=true&critical=true`），不能再套一层前端谓词冒充。
 *
 * <p>服务端没有 keyword 参数（需求 4.17.2 的关键词是前端模糊匹配口径），所以关键词仍在本地滤。
 * 服务端返回的是**扁平页**：父节点可能不在本页，父缺的行必须挂到虚拟根，否则整行不显示。
 */

/** 只看服务端才能判定的条件（前端三个条件里前两类）。 */
export interface ServerFilterFlags {
  milestoneOnly: boolean
  criticalOnly: boolean
}

/** 是否必须走服务端筛选（任一服务端专属条件成立）。 */
export function needsServerQuery(f: ServerFilterFlags): boolean {
  return f.milestoneOnly === true || f.criticalOnly === true
}

/** 数字型参数：只认纯数字，拼错的输入不发给服务端（否则整页报 E10001，用户查不到任何东西）。 */
function numericOrNull(raw: string): string | null {
  const v = raw.trim()
  return /^\d+$/.test(v) ? v : null
}

/**
 * 把前端筛选态翻成服务端查询参数（`TaskListQueryParser` 的已知参数名）。
 *
 * <p>只翻**能被服务端精确表达**的部分：status / ownerId / stageId / timeLocked / milestone / critical。
 * keyword、非法数字的 ownerId/stageId 由调用方留在本地过滤（`residualFilter`）。
 */
export function toServerParams(f: ServerFilterFlags & {
  status?: string
  ownerId?: string
  stageId?: string
  lockedOnly?: boolean
}): Record<string, string> {
  const p: Record<string, string> = {}
  if (f.milestoneOnly) {
    p.milestone = 'true'
  }
  if (f.criticalOnly) {
    p.critical = 'true'
  }
  if (f.status) {
    p.status = f.status
  }
  const owner = numericOrNull(f.ownerId ?? '')
  if (owner) {
    p.ownerId = owner
  }
  const stage = numericOrNull(f.stageId ?? '')
  if (stage) {
    p.stageId = stage
  }
  if (f.lockedOnly) {
    p.timeLocked = 'true'
  }
  return p
}

/**
 * 父缺的行挂到虚拟根（parentPk = 0）。
 *
 * <p>服务端按条件筛出的扁平页里，父节点常常不满足条件而不在结果里；若照原 parentPk 建索引，
 * 这些行会落在「父主键不在 byId」的桶里，界面上一条都看不见——筛选看起来"筛没了"而非"筛到了"。
 * 只有"父确实不在本批"才改挂，父在批内的仍需保持真实层级（否则子节点会跳到顶层）。
 */
export function attachOrphans(items: TaskVO[]): TaskVO[] {
  const present = new Set<number>()
  for (const t of items) {
    present.add(t.taskPk)
  }
  return items.map((t) => {
    const parent = t.parentPk
    if (parent === null || parent === undefined || parent === 0 || present.has(parent)) {
      return t
    }
    return { ...t, parentPk: 0 }
  })
}

/**
 * 本地残余过滤：服务端表达不了的条件（关键词，以及不合法数字的负责人/阶段）。
 *
 * <p>不重复判定服务端已负责的条件（status/milestone/critical/timeLocked）——本地行上的
 * `isCritical` 只在甘特 DTO 上，任务列表行未必带，重复判会误杀。
 */
export function residualFilter(kw: string, ownerId: string, stageId: string): ((t: TaskVO) => boolean) | null {
  const kwLow = kw.trim().toLowerCase()
  const owner = ownerId.trim()
  const ownerWant = /^\d+$/.test(owner) ? Number(owner) : null
  const ownerBad = owner !== '' && ownerWant === null
  const stage = stageId.trim()
  const stageWant = /^\d+$/.test(stage) ? Number(stage) : null
  const stageBad = stage !== '' && stageWant === null
  if (!kwLow && !ownerBad && !stageBad) {
    return null
  }
  return (t: TaskVO) => {
    if (kwLow) {
      const hay = `${t.name ?? ''}\n${t.taskId ?? ''}\n${t.wbsCode ?? ''}`.toLowerCase()
      if (!hay.includes(kwLow)) {
        return false
      }
    }
    if (ownerBad || (ownerWant !== null && t.ownerId !== ownerWant)) {
      return false
    }
    if (stageBad || (stageWant !== null && t.stageId !== stageWant)) {
      return false
    }
    return true
  }
}
