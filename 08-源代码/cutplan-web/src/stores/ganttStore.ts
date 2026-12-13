import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { keepCenterTime, SCALES, SCALE_ORDER, type ScaleLevel, type ScaleSpec } from '@/utils/time'

/**
 * 甘特视图状态（设计 §9.1 / §9.3.2）。
 *
 * <p>存的是「视窗（看哪段时间）+ 缩放档位 + 选中项 + 折叠状态」，
 * 不存任何派生出来的像素坐标：坐标由视窗与档位算出，
 * 存下来就等于多了一份可能与视窗不一致的事实。
 */
export const useGanttStore = defineStore('gantt', () => {
  /** 视窗左边界（毫秒时间戳）。 */
  const viewStart = ref<number>(Date.parse('2026-12-12T00:00:00+08:00'))
  /** 视窗右边界（毫秒时间戳）。 */
  const viewEnd = ref<number>(Date.parse('2026-12-13T00:00:00+08:00'))
  /** 当前刻度档位。 */
  const scale = ref<ScaleLevel>('L3')
  /** 选中的任务主键。 */
  const selectedPk = ref<number | null>(null)

  const scaleSpec = computed<ScaleSpec>(() => SCALES[scale.value])

  /** 视窗跨度（毫秒）。 */
  const spanMs = computed(() => viewEnd.value - viewStart.value)

  /** 切换刻度并保持视窗中心时间不变（设计 §9.3.2）。 */
  function setScale(next: ScaleLevel): void {
    const spec = SCALES[next]
    const next2 = keepCenterTime(viewStart.value, viewEnd.value, spec)
    viewStart.value = next2.viewStart
    viewEnd.value = next2.viewEnd
    scale.value = next
  }

  /** 放大一档（更细）。 */
  function zoomIn(): void {
    const index = SCALE_ORDER.indexOf(scale.value)
    if (index > 0) {
      setScale(SCALE_ORDER[index - 1])
    }
  }

  /** 缩小一档（更粗）。 */
  function zoomOut(): void {
    const index = SCALE_ORDER.indexOf(scale.value)
    if (index >= 0 && index < SCALE_ORDER.length - 1) {
      setScale(SCALE_ORDER[index + 1])
    }
  }

  /** 平移视窗（像素）。 */
  function scrollBy(dx: number): void {
    const delta = (dx / scaleSpec.value.pixelsPerHour) * 3_600_000
    viewStart.value += delta
    viewEnd.value += delta
  }

  /** 选中任务。 */
  function select(pk: number | null): void {
    selectedPk.value = pk
  }

  return { viewStart, viewEnd, scale, selectedPk, scaleSpec, spanMs,
    setScale, zoomIn, zoomOut, scrollBy, select }
})
