import { describe, expect, it } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useGanttStore } from '@/stores/ganttStore'
import {
  generateTicks, keepCenterTime, SCALES, SCALE_LABEL, SCALE_ORDER, scaleLabel, snapToMinutes, zonedParts,
  startOfZonedDay, startOfZonedWeek, startOfZonedMonth,
} from '@/utils/time'

/**
 * 五档时间刻度验证（T-S3-04，验收：五档切换中心时间不漂移）。
 *
 * <p>刻度的正确性不看「看起来对不对」，看三条硬约束：
 * 刻度落在真实的日历边界上（L2 的周标签必须落在周一）、
 * 边界按计划时区算（不是浏览器时区）、切换档位时视窗中心不动。
 */

const TZ = 'Asia/Shanghai'

/** 2026-12-20（周日）00:00 上海时间。 */
const DAY_START = Date.parse('2026-12-20T00:00:00+08:00')

describe('五档刻度配置', () => {
  it('五档参数与设计 §9.3.2 一致', () => {
    expect(SCALES.L1.pixelsPerHour).toBe(0.5)
    expect(SCALES.L1.spanHours).toBe(24 * 180)
    expect(SCALES.L2.pixelsPerHour).toBe(3)
    expect(SCALES.L2.spanHours).toBe(24 * 42)
    expect(SCALES.L3.pixelsPerHour).toBe(12)
    expect(SCALES.L3.spanHours).toBe(24 * 10)
    expect(SCALES.L4.pixelsPerHour).toBe(40)
    expect(SCALES.L4.spanHours).toBe(24 * 3)
    expect(SCALES.L5.pixelsPerHour).toBe(120)
    expect(SCALES.L5.spanHours).toBe(12)
  })

  it('吸附间隔来自刻度配置，不硬编码', () => {
    expect(SCALES.L5.snapMinutes).toBe(15)
    expect(SCALES.L4.snapMinutes).toBe(60)
    expect(SCALES.L3.snapMinutes).toBe(360)
  })
})

describe('刻度切换', () => {
  it('五档切换：视窗中心时间不漂移', () => {
    setActivePinia(createPinia())
    const store = useGanttStore()
    store.viewStart = DAY_START
    store.viewEnd = DAY_START + 10 * 86400000
    const center = (store.viewStart + store.viewEnd) / 2

    for (const level of SCALE_ORDER) {
      store.setScale(level)
      const now = (store.viewStart + store.viewEnd) / 2
      expect(now).toBeCloseTo(center, 3)
      // 跨度同时切到该档的一屏跨度
      expect(store.viewEnd - store.viewStart).toBe(SCALES[level].spanHours * 3600000)
    }
  })

  it('连续切换五档再切回来，中心仍然不动', () => {
    setActivePinia(createPinia())
    const store = useGanttStore()
    store.viewStart = DAY_START
    store.viewEnd = DAY_START + 10 * 86400000
    const center = (store.viewStart + store.viewEnd) / 2

    for (const level of [...SCALE_ORDER, ...[...SCALE_ORDER].reverse()]) {
      store.setScale(level)
      expect((store.viewStart + store.viewEnd) / 2).toBeCloseTo(center, 3)
    }
  })

  it('keepCenterTime：中心不变、跨度换成新的', () => {
    const next = keepCenterTime(0, 1000, SCALES.L5)
    expect(next.viewStart + next.viewEnd).toBe(1000)
    expect(next.viewEnd - next.viewStart).toBe(SCALES.L5.spanHours * 3600000)
  })
})

describe('刻度边界（日历对齐）', () => {
  it('L1 主刻度落在每月 1 号', () => {
    const ticks = generateTicks(DAY_START, DAY_START + 180 * 86400000, SCALES.L1, TZ)
    expect(ticks.major.length).toBeGreaterThan(3)
    for (const tick of ticks.major) {
      const parts = zonedParts(tick.time, TZ)
      expect(parts.day).toBe(1)
    }
  })

  it('L2 主刻度落在周一', () => {
    const ticks = generateTicks(DAY_START, DAY_START + 42 * 86400000, SCALES.L2, TZ)
    expect(ticks.major.length).toBeGreaterThan(3)
    for (const tick of ticks.major) {
      expect(zonedParts(tick.time, TZ).weekday).toBe(1)
    }
  })

  it('L3 次刻度落在 00/06/12/18', () => {
    const ticks = generateTicks(DAY_START, DAY_START + 10 * 86400000, SCALES.L3, TZ)
    expect(ticks.minor.length).toBeGreaterThan(30)
    for (const tick of ticks.minor) {
      const parts = zonedParts(tick.time, TZ)
      expect([0, 6, 12, 18]).toContain(parts.hour)
      expect(parts.minute).toBe(0)
    }
  })

  it('L4 次刻度落在整点，主刻度落在 6 小时整', () => {
    const ticks = generateTicks(DAY_START, DAY_START + 3 * 86400000, SCALES.L4, TZ)
    for (const tick of ticks.minor) {
      const parts = zonedParts(tick.time, TZ)
      expect(parts.minute).toBe(0)
      expect(parts.second).toBe(0)
    }
    for (const tick of ticks.major) {
      const parts = zonedParts(tick.time, TZ)
      expect([0, 6, 12, 18]).toContain(parts.hour)
    }
  })

  it('L5 次刻度落在 15 分钟整', () => {
    const ticks = generateTicks(DAY_START, DAY_START + 12 * 3600000, SCALES.L5, TZ)
    expect(ticks.minor.length).toBeGreaterThan(30)
    for (const tick of ticks.minor) {
      const parts = zonedParts(tick.time, TZ)
      expect([0, 15, 30, 45]).toContain(parts.minute)
    }
  })

  it('刻度按计划时区算，与浏览器时区无关', () => {
    const viewStart = DAY_START
    const viewEnd = viewStart + 3 * 86400000
    const shanghai = generateTicks(viewStart, viewEnd, SCALES.L4, TZ)
    const utc = generateTicks(viewStart, viewEnd, SCALES.L4, 'UTC')

    // 同一个绝对时刻，两个时区里的标签不同：标签按各自时区渲染
    expect(shanghai.minor[0].label).toBe('00:00')
    expect(utc.minor[0].label).toBe('16:00')
    // 但刻度时刻都落在各自时区的整点上
    for (const tick of shanghai.minor) {
      expect(zonedParts(tick.time, TZ).minute).toBe(0)
    }
    for (const tick of utc.minor) {
      expect(zonedParts(tick.time, 'UTC').minute).toBe(0)
    }
  })

  it('半小时偏移的时区：刻度时刻本身就与整小时时区不同', () => {
    const viewStart = DAY_START
    const viewEnd = viewStart + 3 * 86400000
    const shanghai = generateTicks(viewStart, viewEnd, SCALES.L4, TZ)
    const kolkata = generateTicks(viewStart, viewEnd, SCALES.L4, 'Asia/Kolkata')

    expect(kolkata.minor.map((t) => t.time)).not.toEqual(shanghai.minor.map((t) => t.time))
    for (const tick of kolkata.minor) {
      expect(zonedParts(tick.time, 'Asia/Kolkata').minute).toBe(0)
    }
  })

  it('自然日/周/月的起点都在计划时区的零点', () => {
    expect(zonedParts(startOfZonedDay(DAY_START + 13 * 3600000, TZ), TZ).hour).toBe(0)
    expect(zonedParts(startOfZonedWeek(DAY_START + 13 * 3600000, TZ), TZ).weekday).toBe(1)
    expect(zonedParts(startOfZonedMonth(DAY_START + 13 * 3600000, TZ), TZ).day).toBe(1)
  })
})

describe('吸附', () => {
  it('按档位间隔吸附，不按自然时长硬编码', () => {
    const t = Date.parse('2026-12-20T10:07:00+08:00')
    expect(snapToMinutes(t, 15) % (15 * 60000)).toBe(0)
    expect(snapToMinutes(t, 60) % (60 * 60000)).toBe(0)
  })
})

describe('档位中文名（S-72）', () => {
  it('五档都有中文名，不再把内部编码 L? 播给用户', () => {
    expect(SCALE_ORDER.map(scaleLabel)).toEqual(['15 分钟', '小时', '日', '周', '月'])
    // 档位表新增一档而忘给中文名时，这里会红（而不是界面静默出现 L6）
    expect(Object.keys(SCALE_LABEL).sort()).toEqual(Object.keys(SCALES).sort())
    for (const level of SCALE_ORDER) {
      expect(scaleLabel(level)).not.toBe(level)
      expect(scaleLabel(level).startsWith('L')).toBe(false)
    }
  })

  it('未知档位原样返回，不猜成某一档', () => {
    expect(scaleLabel('L6')).toBe('L6')
    expect(scaleLabel('')).toBe('')
  })
})
