import { afterEach, describe, expect, it } from 'vitest'
import { LEGEND_ITEMS, loadLegendVisible, saveLegendVisible } from '@/utils/ganttLegend'
import { PALETTE } from '@/utils/color'

/**
 * 甘特图例色板与开关（S-30a3，需求 4.13.3）。
 *
 * <p>只钉会静默出错的分支：颜色与 PALETTE 不一致（色板改了图例没跟）；
 * localStorage 抛错时图例必须仍默认显示、写入失败不得抛。
 */

const original = Object.getOwnPropertyDescriptor(window, 'localStorage')

function installStorage(impl: { getItem?: (k: string) => string | null; setItem?: (k: string, v: string) => void }) {
  Object.defineProperty(window, 'localStorage', { value: impl, configurable: true })
}

afterEach(() => {
  if (original) {
    Object.defineProperty(window, 'localStorage', original)
  } else {
    // 恢复成测试环境默认的空对象（之前 spec 已验证它没有可用方法）
    Object.defineProperty(window, 'localStorage', { value: {}, configurable: true })
  }
})

describe('ganttLegend', () => {
  it('图例覆盖关键/普通/里程碑/基线幽灵条，颜色取自 PALETTE', () => {
    const byKey = Object.fromEntries(LEGEND_ITEMS.map(i => [i.key, i]))
    expect(byKey.critical.fill).toBe(PALETTE.barCritical)
    expect(byKey.normal.fill).toBe(PALETTE.bar)
    expect(byKey.milestone.fill).toBe(PALETTE.barMilestone)
    expect(byKey.milestone.diamond).toBe(true)
    expect(byKey.baseline.fill).toBe(PALETTE.ghostBar)
    expect(byKey.baseline.stroke).toBe(PALETTE.ghostStroke)
  })

  it('未存过值默认显示；存 off 后读取为不显示', () => {
    let value: string | null = null
    installStorage({
      getItem: () => value,
      setItem: (_k, v) => { value = v },
    })
    expect(loadLegendVisible()).toBe(true)
    expect(saveLegendVisible(false)).toBe(true)
    expect(value).toBe('off')
    expect(loadLegendVisible()).toBe(false)
    expect(saveLegendVisible(true)).toBe(true)
    expect(value).toBe('on')
    expect(loadLegendVisible()).toBe(true)
  })

  it('存储不可用（读写都抛）：读取按显示，写入返回 false 不抛', () => {
    installStorage({
      getItem: () => { throw new Error('SecurityError') },
      setItem: () => { throw new Error('QuotaExceededError') },
    })
    expect(loadLegendVisible()).toBe(true)
    expect(saveLegendVisible(false)).toBe(false)
  })
})
