import { computed, ref } from 'vue'
import type { LayoutResult } from '@/utils/layout'
import { resolveDragTarget, resolveDropTarget, type DragTarget } from './HitTester'

/**
 * 甘特拖拽状态机（T-S3-07，设计 §9.4）。
 *
 * <p>五个状态，每个状态明确四件事：允许的落点、预览怎么画、松手发什么命令、
 * 怎么取消。判定错一个，用户就会遇到「拖不动」或者「改错了」——
 * 这两种报障现场最难解释，所以状态机单独抽出来做成纯逻辑，好测。
 *
 * <pre>
 * IDLE
 *  ├─ mousedown 条左边沿 ──> RESIZING_START   改开始时间
 *  ├─ mousedown 条右边沿 ──> RESIZING_END     改工期
 *  ├─ mousedown 条身     ──> MOVING           整体平移
 *  ├─ mousedown 汇总条   ──> STRUCTURE_DRAG   移动整棵子树（不触发重算）
 *  └─ mousedown 依赖点   ──> LINKING          建依赖
 * </pre>
 *
 * <p>三条铁律：
 * <ol>
 *   <li>**拖拽期间不发请求**。松手才发，否则拖一次打一串请求，50 人协同直接打瘫。</li>
 *   <li>**改时间走预览**（RESCHEDULE 命令 → 后端预览 → 用户确认 → 应用），
 *       结构拖拽不走（STRUCTURE_DRAG 只改层级，不动时间，不该触发重算）。</li>
 *   <li>**平移不改工期**。拖条身时长度必须保持原值——工期是工作量，
 *       拖一下就变长，工作量凭空就变了。</li>
 * </ol>
 */

/** 拖拽状态。 */
export type DragMode =
  | 'IDLE'
  | 'RESIZING_START'
  | 'RESIZING_END'
  | 'MOVING'
  | 'STRUCTURE_DRAG'
  | 'LINKING'

/** 参与拖拽的任务信息（够算就够了，不引整个 VO）。 */
export interface DragTaskInfo {
  pk: number
  /** 计划开始（毫秒时间戳）。 */
  start: number | null
  /** 计划完成（毫秒时间戳）。 */
  finish: number | null
  isSummary: boolean
  isMilestone: boolean
  /** 时间被锁定（锁定任务不许改时间）。 */
  timeLocked: boolean
  version: number
}

/** 拖拽过程中的预览。 */
export interface DragPreview {
  mode: DragMode
  /** 被拖的任务主键。 */
  pk: number
  /** 预览的开始时间（改时间类才有）。 */
  start: number | null
  /** 预览的完成时间。 */
  finish: number | null
  /** 预览的工期（分钟）。 */
  durationMinutes: number | null
  /** 结构拖拽的落点父节点。 */
  parentPk: number | null
  /** 结构拖拽的落点序号。 */
  sortNo: number
  /** 预计受影响的下游任务数（前端粗估：下游节点数 × 1）。 */
  affectedCount: number
  /** 被拒绝时的原因（有值就说明这次拖拽不成立）。 */
  blocked: string | null
}

/** 松手后发出的命令。 */
export type DragCommand =
  /** 改时间：走「预览 → 确认 → 应用」，最终落到重算流程。 */
  | {
    kind: 'RESCHEDULE'
    pk: number
    planStart: number
    planFinish: number
    durationMinutes: number
    version: number
    affectedCount: number
  }
  /** 结构拖拽：只改层级，不触发重算。 */
  | { kind: 'MOVE'; pk: number; newParentPk: number | null; newSortNo: number; expectedVersion: number }
  /** 建依赖。 */
  | { kind: 'LINK'; predecessorPk: number; successorPk: number }

/** useDrag 的依赖。 */
export interface UseDragOptions {
  /** 取当前布局。 */
  getLayout: () => LayoutResult
  /** 取当前可见行的任务主键（按行序）。 */
  getVisiblePks: () => number[]
  /** 取任务信息。 */
  getTask: (pk: number) => DragTaskInfo | undefined
  /** 取某任务的后代主键集合（不含自己）。 */
  getDescendants: (pk: number) => Set<number>
  /** 行高（像素）。 */
  rowHeight: number
  /** 当前档位像素密度。 */
  pixelsPerHour: () => number
  /** 吸附函数（T-S3-08 注入；不吸附就传恒等函数）。 */
  snapTime: (timeMs: number) => number
  /** 预览变化回调（null 表示取消）。 */
  onPreview: (preview: DragPreview | null) => void
  /** 松手后发命令。 */
  onCommit: (command: DragCommand) => void | Promise<void>
  /** 预估受影响的下游任务数（可选）。 */
  estimateAffected?: (pk: number) => number
}

/** 指针位置（相对时间区左边缘 / 行区顶部）。 */
export interface PointerPos {
  x: number
  y: number
}

const MS_PER_MINUTE = 60_000
const MS_PER_HOUR = 3_600_000

export function useDrag(options: UseDragOptions) {
  const mode = ref<DragMode>('IDLE')
  const preview = ref<DragPreview | null>(null)

  /** 按下时的锚点。 */
  let originX = 0
  /** 被拖的任务。 */
  let dragging: DragTaskInfo | null = null
  /** 按下时的目标（结构拖拽用）。 */
  let originTarget: DragTarget | null = null
  /** 建依赖时的前置任务。 */
  let linkPredecessor: number | null = null

  const active = computed(() => mode.value !== 'IDLE')

  /** 毫秒差 → 像素差（反着用：由像素差算时间差）。 */
  function pixelsToMs(dx: number): number {
    return (dx / options.pixelsPerHour()) * MS_PER_HOUR
  }

  /** 判断这次拖拽是否被拒（锁定的任务不能改时间）。 */
  function blockedReason(task: DragTaskInfo, targetMode: DragMode): string | null {
    if (targetMode === 'STRUCTURE_DRAG' || targetMode === 'LINKING') {
      return null
    }
    if (task.timeLocked) {
      return '任务时间已锁定，不能通过拖拽修改'
    }
    return null
  }

  /**
   * 由命中结果决定拖拽模式。
   *
   * <p>几条经验规则：
   * <ul>
   *   <li>汇总条拖动 = 移动整棵子树，不改时间（汇总的工期是派生值）。</li>
   *   <li>里程碑工期恒 0、区间零长，拖条身其实是「挪时间点」，
   *       所以里程碑的 BODY 归到改开始，而不是平移。</li>
   *   <li>依赖点优先于条：依赖点离条右边缘 8 像素，落在后一条的左边，
   *       先判条会误判。</li>
   * </ul>
   */
  function decideMode(target: DragTarget, task: DragTaskInfo): DragMode {
    if (target.kind === 'link-dot') {
      return 'LINKING'
    }
    if (target.kind !== 'bar' || target.pk === null) {
      return 'IDLE'
    }
    if (task.isSummary) {
      return 'STRUCTURE_DRAG'
    }
    if (task.isMilestone) {
      return 'RESIZING_START'
    }
    if (target.edge === 'START') {
      return 'RESIZING_START'
    }
    if (target.edge === 'END') {
      return 'RESIZING_END'
    }
    return 'MOVING'
  }

  /** 开始拖拽。 */
  function start(pos: PointerPos): boolean {
    const layout = options.getLayout()
    const target = resolveDragTarget(pos.x, pos.y, layout, options.rowHeight,
      options.getVisiblePks())
    if (target.pk === null) {
      return false
    }
    const task = options.getTask(target.pk)
    if (!task) {
      return false
    }
    const targetMode = decideMode(target, task)
    if (targetMode === 'IDLE') {
      return false
    }
    const blocked = blockedReason(task, targetMode)
    mode.value = targetMode
    originX = pos.x
    dragging = task
    originTarget = target
    linkPredecessor = targetMode === 'LINKING' ? target.pk : null
    preview.value = {
      mode: targetMode,
      pk: task.pk,
      start: task.start,
      finish: task.finish,
      durationMinutes: durationOf(task),
      parentPk: null,
      sortNo: 1,
      affectedCount: 0,
      blocked,
    }
    options.onPreview(preview.value)
    return true
  }

  /** 拖拽中：更新预览。 */
  function move(pos: PointerPos): void {
    if (!dragging || mode.value === 'IDLE') {
      return
    }
    const task = dragging
    const deltaMs = pixelsToMs(pos.x - originX)

    if (mode.value === 'STRUCTURE_DRAG') {
      const layout = options.getLayout()
      const target = resolveDragTarget(pos.x, pos.y, layout, options.rowHeight,
        options.getVisiblePks())
      const drop = resolveDropTarget(task.pk, target, options.getDescendants(task.pk))
      preview.value = {
        ...(preview.value as DragPreview),
        parentPk: drop?.parentPk ?? null,
        sortNo: drop?.sortNo ?? 1,
        blocked: drop ? null : '不能挂到自己的子树下面',
      }
      options.onPreview(preview.value)
      return
    }

    if (mode.value === 'LINKING') {
      const layout = options.getLayout()
      const target = resolveDragTarget(pos.x, pos.y, layout, options.rowHeight,
        options.getVisiblePks())
      const successor = target.kind === 'bar' ? target.pk : null
      preview.value = {
        ...(preview.value as DragPreview),
        // 连到谁身上：后继；被拖的那条线就是这条依赖
        start: task.start,
        finish: task.finish,
        parentPk: successor,
        blocked: successor === null || successor === task.pk
          ? '把线拖到目标任务上才能建立依赖'
          : null,
      }
      options.onPreview(preview.value)
      return
    }

    // 三类改时间
    if (task.start === null || task.finish === null) {
      return
    }
    const originalDuration = task.finish - task.start
    let start = task.start
    let finish = task.finish

    if (mode.value === 'RESIZING_START') {
      start = options.snapTime(task.start + deltaMs)
      if (start > task.finish) {
        start = task.finish
      }
      if (task.isMilestone) {
        finish = start
      }
    } else if (mode.value === 'RESIZING_END') {
      finish = options.snapTime(task.finish + deltaMs)
      if (finish < task.start) {
        finish = task.start
      }
    } else {
      // MOVING：整体平移，工期保持不变
      const newStart = options.snapTime(task.start + deltaMs)
      start = newStart
      finish = newStart + originalDuration
    }

    preview.value = {
      ...(preview.value as DragPreview),
      start,
      finish,
      durationMinutes: Math.round((finish - start) / MS_PER_MINUTE),
      affectedCount: options.estimateAffected ? options.estimateAffected(task.pk) : 0,
    }
    options.onPreview(preview.value)
  }

  /** 松手：算出命令并发出。 */
  function end(): DragCommand | null {
    if (!dragging || mode.value === 'IDLE' || !preview.value) {
      return null
    }
    const task = dragging
    const current = preview.value
    const blocked = current.blocked
    const command = buildCommand(task, current, blocked)
    reset()
    if (command) {
      void options.onCommit(command)
    }
    return command
  }

  /** 取消（Esc / 右键）。 */
  function cancel(): void {
    reset()
  }

  function buildCommand(task: DragTaskInfo, current: DragPreview,
                        blocked: string | null): DragCommand | null {
    if (blocked) {
      return null
    }
    if (current.mode === 'STRUCTURE_DRAG') {
      return {
        kind: 'MOVE',
        pk: task.pk,
        newParentPk: current.parentPk,
        newSortNo: current.sortNo,
        expectedVersion: task.version,
      }
    }
    if (current.mode === 'LINKING') {
      if (current.parentPk === null || current.parentPk === task.pk) {
        return null
      }
      return { kind: 'LINK', predecessorPk: task.pk, successorPk: current.parentPk }
    }
    // 改时间：值没变就不发命令（避免无谓的预览与重算）
    if (current.start === null || current.finish === null) {
      return null
    }
    if (current.start === task.start && current.finish === task.finish) {
      return null
    }
    return {
      kind: 'RESCHEDULE',
      pk: task.pk,
      planStart: current.start,
      planFinish: current.finish,
      durationMinutes: current.durationMinutes ?? 0,
      version: task.version,
      affectedCount: current.affectedCount,
    }
  }

  function durationOf(task: DragTaskInfo): number | null {
    if (task.start === null || task.finish === null) {
      return null
    }
    return Math.round((task.finish - task.start) / MS_PER_MINUTE)
  }

  function reset(): void {
    mode.value = 'IDLE'
    preview.value = null
    dragging = null
    originTarget = null
    linkPredecessor = null
  }

  return {
    mode,
    preview,
    active,
    start,
    move,
    end,
    cancel,
    /** 当前建依赖的前置任务（LINKING 状态用）。 */
    linkPredecessor: () => linkPredecessor,
    /** 按下时的命中目标（调试与测试用）。 */
    originTarget: () => originTarget,
  }
}
