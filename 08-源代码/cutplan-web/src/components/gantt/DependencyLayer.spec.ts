import { describe, expect, it } from 'vitest'
import { buildDependencyPath, drawDependencies, MIN_GAP, type DependencyPath } from './DependencyLayer'
import type { Canvas2D } from './draw'
import { PALETTE } from '@/utils/color'

/**
 * 依赖线渲染验证（T-S3-06，验收：跨行跨列路径无重叠错位）。
 *
 * <p>「无重叠错位」拆成三条可断言的：
 * 竖直段必须落在出端与入端之间（线不能往回折）、
 * 水平段必须正好落在后继条的左边缘（不能差几个像素错位）、
 * 绕行时不能压在后继条上。
 */

/** 记录操作序列的假画布。 */
function recordingContext(): { ctx: Canvas2D; ops: Array<{ op: string; args: number[] }> } {
  const ops: Array<{ op: string; args: number[] }> = []
  const ctx = {
    fillStyle: '',
    strokeStyle: '',
    lineWidth: 1,
    font: '',
    textBaseline: 'middle',
    save() { /* 忽略 */ },
    restore() { /* 忽略 */ },
    beginPath() { ops.push({ op: 'beginPath', args: [] }) },
    closePath() { ops.push({ op: 'closePath', args: [] }) },
    moveTo(x: number, y: number) { ops.push({ op: 'moveTo', args: [x, y] }) },
    lineTo(x: number, y: number) { ops.push({ op: 'lineTo', args: [x, y] }) },
    stroke() { ops.push({ op: 'stroke', args: [] }) },
    fill() { ops.push({ op: 'fill', args: [] }) },
    fillRect() { /* 忽略 */ },
    clearRect() { ops.push({ op: 'clearRect', args: [] }) },
    fillText() { /* 忽略 */ },
    strokeRect() { /* 忽略 */ },
    measureText(text: string) { return { width: text.length * 6 } },
    setLineDash() { /* 忽略 */ },
    translate() { /* 忽略 */ },
    setTransform() { /* 忽略 */ },
    arc() { /* 忽略 */ },
  }
  return { ctx: ctx as unknown as Canvas2D, ops }
}

const ROW_HEIGHT = 28

describe('依赖线四类几何形态', () => {
  it('forward：后继在前置之后，标准 Z 形，箭头向右进后继左边', () => {
    const path = buildDependencyPath(
      { x: 0, width: 100, y: 14 },
      { x: 200, width: 100, y: 42 },
      ROW_HEIGHT)

    expect(path.shape).toBe('forward')
    expect(path.arrow).toBe('right')
    // 起点在前置条的右边缘
    expect(path.points[0][0]).toBe(100)
    // 终点正好落在后继条的左边缘（不差一个像素）
    expect(path.points[path.points.length - 1][0]).toBe(200)
    expect(path.points[path.points.length - 1][1]).toBe(42)
  })

  it('tight：空隙小于最小间距时竖直段贴着后继左边，不压在后继条上', () => {
    const path = buildDependencyPath(
      { x: 0, width: 100, y: 14 },
      { x: 104, width: 100, y: 42 },
      ROW_HEIGHT)

    expect(path.shape).toBe('tight')
    // 竖直段的 x 在出端与入端之间
    const verticalX = path.points[1][0]
    expect(verticalX).toBeGreaterThan(100)
    expect(verticalX).toBeLessThan(104)
    expect(path.arrow).toBe('right')
  })

  it('sameRow：同一行画直线，不画折线', () => {
    const path = buildDependencyPath(
      { x: 0, width: 100, y: 14 },
      { x: 200, width: 100, y: 14 },
      ROW_HEIGHT)

    expect(path.shape).toBe('sameRow')
    expect(path.points).toHaveLength(2)
    expect(path.arrow).toBe('right')
  })

  it('detour：后继开始早于前置完成（倒挂）时绕行，从下方进入', () => {
    const path = buildDependencyPath(
      { x: 200, width: 100, y: 42 },
      { x: 0, width: 100, y: 14 },
      ROW_HEIGHT)

    expect(path.shape).toBe('detour')
    expect(path.arrow).toBe('down')
    // 绕行点在后继的另一侧，不与条重叠
    const detourY = path.points[2][1]
    expect(detourY).toBeLessThan(14)
    expect(path.points[path.points.length - 1][1]).toBe(14)
  })

  it('forward：竖直段严格落在出端与入端之间，线不往回折', () => {
    const path = buildDependencyPath(
      { x: 0, width: 100, y: 14 },
      { x: 300, width: 100, y: 98 },
      ROW_HEIGHT)

    const xs = path.points.map((p) => p[0])
    for (let i = 1; i < xs.length; i++) {
      expect(xs[i]).toBeGreaterThanOrEqual(xs[i - 1])
    }
    // 竖直段的 x 与后继左边缘之间留够空隙（不压在后继条上）
    const verticalX = path.points[1][0]
    expect(300 - verticalX).toBeGreaterThanOrEqual(MIN_GAP)
  })
})

describe('依赖层绘制', () => {
  it('折线与箭头都画出来：一条 stroke + 每条依赖一个箭头填充', () => {
    const paths: DependencyPath[] = [
      buildDependencyPath({ x: 0, width: 100, y: 14 }, { x: 200, width: 100, y: 42 }, ROW_HEIGHT),
      buildDependencyPath({ x: 0, width: 100, y: 42 }, { x: 200, width: 100, y: 70 }, ROW_HEIGHT),
    ]
    const { ctx, ops } = recordingContext()

    drawDependencies(ctx, paths, { width: 800, height: 400, scrollTop: 0, offsetX: 0 })

    expect(ops.filter((o) => o.op === 'stroke').length).toBe(1)
    expect(ops.filter((o) => o.op === 'fill').length).toBe(2)
    // 两条依赖共 14 个绘图点：每条 = 折线（1 起点 + 3 折点）+ 箭头（1 起点 + 2 折点）
    expect(ops.filter((o) => o.op === 'moveTo' || o.op === 'lineTo').length).toBe(14)
  })

  it('滚动偏移与横向偏移都作用到画出的坐标上', () => {
    const path = buildDependencyPath(
      { x: 0, width: 100, y: 14 }, { x: 200, width: 100, y: 42 }, ROW_HEIGHT)
    const { ctx, ops } = recordingContext()

    drawDependencies(ctx, [path], { width: 800, height: 400, scrollTop: 10, offsetX: 320 })

    const move = ops.find((o) => o.op === 'moveTo')
    // 出端 x = 100 + 横向偏移 320；y = 14 - 滚动 10
    expect(move?.args[0]).toBe(420)
    expect(move?.args[1]).toBe(4)
  })

  it('前置已停用：线单独画成虚线并标「前置已停用」，活动线仍批量一次 stroke', () => {
    const active = buildDependencyPath(
      { x: 0, width: 100, y: 14 }, { x: 200, width: 100, y: 42 }, ROW_HEIGHT)
    const inactive: DependencyPath = {
      ...buildDependencyPath(
        { x: 0, width: 100, y: 42 }, { x: 200, width: 100, y: 70 }, ROW_HEIGHT),
      inactive: true,
    }
    const dashLog: number[][] = []
    const texts: string[] = []
    const ops: string[] = []
    const ctx = {
      fillStyle: '', strokeStyle: '', lineWidth: 1, font: '', textBaseline: 'middle',
      save() { /* 忽略 */ }, restore() { /* 忽略 */ },
      beginPath() { ops.push('beginPath') }, closePath() { /* 忽略 */ },
      moveTo() { ops.push('moveTo') }, lineTo() { ops.push('lineTo') },
      stroke() { ops.push('stroke') }, fill() { ops.push('fill') },
      fillRect() { /* 忽略 */ }, clearRect() { /* 忽略 */ },
      fillText(text: string) { texts.push(text) },
      strokeRect() { /* 忽略 */ },
      measureText(text: string) { return { width: text.length * 6 } },
      setLineDash(segments: number[]) { dashLog.push(segments) },
      translate() { /* 忽略 */ }, setTransform() { /* 忽略 */ }, arc() { /* 忽略 */ },
    } as unknown as Canvas2D

    drawDependencies(ctx, [active, inactive], { width: 800, height: 400, scrollTop: 0, offsetX: 0 })

    // 活动线 1 次批量 stroke + 停用线各自 1 次 stroke
    expect(ops.filter((op) => op === 'stroke')).toHaveLength(2)
    // 虚线只在画停用线时开、画完关掉（否则后面的箭头/其他线都变虚线）
    expect(dashLog).toEqual([[4, 3], []])
    expect(texts).toEqual(['前置已停用'])
  })

  it('全部活动：不调用 setLineDash、不标停用文字（旧输出不变）', () => {
    const path = buildDependencyPath(
      { x: 0, width: 100, y: 14 }, { x: 200, width: 100, y: 42 }, ROW_HEIGHT)
    let dashCalls = 0
    const texts: string[] = []
    const ctx = {
      fillStyle: '', strokeStyle: '', lineWidth: 1, font: '', textBaseline: 'middle',
      save() { /* 忽略 */ }, restore() { /* 忽略 */ },
      beginPath() { /* 忽略 */ }, closePath() { /* 忽略 */ },
      moveTo() { /* 忽略 */ }, lineTo() { /* 忽略 */ },
      stroke() { /* 忽略 */ }, fill() { /* 忽略 */ },
      fillRect() { /* 忽略 */ }, clearRect() { /* 忽略 */ },
      fillText(text: string) { texts.push(text) },
      strokeRect() { /* 忽略 */ },
      measureText(text: string) { return { width: text.length * 6 } },
      setLineDash() { dashCalls += 1 },
      translate() { /* 忽略 */ }, setTransform() { /* 忽略 */ }, arc() { /* 忽略 */ },
    } as unknown as Canvas2D

    drawDependencies(ctx, [path], { width: 800, height: 400, scrollTop: 0, offsetX: 0 })

    expect(dashCalls).toBe(0)
    expect(texts).toHaveLength(0)
  })
})

describe('关键依赖连线（4.13.3，S-30a2）', () => {
  /** 记录每次 stroke/fill 当时的颜色与线宽（属性在调用时读取，事后看 ctx 分不出来）。 */
  function styleContext(): {
    ctx: Canvas2D
    strokes: Array<{ color: string; width: number }>
    fills: string[]
  } {
    const strokes: Array<{ color: string; width: number }> = []
    const fills: string[] = []
    const ctx = {
      fillStyle: '',
      strokeStyle: '',
      lineWidth: 1,
      font: '',
      textBaseline: 'middle',
      save() { /* 忽略 */ },
      restore() { /* 忽略 */ },
      beginPath() { /* 忽略 */ },
      closePath() { /* 忽略 */ },
      moveTo() { /* 忽略 */ },
      lineTo() { /* 忽略 */ },
      stroke() { strokes.push({ color: String(ctx.strokeStyle), width: Number(ctx.lineWidth) }) },
      fill() { fills.push(String(ctx.fillStyle)) },
      fillRect() { /* 忽略 */ },
      clearRect() { /* 忽略 */ },
      fillText() { /* 忽略 */ },
      strokeRect() { /* 忽略 */ },
      measureText(t: string) { return { width: t.length * 6 } },
      setLineDash() { /* 忽略 */ },
      translate() { /* 忽略 */ },
      setTransform() { /* 忽略 */ },
      arc() { /* 忽略 */ },
    }
    return { ctx: ctx as unknown as Canvas2D, strokes, fills }
  }

  const normal = buildDependencyPath(
    { x: 0, width: 100, y: 14 }, { x: 200, width: 100, y: 42 }, ROW_HEIGHT)
  const critical: DependencyPath = {
    ...buildDependencyPath(
      { x: 0, width: 100, y: 42 }, { x: 200, width: 100, y: 70 }, ROW_HEIGHT),
    critical: true,
  }

  it('关键线用关键色且线宽 2，箭头同色；普通线仍是灰细', () => {
    const { ctx, strokes, fills } = styleContext()

    drawDependencies(ctx, [normal, critical], { width: 800, height: 400, scrollTop: 0, offsetX: 0 })

    expect(strokes).toContainEqual({ color: PALETTE.dependency, width: 1 })
    expect(strokes).toContainEqual({ color: PALETTE.dependencyCritical, width: 2 })
    // 两条依赖各一个箭头：一灰一红，数量相同
    expect(fills.filter((c) => c === PALETTE.dependency)).toHaveLength(1)
    expect(fills.filter((c) => c === PALETTE.dependencyCritical)).toHaveLength(1)
  })

  it('停用优先于关键：虚线灰线画，不出现红色描边', () => {
    const { ctx, strokes } = styleContext()
    const both: DependencyPath = { ...critical, inactive: true }

    drawDependencies(ctx, [both], { width: 800, height: 400, scrollTop: 0, offsetX: 0 })

    expect(strokes.every((s) => s.color === PALETTE.dependency)).toBe(true)
    expect(strokes.some((s) => s.width === 2)).toBe(false)
  })

  it('全是普通线时只 stroke 一次（性能与旧输出不变）', () => {
    const { ctx, strokes } = styleContext()

    drawDependencies(ctx, [normal, normal], { width: 800, height: 400, scrollTop: 0, offsetX: 0 })

    expect(strokes).toHaveLength(1)
  })
})
