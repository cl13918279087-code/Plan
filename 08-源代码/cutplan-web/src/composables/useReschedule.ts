import { ref } from 'vue'
import { PreviewExpiredError } from '@/api/client'
import { applyReschedule, previewReschedule, type SeedPayload } from '@/api/schedule'
import type { PreviewResultVO } from '@/types'

/**
 * 重算两步流程的组合式封装（T-S3-10，A-10 / A-11，设计 §9.2）。
 *
 * <p>把「预览 → 用户确认 → 应用」这段抽出来，为的是一件具体的事：
 * 应用时预览令牌可能已经失效（E30410，HTTP 410）——期间别人改过计划。
 * 这时正确反应不是弹错误框让用户自己重来，而是用同一个种子静默重算一次，
 * 重新把影响面板摆出来。用户改的主意没变，没必要让他重做一遍。
 *
 * <p>重算次数有上限：连续失效说明计划正在被别人高频修改，继续自动重试
 * 只会形成死循环，此时交回用户判断。
 */

/** 一次面板生命周期内允许的自动重算次数。 */
export const MAX_AUTO_RETRY = 2

export function useReschedule(planId: () => number) {
  const preview = ref<PreviewResultVO | null>(null)
  const busy = ref(false)
  /** 面向用户的一句话（banner），不是错误——重算成功时它只说明发生了什么。 */
  const notice = ref('')
  const error = ref('')
  /** 面板对应的种子：E30410 重算时必须用同一个，否则算出来的是另一件事。 */
  const seed = ref<SeedPayload[] | null>(null)
  /** 本次面板已经自动重算过几次。 */
  const retries = ref(0)

  async function fetchPreview(seeds: SeedPayload[]): Promise<PreviewResultVO | null> {
    try {
      const result = await previewReschedule(planId(), seeds)
      preview.value = result
      seed.value = seeds
      return result
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
      return null
    }
  }

  /** 用户主动发起的预览（拖拽松手后），重置重算计数。 */
  async function run(seeds: SeedPayload[]): Promise<PreviewResultVO | null> {
    busy.value = true
    error.value = ''
    notice.value = ''
    retries.value = 0
    try {
      return await fetchPreview(seeds)
    } finally {
      busy.value = false
    }
  }

  /**
   * 确认应用。
   *
   * <p>返回 true 表示已落库（调用方负责刷新）；false 表示用户仍停在面板上
   * ——要么重算出了新面板，要么出了错。
   */
  async function confirm(acceptConflicts: boolean): Promise<boolean> {
    const current = preview.value
    const currentSeed = seed.value
    if (!current || !currentSeed) {
      return false
    }
    busy.value = true
    error.value = ''
    notice.value = ''
    try {
      await applyReschedule(planId(), current.previewToken, acceptConflicts)
      preview.value = null
      seed.value = null
      retries.value = 0
      return true
    } catch (e) {
      if (!(e instanceof PreviewExpiredError)) {
        error.value = e instanceof Error ? e.message : String(e)
        return false
      }
      if (retries.value >= MAX_AUTO_RETRY) {
        error.value = '计划正在被频繁修改，请稍后重试'
        return false
      }
      retries.value += 1
      notice.value = '计划已变化，正在重新计算…'
      // 用同一个种子重算：面板保持打开，用户看到的是新的影响清单
      await fetchPreview(currentSeed)
      return false
    } finally {
      busy.value = false
    }
  }

  /** 放弃：不发应用请求，令牌自然过期。 */
  function cancel(): void {
    preview.value = null
    seed.value = null
    notice.value = ''
    retries.value = 0
  }

  return { preview, busy, notice, error, seed, retries, run, confirm, cancel }
}
