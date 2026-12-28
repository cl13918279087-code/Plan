import type { TaskVO } from '@/types'

/**
 * 网络图视图模型（S-23，需求 4.7「网络图：节点-连线自动分层布局」）。
 *
 * <p>三项口径：
 * <ol>
 *   <li><b>分层</b>：按依赖做最长路径分层（前置所在层的下一层），同层按 WBS 排序；
 *       有环时迭代收敛上限 = 节点数，超限把环内节点夹到末层并给出提示（画图不能死循环）。</li>
 *   <li><b>聚合</b>：叶子任务超过阈值（默认 120）时按顶层阶段（无父的祖先任务）聚合，
 *       聚合后仍超限则按 stageId 聚合；聚合节点之间的边去重，多条原始边任一条关键即关键。</li>
 *   <li><b>关键标红</b>：节点取任务自身的 isCritical；边取依赖的 isCritical。</li>
 * </ol>
 *
 * <p>节点只画叶子任务：摘要任务是容器，画进来会让「同一件事两个框」；
 * 依赖落在摘要任务上时把该端归到其所属单元（聚合时就是顶层阶段）。
 */

export interface NetworkEdgeInput {
  from: number
  to: number
  critical: boolean
}

export interface NetworkOptions {
  /** 节点数阈值，超过即聚合。 */
  maxNodes?: number
  nodeWidth?: number
  nodeHeight?: number
  gapX?: number
  gapY?: number
  margin?: number
}

export interface NetworkNode {
  /** 单元标识：未聚合时为真实任务主键；按阶段聚合时为负数合成键。 */
  id: number
  name: string
  wbsCode: string
  layer: number
  x: number
  y: number
  critical: boolean
  milestone: boolean
  isSummary: boolean
  /** 聚合了多少个叶子任务（未聚合为 1）。 */
  memberCount: number
  /** 代表任务主键（未聚合 = 自身；阶段聚合为空）。 */
  taskPk: number | null
}

export interface NetworkEdge {
  from: number
  to: number
  critical: boolean
}

export interface NetworkModel {
  empty: boolean
  /** 是否发生聚合。 */
  aggregated: boolean
  /** 依赖存在环（已夹层，不保证层次最优）。 */
  cycleBroken: boolean
  nodes: NetworkNode[]
  edges: NetworkEdge[]
  width: number
  height: number
  layerCount: number
  warning: string
}

interface Unit {
  id: number
  name: string
  wbsCode: string
  critical: boolean
  milestone: boolean
  isSummary: boolean
  taskPk: number | null
  members: number[]
}

const EMPTY_MODEL: NetworkModel = {
  empty: true,
  aggregated: false,
  cycleBroken: false,
  nodes: [],
  edges: [],
  width: 0,
  height: 0,
  layerCount: 0,
  warning: '',
}

/** WBS 自然序：2 < 10（拆段按数字比较），非数字段按字典序。 */
export function compareWbs(a: string, b: string): number {
  const pa = a.split('.')
  const pb = b.split('.')
  const len = Math.min(pa.length, pb.length)
  for (let i = 0; i < len; i += 1) {
    const na = Number(pa[i])
    const nb = Number(pb[i])
    if (!Number.isNaN(na) && !Number.isNaN(nb) && pa[i] !== '' && pb[i] !== '') {
      if (na !== nb) {
        return na - nb
      }
    } else if (pa[i] !== pb[i]) {
      return pa[i] < pb[i] ? -1 : 1
    }
  }
  if (pa.length !== pb.length) {
    return pa.length - pb.length
  }
  return a === b ? 0 : (a < b ? -1 : 1)
}

/** 顶层祖先（沿 parentPk 上溯到无父或父不在表内），带防环。 */
function topAncestor(task: TaskVO, byPk: Map<number, TaskVO>): TaskVO {
  let cur = task
  const seen = new Set<number>([cur.taskPk])
  while (cur.parentPk != null) {
    const parent = byPk.get(cur.parentPk)
    if (!parent || seen.has(parent.taskPk)) {
      break
    }
    seen.add(parent.taskPk)
    cur = parent
  }
  return cur
}

/** 按给定分组键把叶子任务聚成单元。 */
function groupUnits(leaves: TaskVO[], keyOf: (t: TaskVO) => number,
  make: (key: number, members: TaskVO[]) => Unit): Unit[] {
  const buckets = new Map<number, TaskVO[]>()
  for (const leaf of leaves) {
    const key = keyOf(leaf)
    const bucket = buckets.get(key)
    if (bucket) {
      bucket.push(leaf)
    } else {
      buckets.set(key, [leaf])
    }
  }
  const units: Unit[] = []
  for (const [key, members] of buckets) {
    units.push(make(key, members))
  }
  return units
}

function buildUnits(tasks: TaskVO[], byPk: Map<number, TaskVO>, maxNodes: number):
{ units: Unit[]; aggregated: boolean } {
  const hasChild = new Set<number>()
  for (const t of tasks) {
    if (t.parentPk != null) {
      hasChild.add(t.parentPk)
    }
  }
  let leaves = tasks.filter((t) => !hasChild.has(t.taskPk))
  if (leaves.length === 0) {
    // 数据异常（全是摘要）时退回全部任务，图表不至于空白
    leaves = tasks
  }
  if (leaves.length <= maxNodes) {
    return {
      units: leaves.map((t) => ({
        id: t.taskPk,
        name: t.name,
        wbsCode: t.wbsCode,
        critical: t.isCritical === true,
        milestone: t.isMilestone === true,
        isSummary: t.isSummary === true,
        taskPk: t.taskPk,
        members: [t.taskPk],
      })),
      aggregated: false,
    }
  }
  // 第一档：按顶层阶段聚合
  let units = groupUnits(leaves, (t) => topAncestor(t, byPk).taskPk, (key, members) => {
    const root = byPk.get(key) ?? members[0]
    return {
      id: key,
      name: root.name,
      wbsCode: members.length === 1 ? members[0].wbsCode : root.wbsCode,
      critical: members.some((m) => m.isCritical === true),
      milestone: false,
      isSummary: true,
      taskPk: key,
      members: members.map((m) => m.taskPk),
    }
  })
  if (units.length <= maxNodes) {
    return { units, aggregated: true }
  }
  // 第二档：按 stageId 聚合（合成负数键，避免与真实主键撞）
  units = groupUnits(leaves, (t) => (t.stageId == null ? -1 : -(t.stageId + 2)), (key, members) => {
    const stageId = key === -1 ? null : -(key + 2)
    return {
      id: key,
      name: stageId == null ? '未分期' : `阶段#${stageId}`,
      wbsCode: '',
      critical: members.some((m) => m.isCritical === true),
      milestone: false,
      isSummary: true,
      taskPk: null,
      members: members.map((m) => m.taskPk),
    }
  })
  return { units, aggregated: true }
}

export function buildNetwork(tasks: TaskVO[], inputs: NetworkEdgeInput[],
  options: NetworkOptions = {}): NetworkModel {
  if (tasks.length === 0) {
    return { ...EMPTY_MODEL, nodes: [], edges: [] }
  }
  const maxNodes = options.maxNodes ?? 120
  const nodeWidth = options.nodeWidth ?? 180
  const nodeHeight = options.nodeHeight ?? 44
  const gapX = options.gapX ?? 70
  const gapY = options.gapY ?? 18
  const margin = options.margin ?? 24

  const byPk = new Map<number, TaskVO>(tasks.map((t) => [t.taskPk, t]))
  const { units, aggregated } = buildUnits(tasks, byPk, maxNodes)
  const ownerOf = new Map<number, number>()
  for (const unit of units) {
    for (const pk of unit.members) {
      ownerOf.set(pk, unit.id)
    }
  }

  // 边翻译到单元：任一端找不到归属（不在本计划内）即丢；自环（聚合后）丢弃
  const edgeMap = new Map<string, NetworkEdge>()
  for (const input of inputs) {
    const from = ownerOf.get(input.from)
    const to = ownerOf.get(input.to)
    if (from == null || to == null || from === to) {
      continue
    }
    const key = `${from}→${to}`
    const existing = edgeMap.get(key)
    if (existing) {
      existing.critical = existing.critical || input.critical
    } else {
      edgeMap.set(key, { from, to, critical: input.critical })
    }
  }
  const edges = [...edgeMap.values()].sort((a, b) =>
    (a.from - b.from) || (a.to - b.to))

  // 最长路径分层（Bellman-Ford 风格松弛，迭代上限 = 单元数）
  const layer = new Map<number, number>(units.map((u) => [u.id, 0]))
  const cap = Math.max(1, units.length - 1)
  let cycleBroken = false
  for (let i = 0; i < units.length; i += 1) {
    let changed = false
    for (const e of edges) {
      const next = (layer.get(e.from) ?? 0) + 1
      const cur = layer.get(e.to) ?? 0
      if (next <= cur) {
        continue
      }
      if (next > cap) {
        // 环上的节点层号会被无限推高：夹到上限并标记
        cycleBroken = true
        continue
      }
      layer.set(e.to, next)
      changed = true
    }
    if (!changed) {
      break
    }
    if (i === units.length - 1) {
      cycleBroken = true
    }
  }

  const buckets = new Map<number, Unit[]>()
  for (const unit of units) {
    const l = Math.min(layer.get(unit.id) ?? 0, cap)
    const bucket = buckets.get(l)
    if (bucket) {
      bucket.push(unit)
    } else {
      buckets.set(l, [unit])
    }
  }
  const layerKeys = [...buckets.keys()].sort((a, b) => a - b)
  // 层号压缩成连续 0..n-1（稀疏层不留空列）
  const compact = new Map<number, number>()
  layerKeys.forEach((k, i) => compact.set(k, i))

  const nodes: NetworkNode[] = []
  let maxRows = 0
  for (const k of layerKeys) {
    const col = compact.get(k) ?? 0
    const row = buckets.get(k) ?? []
    row.sort((a, b) => compareWbs(a.wbsCode, b.wbsCode) || (a.id - b.id))
    maxRows = Math.max(maxRows, row.length)
    row.forEach((unit, i) => {
      nodes.push({
        id: unit.id,
        name: unit.name,
        wbsCode: unit.wbsCode,
        layer: col,
        x: margin + col * (nodeWidth + gapX),
        y: margin + i * (nodeHeight + gapY),
        critical: unit.critical,
        milestone: unit.milestone,
        isSummary: unit.isSummary,
        memberCount: unit.members.length,
        taskPk: unit.taskPk,
      })
    })
  }
  const layerCount = layerKeys.length
  const width = margin * 2 + Math.max(1, layerCount) * nodeWidth + Math.max(0, layerCount - 1) * gapX
  const height = margin * 2 + Math.max(1, maxRows) * nodeHeight + Math.max(0, maxRows - 1) * gapY

  const warnings: string[] = []
  if (aggregated) {
    warnings.push(`节点超过 ${maxNodes} 个，已聚合为 ${nodes.length} 个`)
  }
  if (cycleBroken) {
    warnings.push('依赖存在环，已按最大层数夹取')
  }
  return {
    empty: false,
    aggregated,
    cycleBroken,
    nodes,
    edges,
    width,
    height,
    layerCount,
    warning: warnings.join('；'),
  }
}

/** 节点默认尺寸（组件绘线时用，与 buildNetwork 默认一致）。 */
export const NETWORK_NODE_SIZE = { width: 180, height: 44 }
