/**
 * 时间换算工具（设计 §9.3.2）。
 *
 * <p>刻度换算集中在这一处，禁止组件内各算各的：五档刻度各有不同的像素密度，
 * 只要有一处自己算 round(x)，甘特上的条就会和刻度线错开几个像素，
 * 而这种错位在截图里很难被发现。
 */

/** 五档刻度。 */
export type ScaleLevel = 'L1' | 'L2' | 'L3' | 'L4' | 'L5'

export interface ScaleSpec {
  level: ScaleLevel
  /** 主刻度单位（天）。 */
  majorUnitDays: number
  /** 次刻度单位（小时）。 */
  minorUnitHours: number
  /** 一屏跨度（小时）。 */
  spanHours: number
  /** 像素/小时。 */
  pixelsPerHour: number
}

/** 五档刻度参数表（设计 §9.3.2）。 */
export const SCALES: Record<ScaleLevel, ScaleSpec> = {
  L1: { level: 'L1', majorUnitDays: 30, minorUnitHours: 24, spanHours: 24 * 180, pixelsPerHour: 0.5 },
  L2: { level: 'L2', majorUnitDays: 7, minorUnitHours: 24, spanHours: 24 * 42, pixelsPerHour: 3 },
  L3: { level: 'L3', majorUnitDays: 1, minorUnitHours: 6, spanHours: 24 * 10, pixelsPerHour: 12 },
  L4: { level: 'L4', majorUnitDays: 0.25, minorUnitHours: 1, spanHours: 24 * 3, pixelsPerHour: 40 },
  L5: { level: 'L5', majorUnitDays: 1 / 24, minorUnitHours: 0.25, spanHours: 12, pixelsPerHour: 120 },
}

/** 由细到粗的档位顺序，用于「放大/缩小」按钮。 */
export const SCALE_ORDER: ScaleLevel[] = ['L5', 'L4', 'L3', 'L2', 'L1']

/** 小时数 → 像素。 */
export function hoursToPixels(hours: number, scale: ScaleSpec): number {
  return hours * scale.pixelsPerHour
}

/** 像素 → 小时数。 */
export function pixelsToHours(pixels: number, scale: ScaleSpec): number {
  return pixels / scale.pixelsPerHour
}

/** 时刻 → 横向像素坐标。 */
export function timeToX(time: number, origin: number, scale: ScaleSpec): number {
  return hoursToPixels((time - origin) / 3_600_000, scale)
}

/** 横向像素坐标 → 时刻。 */
export function xToTime(x: number, origin: number, scale: ScaleSpec): number {
  return origin + pixelsToHours(x, scale) * 3_600_000
}

/**
 * 刻度切换时保持视窗中心时间不变。
 *
 * <p>否则用户从 L3 切到 L5 之后会突然不知道自己在看哪一段时间——
 * 缩放后丢失上下文是甘特图最常见也最招骂的体验缺陷。
 */
export function keepCenterTime(viewStart: number, viewEnd: number, nextScale: ScaleSpec): {
  viewStart: number
  viewEnd: number
} {
  const center = (viewStart + viewEnd) / 2
  const spanMs = nextScale.spanHours * 3_600_000
  return { viewStart: center - spanMs / 2, viewEnd: center + spanMs / 2 }
}

/** 吸附到最近的刻度间隔（分钟）。 */
export function snapToMinutes(time: number, stepMinutes: number): number {
  const stepMs = stepMinutes * 60_000
  return Math.round(time / stepMs) * stepMs
}

/** 把 ISO-8601 字符串转成毫秒时间戳；空值返回 null。 */
export function parseTime(iso: string | null | undefined): number | null {
  if (!iso) {
    return null
  }
  const t = Date.parse(iso)
  return Number.isNaN(t) ? null : t
}

/** 毫秒时间戳 → 本地时区的 ISO 字符串（用于回写后端）。 */
export function formatTime(ms: number): string {
  return new Date(ms).toISOString()
}
