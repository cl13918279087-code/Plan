/**
 * 甘特图例（S-30a3，需求 4.13.3）。
 *
 * <p>图例是「颜色语义」的唯一说明处：没有它，用户看到关键条标红只能猜是「在关键路径」还是「坏了」。
 * 颜色一律引用 {@link PALETTE}，不在组件里写死十六进制——色板一改，图例跟着改。
 *
 * <p>开关存 localStorage：存不下（隐私模式/配额满/存储不可用）不影响渲染，读不到按默认「显示」。
 */
import { PALETTE } from './color'

/** 图例条目：`fill` 是主色，`stroke` 仅幽灵条使用，`diamond` 表示里程碑菱形。 */
export interface LegendItem {
  key: string
  label: string
  fill: string
  stroke?: string
  diamond?: boolean
}

/** 图例条目（顺序即展示顺序：常见→特殊）。 */
export const LEGEND_ITEMS: LegendItem[] = [
  { key: 'normal', label: '普通任务', fill: PALETTE.bar },
  { key: 'summary', label: '汇总任务', fill: PALETTE.barSummary },
  { key: 'milestone', label: '里程碑', fill: PALETTE.barMilestone, diamond: true },
  { key: 'locked', label: '锁定任务', fill: PALETTE.barLocked },
  { key: 'critical', label: '关键路径', fill: PALETTE.barCritical },
  { key: 'baseline', label: '基线（旧版）', fill: PALETTE.ghostBar, stroke: PALETTE.ghostStroke },
]

const LEGEND_KEY = 'cutplan.gantt.legend.visible'

/** 读取图例是否显示（缺省显示；存储不可用或值不是 'off' 都按显示）。 */
export function loadLegendVisible(): boolean {
  try {
    return window.localStorage.getItem(LEGEND_KEY) !== 'off'
  } catch {
    return true
  }
}

/** 保存图例开关；返回是否真的写成功（写失败不抛，调用方照常切换界面状态）。 */
export function saveLegendVisible(visible: boolean): boolean {
  try {
    window.localStorage.setItem(LEGEND_KEY, visible ? 'on' : 'off')
    return true
  } catch {
    return false
  }
}
