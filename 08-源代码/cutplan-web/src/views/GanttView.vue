<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import TaskTree from '@/components/tree/TaskTree.vue'
import { useGanttStore } from '@/stores/ganttStore'
import { useTaskStore } from '@/stores/taskStore'

/**
 * 甘特视图骨架（T-S3-01 / T-S3-02）。
 *
 * <p>布局：左侧任务树、右侧甘特区，两者共享 {@code taskStore.flatRows}，
 * 树里第 N 行与甘特第 N 行必然是同一个任务。
 *
 * <p>本阶段甘特区仍是表格形态，真正的分层 Canvas 在 T-S3-03 之后才有。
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
</script>

<template>
  <section>
    <h2>甘特视图 · 计划 {{ planId }}</h2>

    <div class="toolbar">
      <button class="secondary" @click="ganttStore.zoomOut()">缩小</button>
      <button class="secondary" @click="ganttStore.zoomIn()">放大</button>
      <span class="muted">当前档位 {{ ganttStore.scale }}
        （{{ ganttStore.scaleSpec.pixelsPerHour }} 像素/小时）</span>
      <span class="muted">共 {{ taskStore.total }} 个任务，展开后 {{ taskStore.flatRows.length }} 行</span>
    </div>

    <p v-if="loading" class="muted">加载中…</p>
    <p v-else-if="error" class="error">{{ error }}</p>

    <div v-else class="gantt-layout">
      <aside class="gantt-layout__tree">
        <TaskTree :plan-id="planId" />
      </aside>
      <div class="gantt-layout__body">
        <table>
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
              <td class="muted">{{ row.task?.planStart }} ~ {{ row.task?.planFinish }}</td>
              <td>{{ row.task?.durationMinutes }}</td>
              <td>{{ row.task?.status }}</td>
            </tr>
            <tr v-if="rows.length === 0">
              <td colspan="5" class="muted">该计划暂无任务</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>
  </section>
</template>

<style scoped>
.gantt-layout {
  display: flex;
  gap: 12px;
  align-items: stretch;
}

.gantt-layout__tree {
  flex: 0 0 340px;
  height: 520px;
}

.gantt-layout__body {
  flex: 1 1 auto;
  overflow: auto;
  max-height: 520px;
}
</style>
