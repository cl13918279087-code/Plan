import { describe, expect, it } from 'vitest'
import { drawBars, stateOf } from './BarRenderer'
import type { Canvas2D } from './draw'
import { PALETTE } from '@/utils/color'
import { computeLayout, type LayoutTask } from '@/utils/layout'

/**
 * 六种视觉状态的渲染验证（T-S3-05）。
 *
 * <p>怎么验「视觉状态与设计一致」？截图人眼看不了差异，颜色和形状却能断言：
 * 用一个**记录操作序列**的假画布，把 fillRect/fill 的调用与当时的颜色记下来，
 * 再逐条断言。六种状态各有各的形状与颜色，断言得了就说明画对了。
 */

/** 记录操作序列的假画布。 */
interface Op {
  op: string
  args: number[]
  fillStyle: string
  strokeStyle: string
}

function recordingContext(): { ctx: Canvas2D; ops: Op[] } {
  const ops: Op[] = []
  // 颜色要在设置时记住：fillRect 时读的是「当前颜色」
  let fill = ''
  let stroke = ''
  const ctx = {
    get fillStyle() { return fill },
    set fillStyle(v: string) { fill = v },
    get strokeStyle() { return stroke },
    set strokeStyle(v: string) { stroke = v },
    lineWidth: 1,
    font: '',
    textBaseline: 'middle',
    save() { ops.push({ op: 'save', args: [], fillStyle: '', strokeStyle: '' }) },
    restore() { ops.push({ op: 'restore', args: [], fillStyle: '', strokeStyle: '' }) },
    beginPath() { ops.push({ op: 'beginPath', args: [], fillStyle: '', strokeStyle: '' }) },
    closePath() { ops.push({ op: 'closePath', args: [], fillStyle: '', strokeStyle: '' }) },
    moveTo(x: number, y: number) {
      ops.push({ op: 'moveTo', args: [x, y], fillStyle: '', strokeStyle: '' })
    },
    lineTo(x: number, y: number) {
      ops.push({ op: 'lineTo', args: [x, y], fillStyle: '', strokeStyle: '' })
    },
    stroke() { ops.push({ op: 'stroke', args: [], fillStyle: '', strokeStyle: '' }) },
    fill() { ops.push({ op: 'fill', args: [], fillStyle: '', strokeStyle: '' }) },
    fillRect(x: number, y: number, w: number, h: number) {
      ops.push({ op: 'fillRect', args: [x, y, w, h], fillStyle: fill, strokeStyle: '' })
    },
    clearRect() { ops.push({ op: 'clearRect', args: [], fillStyle: '', strokeStyle: '' }) },
    fillText() { ops.push({ op: 'fillText', args: [], fillStyle: '', strokeStyle: '' }) },
    strokeRect(x: number, y: number, w: number, h: number) {
      ops.push({ op: 'strokeRect', args: [x, y, w, h], fillStyle: '', strokeStyle: stroke })
    },
    measureText(text: string) { return { width: text.length * 6 } },
    setLineDash() { /* 忽略 */ },
    translate() { /* 忽略 */ },
    setTransform() { /* 忽略 */ },
    arc() { ops.push({ op: 'arc', args: [], fillStyle: '', strokeStyle: '' }) },
  }
  return { ctx: ctx as unknown as Canvas2D, ops }
}

const BASE = Date.parse('2026-12-20T01:00:00Z')

function bar(overrides: Partial<LayoutTask>): LayoutTask {
  return {
    pk: 1,
    start: BASE,
    finish: BASE + 3600_000,
    isSummary: false,
    isMilestone: false,
    progress: 0,
    timeLocked: false,
    hasConflict: false,
    ...overrides,
  }
}

function render(task: LayoutTask): { ops: Op[] } {
  const layout = computeLayout({
    tasks: [task],
    rowHeight: 28,
    originTime: BASE - 3600_000,
    pixelsPerHour: 12,
  })
  const { ctx, ops } = recordingContext()
  drawBars(ctx, layout.bars, {
    width: 800,
    height: 400,
    scrollTop: 0,
    rowHeight: 28,
    startRow: 0,
    endRow: 0,
    offsetX: 0,
  })
  return { ops }
}

describe('任务条六种视觉状态', () => {
  it('普通任务条：主色矩形', () => {
    const { ops } = render(bar({}))
    const fills = ops.filter((o) => o.op === 'fillRect')
    expect(fills.length).toBe(1)
    expect(fills[0].fillStyle).toBe(PALETTE.bar)
    // 宽度 = 1 小时 × 12 像素/小时
    expect(fills[0].args[2]).toBe(12)
  })

  it('汇总任务条：深色（不是一份真实工作量）', () => {
    const { ops } = render(bar({ isSummary: true }))
    const fills = ops.filter((o) => o.op === 'fillRect')
    expect(fills[0].fillStyle).toBe(PALETTE.barSummary)
  })

  it('里程碑：菱形而不是矩形', () => {
    const { ops } = render(bar({ isMilestone: true }))
    expect(ops.filter((o) => o.op === 'fillRect').length).toBe(0)
    // 菱形 = 一个起点 + 三条边 + closePath 闭合
    expect(ops.filter((o) => o.op === 'moveTo').length).toBe(1)
    expect(ops.filter((o) => o.op === 'lineTo').length).toBe(3)
    expect(ops.filter((o) => o.op === 'closePath').length).toBe(1)
    expect(ops.filter((o) => o.op === 'fill').length).toBe(1)
  })

  it('进度：叠加一段浅色覆盖段，底色仍在', () => {
    const { ops } = render(bar({ progress: 50 }))
    const fills = ops.filter((o) => o.op === 'fillRect')
    expect(fills.length).toBe(2)
    expect(fills[0].fillStyle).toBe(PALETTE.bar)
    expect(fills[1].fillStyle).toBe(PALETTE.barProgress)
    // 覆盖段宽度是总宽的一半
    expect(fills[1].args[2]).toBe(fills[0].args[2] / 2)
  })

  it('锁定：琥珀色 + 锁标记（形状画，不依赖 emoji 字体）', () => {
    const { ops } = render(bar({ timeLocked: true }))
    const fills = ops.filter((o) => o.op === 'fillRect')
    expect(fills[0].fillStyle).toBe(PALETTE.barLocked)
    // 锁 = 一个锁体矩形 + 一段锁梁弧线
    expect(fills.length).toBe(2)
    expect(ops.filter((o) => o.op === 'arc').length).toBe(1)
  })

  it('冲突角标：右上角红色三角，而不是整条变红', () => {
    const { ops } = render(bar({ hasConflict: true }))
    // 条本身仍是主色
    const barFillOp = ops.find((o) => o.op === 'fillRect' && o.args[2] === 12)
    expect(barFillOp?.fillStyle).toBe(PALETTE.bar)
    // 角标是一个三角：两条边 + 填充，颜色是冲突红
    expect(ops.filter((o) => o.op === 'fill').length).toBe(1)
  })

  it('状态优先级：里程碑 > 锁定 > 汇总 > 普通', () => {
    expect(stateOf({
      pk: 1, x: 0, y: 0, width: 10, rowIndex: 0, start: 0, finish: 1,
      isSummary: true, isMilestone: true, progress: 0, timeLocked: true, hasConflict: false,
    })).toBe('milestone')
    expect(stateOf({
      pk: 1, x: 0, y: 0, width: 10, rowIndex: 0, start: 0, finish: 1,
      isSummary: true, isMilestone: false, progress: 0, timeLocked: true, hasConflict: false,
    })).toBe('locked')
    expect(stateOf({
      pk: 1, x: 0, y: 0, width: 10, rowIndex: 0, start: 0, finish: 1,
      isSummary: true, isMilestone: false, progress: 0, timeLocked: false, hasConflict: false,
    })).toBe('summary')
    expect(stateOf({
      pk: 1, x: 0, y: 0, width: 10, rowIndex: 0, start: 0, finish: 1,
      isSummary: false, isMilestone: false, progress: 0, timeLocked: false, hasConflict: false,
    })).toBe('normal')
  })

  it('关键路径任务：主色换关键红、宽度不变；优先级 里程碑 > 锁定 > 关键 > 汇总', () => {
    const { ops } = render(bar({ isCritical: true }))
    const fills = ops.filter((o) => o.op === 'fillRect')
    expect(fills.length).toBe(1)
    expect(fills[0].fillStyle).toBe(PALETTE.barCritical)
    expect(fills[0].fillStyle).not.toBe(PALETTE.bar)
    expect(fills[0].fillStyle).not.toBe(PALETTE.barMilestone)
    expect(fills[0].args[2]).toBe(12)

    // 进度覆盖在关键色之上，仍可分辨
    const progressed = render(bar({ isCritical: true, progress: 50 }))
    const pf = progressed.ops.filter((o) => o.op === 'fillRect')
    expect(pf[0].fillStyle).toBe(PALETTE.barCritical)
    expect(pf[1].fillStyle).toBe(PALETTE.barProgress)

    // 关键 + 汇总：关键优先（摘要被标关键时也得看得出）
    expect(stateOf({
      pk: 1, x: 0, y: 0, width: 10, rowIndex: 0, start: 0, finish: 1,
      isSummary: true, isMilestone: false, progress: 0, timeLocked: false,
      isCritical: true, hasConflict: false,
    })).toBe('critical')
    // 锁定优先于关键：锁定是「不能动」的操作语义
    expect(stateOf({
      pk: 1, x: 0, y: 0, width: 10, rowIndex: 0, start: 0, finish: 1,
      isSummary: false, isMilestone: false, progress: 0, timeLocked: true,
      isCritical: true, hasConflict: false,
    })).toBe('locked')
    // 里程碑优先于关键（菱形仍是里程碑红）
    expect(stateOf({
      pk: 1, x: 0, y: 0, width: 10, rowIndex: 0, start: 0, finish: 1,
      isSummary: false, isMilestone: true, progress: 0, timeLocked: false,
      isCritical: true, hasConflict: false,
    })).toBe('milestone')
  })

  it('isCritical 缺省（旧数据/未重算）按普通条画，不误标红', () => {
    const { ops } = render(bar({}))
    const fills = ops.filter((o) => o.op === 'fillRect')
    expect(fills[0].fillStyle).toBe(PALETTE.bar)
  })

  it('只画可见区间：区间外的条不出现在绘制序列里', () => {
    const tasks: LayoutTask[] = []
    for (let i = 0; i < 100; i++) {
      tasks.push(bar({ pk: i, start: BASE + i * 3600_000, finish: BASE + (i + 1) * 3600_000 }))
    }
    const layout = computeLayout({
      tasks, rowHeight: 28, originTime: BASE - 3600_000, pixelsPerHour: 12,
    })
    const { ctx, ops } = recordingContext()
    drawBars(ctx, layout.bars, {
      width: 800, height: 400, scrollTop: 0, rowHeight: 28,
      startRow: 0, endRow: 5, offsetX: 0,
    })
    expect(ops.filter((o) => o.op === 'fillRect').length).toBe(6)
  })
})

describe('链路高亮框（S-10c）', () => {
  function renderWith(tasks: LayoutTask[], highlight?: Set<number>): Op[] {
    const layout = computeLayout({
      tasks, rowHeight: 28, originTime: BASE - 3600_000, pixelsPerHour: 12,
    })
    const { ctx, ops } = recordingContext()
    drawBars(ctx, layout.bars, {
      width: 800, height: 400, scrollTop: 0, rowHeight: 28,
      startRow: 0, endRow: 5, offsetX: 0,
      ...(highlight ? { highlight } : {}),
    })
    return ops
  }

  it('只给高亮主键的条画框，其余不画', () => {
    const ops = renderWith([
      bar({ pk: 1 }),
      bar({ pk: 2, start: BASE + 2 * 3600_000, finish: BASE + 3 * 3600_000 }),
    ], new Set([2]))
    const rings = ops.filter((o) => o.op === 'strokeRect')
    expect(rings).toHaveLength(1)
    // 框比条宽 4 像素（左右各 2）
    const fills = ops.filter((o) => o.op === 'fillRect')
    expect(rings[0].args[2]).toBe(fills[1].args[2] + 4)
  })

  it('不传 highlight 时不画框：旧输出零变化', () => {
    const ops = renderWith([bar({ pk: 1 })])
    expect(ops.filter((o) => o.op === 'strokeRect')).toHaveLength(0)
  })

  it('空集合也不画框', () => {
    const ops = renderWith([bar({ pk: 1 })], new Set())
    expect(ops.filter((o) => o.op === 'strokeRect')).toHaveLength(0)
  })

  it('里程碑也能被框住（菱形外接方框，不重算几何）', () => {
    const ops = renderWith([bar({ pk: 1, isMilestone: true })], new Set([1]))
    const rings = ops.filter((o) => o.op === 'strokeRect')
    expect(rings).toHaveLength(1)
    expect(rings[0].args[2]).toBe(rings[0].args[3])
    // 里程碑本身仍是菱形（fill 一次）
    expect(ops.filter((o) => o.op === 'fill')).toHaveLength(1)
  })
})

describe('基线幽灵条（S-12）', () => {
  function renderGhost(tasks: LayoutTask[], ghosts: Map<number, { x: number; width: number }>): Op[] {
    const layout = computeLayout({
      tasks, rowHeight: 28, originTime: BASE - 3600_000, pixelsPerHour: 12,
    })
    const { ctx, ops } = recordingContext()
    drawBars(ctx, layout.bars, {
      width: 800, height: 400, scrollTop: 0, rowHeight: 28,
      startRow: 0, endRow: 5, offsetX: 0, ghosts,
    })
    return ops
  }

  it('不传 ghosts 时不画锤带：旧输出零变化', () => {
    const { ops } = render(bar({ pk: 1 }))
    expect(ops.filter((o) => o.fillStyle === PALETTE.ghostBar)).toHaveLength(0)
    expect(ops.filter((o) => o.strokeStyle === PALETTE.ghostStroke)).toHaveLength(0)
  })

  it('幽灵条画在行顶，当前条几何不变（两层同现）', () => {
    const ops = renderGhost([bar({ pk: 1 })], new Map([[1, { x: 6, width: 30 }]]))
    const ghost = ops.filter((o) => o.op === 'fillRect' && o.fillStyle === PALETTE.ghostBar)
    expect(ghost).toHaveLength(1)
    expect(ghost[0].args[1]).toBe(1)
    expect(ghost[0].args[2]).toBe(30)
    // 当前条仍在（普通色，宽度仍为 12px）
    const current = ops.filter((o) => o.op === 'fillRect' && o.fillStyle === PALETTE.bar)
    expect(current).toHaveLength(1)
    expect(current[0].args[2]).toBe(12)
    // 虚线描边只用于幽灵条
    expect(ops.filter((o) => o.op === 'strokeRect' && o.strokeStyle === PALETTE.ghostStroke))
      .toHaveLength(1)
  })

  it('只给有基线的主键画锤带；零工期里程碑也能画', () => {
    const ops = renderGhost(
      [bar({ pk: 1 }), bar({ pk: 2, start: BASE, finish: BASE, isMilestone: true })],
      new Map([[2, { x: 0, width: 4 }]]),
    )
    const ghost = ops.filter((o) => o.op === 'fillRect' && o.fillStyle === PALETTE.ghostBar)
    expect(ghost).toHaveLength(1)
    // 行 1 的 y = 28，锤带贴行顶
    expect(ghost[0].args[1]).toBe(29)
  })
})
