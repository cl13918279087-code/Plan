import { PALETTE } from '@/utils/color'
import type { Canvas2D } from './draw'

/**
 * 依赖线渲染（T-S3-06）。
 *
 * <p>一期只有 FS 一种依赖类型（业务确认 2026-12-12），但**几何形态有四类**：
 * 后继在前置之后、后继紧跟前置、两者同行、以及后继开始早于前置完成（倒挂/重叠）。
 * 这四类必须分开画：后两种如果按标准 Z 形画，线会从任务条里穿过去，
 * 或者箭头指向条的内侧——用户看着别扭却说不清哪里不对。
 *
 * <p>路径的四种形态：
 * <pre>
 * forward（同列顺向）   ex ──┐          ┌──▶ 入端
 *                        │          │
 *                        └──────────┘
 *
 * tight（空隙过小）     ex ─┐  ┌──▶ 入端
 *                          └──┘
 *
 * sameRow（同行）       ex ──────────▶ 入端
 *
 * detour（倒挂/重叠）   ex ──┐
 *                          │      ┌──▶ 从下方进入（箭头向上）
 *                          └──────┘
 * </pre>
 */

/** 依赖线的几何形态。 */
export type DependencyShape = 'forward' | 'tight' | 'sameRow' | 'detour'

/** 箭头方向。 */
export type ArrowDirection = 'right' | 'left' | 'up' | 'down'

/** 一条依赖的折线路径。 */
export interface DependencyPath {
  fromPk: number
  toPk: number
  /** 折线点（像素坐标）。 */
  points: Array<[number, number]>
  /** 箭头方向。 */
  arrow: ArrowDirection
  /** 几何形态。 */
  shape: DependencyShape
  /**
   * 前置已停用（4.23）：线画成虚线并在旁边标「前置已停用」。
   *
   * <p>缺省/undefined 视为活动——所有旧调用与旧断言输出不变。
   */
  inactive?: boolean
  /**
   * 关键依赖（4.13.3）：两端都在关键路径上，线用关键色且加粗。
   *
   * <p>缺省/undefined 视为非关键——旧调用与旧断言输出不变。
   * 与 inactive 同时为真时停用优先（虚线灰线 + 标注，说明它已不再约束后继）。
   */
  critical?: boolean
}

/** 路径端点：一个任务条在某一行里的位置。 */
export interface PathEndpoint {
  /** 条左边（相对布局原点的横向像素）。 */
  x: number
  /** 条左边相对布局原点的横向像素（与 x 相同，此处仅为语义清晰）。 */
  width: number
  /** 行中心（相对布局原点的纵向像素）。 */
  y: number
}

/** 出端水平段长度（像素）：线不能贴着条的边缘，要留一点距离才看得出是连线。 */
export const STUB = 8

/** 后继左边与出端之间的最小空隙：小于它就换形态。 */
export const MIN_GAP = 16

/** 箭头边长（像素）。 */
export const ARROW_SIZE = 5

/**
 * 生成一条依赖的折线路径。
 *
 * @param from      前置条的位置
 * @param to        后继条的位置
 * @param rowHeight 行高（绕行时用它算绕多远）
 */
export function buildDependencyPath(from: PathEndpoint, to: PathEndpoint,
                                    rowHeight: number): DependencyPath {
  const exitX = from.x + from.width
  const exitY = from.y
  const entryX = to.x
  const entryY = to.y

  // 同行：直线连过去
  if (Math.abs(entryY - exitY) < 1) {
    return {
      fromPk: 0,
      toPk: 0,
      points: [[exitX, exitY], [entryX, entryY]],
      arrow: entryX >= exitX ? 'right' : 'left',
      shape: 'sameRow',
    }
  }

  // 倒挂/重叠：后继开始早于前置完成，线要绕到后继的另一侧再进入
  if (entryX < exitX) {
    const dir = entryY >= exitY ? 1 : -1
    const detourY = entryY + dir * (rowHeight / 2)
    const centerX = entryX + to.width / 2
    return {
      fromPk: 0,
      toPk: 0,
      points: [
        [exitX, exitY],
        [exitX + STUB, exitY],
        [exitX + STUB, detourY],
        [centerX, detourY],
        [centerX, entryY],
      ],
      arrow: dir === 1 ? 'up' : 'down',
      shape: 'detour',
    }
  }

  // 空隙过小：竖直段贴着后继左边，否则会压在后继条上
  if (entryX - exitX < MIN_GAP) {
    const stub = Math.max(2, (entryX - exitX) / 2)
    return {
      fromPk: 0,
      toPk: 0,
      points: [
        [exitX, exitY],
        [exitX + stub, exitY],
        [exitX + stub, entryY],
        [entryX, entryY],
      ],
      arrow: 'right',
      shape: 'tight',
    }
  }

  // 标准 Z 形
  return {
    fromPk: 0,
    toPk: 0,
    points: [
      [exitX, exitY],
      [exitX + STUB, exitY],
      [exitX + STUB, entryY],
      [entryX, entryY],
    ],
    arrow: 'right',
    shape: 'forward',
  }
}

/** 依赖层参数。 */
export interface DependenciesParams {
  width: number
  height: number
  /** 纵向滚动偏移。 */
  scrollTop: number
  /** 横向偏移。 */
  offsetX: number
}

/**
 * 画依赖层：折线 + 箭头。
 */
export function drawDependencies(ctx: Canvas2D, paths: DependencyPath[],
                                 params: DependenciesParams): void {
  const { width, height } = params
  ctx.clearRect(0, 0, width, height)

  // 四类分开：停用（虚线，优先级最高）> 关键（红粗）> 普通（灰细）
  const inactivePaths = paths.filter((p) => p.inactive === true)
  const activePaths = paths.filter((p) => p.inactive !== true)
  const criticalPaths = activePaths.filter((p) => p.critical === true)
  const normalPaths = activePaths.filter((p) => p.critical !== true)

  // 活动前置的线按类批量描边（每类一次 stroke，同旧输出）
  strokeBatch(ctx, normalPaths, params, PALETTE.dependency, 1)
  strokeBatch(ctx, criticalPaths, params, PALETTE.dependencyCritical, 2)

  // 前置已停用（4.23）：虚线单独画——每条的虚线样式一样，但必须各自 stroke 才能换 dash
  if (inactivePaths.length > 0) {
    drawInactivePaths(ctx, inactivePaths, params)
  }

  // 箭头单独画：填充三角与描边折线不是同一个操作；关键线箭头与线同色
  const normalArrowPaths = paths.filter(
    (p) => !(p.inactive !== true && p.critical === true))
  fillArrows(ctx, normalArrowPaths, params, PALETTE.dependency)
  fillArrows(ctx, criticalPaths, params, PALETTE.dependencyCritical)
}

/** 同一颜色与线宽的一批折线一次 stroke。 */
function strokeBatch(ctx: Canvas2D, paths: DependencyPath[], params: DependenciesParams,
                     color: string, lineWidth: number): void {
  if (paths.length === 0) {
    return
  }
  const { scrollTop, offsetX } = params
  ctx.strokeStyle = color
  ctx.lineWidth = lineWidth
  ctx.beginPath()
  for (const path of paths) {
    const points = path.points
    if (points.length === 0) {
      continue
    }
    ctx.moveTo(points[0][0] + offsetX, points[0][1] - scrollTop)
    for (let i = 1; i < points.length; i++) {
      ctx.lineTo(points[i][0] + offsetX, points[i][1] - scrollTop)
    }
  }
  ctx.stroke()
}

/** 一批路径的箭头（同一填充色）。 */
function fillArrows(ctx: Canvas2D, paths: DependencyPath[], params: DependenciesParams,
                    color: string): void {
  if (paths.length === 0) {
    return
  }
  const { scrollTop, offsetX } = params
  ctx.fillStyle = color
  for (const path of paths) {
    const points = path.points
    if (points.length < 2) {
      continue
    }
    const tip = points[points.length - 1]
    drawArrowHead(ctx, tip[0] + offsetX, tip[1] - scrollTop, path.arrow)
  }
}

/** 停用前置的线：虚线 + 首段中点上方标注「前置已停用」。 */
function drawInactivePaths(ctx: Canvas2D, paths: DependencyPath[],
                           params: DependenciesParams): void {
  const { scrollTop, offsetX } = params
  ctx.save()
  // 只有停用线时上面两类批量描边会跳过，颜色必须在这里自己设，不能靠前一步残留
  ctx.strokeStyle = PALETTE.dependency
  ctx.lineWidth = 1
  ctx.setLineDash?.([4, 3])
  for (const path of paths) {
    const points = path.points
    if (points.length === 0) {
      continue
    }
    ctx.beginPath()
    ctx.moveTo(points[0][0] + offsetX, points[0][1] - scrollTop)
    for (let i = 1; i < points.length; i++) {
      ctx.lineTo(points[i][0] + offsetX, points[i][1] - scrollTop)
    }
    ctx.stroke()
  }
  ctx.setLineDash?.([])
  // 提示只标在首段中点上方：标在每条折线拐点会压住线
  ctx.font = '11px sans-serif'
  ctx.textBaseline = 'bottom'
  for (const path of paths) {
    const points = path.points
    if (points.length < 2) {
      continue
    }
    const midX = (points[0][0] + points[1][0]) / 2 + offsetX
    const midY = (points[0][1] + points[1][1]) / 2 - scrollTop
    ctx.fillText('前置已停用', midX, midY - 2)
  }
  ctx.restore()
}

/** 在终点画一个箭头（方向由折线形态决定，不依赖最后一段的方向向量）。 */
function drawArrowHead(ctx: Canvas2D, tipX: number, tipY: number,
                       direction: ArrowDirection): void {
  ctx.beginPath()
  if (direction === 'right' || direction === 'left') {
    const sign = direction === 'right' ? 1 : -1
    ctx.moveTo(tipX, tipY)
    ctx.lineTo(tipX - sign * ARROW_SIZE, tipY - ARROW_SIZE / 2)
    ctx.lineTo(tipX - sign * ARROW_SIZE, tipY + ARROW_SIZE / 2)
  } else {
    const sign = direction === 'up' ? -1 : 1
    ctx.moveTo(tipX, tipY)
    ctx.lineTo(tipX - ARROW_SIZE / 2, tipY - sign * ARROW_SIZE)
    ctx.lineTo(tipX + ARROW_SIZE / 2, tipY - sign * ARROW_SIZE)
  }
  ctx.closePath()
  ctx.fill()
}
