import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { fetchPlan, fetchPlans } from '@/api/plan'
import type { PlanVO } from '@/types'

/**
 * 当前计划上下文（设计 §9.1）。
 *
 * <p>存的是「当前正在看哪个计划」以及由它派生出来的权限与割接窗口。
 * 权限先按角色粗分，真正细的字段权限在网关与后端兜底——
 * 前端隐藏按钮只是体验，不是安全边界。
 */
export const usePlanStore = defineStore('plan', () => {
  const plans = ref<PlanVO[]>([])
  const currentPlanId = ref<number | null>(null)
  const current = computed(() => plans.value.find((p) => p.id === currentPlanId.value) ?? null)

  /** 割接窗口（毫秒时间戳）；未选计划时为 null。 */
  const cutoverWindow = computed(() => {
    const plan = current.value
    if (!plan) {
      return null
    }
    return {
      start: Date.parse(plan.cutoverStart),
      finish: Date.parse(plan.cutoverFinish),
    }
  })

  /** 计划状态：只有草稿与评审中可改结构。 */
  const editable = computed(() => {
    const status = current.value?.status
    return status === 'DRAFT' || status === 'REVIEW'
  })

  /** 列表总数（分页器用）：后端只返回我参与的计划。 */
  const total = ref(0)

  async function loadPlans(): Promise<void> {
    const page = await fetchPlans()
    plans.value = page.items
    total.value = page.total
  }

  async function select(planId: number): Promise<void> {
    const found = plans.value.find((p) => p.id === planId)
    if (!found) {
      const plan = await fetchPlan(planId)
      plans.value = [...plans.value, plan]
    }
    currentPlanId.value = planId
  }

  return { plans, total, currentPlanId, current, cutoverWindow, editable, loadPlans, select }
})
