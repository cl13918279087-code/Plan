import { edgeOf, hitTest, type BarLayout, type LayoutResult } from '@/utils/layout'

/**
 * 甘特命中测试（T-S3-07，设计 §9.3.3 + §9.4）。
 *
 * <p>为什么要单独一个 HitTester，而不是直接把 {@code layout.hitTest} 拿来用：
 * 拖拽状态机要判断的不止「点在不在条上」，还要判断
 * <ul>
 *   <li>点的是不是**依赖点**（条右端那个小圆点）——那是「建依赖」的起点，
 *       和「拖条」是两种意图，判定错了用户想建依赖却把任务挪了；</li>
 *   <li>结构拖拽的**落点**能不能作为新父节点——把任务拖进自己的子树里，
 *       服务端会拒（E30203），但界面上先拦一道更省事。</li>
 * </ul>
 */

/** 依赖点半径（像素）。 */
export const LINK_DOT_RADIUS = 4

/** 依赖点相对任务条右边缘的间距（像素）。 */
export const LINK_DOT_GAP = 8

/** 命中结果的种类。 */
export type DragTargetKind = 'bar' | 'row' | 'link-dot' | 'none'

/** 一次拖拽起点的判定结果。 */
export interface DragTarget {
  kind: DragTargetKind
  /** 命中的任务主键。 */
  pk: number | null
  /** 落在条上的哪一段（START/END/BODY）。 */
  edge?: 'START' | 'END' | 'BODY'
  /** 依赖点的坐标（像素，相对时间区左边缘）。 */
  dotX?: number
  dotY?: number
}

/**
 * 判断依赖点的位置。
 *
 * <p>依赖点画在任务条右端外侧：条本身已经占了右边缘，
 * 点画在条上会抢走「拖右边缘改工期」的命中，所以留一点间距。
 *
 * @param bar 条的布局
 * @param rowHeight 行高（算条的中心线用）
 */
export function linkDotPosition(bar: BarLayout, rowHeight: number): { x: number; y: number } {
  return {
    x: bar.x + bar.width + LINK_DOT_GAP,
    y: bar.y + rowHeight / 2,
  }
}

/**
 * 判定鼠标位置是不是落在某个依赖点上。
 *
 * @param x 相对时间区左边缘的横向像素
 * @param y 相对行区顶部的纵向像素（含滚动偏移）
 * @param layout 当前布局
 * @param rowHeight 行高
 */
export function findLinkDot(x: number, y: number, layout: LayoutResult,
                            rowHeight: number): DragTarget | null {
  for (const bar of layout.bars) {
    const dot = linkDotPosition(bar, rowHeight)
    const dx = x - dot.x
    const dy = y - dot.y
    if (dx * dx + dy * dy <= LINK_DOT_RADIUS * LINK_DOT_RADIUS) {
      return { kind: 'link-dot', pk: bar.pk, dotX: dot.x, dotY: dot.y }
    }
  }
  return null
}

/**
 * 判定一次鼠标按下的拖拽目标。
 *
 * <p>顺序有讲究：**先判依赖点，再判条**。依赖点离条右边缘 8 像素，
 * 而条的命中带只有 4 像素，两者不重叠，但依赖点会落在**后一条**的左边缘附近——
 * 先判条的话，拖后一条时会在它左边的依赖点上误判成「建依赖」。
 */
export function resolveDragTarget(x: number, y: number, layout: LayoutResult,
                                  rowHeight: number, visiblePks: number[]): DragTarget {
  const dot = findLinkDot(x, y, layout, rowHeight)
  if (dot) {
    return dot
  }
  const hit = hitTest(x, y, rowHeight, visiblePks, layout.byPk)
  if (hit.type === 'bar' && hit.pk !== null) {
    const edge = hit.edge ?? edgeOf(x, layout.byPk.get(hit.pk) as BarLayout)
    return { kind: 'bar', pk: hit.pk, edge }
  }
  if (hit.type === 'row') {
    return { kind: 'row', pk: hit.pk }
  }
  return { kind: 'none', pk: null }
}

/**
 * 结构拖拽的落点解析。
 *
 * <p>规则：
 * <ul>
 *   <li>落在某条**条上** → 把被拖任务挂到那条任务下面；</li>
 *   <li>落在空白行 → 挂到根下（顶级）；</li>
 *   <li>落点是自己或自己的子孙 → 拒绝（挂到自己下面会成环，E30203）。</li>
 * </ul>
 *
 * @param draggedPk 被拖的任务主键
 * @param descendants 被拖任务的后代主键集合（自己也不在里面）
 */
export function resolveDropTarget(draggedPk: number, target: DragTarget,
                                  descendants: Set<number>): { parentPk: number | null;
                                                        sortNo: number } | null {
  if (target.kind === 'none') {
    return null
  }
  if (target.kind === 'bar' && target.pk !== null) {
    if (target.pk === draggedPk || descendants.has(target.pk)) {
      // 拖进自己的子树：结构上会成环，服务端会拒（E30203），这里先拦一道
      return null
    }
    return { parentPk: target.pk, sortNo: 1 }
  }
  // 空白行：挂到根下，序号由落点行决定
  return { parentPk: null, sortNo: 1 }
}
