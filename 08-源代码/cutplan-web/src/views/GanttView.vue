<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import GanttCanvas from '@/components/gantt/GanttCanvas.vue'
import TaskTree from '@/components/tree/TaskTree.vue'
import VirtualList from '@/components/common/VirtualList.vue'
import ImpactDialog from '@/components/gantt/ImpactDialog.vue'
import TaskDrawer from '@/components/gantt/TaskDrawer.vue'
import { useGanttStore } from '@/stores/ganttStore'
import { useTaskStore } from '@/stores/taskStore'
import type { DragCommand } from '@/components/gantt/useDrag'
import { applyReschedule, createDependency, previewReschedule } from '@/api/schedule'
import type { PreviewResultVO } from '@/types'
import { moveTask } from '@/api/task'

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

// ------------------------------------------------------------------
// 拖拽命令分派（T-S3-07）
// ------------------------------------------------------------------

/** 影响面板：有值就弹窗。 */
const impact = ref<PreviewResultVO | null>(null)
/** 当前待确认的种子（应用时要用）。 */
const pendingSeed = ref<{ taskPk: number; planStart?: string; planFinish?: string;
                          durationMinutes?: number } | null>(null)
const committing = ref(false)
const commandError = ref('')

/**
 * 松手后的命令分派。
 *
 * <p>三类改时间走预览（用户必须先看到“会动哪些条”才落库），
 * 结构拖拽直接发（不动时间，不触发重算），建依赖直接发（服务端判环）。
 */
async function onDragCommand(command: DragCommand): Promise<void> {
  commandError.value = ''
  try {
    if (command.kind === 'MOVE') {
      committing.value = true
      await moveTask(command.pk, command.newParentPk, command.newSortNo, command.expectedVersion)
      await taskStore.loadPlan(planId.value)
      return
    }
    if (command.kind === 'LINK') {
      committing.value = true
      await createDependency(command.successorPk, command.predecessorPk)
      await taskStore.loadGantt(planId.value,
        new Date(ganttStore.viewStart).toISOString(),
        new Date(ganttStore.viewEnd).toISOString())
      return
    }
    // RESCHEDULE：先预览，拿到影响面板再让用户确认
    const seed = {
      taskPk: command.pk,
      planStart: new Date(command.planStart).toISOString(),
      planFinish: new Date(command.planFinish).toISOString(),
    }
    committing.value = true
    pendingSeed.value = seed
    impact.value = await previewReschedule(planId.value, [seed])
  } catch (e) {
    commandError.value = e instanceof Error ? e.message : String(e)
  } finally {
    committing.value = false
  }
}

/** 确认应用：预览令牌换落库。 */
async function confirmImpact(acceptConflicts: boolean): Promise<void> {
  const current = impact.value
  if (!current) {
    return
  }
  committing.value = true
  commandError.value = ''
  try {
    await applyReschedule(planId.value, current.previewToken, acceptConflicts)
    impact.value = null
    pendingSeed.value = null
    await taskStore.loadPlan(planId.value)
  } catch (e) {
    commandError.value = e instanceof Error ? e.message : String(e)
  } finally {
    committing.value = false
  }
}

/** 放弃：不发应用请求，预览令牌自然过期。 */
function cancelImpact(): void {
  impact.value = null
  pendingSeed.value = null
}

// ------------------------------------------------------------------
// 任务编辑抽屉（T-S3-09）
// ------------------------------------------------------------------

/** 正在编辑的任务主键；null 表示抽屉关闭。 */
const editingPk = ref<number | null>(null)

function onTaskClick(taskPk: number): void {
  editingPk.value = taskPk
}

function closeDrawer(): void {
  editingPk.value = null
}

/** 保存成功后重载：服务端可能做了归一化（按日历取整等），本地值不算数。 */
async function onDrawerSaved(): Promise<void> {
  try {
    await taskStore.loadPlan(planId.value)
  } catch (e) {
    commandError.value = e instanceof Error ? e.message : String(e)
  }
}

/** 版本冲突：T-S3-10 会接管三列弹窗，这里先给出可读提示。 */
function onDrawerConflict(taskPk: number, _local: unknown, serverVersion: number): void {
  commandError.value = `任务 ${taskPk} 已被他人更新（服务端版本 ${serverVersion}），请关闭抽屉后重新打开。`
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
      <span v-if="committing" class="muted">处理中…</span>
    </div>

    <p v-if="commandError" class="error">{{ commandError }}</p>

    <p v-if="loading" class="muted">加载中…</p>
    <p v-else-if="error" class="error">{{ error }}</p>

    <div v-else class="gantt-layout">
      <aside class="gantt-layout__tree">
        <TaskTree :plan-id="planId" />
      </aside>
      <div class="gantt-layout__body">
        <GanttCanvas :plan-id="planId" @scroll-sync="onScrollSync"
          @drag-command="onDragCommand" @task-click="onTaskClick" />
      </div>
    </div>

    <TaskDrawer
      v-if="editingPk !== null"
      :task-pk="editingPk"
      :plan-id="planId"
      @close="closeDrawer"
      @saved="onDrawerSaved"
      @conflict="onDrawerConflict"
    />

    <ImpactDialog
      v-if="impact"
      :preview="impact"
      :busy="committing"
      @confirm="confirmImpact"
      @cancel="cancelImpact"
    />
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
