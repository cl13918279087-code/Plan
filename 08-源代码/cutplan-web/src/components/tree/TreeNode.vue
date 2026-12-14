<script setup lang="ts">
import { computed } from 'vue'
import EditLockHint from '@/components/gantt/EditLockHint.vue'
import type { LockView } from '@/composables/useEditLock'
import type { TaskVO } from '@/types'

/**
 * 任务树的一行（T-S3-02）。
 *
 * <p>缩进由层级决定，展开箭头只在有子节点时出现——
 * 一棵树里到处是「点了没反应」的箭头，用户就不信这棵树。
 */
const props = defineProps<{
  task: TaskVO | undefined
  /** 是否有子节点（已加载或已展开）。 */
  hasChildren: boolean
  /** 是否已折叠。 */
  collapsed: boolean
  /** 是否正在加载子节点。 */
  loading: boolean
  /** 别人正持有这把锁（T-S3-10）：行内提示，不进弹窗。 */
  lock?: LockView | null
}>()

const emit = defineEmits<{
  (e: 'toggle', taskPk: number): void
  (e: 'select', taskPk: number): void
}>()

/** 缩进：顶级不缩，每深一层多 16px。 */
const indent = computed(() => `${Math.max(0, (props.task?.level ?? 1) - 1) * 16}px`)
</script>

<template>
  <div
    class="tree-node"
    :class="{ 'tree-node--summary': task?.isSummary, 'tree-node--locked': task?.timeLocked }"
    @click="task && emit('select', task.taskPk)"
  >
    <span class="tree-node__indent" :style="{ width: indent }"></span>
    <button
      v-if="hasChildren"
      class="tree-node__toggle"
      :title="collapsed ? '展开' : '折叠'"
      @click.stop="task && emit('toggle', task.taskPk)"
    >
      {{ loading ? '…' : (collapsed ? '▸' : '▾') }}
    </button>
    <span v-else class="tree-node__toggle tree-node__toggle--leaf"></span>

    <span class="tree-node__code">{{ task?.wbsCode }}</span>
    <span class="tree-node__name" :title="task?.name">{{ task?.name }}</span>
    <span v-if="task?.timeLocked" class="tree-node__badge" title="时间已锁定">锁</span>
    <span v-if="task?.isMilestone" class="tree-node__badge" title="里程碑">◆</span>
    <EditLockHint v-if="lock" :lock="lock" compact />
    <span class="tree-node__duration">{{ task?.durationMinutes }} 分</span>
  </div>
</template>

<style scoped>
.tree-node {
  display: flex;
  align-items: center;
  gap: 6px;
  height: 100%;
  padding: 0 8px;
  border-bottom: 1px solid #eef1f6;
  cursor: pointer;
  white-space: nowrap;
}

.tree-node:hover {
  background: #f4f7fb;
}

.tree-node--summary .tree-node__name {
  font-weight: 600;
  color: #1f3864;
}

.tree-node__indent {
  flex: 0 0 auto;
}

.tree-node__toggle {
  flex: 0 0 auto;
  width: 20px;
  height: 20px;
  padding: 0;
  line-height: 1;
  font-size: 12px;
  background: transparent;
  color: #5b6472;
  border: none;
}

.tree-node__toggle--leaf {
  display: inline-block;
}

.tree-node__code {
  flex: 0 0 auto;
  color: #5b6472;
  font-family: "SF Mono", Menlo, Consolas, monospace;
  font-size: 12px;
}

.tree-node__name {
  flex: 1 1 auto;
  overflow: hidden;
  text-overflow: ellipsis;
}

.tree-node__badge {
  flex: 0 0 auto;
  padding: 0 5px;
  border-radius: 3px;
  background: #eef1f6;
  color: #1f3864;
  font-size: 11px;
}

.tree-node__duration {
  flex: 0 0 auto;
  color: #5b6472;
  font-size: 12px;
}
</style>
