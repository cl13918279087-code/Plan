import { describe, expect, it } from 'vitest'
import {
  findLinkDot,
  linkDotPosition,
  resolveDragTarget,
  resolveDropTarget,
  LINK_DOT_GAP,
  LINK_DOT_RADIUS,
} from './HitTester'
import { computeLayout, type LayoutTask } from '@/utils/layout'

/**
 * 命中测试验证（T-S3-07，设计 §9.3.3 + §9.4）。
 *
 * <p>盯的是**别抢命中**：依赖点离条右边缘只有几像素，
 * 判定顺序错了会出现「想拖条却建了依赖」或者「想建依赖却拖不动」。
 */

const ROW_HEIGHT = 28
const BASE = Date.parse('2026-12-20T00:00:00Z')
const PIXELS_PER_HOUR = 12

function makeTasks(count: number): LayoutTask[] {
  const tasks: LayoutTask[] = []
  for (let i = 0; i < count; i++) {
    tasks.push({
      pk: 1000 + i,
      start: BASE + i * 3600_000,
      finish: BASE + (i + 1) * 3600_000,
      isSummary: false,
      isMilestone: false,
      progress: 0,
      timeLocked: false,
      hasConflict: false,
    })
  }
  return tasks
}

function layoutOf(count: number) {
  return computeLayout({
    tasks: makeTasks(count),
    rowHeight: ROW_HEIGHT,
    originTime: BASE,
    pixelsPerHour: PIXELS_PER_HOUR,
  })
}

describe('依赖点', () => {
  it('位置在条右边缘外侧，不与条的命中带重叠', () => {
    const layout = layoutOf(3)
    const bar = layout.byPk.get(1000)!
    const dot = linkDotPosition(bar, ROW_HEIGHT)

    expect(dot.x).toBe(bar.x + bar.width + LINK_DOT_GAP)
    expect(dot.y).toBe(bar.y + ROW_HEIGHT / 2)
    // 与条右边缘的距离大于条的边缘命中带（4 像素），否则两个命中区会打架
    expect(dot.x - (bar.x + bar.width)).toBeGreaterThan(4)
  })

  it('点在依赖点上就命中依赖点', () => {
    const layout = layoutOf(3)
    const bar = layout.byPk.get(1000)!
    const dot = linkDotPosition(bar, ROW_HEIGHT)

    const hit = findLinkDot(dot.x, dot.y, layout, ROW_HEIGHT)
    expect(hit?.kind).toBe('link-dot')
    expect(hit?.pk).toBe(1000)
  })

  it('离依赖点太远不算命中', () => {
    const layout = layoutOf(3)
    const bar = layout.byPk.get(1000)!
    const dot = linkDotPosition(bar, ROW_HEIGHT)

    const hit = findLinkDot(dot.x + LINK_DOT_RADIUS + 3, dot.y, layout, ROW_HEIGHT)
    expect(hit).toBeNull()
  })

  it('依赖点优先于条：点在依赖点上不会被判成别处的条', () => {
    const layout = layoutOf(3)
    const first = layout.byPk.get(1000)!
    const dot = linkDotPosition(first, ROW_HEIGHT)

    // 第一条的依赖点可能落在第二条的左边附近：必须判成依赖点
    const target = resolveDragTarget(dot.x, dot.y, layout, ROW_HEIGHT, [1000, 1001, 1002])
    expect(target.kind).toBe('link-dot')
    expect(target.pk).toBe(1000)
  })
})

describe('条的三分法命中', () => {
  it('左沿 / 条身 / 右沿分别命中 START / BODY / END', () => {
    const layout = layoutOf(3)
    const bar = layout.byPk.get(1000)!
    const y = bar.y + ROW_HEIGHT / 2

    expect(resolveDragTarget(bar.x + 1, y, layout, ROW_HEIGHT, [1000, 1001, 1002]).edge)
      .toBe('START')
    expect(resolveDragTarget(bar.x + bar.width / 2, y, layout, ROW_HEIGHT,
      [1000, 1001, 1002]).edge).toBe('BODY')
    expect(resolveDragTarget(bar.x + bar.width - 1, y, layout, ROW_HEIGHT,
      [1000, 1001, 1002]).edge).toBe('END')
  })

  it('点在空白行上算命中这一行，不是命中条', () => {
    const layout = layoutOf(3)
    const bar = layout.byPk.get(1000)!

    const target = resolveDragTarget(bar.x - 50, bar.y + 5, layout, ROW_HEIGHT,
      [1000, 1001, 1002])
    expect(target.kind).toBe('row')
    expect(target.pk).toBe(1000)
  })
})

describe('结构拖拽落点', () => {
  it('落在条上：挂到那条任务下面', () => {
    const drop = resolveDropTarget(1000, { kind: 'bar', pk: 1002, edge: 'BODY' }, new Set())
    expect(drop).toEqual({ parentPk: 1002, sortNo: 1 })
  })

  it('落在空白行：挂到根下', () => {
    const drop = resolveDropTarget(1000, { kind: 'row', pk: 1002 }, new Set())
    expect(drop).toEqual({ parentPk: null, sortNo: 1 })
  })

  it('拖进自己的子树：拒绝（否则结构成环，服务端会拒 E30203）', () => {
    expect(resolveDropTarget(1000, { kind: 'bar', pk: 1001, edge: 'BODY' }, new Set([1001])))
      .toBeNull()
    expect(resolveDropTarget(1000, { kind: 'bar', pk: 1000, edge: 'BODY' }, new Set()))
      .toBeNull()
  })

  it('落在空白处（none）：不产生落点', () => {
    expect(resolveDropTarget(1000, { kind: 'none', pk: null }, new Set())).toBeNull()
  })
})
