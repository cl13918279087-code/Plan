import { describe, expect, it } from 'vitest'
import { computeLayout, type LayoutTask } from '@/utils/layout'
import { drawBars } from '@/components/gantt/BarRenderer'
import { drawBackground } from '@/components/gantt/draw'
import { buildDependencyPath, drawDependencies } from '@/components/gantt/DependencyLayer'

/**
 * T-S3-12：性能预算回归（设计 §9.7）。
 *
 * <p>这里跑的是**真实的热路径代码**（布局、条层绘制、依赖层绘制），只是把 Canvas
 * 换成记账用的假对象。真浏览器里的 rAF 帧率没法在 Node 里测，但「一帧要画多久」
 * 这个决定性指标可以测——帧预算 20ms 对应 50fps，画不满 20ms 才可能跑到 50fps。
 *
 * <p>阈值故意留了余量（测出来通常是阈值的 1/5 左右）：CI 机器性能参差不齐，
 * 卡着阈值断言只会收获随机红灯，而这种红灯会被人加 `skip` 掉，最后等于没有度量。
 */

const ROW_HEIGHT = 32
const VIEW_WIDTH = 1400
const VIEW_HEIGHT = 900
const PIXELS_PER_HOUR = 40
const ORIGIN = Date.parse('2026-12-01T00:00:00+08:00')

/** 造 N 个任务：每 10 个里 1 个汇总、1 个里程碑，其余普通任务。 */
function makeTasks(n: number): LayoutTask[] {
  return Array.from({ length: n }, (_, i) => {
    const start = ORIGIN + i * 3_600_000
    return {
      pk: i + 1,
      start,
      finish: start + (i % 7 + 1) * 8 * 3_600_000,
      isSummary: i % 10 === 0,
      isMilestone: i % 10 === 5,
      progress: i % 100,
      timeLocked: i % 13 === 0,
      hasConflict: i % 17 === 0
    }
  })
}

/** 记账用 2D 上下文：只数调用次数，不做任何绘制。 */
function fakeCtx() {
  const calls = { fillRect: 0, stroke: 0, fillText: 0, moveTo: 0, lineTo: 0, arc: 0 }
  const ctx = {
    canvas: { width: VIEW_WIDTH, height: VIEW_HEIGHT },
    fillStyle: '',
    strokeStyle: '',
    lineWidth: 1,
    font: '',
    textBaseline: 'middle',
    textAlign: 'left',
    globalAlpha: 1,
    clearRect: () => undefined,
    fillRect: () => {
      calls.fillRect += 1
    },
    strokeRect: () => undefined,
    beginPath: () => undefined,
    closePath: () => undefined,
    moveTo: () => {
      calls.moveTo += 1
    },
    lineTo: () => {
      calls.lineTo += 1
    },
    stroke: () => {
      calls.stroke += 1
    },
    fill: () => undefined,
    arc: () => {
      calls.arc += 1
    },
    fillText: () => {
      calls.fillText += 1
    },
    save: () => undefined,
    restore: () => undefined,
    translate: () => undefined,
    setTransform: () => undefined,
    setLineDash: () => undefined,
    measureText: () => ({ width: 40 })
  }
  return { ctx, calls }
}

/** 跑 ms 毫秒或 count 次，返回单帧平均耗时。 */
function timeIt(fn: () => void, count: number): number {
  // 预热：第一遍有 JIT 编译与缓存未命中，计进去会把结果放大好几倍
  fn()
  const started = performance.now()
  for (let i = 0; i < count; i++) {
    fn()
  }
  return (performance.now() - started) / count
}

describe('甘特性能预算（设计 §9.7）', () => {
  it('1000 任务布局 ≤ 3s（实测通常 < 10ms）', () => {
    const tasks = makeTasks(1000)
    const started = performance.now()
    const result = computeLayout({
      tasks,
      rowHeight: ROW_HEIGHT,
      originTime: ORIGIN,
      pixelsPerHour: PIXELS_PER_HOUR
    })
    const elapsed = performance.now() - started

    expect(result.bars).toHaveLength(1000)
    expect(result.totalHeight).toBe(1000 * ROW_HEIGHT)
    expect(elapsed).toBeLessThan(3000)
    console.log(`[perf] 1000 任务布局：${elapsed.toFixed(1)}ms`)
  })

  it('5000 条布局 ≤ 300ms（设计要求的 Worker 场景）', () => {
    const tasks = makeTasks(5000)
    const elapsed = timeIt(
      () =>
        computeLayout({
          tasks,
          rowHeight: ROW_HEIGHT,
          originTime: ORIGIN,
          pixelsPerHour: PIXELS_PER_HOUR
        }),
      3
    )
    expect(elapsed).toBeLessThan(300)
    console.log(`[perf] 5000 条布局：${elapsed.toFixed(1)}ms`)
  })

  it('一帧绘制（背景 + 可见条 + 依赖线）≤ 20ms，即 ≥ 50fps 的帧预算', () => {
    const tasks = makeTasks(5000)
    const layout = computeLayout({
      tasks,
      rowHeight: ROW_HEIGHT,
      originTime: ORIGIN,
      pixelsPerHour: PIXELS_PER_HOUR
    })
    // 视窗只能容纳约 28 行：一次全画 5000 条就不是虚拟滚动了
    const startRow = 1000
    const endRow = startRow + Math.ceil(VIEW_HEIGHT / ROW_HEIGHT)

    const paths = layout.bars
      .filter((bar) => bar.rowIndex >= startRow && bar.rowIndex <= endRow)
      .slice(0, 20)
      .map((bar, i) => buildDependencyPath(layout.bars[i], bar, ROW_HEIGHT))

    const { ctx } = fakeCtx()
    const frame = () => {
      drawBackground(ctx, {
        width: VIEW_WIDTH,
        height: VIEW_HEIGHT,
        viewStart: ORIGIN + startRow * 3_600_000,
        pixelsPerHour: PIXELS_PER_HOUR,
        majorStepHours: 24,
        minorStepHours: 1,
        nonWorkingRanges: [],
        today: ORIGIN
      })
      drawBars(ctx, layout.bars, {
        width: VIEW_WIDTH,
        height: VIEW_HEIGHT,
        scrollTop: startRow * ROW_HEIGHT,
        rowHeight: ROW_HEIGHT,
        startRow,
        endRow,
        offsetX: 0
      })
      drawDependencies(ctx, paths, {
        width: VIEW_WIDTH,
        height: VIEW_HEIGHT,
        scrollTop: startRow * ROW_HEIGHT,
        offsetX: 0
      })
    }
    const perFrame = timeIt(frame, 30)

    expect(perFrame).toBeLessThan(20)
    console.log(`[perf] 单帧绘制：${perFrame.toFixed(2)}ms（≈ ${Math.round(1000 / perFrame)}fps 上限）`)
  })

  it('只画可见行：5000 行时 fillRect 次数与总行数无关', () => {
    const tasks = makeTasks(5000)
    const layout = computeLayout({
      tasks,
      rowHeight: ROW_HEIGHT,
      originTime: ORIGIN,
      pixelsPerHour: PIXELS_PER_HOUR
    })
    const visibleRows = Math.ceil(VIEW_HEIGHT / ROW_HEIGHT)

    const small = fakeCtx()
    drawBars(small.ctx, layout.bars, {
      width: VIEW_WIDTH,
      height: VIEW_HEIGHT,
      scrollTop: 0,
      rowHeight: ROW_HEIGHT,
      startRow: 0,
      endRow: visibleRows,
      offsetX: 0
    })

    // 每根可见条最多若干次 fillRect，绝不该出现「每行一次」的规模
    expect(small.calls.fillRect).toBeLessThan(visibleRows * 10)
    console.log(`[perf] 可见 ${visibleRows} 行：fillRect ${small.calls.fillRect} 次`)
  })
})
