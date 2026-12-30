/**
 * 时间换算与刻度生成（T-S3-04，设计 §9.3.2）。
 *
 * <p>刻度换算集中在这一处，禁止组件内各算各的：五档刻度各有不同的像素密度，
 * 只要有一处自己算 round(x)，甘特上的条就会和刻度线错开几个像素，
 * 而这种错位在截图里很难被发现。
 *
 * <p>两处容易做错的地方，这里都处理了：
 * <ul>
 *   <li><b>日历对齐</b>：刻度要落在「月初」「周一」「整点」这些真实边界上，
 *       不能从视窗左边界开始按固定步长数——那样 L2 的周标签会与日历差几天</li>
 *   <li><b>时区</b>：刻度边界按<b>计划所在时区</b>算，不是浏览器时区。
 *       浏览器在纽约、计划在北京，「整点」就差 12 小时</li>
 * </ul>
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
  /** 拖拽吸附间隔（分钟）：来自刻度配置，不硬编码（设计 §9.4）。 */
  snapMinutes: number
}

const MS_MINUTE = 60_000
const MS_HOUR = 3_600_000
const MS_DAY = 86_400_000

/** 五档刻度参数表（设计 §9.3.2）。 */
export const SCALES: Record<ScaleLevel, ScaleSpec> = {
  L1: {
    level: 'L1', majorUnitDays: 30, minorUnitHours: 24, spanHours: 24 * 180,
    pixelsPerHour: 0.5, snapMinutes: 1440,
  },
  L2: {
    level: 'L2', majorUnitDays: 7, minorUnitHours: 24, spanHours: 24 * 42,
    pixelsPerHour: 3, snapMinutes: 1440,
  },
  L3: {
    level: 'L3', majorUnitDays: 1, minorUnitHours: 6, spanHours: 24 * 10,
    pixelsPerHour: 12, snapMinutes: 360,
  },
  L4: {
    level: 'L4', majorUnitDays: 0.25, minorUnitHours: 1, spanHours: 24 * 3,
    pixelsPerHour: 40, snapMinutes: 60,
  },
  L5: {
    level: 'L5', majorUnitDays: 1 / 24, minorUnitHours: 0.25, spanHours: 12,
    pixelsPerHour: 120, snapMinutes: 15,
  },
}

/** 由细到粗的档位顺序，用于「放大/缩小」按钮。 */
export const SCALE_ORDER: ScaleLevel[] = ['L5', 'L4', 'L3', 'L2', 'L1']

/**
 * 档位给人看的名字（S-72）。
 *
 * <p>用户在工具条上看到的是「当前档位 L?」，`L1`~`L5` 是内部编码，读者无从
 * 判断「一格代表多久」。按主刻度的自然语言命名（月 / 周 / 日 / 小时 / 15 分钟），
 * 与 4.1 读图口径的五档说法一致；未知档位原样返回，不猜。
 */
export const SCALE_LABEL: Record<ScaleLevel, string> = {
  L1: '月',
  L2: '周',
  L3: '日',
  L4: '小时',
  L5: '15 分钟',
}

/** 档位中文名：未知档位原样返回（不猜成某一档）。 */
export function scaleLabel(level: string): string {
  return SCALE_LABEL[level as ScaleLevel] ?? level
}

/** 默认时区：计划默认在 Asia/Shanghai（设计 §2.7）。 */
export const DEFAULT_TIME_ZONE = 'Asia/Shanghai'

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
  return hoursToPixels((time - origin) / MS_HOUR, scale)
}

/** 横向像素坐标 → 时刻。 */
export function xToTime(x: number, origin: number, scale: ScaleSpec): number {
  return origin + pixelsToHours(x, scale) * MS_HOUR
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
  const spanMs = nextScale.spanHours * MS_HOUR
  return { viewStart: center - spanMs / 2, viewEnd: center + spanMs / 2 }
}

/** 吸附到最近的刻度间隔（分钟）。 */
export function snapToMinutes(time: number, stepMinutes: number): number {
  const stepMs = stepMinutes * MS_MINUTE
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

/** 毫秒时间戳 → ISO 字符串（用于回写后端）。 */
export function formatTime(ms: number): string {
  return new Date(ms).toISOString()
}

// ----------------------------------------------------------------------
// 时区与日历边界
// ----------------------------------------------------------------------

/** 取某时刻在指定时区的「墙上时间」分量。 */
export interface ZonedParts {
  year: number
  month: number
  day: number
  hour: number
  minute: number
  second: number
  /** 0=周日 … 6=周六（本地时区的星期）。 */
  weekday: number
}

const partsCache = new Map<string, Intl.DateTimeFormat>()

function formatterFor(timeZone: string): Intl.DateTimeFormat {
  let fmt = partsCache.get(timeZone)
  if (!fmt) {
    fmt = new Intl.DateTimeFormat('en-US', {
      timeZone,
      hour12: false,
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
      weekday: 'short',
    })
    partsCache.set(timeZone, fmt)
  }
  return fmt
}

const WEEKDAY_INDEX: Record<string, number> = {
  Sun: 0, Mon: 1, Tue: 2, Wed: 3, Thu: 4, Fri: 5, Sat: 6,
}

/** 取某时刻在指定时区的墙上时间分量。 */
export function zonedParts(ms: number, timeZone: string): ZonedParts {
  const parts = formatterFor(timeZone).formatToParts(new Date(ms))
  const map: Record<string, string> = {}
  for (const part of parts) {
    map[part.type] = part.value
  }
  return {
    year: Number(map.year),
    month: Number(map.month),
    day: Number(map.day),
    // Intl 在 hour12=false 时可能给出 "24" 表示午夜
    hour: Number(map.hour) % 24,
    minute: Number(map.minute),
    second: Number(map.second),
    weekday: WEEKDAY_INDEX[map.weekday] ?? 0,
  }
}

/**
 * 某时刻在指定时区的 UTC 偏移（毫秒）。
 *
 * <p>做法：把该时刻的墙上时间当成 UTC 读一遍，与真实时刻相减。
 * 这是没有时区库时最省事的写法，且对整小时偏移（含半小时时区）都准。
 */
export function zoneOffsetMs(ms: number, timeZone: string): number {
  const p = zonedParts(ms, timeZone)
  const asUtc = Date.UTC(p.year, p.month - 1, p.day, p.hour, p.minute, p.second)
  return asUtc - Math.floor(ms / 1000) * 1000
}

/**
 * 指定时区里某个自然日的零点（毫秒时间戳）。
 *
 * <p>夏令时切换的那一天只有 23 或 25 小时，直接按 24 小时推会偏出去，
 * 所以落点之后再用落点处的偏移量校正一次。
 */
export function startOfZonedDay(ms: number, timeZone: string): number {
  const offset = zoneOffsetMs(ms, timeZone)
  const local = ms + offset
  const dayStartLocal = Math.floor(local / MS_DAY) * MS_DAY
  const candidate = dayStartLocal - offset
  const offset2 = zoneOffsetMs(candidate, timeZone)
  return offset2 === offset ? candidate : dayStartLocal - offset2
}

/** 指定时区里某个自然月的第一天零点。 */
export function startOfZonedMonth(ms: number, timeZone: string): number {
  const p = zonedParts(ms, timeZone)
  // 先落到当月 1 号的中午（避开日界线的边界），再取那天的零点
  const noonUtc = Date.UTC(p.year, p.month - 1, 1, 12)
  const offset = zoneOffsetMs(noonUtc, timeZone)
  return startOfZonedDay(noonUtc - offset, timeZone)
}

/** 指定时区里某个自然周（周一起）的零点。 */
export function startOfZonedWeek(ms: number, timeZone: string): number {
  const p = zonedParts(ms, timeZone)
  const weekday = p.weekday === 0 ? 6 : p.weekday - 1
  let target = startOfZonedDay(ms, timeZone)
  for (let i = 0; i < weekday; i++) {
    // 逐日回退而不是直接减 7 天：夏令时切换的那一天只有 23 或 25 小时
    target = startOfZonedDay(target - MS_HOUR, timeZone)
  }
  return target
}

// ----------------------------------------------------------------------
// 刻度生成
// ----------------------------------------------------------------------

/** 一个刻度。 */
export interface AxisTick {
  /** 刻度时刻（毫秒时间戳）。 */
  time: number
  /** 刻度文字。 */
  label: string
}

/** 两档刻度（上层主刻度、下层次刻度）。 */
export interface AxisTicks {
  major: AxisTick[]
  minor: AxisTick[]
}

const WEEKDAY_LABELS = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']

function pad2(n: number): string {
  return n < 10 ? `0${n}` : String(n)
}

/** 次刻度时刻的下一个边界（严格大于 from）。 */
function nextMinorTick(from: number, scale: ScaleSpec, timeZone: string): number {
  switch (scale.level) {
    case 'L1':
    case 'L2': {
      // 次刻度是「天」：按自然日推进，DST 安全
      const dayStart = startOfZonedDay(from, timeZone)
      const next = startOfZonedDay(dayStart + MS_DAY + MS_HOUR, timeZone)
      return next > from ? next : dayStart + MS_DAY
    }
    case 'L3': {
      // 次刻度 6 小时：从本地零点起每 6 小时
      const dayStart = startOfZonedDay(from, timeZone)
      const elapsed = from - dayStart
      const slots = Math.floor(elapsed / (6 * MS_HOUR)) + 1
      return dayStart + slots * 6 * MS_HOUR
    }
    case 'L4': {
      // 次刻度 1 小时：从本地零点起整点
      const dayStart = startOfZonedDay(from, timeZone)
      const elapsed = from - dayStart
      const hours = Math.floor(elapsed / MS_HOUR) + 1
      return dayStart + hours * MS_HOUR
    }
    case 'L5':
    default: {
      // 次刻度 15 分钟：整刻
      return Math.floor(from / (15 * MS_MINUTE)) * 15 * MS_MINUTE + 15 * MS_MINUTE
    }
  }
}

/** 主刻度时刻的下一个边界（严格大于 from）。 */
function nextMajorTick(from: number, scale: ScaleSpec, timeZone: string): number {
  switch (scale.level) {
    case 'L1': {
      const monthStart = startOfZonedMonth(from, timeZone)
      const next = startOfZonedMonth(monthStart + 32 * MS_DAY, timeZone)
      return next > from ? next : monthStart
    }
    case 'L2': {
      const weekStart = startOfZonedWeek(from, timeZone)
      const next = startOfZonedWeek(weekStart + 8 * MS_DAY, timeZone)
      return next > from ? next : weekStart
    }
    case 'L3': {
      const dayStart = startOfZonedDay(from, timeZone)
      return startOfZonedDay(dayStart + MS_DAY + MS_HOUR, timeZone)
    }
    case 'L4': {
      const dayStart = startOfZonedDay(from, timeZone)
      const elapsed = from - dayStart
      const slots = Math.floor(elapsed / (6 * MS_HOUR)) + 1
      return dayStart + slots * 6 * MS_HOUR
    }
    case 'L5':
    default: {
      const dayStart = startOfZonedDay(from, timeZone)
      const elapsed = from - dayStart
      const hours = Math.floor(elapsed / MS_HOUR) + 1
      return dayStart + hours * MS_HOUR
    }
  }
}

/** 主刻度的文字。 */
function majorLabel(time: number, scale: ScaleSpec, timeZone: string): string {
  const p = zonedParts(time, timeZone)
  switch (scale.level) {
    case 'L1':
      return `${p.year}-${pad2(p.month)}`
    case 'L2':
      return `${pad2(p.month)}/${pad2(p.day)}`
    case 'L3':
      return `${pad2(p.month)}-${pad2(p.day)} ${WEEKDAY_LABELS[p.weekday]}`
    case 'L4':
      return `${pad2(p.month)}-${pad2(p.day)}`
    case 'L5':
    default:
      return `${pad2(p.hour)}:${pad2(p.minute)}`
  }
}

/** 次刻度的文字。 */
function minorLabel(time: number, scale: ScaleSpec, timeZone: string): string {
  const p = zonedParts(time, timeZone)
  switch (scale.level) {
    case 'L1':
    case 'L2':
      return String(p.day)
    case 'L3':
      return `${pad2(p.hour)}:00`
    case 'L4':
      return `${pad2(p.hour)}:00`
    case 'L5':
    default:
      return `${pad2(p.hour)}:${pad2(p.minute)}`
  }
}

/**
 * 生成视窗内的刻度。
 *
 * <p>主刻度与次刻度是两条独立的序列：L3 的主刻度是「天」、次刻度是「6 小时」，
 * 两者边界不同（6 小时的刻度落在 00/06/12/18），不能由主刻度推导。
 */
export function generateTicks(viewStart: number, viewEnd: number, scale: ScaleSpec,
                              timeZone: string = DEFAULT_TIME_ZONE): AxisTicks {
  const major: AxisTick[] = []
  const minor: AxisTick[] = []

  // 主刻度：从视窗左边界之前最近的一个主边界开始
  let majorTime = nextMajorTick(viewStart - 1000 * MS_DAY, scale, timeZone)
  while (majorTime <= viewEnd && major.length < 400) {
    if (majorTime >= viewStart) {
      major.push({ time: majorTime, label: majorLabel(majorTime, scale, timeZone) })
    }
    majorTime = nextMajorTick(majorTime, scale, timeZone)
  }

  // 次刻度
  let minorTime = nextMinorTick(viewStart - 1000 * MS_MINUTE, scale, timeZone)
  while (minorTime <= viewEnd && minor.length < 2000) {
    if (minorTime >= viewStart) {
      minor.push({ time: minorTime, label: minorLabel(minorTime, scale, timeZone) })
    }
    minorTime = nextMinorTick(minorTime, scale, timeZone)
  }

  return { major, minor }
}
