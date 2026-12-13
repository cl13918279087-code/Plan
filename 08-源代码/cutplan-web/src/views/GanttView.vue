<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useGanttStore } from '@/stores/ganttStore'
import { useTaskStore } from '@/stores/taskStore'
import { parseTime } from '@/utils/time'

/**
 * 甘特视图骨架（T-S3-01）。
 *
 * <p>本阶段只把「视窗 + 刻度 + 行序」跑通：任务列表按 WBS 平铺，
 * 刻度按钮切换档位并保持中心时间不变。真正的 Canvas 渲染在 T-S3-03。
 */
const props = defineProps<{ planId: string }>()

const ganttStore = useGanttStore()
const taskStore = useTaskStore()
const loading = ref(false)
const error = ref('')

const planId = computed(() => Number(props.planId))

const rows = computed(() => taskStore.flatRows.map((pk) => ({
  pk,
  task: taskStore.get(pk),
})))

onMounted(async () => {
  loading.value = true
  try {
    await taskStore.loadPlan(planId.value)
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
})

function formatRange(start: string | null, finish: string | null): string {
  const s = parseTime(start)
  const f = parseTime(finish)
  if (s === null || f === null) {
    return '—'
  }
  const fmt = (ms: number) => new Date(ms).toLocaleString('zh-CN', { hour12: false })
  return `${fmt(s)} ~ ${fmt(f)}`
}
</script>

<template>
  <section>
    <h2>甘特视图 · 计划 {{ planId }}</h2>

    <div class="toolbar">
      <button class="secondary" @click="ganttStore.zoomOut()">缩小</button>
      <button class="secondary" @click="ganttStore.zoomIn()">放大</button>
      <span class="muted">当前档位 {{ ganttStore.scale }}
        （{{ ganttStore.scaleSpec.pixelsPerHour }} 像素/小时）</span>
    </div>

    <p v-if="loading" class="muted">加载中…</p>
    <p v-else-if="error" class="error">{{ error }}</p>

    <table v-else>
      <thead>
        <tr>
          <th>WBS</th>
          <th>任务</th>
          <th>计划时间</th>
          <th>工期(分钟)</th>
          <th>状态</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="row in rows" :key="row.pk">
          <td>{{ row.task?.wbsCode }}</td>
          <td>{{ row.task?.name }}</td>
          <td class="muted">{{ formatRange(row.task?.planStart ?? null, row.task?.planFinish ?? null) }}</td>
          <td>{{ row.task?.durationMinutes }}</td>
          <td>{{ row.task?.status }}</td>
        </tr>
        <tr v-if="rows.length === 0">
          <td colspan="5" class="muted">该计划暂无任务</td>
        </tr>
      </tbody>
    </table>
  </section>
</template>
