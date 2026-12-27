<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import {
  buildTimeline,
  buildTimelineSvg,
  timelineImageName,
  type TimelineMarker,
} from '@/utils/timelineView'
import { useTaskStore } from '@/stores/taskStore'

/**
 * 时间线视图（S-22，需求 4.7「里程碑视图」）。
 *
 * <p>与日历 / 甘特同源：一次 `taskStore.loadPlan` 取全量任务，本地只筛里程碑与阶段
 * （`utils/timelineView`）。一屏放下整个投产窗口：横向比例按全量任务的最早开始 ~ 最晚完成
 * 固定算百分比，不随筛选重排。
 *
 * <p>导出图片：把 `buildTimelineSvg` 生成的 SVG 文本画进 canvas 再导 PNG，
 * 不引第三方画图库；导出失败（浏览器不支持 / 画布被污染）只提示，不影响页面。
 */
const props = defineProps<{ planId: string }>()

const taskStore = useTaskStore()
const loading = ref(false)
const error = ref('')
const exporting = ref(false)
const exportError = ref('')

const planIdNum = computed(() => Number(props.planId))

const model = computed(() => buildTimeline([...taskStore.byId.values()]))

const title = computed(() => `投产时间线 · 计划 ${props.planId}`)

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    taskStore.reset()
    await taskStore.loadPlan(planIdNum.value)
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

onMounted(load)
watch(() => props.planId, load)

function markerStyle(m: TimelineMarker): Record<string, string> {
  if (m.kind === 'milestone') {
    return { left: `${m.leftPct}%` }
  }
  return { left: `${m.leftPct}%`, width: `${m.widthPct}%` }
}

function markerTitle(m: TimelineMarker): string {
  return `${m.kind === 'milestone' ? '◆ ' : ''}${m.name}（${m.wbsCode}）${m.timeText}`
}

/** 导出 PNG。 */
async function exportImage(): Promise<void> {
  exporting.value = true
  exportError.value = ''
  try {
    const svg = buildTimelineSvg(model.value, title.value)
    const blob = new Blob([svg], { type: 'image/svg+xml;charset=utf-8' })
    const url = URL.createObjectURL(blob)
    try {
      const img = new Image()
      await new Promise<void>((resolve, reject) => {
        img.onload = () => resolve()
        img.onerror = () => reject(new Error('时间线图片渲染失败'))
        img.src = url
      })
      const canvas = document.createElement('canvas')
      canvas.width = img.width
      canvas.height = img.height
      const ctx = canvas.getContext('2d')
      if (!ctx) {
        throw new Error('画布不可用')
      }
      ctx.drawImage(img, 0, 0)
      const link = document.createElement('a')
      link.href = canvas.toDataURL('image/png')
      link.download = timelineImageName(props.planId, Date.now())
      link.click()
    } finally {
      URL.revokeObjectURL(url)
    }
  } catch (e) {
    exportError.value = e instanceof Error ? e.message : String(e)
  } finally {
    exporting.value = false
  }
}
</script>

<template>
  <section>
    <h2>时间线视图 · 计划 {{ planId }}</h2>

    <div class="toolbar">
      <button class="secondary" data-test="export" :disabled="model.empty || exporting"
        @click="exportImage">{{ exporting ? '导出中…' : '导出图片' }}</button>
      <span class="muted">仅里程碑 ◆ 与阶段（摘要任务）起止；横向比例按整个投产窗口。</span>
    </div>

    <p v-if="loading" class="muted">加载中…</p>
    <p v-else-if="error" class="error" data-test="error">{{ error }}</p>
    <p v-else-if="model.empty" class="muted" data-test="empty">计划内暂无已排期任务。</p>
    <div v-else class="tl" data-test="timeline">
      <div class="tl-axis">
        <span v-for="t in model.ticks" :key="t.key" class="tl-tick" :style="{ left: `${t.leftPct}%` }"
          :data-tick="t.key">{{ t.label }}</span>
      </div>

      <div class="tl-row tl-row--phase" v-for="p in model.phases" :key="`p-${p.taskPk}`">
        <div class="tl-phase" :style="markerStyle(p)" :title="markerTitle(p)" data-test="phase">
          <span class="tl-label">{{ p.wbsCode }} {{ p.name }}</span>
        </div>
      </div>
      <p v-if="model.phases.length === 0" class="muted" data-test="no-phase">无阶段（摘要任务）。</p>

      <div class="tl-row tl-row--milestone" v-for="m in model.milestones" :key="`m-${m.taskPk}`">
        <div class="tl-milestone" :style="markerStyle(m)" :title="markerTitle(m)" data-test="milestone">
          <span class="tl-diamond">◆</span>
          <span class="tl-label">{{ m.wbsCode }} {{ m.name }} · {{ m.timeText }}</span>
        </div>
      </div>
      <p v-if="model.milestones.length === 0" class="muted" data-test="no-milestone">无里程碑。</p>

      <p v-if="exportError" class="error" data-test="export-error">{{ exportError }}</p>
    </div>
  </section>
</template>

<style scoped>
.tl {
  position: relative;
  border: 1px solid #e5e5e5;
  border-radius: 4px;
  padding: 28px 0 12px;
}

.tl-axis {
  position: absolute;
  top: 6px;
  left: 0;
  right: 0;
  height: 18px;
  border-bottom: 1px solid #e5e5e5;
}

.tl-tick {
  position: absolute;
  transform: translateX(-50%);
  font-size: 11px;
  color: #666;
  white-space: nowrap;
}

.tl-row {
  position: relative;
  height: 26px;
}

.tl-phase {
  position: absolute;
  top: 6px;
  height: 14px;
  border-radius: 7px;
  background: #1677ff;
  min-width: 2px;
  padding: 0 6px;
  display: flex;
  align-items: center;
  overflow: hidden;
  box-sizing: border-box;
}

.tl-phase .tl-label {
  font-size: 11px;
  color: #fff;
  white-space: nowrap;
}

.tl-milestone {
  position: absolute;
  top: 4px;
  display: flex;
  align-items: center;
  white-space: nowrap;
}

.tl-diamond {
  color: #d4380d;
  font-size: 12px;
  margin-right: 4px;
}

.tl-milestone .tl-label {
  font-size: 11px;
  color: #222;
}
</style>
