import { MILESTONE_SIZE, type BarLayout } from '@/utils/layout'

/**
 * 画布绘制（T-S3-03，设计 §9.3.1）。
 *
 * <p>四层各自一套绘制函数，互不相干：**只重绘变化的那层**是分层 Canvas 的全部意义。
 * 鼠标移动只动交互层（≈1ms），不碰条层与依赖层（各 12ms）。
 *
 * <p>绘制函数只依赖一个窄接口 {@link Canvas2D}，不依赖真实的
 * {@code CanvasRenderingContext2D}：这样单测能塞一个计数用的假上下文，
 * 断言「某一层确实没被重绘」，而不是靠肉眼看截图。
 */

/** 绘制用到的画布上下文最小接口。 */
export interface Canvas2D {
  save(): void
  restore(): void
  beginPath(): void
  closePath(): void
  moveTo(x: number, y: number): void
  lineTo(x: number, y: number): void
  stroke(): void
  fill(): void
  fillRect(x: number, y: number, w: number, h: number): void
  clearRect(x: number, y: number, w: number, h: number): void
  fillText(text: string, x: number, y: number): void
  strokeRect(x: number, y: number, w: number, h: number): void
  measureText(text: string): { width: number }
  setLineDash?(segments: number[]): void
  translate?(x: number, y: number): void
  setTransform(a: number, b: number, c: number, d: number, e: number, f: number): void
  fillStyle: string | CanvasGradient | CanvasPattern
  strokeStyle: string | CanvasGradient | CanvasPattern
  lineWidth: number
  font: string
  textBaseline: string
}
/** 配色（设计 §9.1 的 color.ts 尚未拆分，先集中在此）。 */
export const PALETTE = {
  bar: '#2e5496',
  barSummary: '#1f3864',
  barProgress: '#7aa2d6',
  barLocked: '#9a6200',
  barMilestone: '#b3261e',
  grid: '#e4e8ef',
  gridMajor: '#cfd6e2',
  nonWorking: '#f4f7fb',
  today: '#b3261e',
  dependency: '#8a93a5',
  selection: '#f0a020',
  hover: '#dbe6f7',
}

/** 背景层参数。 */
export interface BackgroundParams {
  width: number
  height: number
  /** 视窗左边界（毫秒时间戳）。 */
  viewStart: number
  pixelsPerHour: number
  /** 主刻度间隔（小时）。 */
  majorStepHours: number
  /** 次刻度间隔（小时）。 */
  minorStepHours: number
  /** 非工作时段底纹区间（毫秒时间戳区间）。 */
  nonWorkingRanges: Array<[number, number]>
  /** 「今天」竖线位置（毫秒时间戳）；null 表示不画。 */
  today: number | null
}

/**
 * 背景层：网格、非工作时段底纹、今天竖线。
 *
 * <p>背景只在视窗/缩放变化时重绘：它画的是时间坐标，与行无关，
 * 纵向滚动不影响它。
 */
export function drawBackground(ctx: Canvas2D, params: BackgroundParams): void {
  const { width, height, viewStart, pixelsPerHour } = params
  ctx.clearRect(0, 0, width, height)

  const hoursPerPx = 1 / pixelsPerHour
  const startHour = Math.floor(viewStart / 3_600_000)
  const endHour = Math.ceil((viewStart + (width * hoursPerPx) * 3_600_000) / 3_600_000)

  // 非工作时段底纹先画：网格线要盖在上面
  ctx.fillStyle = PALETTE.nonWorking
  for (const [from, to] of params.nonWorkingRanges) {
    const x1 = ((from - viewStart) / 3_600_000) * pixelsPerHour
    const x2 = ((to - viewStart) / 3_600_000) * pixelsPerHour
    ctx.fillRect(x1, 0, Math.max(1, x2 - x1), height)
  }

  // 次刻度
  ctx.strokeStyle = PALETTE.grid
  ctx.lineWidth = 1
  ctx.beginPath()
  for (let h = startHour; h <= endHour; h += params.minorStepHours) {
    const x = Math.round(((h * 3_600_000) - viewStart) / 3_600_000 * pixelsPerHour) + 0.5
    ctx.moveTo(x, 0)
    ctx.lineTo(x, height)
  }
  ctx.stroke()

  // 主刻度
  ctx.strokeStyle = PALETTE.gridMajor
  ctx.beginPath()
  for (let h = startHour; h <= endHour; h += params.majorStepHours) {
    const x = Math.round(((h * 3_600_000) - viewStart) / 3_600_000 * pixelsPerHour) + 0.5
    ctx.moveTo(x, 0)
    ctx.lineTo(x, height)
  }
  ctx.stroke()

  if (params.today !== null) {
    const x = Math.round(((params.today - viewStart) / 3_600_000) * pixelsPerHour) + 0.5
    ctx.strokeStyle = PALETTE.today
    ctx.beginPath()
    ctx.moveTo(x, 0)
    ctx.lineTo(x, height)
    ctx.stroke()
  }
}

/** 条层参数。 */
export interface BarsParams {
  /** 画布宽高。 */
  width: number
  height: number
  /** 纵向滚动偏移（像素）：可见行在整表里的起点。 */
  scrollTop: number
  rowHeight: number
  /** 可见区的起始行索引（含预渲染）。 */
  startRow: number
  /** 可见区的结束行索引（含预渲染）。 */
  endRow: number
  /** 条层横向偏移（左侧行号列宽度）。 */
  offsetX: number
}

/**
 * 条层：任务条、进度、里程碑菱形。
 *
 * <p>只画可见区间内的行：5000 行全量重绘是 12ms，而可见的三十几行不到 1ms。
 */
export function drawBars(ctx: Canvas2D, bars: BarLayout[], params: BarsParams): void {
  const { width, height, scrollTop, rowHeight, startRow, endRow, offsetX } = params
  ctx.clearRect(offsetX, 0, width, height)
  ctx.textBaseline = 'middle'

  for (const bar of bars) {
    if (bar.rowIndex < startRow || bar.rowIndex > endRow) {
      continue
    }
    const y = bar.y - scrollTop
    if (bar.isMilestone) {
      drawMilestone(ctx, bar.x + offsetX, y + rowHeight / 2)
      continue
    }
    const height = Math.max(6, Math.min(14, rowHeight - 12))
    const top = y + (rowHeight - height) / 2
    ctx.fillStyle = bar.timeLocked ? PALETTE.barLocked
      : (bar.isSummary ? PALETTE.barSummary : PALETTE.bar)
    ctx.fillRect(bar.x + offsetX, top, bar.width, height)

    if (bar.progress > 0 && bar.progress < 100) {
      ctx.fillStyle = PALETTE.barProgress
      ctx.fillRect(bar.x + offsetX, top, (bar.width * bar.progress) / 100, height)
    }
  }
}

/** 里程碑画成菱形：一眼能和普通条区分开。 */
function drawMilestone(ctx: Canvas2D, centerX: number, centerY: number): void {
  ctx.fillStyle = PALETTE.barMilestone
  ctx.beginPath()
  ctx.moveTo(centerX, centerY - MILESTONE_SIZE)
  ctx.lineTo(centerX + MILESTONE_SIZE, centerY)
  ctx.lineTo(centerX, centerY + MILESTONE_SIZE)
  ctx.lineTo(centerX - MILESTONE_SIZE, centerY)
  ctx.closePath()
  ctx.fill()
}

/** 依赖线的折线路径。 */
export interface DependencyPath {
  fromPk: number
  toPk: number
  /** 起点横坐标。 */
  x1: number
  y1: number
  /** 终点横坐标。 */
  x2: number
  y2: number
}

/** 依赖层参数。 */
export interface DependenciesParams {
  width: number
  height: number
  scrollTop: number
  offsetX: number
}

/**
 * 依赖层：折线 + 箭头。
 *
 * <p>路径形态在 T-S3-06 细化（四类折线），这里先给通用的「出端水平 → 竖直 → 入端水平」。
 */
export function drawDependencies(ctx: Canvas2D, paths: DependencyPath[],
                                 params: DependenciesParams): void {
  const { width, height, scrollTop, offsetX } = params
  ctx.clearRect(offsetX, 0, width, height)
  ctx.strokeStyle = PALETTE.dependency
  ctx.lineWidth = 1
  ctx.beginPath()
  for (const path of paths) {
    const x1 = path.x1 + offsetX
    const y1 = path.y1 - scrollTop
    const x2 = path.x2 + offsetX
    const y2 = path.y2 - scrollTop
    const midX = Math.max(x1 + 8, x2 - 8)
    ctx.moveTo(x1, y1)
    ctx.lineTo(midX, y1)
    ctx.lineTo(midX, y2)
    ctx.lineTo(x2, y2)
  }
  ctx.stroke()
}

/** 交互层参数。 */
export interface InteractionParams {
  width: number
  height: number
  /** 选中条（pk）。 */
  selectedPk: number | null
  /** 悬停条（pk）。 */
  hoverPk: number | null
  /** 拖拽预览框。 */
  dragPreview: { x: number; width: number; rowIndex: number } | null
  scrollTop: number
  rowHeight: number
  offsetX: number
  byPk: Map<number, BarLayout>
}

/**
 * 交互层：选框、hover 高亮、拖拽预览。
 *
 * <p>这是唯一在鼠标移动时重绘的一层，也是「仅重绘交互层 <1ms」这条指标的落点。
 */
export function drawInteraction(ctx: Canvas2D, params: InteractionParams): void {
  const { width, height, selectedPk, hoverPk, dragPreview, scrollTop, rowHeight, offsetX, byPk }
    = params
  ctx.clearRect(offsetX, 0, width, height)

  const hover = hoverPk !== null ? byPk.get(hoverPk) : undefined
  if (hover) {
    ctx.fillStyle = PALETTE.hover
    ctx.fillRect(hover.x + offsetX, hover.y - scrollTop, hover.width, rowHeight)
  }

  const selected = selectedPk !== null ? byPk.get(selectedPk) : undefined
  if (selected) {
    ctx.strokeStyle = PALETTE.selection
    ctx.lineWidth = 2
    ctx.strokeRect(selected.x + offsetX - 1, selected.y - scrollTop - 1,
      selected.width + 2, rowHeight + 2)
  }

  if (dragPreview) {
    ctx.strokeStyle = PALETTE.selection
    ctx.setLineDash?.([4, 3])
    ctx.strokeRect(dragPreview.x + offsetX, dragPreview.rowIndex * rowHeight - scrollTop,
      dragPreview.width, rowHeight)
    ctx.setLineDash?.([])
  }
}
