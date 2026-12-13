<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import GanttCanvas from '@/components/gantt/GanttCanvas.vue'
import TaskTree from '@/components/tree/TaskTree.vue'
import VirtualList from '@/components/common/VirtualList.vue'
import { useGanttStore } from '@/stores/ganttStore'
import { useTaskStore } from '@/stores/taskStore'

/**
 * 甘特视图（T-S3-01 ~ T-S3-03）。
 *
 * <p>布局：左侧任务树、右侧甘特画布，两者共享 {@code taskStore.flatRows}，
 * 树里第 N 行与甘特第 N 行必然是同一个任务；纵向滚动由甘特发起、树跟随。
 *
 * <p>甘特区仍是「行名 + 画布」的组合：行名在左（与树对齐），条与依赖在画布里。
 */
const props = defineProps<{ planId: string }>()

const ganttStore = useGanttStore()
const taskStore = useTaskStore()
const treeList = ref<InstanceType<typeof VirtualList> | null>(null)
const loading = ref(false)
const error = ref('')

const planId = computed(() => Number(props.planId))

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

/** 甘特纵向滚动 → 任务树跟随。 */
function onScrollSync(offset: number): void {
  treeList.value?.scrollTo(offset)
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
      <span class="muted">共 {{ taskStore.total }} 个任务，展开后 {{ taskStore.flatRows.length }} 行</span>
    </div>

    <p v-if="loading" class="muted">加载中…</p>
    <p v-else-if="error" class="error">{{ error }}</p>

    <div v-else class="gantt-layout">
      <aside class="gantt-layout__tree">
        <TaskTree :plan-id="planId" />
      </aside>
      <div class="gantt-layout__body">
        <GanttCanvas :plan-id="planId" @scroll-sync="onScrollSync" />
      </div>
    </div>
  </section>
</template>

<style scoped>
.gantt-layout {
  display: flex;
  gap: 12px;
  align-items: stretch;
  height: 560px;
}

.gantt-layout__tree {
  flex: 0 0 340px;
  height: 100%;
}

.gantt-layout__body {
  flex: 1 1 auto;
  height: 100%;
  border: 1px solid #d7dce5;
  border-radius: 4px;
  overflow: hidden;
}
</style>
