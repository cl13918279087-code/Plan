<script setup lang="ts">
import { computed } from 'vue'
import EditLockHint from '@/components/gantt/EditLockHint.vue'
import type { LockView } from '@/composables/useEditLock'
import { formatFormulaValue } from '@/composables/useFormulaValues'
import type { DeviationBadge } from '@/utils/baselineDiffView'
import type { FormulaColumnVO } from '@/api/formula'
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
  /** 要展示的公式列（A-06）：列由父层统一下发，保证每行格子对齐。 */
  formulaColumns?: FormulaColumnVO[]
  /** 本行的公式值；缺失表示尚未算出或该行没有值。 */
  formulaValues?: Record<string, number | null>
  /** 本行的公式求值失败原因（列键→原因）：格子照旧显「—」，原因只进悬浮提示。 */
  formulaFailures?: Record<string, string>
  /** 行内基线偏差徽标（S-34，4.18.2）：不可比行由父层给 null，不挂空壳。 */
  deviation?: DeviationBadge | null
}>()

const emit = defineEmits<{
  (e: 'toggle', taskPk: number): void
  (e: 'select', taskPk: number): void
}>()

/** 是否停用（4.23）：停用任务整行置灰 + 标「停用」，但仍可点开看（不是删除）。 */
const inactive = computed(() => props.task?.active === false)

/** 缩进：顶级不缩，每深一层多 16px。 */
const indent = computed(() => `${Math.max(0, (props.task?.level ?? 1) - 1) * 16}px`)

/** 公式格：每个列都要占位，缺值时显示「—」——少一个格子会错列。 */
const cells = computed(() => {
  const cols = props.formulaColumns ?? []
  return cols.map((col) => {
    const text = formatFormulaValue(props.formulaValues?.[col.fieldKey], col.decimals)
    // 失败原因可能为空串：仍算失败，只是提示里不拼空括号
    const reason = props.formulaFailures?.[col.fieldKey]
    const failed = reason !== undefined
    return {
      key: col.fieldKey,
      title: col.fieldName,
      text,
      failed,
      tooltip: failed
        ? `${col.fieldName}：求值失败${reason === '' ? '' : `（${reason}）`}`
        : `${col.fieldName}：${text || '—'}`,
    }
  })
})
</script>

<template>
  <div
    class="tree-node"
    :class="{ 'tree-node--summary': task?.isSummary, 'tree-node--locked': task?.timeLocked,
              'tree-node--inactive': inactive }"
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
    <span v-if="inactive" class="tree-node__badge tree-node__badge--inactive"
      title="任务已停用（不参与排程与汇总）" data-test="inactive-badge">停用</span>
    <span v-if="task?.timeLocked" class="tree-node__badge" title="时间已锁定">锁</span>
    <span v-if="task?.isMilestone" class="tree-node__badge" title="里程碑">◆</span>
    <span
      v-if="deviation"
      class="tree-node__badge tree-node__deviation"
      :class="`tree-node__deviation--${deviation.tone}`"
      :title="deviation.tooltip"
      data-test="deviation-badge"
    >{{ deviation.text }}</span>
    <EditLockHint v-if="lock" :lock="lock" compact />
    <span class="tree-node__duration">{{ task?.durationMinutes }} 分</span>
    <span
      v-for="cell in cells"
      :key="cell.key"
      class="tree-node__formula"
      :class="{ 'tree-node__formula--failed': cell.failed }"
      :data-test="`formula-${cell.key}`"
      :data-failed="cell.failed ? 'true' : undefined"
      :title="cell.tooltip"
    >{{ cell.text || '—' }}</span>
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

/* 停用：整行降透明度，名称加删除线——只灰不划线，在浅色行里几乎看不出 */
.tree-node--inactive {
  opacity: 0.55;
}

.tree-node--inactive .tree-node__name {
  text-decoration: line-through;
  text-decoration-color: #8a93a5;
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

/* 偏差徽标（S-34）：色阶与偏差面板同一套 tone，提前绿/准时灰/晚红/超 1 天深红。 */
.tree-node__deviation {
  font-family: "SF Mono", Menlo, Consolas, monospace;
}
.tree-node__deviation--none {
  background: #eef1f6;
  color: #5b6472;
}
.tree-node__deviation--early {
  background: #e6f4ea;
  color: #1e8449;
}
.tree-node__deviation--ontime {
  background: #eef1f6;
  color: #1f3864;
}
.tree-node__deviation--late {
  background: #fdf1e3;
  color: #b9770e;
}
.tree-node__deviation--severe {
  background: #fdecea;
  color: #c0392b;
}

/* 公式格：固定宽度（不只是 min-width）+ 右对齐。
   宽度随内容变时，同一列在不同行长不一样，「列」就不存在了，
   汇总行也就无从对齐（S-19c2c：72px 与 utils/treeColumnLayout 的兜底宽一致）。 */
.tree-node__formula {
  flex: 0 0 72px;
  width: 72px;
  overflow: hidden;
  text-overflow: ellipsis;
  text-align: right;
  color: #1f3864;
  font-family: "SF Mono", Menlo, Consolas, monospace;
  font-size: 12px;
}
.tree-node__formula--failed {
  text-decoration: underline dotted #c0392b;
  cursor: help;
}
</style>
