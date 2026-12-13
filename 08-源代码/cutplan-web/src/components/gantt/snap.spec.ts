import { describe, expect, it } from 'vitest'
import { createSnapTime, snapConfigFor, snapToGrid } from './snap'
import { zoneOffsetMs } from '@/utils/time'

const MIN = 60_000
const HOUR = 60 * MIN

/** 2026-12-20T00:00:00+08:00 的 epoch。 */
const T0 = Date.UTC(2026, 11, 19, 16, 0, 0)

describe('snapToGrid', () => {
  it('L5 档位吸附到 15 分钟', () => {
    const t = T0 + 7 * MIN
    expect(snapToGrid(t, { snapMinutes: 15 })).toBe(T0)
    expect(snapToGrid(T0 + 8 * MIN, { snapMinutes: 15 })).toBe(T0 + 15 * MIN)
  })

  it('L4 档位吸附到 1 小时', () => {
    expect(snapToGrid(T0 + 29 * MIN, { snapMinutes: 60, utcOffsetMinutes: 480 }))
      .toBe(T0)
    expect(snapToGrid(T0 + 31 * MIN, { snapMinutes: 60, utcOffsetMinutes: 480 }))
      .toBe(T0 + HOUR)
  })

  it('Alt 精确模式（enabled=false）不吸附，保留分钟级', () => {
    const t = T0 + 7 * MIN + 23_000
    expect(snapToGrid(t, { snapMinutes: 15, enabled: false })).toBe(t)
  })

  it('snapMinutes ≤ 0 视为不吸附（档位没配吸附时不能崩）', () => {
    const t = T0 + 7 * MIN
    expect(snapToGrid(t, { snapMinutes: 0 })).toBe(t)
    expect(snapToGrid(t, { snapMinutes: -15 })).toBe(t)
  })

  it('带时区偏移时对齐到本地整点，而不是 UTC 整点', () => {
    // +08:00 的 00:00 即 UTC 前一天 16:00；若按 UTC 取整会算到 08:00
    const t = T0 + 20 * MIN
    const snapped = snapToGrid(t, { snapMinutes: 60, utcOffsetMinutes: 480 })
    expect(snapped).toBe(T0)
    const localHour = new Date(snapped).getUTCHours()
    // T0 在 UTC 是 16 点，本地是 0 点：证明对齐的是本地时间轴
    expect(localHour).toBe(16)
  })

  it('负方向也对称吸附（往左拖与往右拖的手感必须一致）', () => {
    expect(snapToGrid(T0 - 7 * MIN, { snapMinutes: 15 })).toBe(T0)
    expect(snapToGrid(T0 - 8 * MIN, { snapMinutes: 15 })).toBe(T0 - 15 * MIN)
  })
})

describe('createSnapTime', () => {
  it('每次调用都重读配置：档位在拖拽中切换后粒度跟着变', () => {
    let snapMinutes = 15
    const snap = createSnapTime(() => ({ snapMinutes }))
    expect(snap(T0 + 8 * MIN)).toBe(T0 + 15 * MIN)

    snapMinutes = 60
    expect(snap(T0 + 40 * MIN)).toBe(T0 + HOUR)
  })
})

describe('snapConfigFor', () => {
  it('按住 Alt 关闭吸附，松开恢复', () => {
    expect(snapConfigFor(15, 480, true).enabled).toBe(false)
    expect(snapConfigFor(15, 480, false).enabled).toBe(true)
  })
})

describe('与 zoneOffsetMs 配合（真正接进画布时的用法）', () => {
  it('Asia/Shanghai 偏移 480 分钟，吸附后落在本地整点', () => {
    const offsetMinutes = zoneOffsetMs(T0, 'Asia/Shanghai') / MIN
    expect(offsetMinutes).toBe(480)
    expect(snapToGrid(T0 + 20 * MIN, { snapMinutes: 60, utcOffsetMinutes: offsetMinutes }))
      .toBe(T0)
  })

  it('半小时时区（Asia/Kolkata）偏移 330 分钟，不能被取整吃掉 30 分钟', () => {
    expect(zoneOffsetMs(T0, 'Asia/Kolkata') / MIN).toBe(330)
  })
})