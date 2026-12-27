/**
 * 甘特配色（T-S3-05，设计 §9.1 的 color.ts）。
 *
 * <p>集中在一处，理由和刻度一样：甘特上「这个条是什么颜色」是有业务含义的
 * （锁定=不能改、冲突=有问题、汇总=不是真实工作），颜色散在各处画，
 * 过两个月就会变成「红色到底是冲突还是选中」。
 *
 * <p>六种视觉状态的颜色区分（设计 §9.3.2 与冲突处理 §9.5）：
 * <ul>
 *   <li>普通任务条 —— 常态</li>
 *   <li>汇总任务 —— 深色，因为它不是一份真实工作量，只是一个范围</li>
 *   <li>里程碑 —— 菱形，一眼与条区分</li>
 *   <li>进度 —— 进度覆盖段用浅色叠加</li>
 *   <li>锁定 —— 琥珀色，一眼看出「这个时间不能动」</li>
 *   <li>冲突角标 —— 条右上角的红色三角</li>
 * </ul>
 */

/** 色板。 */
export const PALETTE = {
  /** 普通任务条。 */
  bar: '#2e5496',
  /** 汇总任务条。 */
  barSummary: '#1f3864',
  /** 进度覆盖段。 */
  barProgress: '#8fb4e0',
  /** 锁定任务条。 */
  barLocked: '#c98a1b',
  /** 里程碑。 */
  barMilestone: '#b3261e',
  /** 关键路径任务条（4.13.3）：比里程碑红更亮、比冲突角标深，一眼分出「在关键路径上」与「坏了」。 */
  barCritical: '#d93025',
  /** 冲突角标。 */
  conflict: '#b3261e',
  /** 网格。 */
  grid: '#e4e8ef',
  /** 主网格。 */
  gridMajor: '#cfd6e2',
  /** 非工作时段底纹。 */
  nonWorking: '#f4f7fb',
  /** 今天竖线。 */
  today: '#b3261e',
  /** 依赖线。 */
  dependency: '#8a93a5',
  /** 关键路径上的依赖线（4.13.3）：与关键任务条同色系，线宽加倍，只在两端都关键时使用。 */
  dependencyCritical: '#d93025',
  /** 选中框。 */
  selection: '#f0a020',
  /** 悬停高亮。 */
  hover: '#dbe6f7',
  /** 锁定标记。 */
  lockMark: '#7a4f06',
  /** 拖拽被拒（锁定/非法落点）。 */
  blocked: '#b3261e',
  /** 拖拽被拒的底纹。 */
  blockedFill: 'rgba(179, 38, 30, 0.12)',
  /** 结构拖拽落点行高亮。 */
  dropFill: 'rgba(46, 84, 150, 0.14)',
  /** 基线幽灵条（S-12）：半透明灰，压在当前条下方，不抢任务条的颜色语义。 */
  ghostBar: 'rgba(120, 130, 150, 0.35)',
  /** 基线幽灵条描边。 */
  ghostStroke: 'rgba(120, 130, 150, 0.8)',
} as const

/** 任务条的视觉状态。 */
export type BarState = 'normal' | 'summary' | 'milestone' | 'locked' | 'critical'

/**
 * 条的主色。
 *
 * <p>优先级：里程碑 > 锁定 > 关键 > 汇总 > 普通。
 * 里程碑与锁定都是「这条不是普通条」的强信号，应该盖过关键与汇总；
 * 锁定优先于关键：锁定是「不能动」的操作语义，关键只说明它在最长路径上。
 */
export function barFill(state: BarState): string {
  switch (state) {
    case 'milestone':
      return PALETTE.barMilestone
    case 'locked':
      return PALETTE.barLocked
    case 'critical':
      return PALETTE.barCritical
    case 'summary':
      return PALETTE.barSummary
    case 'normal':
    default:
      return PALETTE.bar
  }
}
