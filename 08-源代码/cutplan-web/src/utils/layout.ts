/**
 * 甘特布局计算（T-S3-03，设计 §9.3）。
 *
 * <p>纯函数：输入任务与视窗，输出每根任务条的位置尺寸。
 * 纯函数的好处是能直接放进 Worker 里跑（不碰 DOM），也能在单测里直接验。
 *
 * <p>为什么布局要单独一层：渲染时每帧都可能要重新算一遍「条在哪」，
 * 如果这个计算里混着 DOM 操作，就没法搬到 Worker，也没法在测试里断言。
 */

/** 布局所需的最小任务信息（不引整个任务 VO，避免布局层依赖接口层）。 */
export interface LayoutTask {
  pk: number
  /** 计划开始（毫秒时间戳）；null 表示还没排时间。 */
  start: number | null
  /** 计划完成（毫秒时间戳）。 */
  finish: number | null
  isSummary: boolean
  isMilestone: boolean
  /** 进度 0~100。 */
  progress: number
  timeLocked: boolean
  /** 是否关键路径任务（4.13.3）：缺省 false，旧调用输出不变。 */
  isCritical?: boolean
  /** 是否有未处理的冲突（锁定节点被上游挤掉等）：画红色角标。 */
  hasConflict: boolean
}

/** 一根任务条的位置与尺寸。 */
export interface BarLayout {
  pk: number
  /** 相对时间区左边缘的横向像素。 */
  x: number
  /** 相对行区顶部的纵向像素。 */
  y: number
  width: number
  /** 行序号（虚拟滚动的索引）。 */
  rowIndex: number
  start: number
  finish: number
  isSummary: boolean
  isMilestone: boolean
  progress: number
  timeLocked: boolean
  /** 是否关键路径任务（4.13.3）：画关键色；缺省按非关键。 */
  isCritical?: boolean
  hasConflict: boolean
}

/** 布局输入。 */
export interface LayoutInput {
  tasks: LayoutTask[]
  rowHeight: number
  /**
   * 横向参考原点（毫秒时间戳）。
   *
   * <p>条的位置相对这个原点算，而不是相对「当前视窗左边界」——
   * 否则横向滚动一次就得重算全部布局。绘制时再用一个整体偏移把原点挪到视窗上，
   * 横向滚动就退化成一次平移，不用重算。
   */
  originTime: number
  pixelsPerHour: number
}

/** 布局结果。 */
export interface LayoutResult {
  bars: BarLayout[]
  byPk: Map<number, BarLayout>
  rowHeight: number
  /** 全部行的总高度（像素）。 */
  totalHeight: number
  /** 本次布局用的横向参考原点。 */
  originTime: number
}

/** 一毫秒对应多少小时。 */
const MS_PER_HOUR = 3_600_000

/** 任务条最小宽度：短任务（里程碑、几分钟的活）也得看得见、能点中。 */
export const MIN_BAR_WIDTH = 2

/** 里程碑菱形的半边长（像素）。 */
export const MILESTONE_SIZE = 6

/**
 * 计算布局。
 *
 * <p>横向坐标按「视窗左边界」换算，因此视窗一动全部条都要重算——
 * 这正是把布局放进 Worker 的价值：主线程只负责画。
 */
export function computeLayout(input: LayoutInput): LayoutResult {
  const { tasks, rowHeight, originTime, pixelsPerHour } = input
  const bars: BarLayout[] = []
  const byPk = new Map<number, BarLayout>()

  for (let rowIndex = 0; rowIndex < tasks.length; rowIndex++) {
    const task = tasks[rowIndex]
    if (task.start === null || task.finish === null) {
      // 还没排时间的任务不画条，但行高照占（行序不能错位）
      continue
    }
    const x = ((task.start - originTime) / MS_PER_HOUR) * pixelsPerHour
    const width = Math.max(MIN_BAR_WIDTH,
      ((task.finish - task.start) / MS_PER_HOUR) * pixelsPerHour)
    const bar: BarLayout = {
      pk: task.pk,
      x,
      y: rowIndex * rowHeight,
      width,
      rowIndex,
      start: task.start,
      finish: task.finish,
      isSummary: task.isSummary,
      isMilestone: task.isMilestone,
      progress: task.progress,
      timeLocked: task.timeLocked,
      isCritical: task.isCritical === true,
      hasConflict: task.hasConflict,
    }
    bars.push(bar)
    byPk.set(task.pk, bar)
  }

  return { bars, byPk, rowHeight, totalHeight: tasks.length * rowHeight, originTime }
}

/**
 * 命中测试（设计 §9.3.3）。
 *
 * <p>两级过滤：先由 y 算出行号，再由 x 判断是否落在条上。
 * 不做逐条碰撞检测——5000 个条逐个比对，每次鼠标移动就是 5000 次比较，
 * 而拖拽要求 60fps。
 */
export type HitType = 'bar' | 'row' | 'none'

/** 条上的边缘位置，决定拖拽意图。 */
export type BarEdge = 'START' | 'END' | 'BODY'

export interface HitResult {
  type: HitType
  pk: number | null
  edge?: BarEdge
  x: number
  y: number
}

/** 边缘判定带宽（像素）：条的两端各这么多像素算「边缘」。 */
export const EDGE_HIT_WIDTH = 4

/**
 * 命中测试。
 *
 * @param x 相对时间区左边缘的横向像素
 * @param y 相对行区顶部的纵向像素（含滚动偏移）
 * @param rowHeight 行高
 * @param rows 当前可见行的任务主键（按行序）
 * @param byPk 任务 pk → 布局
 */
export function hitTest(x: number, y: number, rowHeight: number, rows: number[],
                        byPk: Map<number, BarLayout>): HitResult {
  const rowIndex = Math.floor(y / rowHeight)
  const pk = rowIndex >= 0 && rowIndex < rows.length ? rows[rowIndex] : null
  if (pk === null || pk === undefined) {
    return { type: 'none', pk: null, x, y }
  }
  const bar = byPk.get(pk)
  if (!bar) {
    // 这一行没有条（没排时间），但仍然算命中这一行
    return { type: 'row', pk, x, y }
  }
  if (x < bar.x - EDGE_HIT_WIDTH || x > bar.x + bar.width + EDGE_HIT_WIDTH) {
    return { type: 'row', pk, x, y }
  }
  const edge = edgeOf(x, bar)
  return { type: 'bar', pk, edge, x, y }
}

/**
 * 判断落在条的哪一段。
 *
 * <p>三分法（START / END / BODY）是拖拽体验的核心：
 * 边缘拖是「改开始」或「改工期」，条身拖是「整体平移」，
 * 三种意图的手感完全不同，判定错了用户就会「拖不动」或者「改错了」。
 */
export function edgeOf(x: number, bar: BarLayout): BarEdge {
  if (x <= bar.x + EDGE_HIT_WIDTH) {
    return 'START'
  }
  if (x >= bar.x + bar.width - EDGE_HIT_WIDTH) {
    return 'END'
  }
  return 'BODY'
}
