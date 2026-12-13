import { PALETTE } from '@/utils/color'
import type { BarLayout } from '@/utils/layout'

/**
 * 画布绘制（T-S3-03，设计 §9.3.1）。
 *
 * <p>四层各自一套绘制函数，互不相干：**只重绘变化的那层**是分层 Canvas 的全部意义。
 * 鼠标移动只动交互层（≈1ms），不碰条层与依赖层（各 12ms）。
 *
 * <p>绘制函数只依赖一个窄接口 {@link Canvas2D}，不依赖真实的
 * {@code CanvasRenderingContext2D}：这样单测能塞一个计数用的假上下文，
 * 断言「某一层确实没被重绘」，而不是靠肉眼看截图。
 *
 * <p>条层的绘制在 {@code BarRenderer.ts}（六种视觉状态单独一个模块）。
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
  arc(x: number, y: number, radius: number, startAngle: number, endAngle: number): void
  fillStyle: string | CanvasGradient | CanvasPattern
  strokeStyle: string | CanvasGradient | CanvasPattern
  lineWidth: number
  font: string
  textBaseline: string
}

/** 配色集中在 color.ts：甘特上颜色的业务含义不能散在各处。 */
export { PALETTE } from '@/utils/color'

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

// 依赖层的折线路径与绘制已迁到 DependencyLayer.ts（T-S3-06）：
// 这里只留背景层与交互层，避免两套依赖线类型并存。

/**
 * 拖拽预览形状（T-S3-07）。
 *
 * <p>三种拖拽画法不同，所以不能只给一个矩形：
 * <ul>
 *   <li>TIME：虚线占位框，框的位置就是松手后条会变成的样子；</li>
 *   <li>STRUCTURE：高亮落点行，不画框——结构变更不动时间，画时间框会让人
 *       以为时间也变了；</li>
 *   <li>LINK：从依赖点拉出来的一条橡皮筋线。</li>
 * </ul>
 */
export interface DragPreviewShape {
  kind: 'TIME' | 'STRUCTURE' | 'LINK'
  /** 时间类：预览框横向位置与宽度（相对布局原点，未加 offsetX）。 */
  x: number
  width: number
  /** 时间类：行号。 */
  rowIndex: number
  /** 被拒时为真：画成灰色并带上原因。 */
  blocked?: boolean
  /** LINK：起点（布局坐标，不含 offsetX / scrollTop）。 */
  from?: { x: number; y: number }
  /** LINK：终点（画布坐标）。 */
  to?: { x: number; y: number }
  /** STRUCTURE：落点行号。 */
  dropRowIndex?: number | null
  /** 预览文字（如「工期 4 小时 → 6 小时」）。 */
  label?: string | null
}

/** 交互层参数。 */
export interface InteractionParams {
  width: number
  height: number
  /** 选中条（pk）。 */
  selectedPk: number | null
  /** 悬停条（pk）。 */
  hoverPk: number | null
  /** 拖拽预览。 */
  dragPreview: DragPreviewShape | null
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
    drawDragPreview(ctx, dragPreview, { width, height, scrollTop, rowHeight, offsetX })
  }
}

/** 拖拽预览的三种画法（T-S3-07）。 */
function drawDragPreview(ctx: Canvas2D, preview: DragPreviewShape,
                         geo: { width: number; height: number; scrollTop: number;
                                rowHeight: number; offsetX: number }): void {
  const color = preview.blocked ? PALETTE.blocked : PALETTE.selection

  if (preview.kind === 'LINK') {
    if (!preview.from || !preview.to) {
      return
    }
    ctx.save()
    ctx.strokeStyle = color
    ctx.lineWidth = 1.5
    ctx.setLineDash?.([4, 3])
    ctx.beginPath()
    ctx.moveTo(preview.from.x + geo.offsetX, preview.from.y - geo.scrollTop)
    ctx.lineTo(preview.to.x, preview.to.y)
    ctx.stroke()
    ctx.setLineDash?.([])
    // 终点小圆点：告诉用户「松在这里就建立了」
    ctx.fillStyle = color
    ctx.beginPath()
    ctx.arc(preview.to.x, preview.to.y, 3, 0, Math.PI * 2)
    ctx.fill()
    ctx.restore()
    return
  }

  if (preview.kind === 'STRUCTURE') {
    if (preview.dropRowIndex === null || preview.dropRowIndex === undefined) {
      return
    }
    // 落点行整行高亮：结构拖拽改的是层级，不是时间
    ctx.save()
    ctx.fillStyle = preview.blocked ? PALETTE.blockedFill : PALETTE.dropFill
    ctx.fillRect(geo.offsetX, preview.dropRowIndex * geo.rowHeight - geo.scrollTop,
      geo.width, geo.rowHeight)
    ctx.strokeStyle = color
    ctx.lineWidth = 1
    ctx.strokeRect(geo.offsetX, preview.dropRowIndex * geo.rowHeight - geo.scrollTop,
      geo.width, geo.rowHeight)
    ctx.restore()
    return
  }

  // TIME：虚线占位框——松手后条就是长这样
  ctx.save()
  ctx.strokeStyle = color
  ctx.lineWidth = 1.5
  ctx.setLineDash?.([4, 3])
  ctx.strokeRect(preview.x + geo.offsetX, preview.rowIndex * geo.rowHeight - geo.scrollTop,
    Math.max(2, preview.width), geo.rowHeight)
  ctx.setLineDash?.([])
  if (preview.blocked) {
    ctx.fillStyle = PALETTE.blockedFill
    ctx.fillRect(preview.x + geo.offsetX, preview.rowIndex * geo.rowHeight - geo.scrollTop,
      Math.max(2, preview.width), geo.rowHeight)
  }
  ctx.restore()
}
