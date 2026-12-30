import type { TaskGroupVO } from '@/types'
import type { TaskGroupBy } from '@/api/task'
import { personLabel, type NameMap } from '@/utils/userView'

/**
 * 任务列表分组展示层（S-06d3，需求 4.17.3）。
 *
 * <p>后端只给「分组桶 + 小计」，组序、空键文案、工期和格式、加权进度是否有意义
 * 都在这里定：把这些判断散进模板会让「0 分钟工期组显示 0%」这类静默错误再犯一次。
 */

/** 分组维度选项（界面上的选择器顺序）。 */
export const GROUP_BY_OPTIONS: ReadonlyArray<{ value: TaskGroupBy | ''; label: string }> = [
  { value: '', label: '不分组' },
  { value: 'stage', label: '阶段' },
  { value: 'owner', label: '负责人' },
  { value: 'status', label: '状态' },
  // 第 4 维度（S-40b / 需求 4.17.3）还要选具体列键；不选列键后端会报 E10001，界面自己先拦住
  { value: 'customField', label: '自定义字段' },
]

/** 状态枚举的展示名与组序（与后端 TaskStatus 同值；顺序是流程顺序，不是字典序）。 */
const STATUS_ORDER: ReadonlyArray<{ key: string; label: string }> = [
  { key: 'NOT_STARTED', label: '未开始' },
  { key: 'IN_PROGRESS', label: '进行中' },
  { key: 'DONE', label: '已完成' },
  { key: 'BLOCKED', label: '受阻' },
  { key: 'CANCELLED', label: '已取消' },
]

/** 未分组桶（后端 key 为 null）的文案：三个维度叫法不同，不能笼统写「未分组」。 */
export function nullKeyLabel(groupBy: TaskGroupBy): string {
  if (groupBy === 'stage') {
    return '未分阶段'
  }
  if (groupBy === 'owner') {
    return '未分配负责人'
  }
  if (groupBy === 'customField') {
    // 未填与空串在后端合成同一个 null 桶，文案要能同时说清「没填这个字段」
    return '未设置（未填该字段）'
  }
  return '未设置状态'
}

/**
 * 组的展示名：空键用维度专属文案；状态翻中文；负责人键是 `app_user.id`，
 * 显姓名（S-73），查不到回落 `#编号`；阶段键就是阶段主键、原样显示。
 *
 * <p>负责人组名原样摆裸编号时，读者只看到「5001」——认不出是谁（与基线发布人、
 * 撤销操作人同一口径）。非数字键（脏数据）原样不猜。
 */
export function groupLabel(group: TaskGroupVO, groupBy: TaskGroupBy, names?: NameMap | null): string {
  if (group.key === null || group.key === '') {
    return nullKeyLabel(groupBy)
  }
  if (groupBy === 'status') {
    const hit = STATUS_ORDER.find((s) => s.key === group.key)
    // 后端新增枚举值时不能吞掉：原样显示，免得「新状态都显示成未开始」
    return hit ? hit.label : group.key
  }
  if (groupBy === 'owner') {
    const id = Number(group.key)
    if (Number.isInteger(id) && id > 0) {
      return personLabel(id, names)
    }
  }
  return group.key
}

/**
 * 组序：状态按流程顺序（未开始→进行中→已完成→受阻→已取消），
 * 阶段/负责人按主键数值升序（后端 GROUP BY 不保证顺序），**空键桶永远排最后**。
 * 未知键（后端未来新增）排在已知键之后、空键之前，保持稳定（同键保持后端给的相对顺序）。
 */
export function sortGroups(groups: TaskGroupVO[],
                           groupBy: TaskGroupBy): TaskGroupVO[] {
  const rank = (g: TaskGroupVO): number => {
    if (g.key === null || g.key === '') {
      return Number.MAX_SAFE_INTEGER
    }
    if (groupBy === 'status') {
      const i = STATUS_ORDER.findIndex((s) => s.key === g.key)
      return i < 0 ? STATUS_ORDER.length : i
    }
    if (groupBy === 'customField') {
      // 自定义字段的键是**文本值**（「核心」「外围」），按数字排会把它们全归到同一档，
      // 结果顺序随后端返回漂移；这里按文本比较，保证同一份数据每次排出来一样
      return Number.MAX_SAFE_INTEGER - 2
    }
    const n = Number(g.key)
    // 非数字键（脏数据）排在数字之后，不参与数值比较（NaN 比较恒 false 会让排序乱序）
    return Number.isFinite(n) ? n : Number.MAX_SAFE_INTEGER - 1
  }
  const byText = (a: TaskGroupVO, b: TaskGroupVO): number =>
    String(a.key).localeCompare(String(b.key), 'zh-Hans-CN')
  return groups
    .map((g, i) => ({ g, i, r: rank(g) }))
    .sort((a, b) => (a.r - b.r) || (
      groupBy === 'customField' && a.r === b.r ? byText(a.g, b.g) : 0) || (a.i - b.i))
    .map((x) => x.g)
}

/** 工期和：0 分钟是真实值（全是里程碑/未估工期的组），显示成「0 分钟」而不是占位符。 */
export function formatDurationSum(minutes: number): string {
  if (!Number.isFinite(minutes) || minutes < 0) {
    return '—'
  }
  if (minutes === 0) {
    return '0 分钟'
  }
  const days = Math.floor(minutes / 1440)
  const rest = minutes % 1440
  const hours = Math.floor(rest / 60)
  const mins = rest % 60
  const parts: string[] = []
  if (days > 0) {
    parts.push(`${days} 天`)
  }
  if (hours > 0) {
    parts.push(`${hours} 小时`)
  }
  if (mins > 0) {
    parts.push(`${mins} 分钟`)
  }
  return parts.join(' ')
}

/**
 * 加权进度：Σ工期为 0 时**没有意义**（后端固定回 0），必须显示「—」。
 * 直接显示 0% 会把「全是里程碑」的组说成「一点没干」。
 */
export function formatWeightedProgress(pct: number, durationSumMinutes: number): string {
  if (durationSumMinutes <= 0) {
    return '—'
  }
  if (!Number.isFinite(pct)) {
    return '—'
  }
  return `${Math.max(0, Math.min(100, Math.round(pct)))}%`
}

/** 一行分组头（已排好序，模板直接遍历）。 */
export interface GroupHeaderRow {
  /** 折叠状态的稳定键：空键桶不能和字符串 'null' 的分组撞车。 */
  id: string
  label: string
  count: number
  durationText: string
  progressText: string
}

/** 分组结果 → 有序分组头；空键桶 id 用 `∅:<维度>` 前缀避免与真实键撞车。 */
export function toGroupHeaders(groups: TaskGroupVO[],
                               groupBy: TaskGroupBy,
                               names?: NameMap | null): GroupHeaderRow[] {
  return sortGroups(groups, groupBy).map((g) => ({
    id: g.key === null || g.key === '' ? `∅:${groupBy}` : `${groupBy}:${g.key}`,
    label: groupLabel(g, groupBy, names),
    count: g.count,
    durationText: formatDurationSum(g.durationSumMinutes),
    progressText: formatWeightedProgress(g.progressWeightedPct, g.durationSumMinutes),
  }))
}
