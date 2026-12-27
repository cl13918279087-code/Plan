import { describe, expect, it } from 'vitest'
import {
  MAX_TICKS,
  buildTimeline,
  buildTimelineSvg,
  escapeXml,
  formatMarkerTime,
  timelineImageName,
  type TimelineSource,
} from '@/utils/timelineView'

/**
 * 时间线视图模型（S-22）。
 *
 * <p>钉住：只取里程碑与摘要阶段（叶子不上线）、百分比按全窗口、停用任务不上线、
 * 里程碑只有一端日期时窗口不被撑歪、刻度去重且不超过上限、SVG 转义。
 */

function t(pk: number, name: string, start: string | null, finish: string | null,
  extra: Partial<TimelineSource> = {}): TimelineSource {
  return {
    taskPk: pk, name, wbsCode: `${pk}`, isSummary: false, isMilestone: false,
    planStart: start, planFinish: finish, ...extra,
  }
}

describe('buildTimeline', () => {
  it('无带日期任务时为空态', () => {
    const m = buildTimeline([t(1, '无日期', null, null)])
    expect(m.empty).toBe(true)
    expect(m.phases).toHaveLength(0)
    expect(m.milestones).toHaveLength(0)
  })

  it('叶子任务不上线，只留摘要阶段与里程碑', () => {
    const m = buildTimeline([
      t(1, '阶段一', '2026-12-01T00:00:00+08:00', '2026-12-10T00:00:00+08:00', { isSummary: true }),
      t(2, '割接完成', '2026-12-10T00:00:00+08:00', '2026-12-10T00:00:00+08:00', { isMilestone: true }),
      t(3, '普通活', '2026-12-02T00:00:00+08:00', '2026-12-03T00:00:00+08:00'),
    ])
    expect(m.phases.map((p) => p.taskPk)).toEqual([1])
    expect(m.milestones.map((x) => x.taskPk)).toEqual([2])
  })

  it('百分比按全窗口：阶段起点 0、里程碑在中点', () => {
    const m = buildTimeline([
      t(1, '阶段', '2026-12-01T00:00:00+08:00', '2026-12-11T00:00:00+08:00', { isSummary: true }),
      t(2, '中点里程碑', '2026-12-06T00:00:00+08:00', '2026-12-06T00:00:00+08:00', { isMilestone: true }),
    ])
    expect(m.phases[0].leftPct).toBe(0)
    expect(m.phases[0].widthPct).toBe(100)
    expect(m.milestones[0].leftPct).toBe(50)
  })

  it('停用任务不上线（导线不算阶段）', () => {
    const m = buildTimeline([
      t(1, '阶段', '2026-12-01T00:00:00+08:00', '2026-12-11T00:00:00+08:00',
        { isSummary: true, active: false }),
      t(2, '里程碑', '2026-12-11T00:00:00+08:00', '2026-12-11T00:00:00+08:00',
        { isMilestone: true, active: false }),
    ])
    expect(m.phases).toHaveLength(0)
    expect(m.milestones).toHaveLength(0)
    // 窗口仍按全量算（停用不影响比例基准），不会变成空态
    expect(m.empty).toBe(false)
  })

  it('里程碑只有一端日期时窗口只按该时刻算，不撑歪', () => {
    const m = buildTimeline([
      t(1, '只有完成时间', null, '2026-12-05T00:00:00+08:00', { isMilestone: true }),
      t(2, '阶段', '2026-12-01T00:00:00+08:00', '2026-12-03T00:00:00+08:00', { isSummary: true }),
    ])
    expect(m.windowStart).toBe(Date.parse('2026-12-01T00:00:00+08:00'))
    expect(m.windowEnd).toBe(Date.parse('2026-12-05T00:00:00+08:00'))
    expect(m.milestones[0].leftPct).toBe(100)
  })

  it('阶段与里程碑均按左端升序，刻度不超过上限且去重', () => {
    const m = buildTimeline([
      t(1, '阶段B', '2026-12-05T00:00:00+08:00', '2026-12-09T00:00:00+08:00', { isSummary: true }),
      t(2, '阶段A', '2026-12-01T00:00:00+08:00', '2026-12-04T00:00:00+08:00', { isSummary: true }),
    ])
    expect(m.phases.map((p) => p.taskPk)).toEqual([2, 1])
    expect(m.ticks.length).toBeLessThanOrEqual(MAX_TICKS)
    const keys = m.ticks.map((x) => x.key)
    expect(new Set(keys).size).toBe(keys.length)
  })

  it('同一时刻的窗口（单点）不除零', () => {
    const m = buildTimeline([t(1, '唯一里程碑', '2026-12-09T10:00:00+08:00',
      '2026-12-09T10:00:00+08:00', { isMilestone: true })])
    expect(m.milestones[0].leftPct).toBe(0)
    expect(Number.isFinite(m.milestones[0].leftPct)).toBe(true)
  })
})

describe('formatMarkerTime', () => {
  it('按上海时区出 MM-DD HH:mm', () => {
    expect(formatMarkerTime(Date.parse('2026-12-01T09:05:00+08:00'))).toBe('12-01 09:05')
  })
})

describe('buildTimelineSvg', () => {
  it('生成带标题与转义文本的 SVG', () => {
    const m = buildTimeline([
      t(1, '阶段 <A&B>', '2026-12-01T00:00:00+08:00', '2026-12-05T00:00:00+08:00', { isSummary: true }),
      t(2, '里程碑', '2026-12-05T00:00:00+08:00', '2026-12-05T00:00:00+08:00', { isMilestone: true }),
    ])
    const svg = buildTimelineSvg(m, '投产时间线 "计划1"')
    expect(svg.startsWith('<svg')).toBe(true)
    expect(svg).toContain('&lt;A&amp;B&gt;')
    expect(svg).toContain('&quot;计划1&quot;')
    expect(svg).toContain('<polygon')
    expect(svg.trimEnd().endsWith('</svg>')).toBe(true)
  })

  it('空模型也能出图（不抛错）', () => {
    const svg = buildTimelineSvg(buildTimeline([]), '空')
    expect(svg).toContain('<svg')
  })
})

describe('escapeXml / timelineImageName', () => {
  it('五个字符都转义', () => {
    expect(escapeXml(`&<>"'`)).toBe('&amp;&lt;&gt;&quot;&apos;')
  })

  it('文件名含计划号与时间戳', () => {
    const name = timelineImageName('7', Date.parse('2026-12-27T19:05:00+08:00'))
    expect(name).toBe('timeline-plan7-20261227-1905.png')
  })
})