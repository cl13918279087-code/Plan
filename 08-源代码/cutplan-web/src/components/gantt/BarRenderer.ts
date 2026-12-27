import { barFill, PALETTE, type BarState } from '@/utils/color'
import { MILESTONE_SIZE, type BarLayout } from '@/utils/layout'
import type { Canvas2D } from './draw'

/**
 * 任务条渲染（T-S3-05）。
 *
 * <p>六种视觉状态：普通 / 汇总 / 里程碑 / 进度 / 锁定 / 冲突角标。
 * 每一种都不是纯装饰——它们回答的是现场每天都要问的问题：
 * 「这条是汇总还是真活？」「进度到哪了？」「这条能拖吗？」「这条是不是有问题？」
 *
 * <p>条画在 Canvas 上而不是 DOM 里（设计 §9.3.1 的分层 Canvas）：
 * 5000 个条就是 5000 个 DOM 节点，滚动时浏览器每帧都要重排它们。
 * 所以本模块是纯绘制代码，不含任何组件逻辑。
 */

/** 条层参数。 */
export interface BarsParams {
  width: number
  height: number
  /** 纵向滚动偏移（像素）。 */
  scrollTop: number
  rowHeight: number
  /** 可见区的起始行索引（含预渲染）。 */
  startRow: number
  /** 可见区的结束行索引（含预渲染）。 */
  endRow: number
  /** 横向偏移（把布局原点挪到视窗，并让出左侧行号列）。 */
  offsetX: number
  /**
   * 需要加框高亮的主键（4.16 链路高亮）。
   *
   * <p>缺省/空集即不画框：不传时输出与原来完全一致，旧截图与旧断言不受影响。
   */
  highlight?: ReadonlySet<number>
  /**
   * 基线幽灵条（4.18，S-12）：按任务主键给基线窗口的横向几何（与 bar.x/width 同一坐标系）。
   *
   * <p>缺省/空即不画，输出与原来完全一致。
   */
  ghosts?: ReadonlyMap<number, { x: number; width: number }>
}

/** 条的最大高度（像素）：再高就压过行距，看起来像一块色斑。 */
const MAX_BAR_HEIGHT = 14

/** 冲突角标边长（像素）。 */
const BADGE_SIZE = 7

/**
 * 画条层。
 *
 * <p>只画可见区间内的行：5000 行全量重绘是 12ms，而可见的三十几行不到 1ms。
 */
export function drawBars(ctx: Canvas2D, bars: BarLayout[], params: BarsParams): void {
  const { width, height, scrollTop, rowHeight, startRow, endRow, offsetX } = params
  ctx.clearRect(0, 0, width, height)
  ctx.textBaseline = 'middle'

  for (const bar of bars) {
    if (bar.rowIndex < startRow || bar.rowIndex > endRow) {
      continue
    }
    const y = bar.y - scrollTop
    const state = stateOf(bar)
    const lit = params.highlight?.has(bar.pk) === true

    // 基线幽灵条：贴在同行的顶部画一条半透明窄带，虚线描边。
    // 放在里程碑分支之前：零工期里程碑的基线也得看得见。
    // 不改当前条的几何：改了会让六种状态的既有截图/断言全部位移，
    // 而且「当前条被压矮」这件事本身没有任何数据含义。
    const ghost = params.ghosts?.get(bar.pk)
    if (ghost) {
      const ghostHeight = Math.max(3, Math.min(5, rowHeight - 16))
      const ghostTop = y + 1
      ctx.fillStyle = PALETTE.ghostBar
      ctx.fillRect(ghost.x + offsetX, ghostTop, ghost.width, ghostHeight)
      ctx.strokeStyle = PALETTE.ghostStroke
      ctx.lineWidth = 1
      ctx.setLineDash?.([3, 2])
      ctx.strokeRect(ghost.x + offsetX, ghostTop, ghost.width, ghostHeight)
      ctx.setLineDash?.([])
    }
    if (state === 'milestone') {
      drawMilestone(ctx, bar.x + offsetX, y + rowHeight / 2)
      if (bar.hasConflict) {
        drawConflictBadge(ctx, bar.x + offsetX, y)
      }
      if (lit) {
        // 里程碑是菱形：按菱形外接方框加 2px 余量，不重算菱形几何
        drawChainRing(ctx, bar.x + offsetX - MILESTONE_SIZE - 2,
          y + rowHeight / 2 - MILESTONE_SIZE - 2,
          (MILESTONE_SIZE + 2) * 2, (MILESTONE_SIZE + 2) * 2)
      }
      continue
    }
    const barHeight = Math.max(6, Math.min(MAX_BAR_HEIGHT, rowHeight - 12))
    const top = y + (rowHeight - barHeight) / 2
    const left = bar.x + offsetX

    ctx.fillStyle = barFill(state)
    ctx.fillRect(left, top, bar.width, barHeight)

    // 进度：覆盖段用浅色叠加，深色底仍能看出总长度
    if (bar.progress > 0 && bar.progress < 100) {
      ctx.fillStyle = PALETTE.barProgress
      ctx.fillRect(left, top, (bar.width * bar.progress) / 100, barHeight)
    }

    if (state === 'locked') {
      drawLockMark(ctx, left + bar.width - 9, top + 1)
    }
    if (bar.hasConflict) {
      drawConflictBadge(ctx, left, top)
    }
    if (lit) {
      drawChainRing(ctx, left - 2, top - 2, bar.width + 4, barHeight + 4)
    }
  }
}

/**
 * 链路高亮框（4.16）：条外面套一个橙框。
 *
 * <p>不换条的填充色：填充色已经被「汇总/锁定/里程碑」占满，再挤一个语义进去
 * 用户就分不清「这条是锁定的」还是「这条在链上」。
 */
function drawChainRing(ctx: Canvas2D, x: number, y: number, w: number, h: number): void {
  ctx.strokeStyle = PALETTE.selection
  ctx.lineWidth = 2
  ctx.strokeRect(x, y, w, h)
}

/** 条的状态判定：里程碑 > 锁定 > 关键 > 汇总 > 普通。 */
export function stateOf(bar: BarLayout): BarState {
  if (bar.isMilestone) {
    return 'milestone'
  }
  if (bar.timeLocked) {
    return 'locked'
  }
  if (bar.isCritical === true) {
    return 'critical'
  }
  if (bar.isSummary) {
    return 'summary'
  }
  return 'normal'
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

/**
 * 锁定标记：一把小锁。
 *
 * <p>用形状画而不是文字：Canvas 里的 emoji 依赖系统字体，
 * 换台机器就可能画成方框或空白。
 */
function drawLockMark(ctx: Canvas2D, x: number, y: number): void {
  ctx.fillStyle = PALETTE.lockMark
  ctx.fillRect(x, y + 3, 7, 5)
  ctx.strokeStyle = PALETTE.lockMark
  ctx.lineWidth = 1.2
  ctx.beginPath()
  ctx.arc(x + 3.5, y + 3, 2.2, Math.PI, 0)
  ctx.stroke()
}

/**
 * 冲突角标：条右上角的红色三角。
 *
 * <p>用角标而不是整条变色：整条变红会让人以为「这条要重做」，
 * 而设计 §5.4.5 的冲突语义是「锁定节点被上游挤掉了，需要人看一眼」，
 * 任务本身没坏。
 */
function drawConflictBadge(ctx: Canvas2D, left: number, top: number): void {
  ctx.fillStyle = PALETTE.conflict
  ctx.beginPath()
  ctx.moveTo(left + 0, top)
  ctx.lineTo(left + BADGE_SIZE, top)
  ctx.lineTo(left, top + BADGE_SIZE)
  ctx.closePath()
  ctx.fill()
}
