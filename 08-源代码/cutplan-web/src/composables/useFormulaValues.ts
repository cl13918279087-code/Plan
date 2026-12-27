import { ref } from 'vue'
import { fetchFormulaColumns, fetchFormulaValues } from '@/api/formula'
import type { FormulaColumnVO } from '@/api/formula'

/**
 * 公式列的值（A-06）。
 *
 * <p>为什么要单独一个组合式函数：配置（有哪些列）与值（每行算出来多少）
 * 是两个接口、两种更新节奏。配置改了要重取一次；任务时间或进度变了，
 * 算出来的值也会变，但那发生在重算之后，不该由树自己去猜。
 *
 * <p>三处克制：
 * <ul>
 *   <li><b>没有公式列就不发请求</b>——求值接口是按整计划算的，
 *       5000 任务约 300KB，计划里一列公式都没有时不该付这份流量</li>
 *   <li><b>只取前 3 列</b>（设计 §5.8.5）：树表一屏放不下更多，
 *       取回用不到的数据等于让别人的 100 万行计划替我们付带宽</li>
 *   <li><b>失败不打断主流程</b>：值算不出来只让这一格显示「—」，
 *       甘特与树本身照常可用；把辅助信息做成阻塞失败的，用户会以为整个计划坏了</li>
 * </ul>
 */
export function useFormulaValues() {
  const columns = ref<FormulaColumnVO[]>([])
  const values = ref(new Map<number, Record<string, number | null>>())
  /** 求值失败原因（列键→原因，4.20）：格子仍显示「—」，原因只用于悬浮提示。 */
  const failures = ref(new Map<number, Record<string, string>>())
  const truncated = ref(false)
  const failedCells = ref(0)
  const error = ref('')

  /** 请求序号：快速切计划时，早发出的响应不能覆盖后发出的结果。 */
  let seq = 0

  async function load(planId: number): Promise<void> {
    const mine = ++seq
    try {
      const config = await fetchFormulaColumns(planId)
      if (mine !== seq) {
        return
      }
      columns.value = config
      if (config.length === 0) {
        values.value = new Map()
        failures.value = new Map()
        truncated.value = false
        failedCells.value = 0
        error.value = ''
        return
      }
      const result = await fetchFormulaValues(planId, 3)
      if (mine !== seq) {
        return
      }
      // 只留配置里还在的列：刚删掉一列时，求值响应可能仍带着它
      const alive = new Set(result.columns.map((c) => c.fieldKey))
      const next = new Map<number, Record<string, number | null>>()
      // 失败原因同样只留仍然存在的列：已删列的失败原因没有格子可挂
      const nextFailures = new Map<number, Record<string, string>>()
      for (const row of result.rows) {
        const picked: Record<string, number | null> = {}
        for (const key of Object.keys(row.values)) {
          if (alive.has(key)) {
            picked[key] = row.values[key]
          }
        }
        next.set(row.taskPk, picked)
        const reasons: Record<string, string> = {}
        for (const key of Object.keys(row.failures ?? {})) {
          if (alive.has(key)) {
            reasons[key] = row.failures?.[key] ?? ''
          }
        }
        if (Object.keys(reasons).length > 0) {
          nextFailures.set(row.taskPk, reasons)
        }
      }
      columns.value = result.columns
      values.value = next
      failures.value = nextFailures
      truncated.value = result.truncated
      failedCells.value = result.failedCells
      error.value = ''
    } catch (e) {
      if (mine !== seq) {
        return
      }
      // 静默降级：清空值但保留列配置，格子显示「—」而不是整页报错
      values.value = new Map()
      failures.value = new Map()
      error.value = e instanceof Error ? e.message : String(e)
    }
  }

  function reset(): void {
    seq++
    columns.value = []
    values.value = new Map()
    failures.value = new Map()
    truncated.value = false
    failedCells.value = 0
    error.value = ''
  }

  return { columns, values, failures, truncated, failedCells, error, load, reset }
}

/** 按列的小数位格式化；没有值返回空串，由模板补「—」。 */
export function formatFormulaValue(
  value: number | null | undefined,
  decimals: number,
): string {
  if (value === null || value === undefined || Number.isNaN(value)) {
    return ''
  }
  return value.toFixed(Math.min(2, Math.max(0, decimals)))
}
