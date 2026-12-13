/**
 * 拖拽刻度吸附（T-S3-08）。
 *
 * <p>为什么吸附值必须来自档位配置而不是写死：五个档位的时间跨度差 360 倍，
 * 在 L5（120 像素/小时）吸附到天，等于拖了没反应；在 L1（0.5 像素/小时）
 * 吸附到 15 分钟，等于鼠标每移动 1 像素改 30 次时间。吸附粒度只能是档位的函数。
 *
 * <p>为什么对齐用「本地零点 + 偏移量」而不是裸 epoch 取整：
 * epoch 取整在 UTC 里对齐整点，落到 +08:00 就变成 08:00 对齐，
 * 玩家看到的时间会全是 :08 结尾。这里先把时间平移到本地坐标再取整，
 * 5 小时 30 分时区（如印度）也不会出现半格偏移。
 */

/** 吸附配置。 */
export interface SnapConfig {
  /** 吸附粒度（分钟）。≤0 表示不吸附。 */
  snapMinutes: number
  /**
   * 时区偏移（分钟，东八区为 480）。
   * 只影响「整点/整日对齐到哪儿」，不影响吸附粒度。
   */
  utcOffsetMinutes?: number
  /** 是否启用。按住 Alt 时传 false（精确到分钟）。 */
  enabled?: boolean
}

const MS_PER_MINUTE = 60_000

/**
 * 把时间戳吸附到最近的刻度点。
 *
 * <p>用四舍五入而不是向下取整：拖到 14:07 时用户想的是「14:00 还是 14:15 更近」，
 * 一律向下会让「往右拖一点点」在跨格之前毫无反馈。
 */
export function snapToGrid(epochMs: number, config: SnapConfig): number {
  const { snapMinutes, utcOffsetMinutes = 0, enabled = true } = config
  if (!enabled || !Number.isFinite(epochMs)) {
    return epochMs
  }
  const step = snapMinutes * MS_PER_MINUTE
  if (!Number.isFinite(step) || step <= 0) {
    return epochMs
  }
  const offset = utcOffsetMinutes * MS_PER_MINUTE
  return Math.round((epochMs - offset) / step) * step + offset
}

/**
 * 生成注入 `useDrag` 的吸附函数。
 *
 * <p>每次调用都重新读配置：档位可能在拖拽中切换（滚轮缩放），
 * 把粒度缓存在闭包里会让「放大后仍按旧粒度吸附」。
 */
export function createSnapTime(getConfig: () => SnapConfig): (epochMs: number) => number {
  return (epochMs: number) => snapToGrid(epochMs, getConfig())
}

/**
 * 由档位与 Alt 状态组出吸附配置。
 *
 * <p>Alt = 精确模式是给「必须落在 03:17 这种时间点」的切割步骤用的，
 * 所以它关掉的是吸附，不是吸附粒度——把粒度改成 0 和关掉是一回事，
 * 但显式分开能避免有人把「粒度 0」当成合法档位配置。
 */
export function snapConfigFor(snapMinutes: number, utcOffsetMinutes: number,
                              altPressed: boolean): SnapConfig {
  return { snapMinutes, utcOffsetMinutes, enabled: !altPressed }
}