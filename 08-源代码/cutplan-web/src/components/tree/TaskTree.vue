<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import VirtualList from '@/components/common/VirtualList.vue'
import TreeNode from './TreeNode.vue'
import { useTaskStore } from '@/stores/taskStore'
import { useEditLock } from '@/composables/useEditLock'
import type { FormulaColumnVO } from '@/api/formula'

/**
 * 任务树（T-S3-02）。
 *
 * <p>三个能力：
 * <ul>
 *   <li><b>懒加载</b>：展开某个节点时才去取它的子节点（A-01 一次只给一层），
 *       5000 节点的树首次只取根层，不做一次性全量</li>
 *   <li><b>展开折叠</b>：折叠状态存在 store 里，与甘特共用同一份行序</li>
 *   <li><b>虚拟滚动</b>：只渲染视口内的行，5000 行滚动不白屏</li>
 * </ul>
 *
 * <p>行序来自 store 的 {@code flatRows}（当前展开状态下的可见行），
 * 树与甘特共用它，两边天然对齐——不会出现「树里第三行和甘特第三行不是同一个任务」。
 */
const props = withDefaults(defineProps<{
  planId: number
  rowHeight?: number
  /** 要展示的公式列（A-06）。空数组时行里不渲染任何额外格子。 */
  formulaColumns?: FormulaColumnVO[]
  /** 每行的公式值，key 是 taskPk。没有的行走「—」。 */
  formulaValues?: Map<number, Record<string, number | null>>
  /** 每行的公式求值失败原因（taskPk→列键→原因），只用于格子悬浮提示。 */
  formulaFailures?: Map<number, Record<string, string>>
}>(), {
  rowHeight: 32,
  formulaColumns: () => [],
  formulaValues: () => new Map<number, Record<string, number | null>>(),
  formulaFailures: () => new Map<number, Record<string, string>>(),
})

const taskStore = useTaskStore()
const loadingPks = ref(new Set<number>())

/**
 * 行级编辑锁提示（T-S3-10）。
 *
 * <p>不做轮询：5000 行每行一个状态请求会把后端按住。徽标来自「抢锁被拒」
 * 这一个已知来源——点开抽屉时若别人持有，持有人信息就落进共享锁表。
 * 实时在线态由 T-S3-11 的 WebSocket 推同一个表，界面不用改。
 */
const { lockedByOther, refreshMany } = useEditLock()

/** 已加载过的父节点（用于判断是否可能有子节点）。 */
const expandedLoaded = computed(() => new Set(taskStore.childrenIndex.keys()))

function hasChildren(pk: number): boolean {
  const task = taskStore.get(pk)
  if (!task) {
    return false
  }
  // 摘要节点一定有子节点；普通节点看本地索引或已加载标记
  if (task.isSummary) {
    return true
  }
  return expandedLoaded.value.has(pk)
    || (taskStore.childrenIndex.get(pk)?.length ?? 0) > 0
}

async function onToggle(pk: number): Promise<void> {
  const wasCollapsed = taskStore.collapsed.has(pk)
  taskStore.toggle(pk)
  if (wasCollapsed) {
    return
  }
  // 首次展开才去取子节点：折叠状态下不预取，省一次往返
  if (taskStore.childrenIndex.has(pk)) {
    return
  }
  const next = new Set(loadingPks.value)
  next.add(pk)
  loadingPks.value = next
  try {
    await taskStore.loadChildren(props.planId, pk)
  } finally {
    const done = new Set(loadingPks.value)
    done.delete(pk)
    loadingPks.value = done
  }
}

function onSelect(pk: number): void {
  taskStore.markDirty(pk)
}

watch(() => props.planId, () => taskStore.reset())

// ------------------------------------------------------------------
// 行级「正在编辑」提示（T-S3-10，设计 §9.5：行内提示，不弹窗）
// ------------------------------------------------------------------

/** 锁状态轮询间隔：锁 TTL 30s，10s 一次能在过期前发现「人走了」。 */
const LOCK_POLL_MS = 10_000

const visiblePks = ref<number[]>([])
let pollTimer: ReturnType<typeof setInterval> | undefined

function currentVisiblePks(): number[] {
  return visiblePks.value
    .map(index => taskStore.flatRows[index])
    .filter((pk): pk is number => typeof pk === 'number')
}

function pollLocks(): void {
  const pks = currentVisiblePks()
  if (pks.length > 0) {
    void refreshMany(pks)
  }
}

function onVisibleChange(range: { startIndex: number; endIndex: number }): void {
  const indexes: number[] = []
  for (let i = range.startIndex; i <= range.endIndex; i++) {
    indexes.push(i)
  }
  visiblePks.value = indexes
  pollLocks()
}

// 行集合变了（展开/折叠、重载）也要重查：新露出来的行可能是别人正在编辑的
watch(() => taskStore.flatRows.length, () => pollLocks())

pollTimer = setInterval(pollLocks, LOCK_POLL_MS)
onBeforeUnmount(() => {
  if (pollTimer !== undefined) {
    clearInterval(pollTimer)
  }
})
</script>

<template>
  <div class="task-tree">
    <VirtualList :item-count="taskStore.flatRows.length" :row-height="rowHeight"
                 @visible-change="onVisibleChange">
      <template #default="{ index }">
        <TreeNode
          :task="taskStore.get(taskStore.flatRows[index])"
          :has-children="hasChildren(taskStore.flatRows[index])"
          :collapsed="taskStore.collapsed.has(taskStore.flatRows[index])"
          :loading="loadingPks.has(taskStore.flatRows[index])"
          :lock="lockedByOther(taskStore.flatRows[index])"
          :formula-columns="props.formulaColumns"
          :formula-values="props.formulaValues.get(taskStore.flatRows[index])"
          :formula-failures="props.formulaFailures.get(taskStore.flatRows[index])"
          @toggle="onToggle"
          @select="onSelect"
        />
      </template>
    </VirtualList>
  </div>
</template>

<style scoped>
.task-tree {
  height: 100%;
  min-height: 200px;
  border: 1px solid #d7dce5;
  border-radius: 4px;
  background: #fff;
}
</style>
