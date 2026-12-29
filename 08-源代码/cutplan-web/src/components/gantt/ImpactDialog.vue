<script setup lang="ts">
import { computed, ref } from 'vue'
import type { PreviewResultVO } from '@/types'

/**
 * 重算影响面板（T-S3-07 的「预览后应用」环节）。
 *
 * <p>为什么必须先弹这个：拖一下条，下游可能有几十个任务跟着动。
 * 不先给用户看清单就直接落库，等于让他在不知情的情况下改了自己的计划——
 * 这在割接窗口里不可接受。
 *
 * <p>有冲突时必须**显式勾选**才能继续（默认不勾）。
 * 默认勾上等于默认接受冲突，用户点「确定」时根本不会注意到自己同意了冲突。
 */
const props = defineProps<{
  preview: PreviewResultVO
  busy?: boolean
}>()

const emit = defineEmits<{
  (e: 'confirm', acceptConflicts: boolean): void
  (e: 'cancel'): void
}>()

/** 字段名给人看的说法：接口里是列名，用户认的是中文。 */
const FIELD_LABEL: Record<string, string> = {
  plan_start: '开始时间',
  plan_finish: '完成时间',
  duration_minutes: '工期',
}

/** 任务主键 → 冲突说明。冲突在服务端是独立数组，渲染时才并到行上。 */
const conflictByPk = computed(() => {
  const map = new Map<number, string>()
  for (const conflict of props.preview.conflicts) {
    map.set(conflict.taskPk, conflict.message || conflict.type)
  }
  return map
})

/** 表格行：一条字段变更一行，冲突并到同任务的行上。 */
const rows = computed(() => props.preview.items.map(item => ({
  key: `${item.taskPk}-${item.field}`,
  taskPk: item.taskPk,
  taskId: item.taskId,
  field: FIELD_LABEL[item.field] ?? item.field,
  before: item.before ?? '—',
  after: item.after ?? '—',
  conflict: conflictByPk.value.get(item.taskPk) ?? '',
})))

/**
 * 排程警告（负 lag 被压到前置开始 / 约束被违反）。
 *
 * <p>服务端在预览里给了 warnings，此前弹窗一个字都不显示＝用户点「确认应用」时
 * 并不知道有任务的开始时间被夹取或约束没满足（那些任务在清单里与正常变动长得一样）。
 */
const warnings = computed(() => {
  const idByPk = new Map<number, string>()
  for (const item of props.preview.items) {
    idByPk.set(item.taskPk, item.taskId)
  }
  return (props.preview.warnings ?? []).map((w, index) => ({
    key: `${w.taskPk}-${w.code}-${index}`,
    taskLabel: idByPk.get(w.taskPk) ?? `#${w.taskPk}`,
    detail: w.detail || w.code,
  }))
})

const hasConflict = computed(() => props.preview.conflicts.length > 0)

/** 用户是否勾选了「接受冲突」（默认不勾）。 */
const acceptConflicts = ref(false)

const canConfirm = computed(() => !props.busy && (!hasConflict.value || acceptConflicts.value))

function onConfirm(): void {
  if (!canConfirm.value) {
    return
  }
  emit('confirm', acceptConflicts.value)
}
</script>

<template>
  <div class="mask">
    <div class="dialog" role="dialog" aria-modal="true">
      <h3>变更影响确认</h3>

      <p class="summary">
        本次修改将影响 <strong>{{ preview.summary.changed }}</strong> 个任务。
        <span v-if="hasConflict" class="danger">
          其中 {{ preview.conflicts.length }} 条存在冲突。
        </span>
      </p>

      <ul v-if="warnings.length" class="warnings" data-test="impact-warnings">
        <li v-for="w in warnings" :key="w.key">
          {{ w.taskLabel }}：{{ w.detail }}
        </li>
      </ul>

      <div class="table-wrap">
        <table>
          <thead>
            <tr>
              <th>任务</th>
              <th>字段</th>
              <th>原值</th>
              <th>新值</th>
              <th>冲突</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in rows" :key="item.key"
              :class="{ 'row--conflict': !!item.conflict }">
              <td>{{ item.taskId }}</td>
              <td>{{ item.field }}</td>
              <td>{{ item.before }}</td>
              <td>{{ item.after }}</td>
              <td>{{ item.conflict }}</td>
            </tr>
          </tbody>
        </table>
      </div>

      <label v-if="hasConflict" class="accept">
        <input v-model="acceptConflicts" type="checkbox" />
        我已知悉上述冲突，仍要应用（冲突项会按冲突策略处理）
      </label>

      <div class="actions">
        <button class="secondary" :disabled="busy" @click="emit('cancel')">放弃</button>
        <button :disabled="!canConfirm" @click="onConfirm">
          {{ busy ? '应用中…' : '确认应用' }}
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.mask {
  position: fixed;
  inset: 0;
  background: rgba(20, 26, 40, 0.42);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 50;
}

.dialog {
  width: 680px;
  max-height: 76vh;
  display: flex;
  flex-direction: column;
  background: #fff;
  border-radius: 6px;
  padding: 20px 22px;
  box-shadow: 0 12px 32px rgba(20, 26, 40, 0.24);
}

h3 {
  margin: 0 0 10px;
  font-size: 16px;
}

.summary {
  margin: 0 0 12px;
  font-size: 13px;
  color: #333c4d;
}

.danger {
  color: #b3261e;
}

.warnings {
  margin: 0 0 12px;
  padding: 8px 10px 8px 26px;
  max-height: 96px;
  overflow: auto;
  background: rgba(180, 120, 20, 0.08);
  border: 1px solid rgba(180, 120, 20, 0.32);
  border-radius: 4px;
  font-size: 12px;
  color: #7a5200;
  word-break: break-all;
}

.table-wrap {
  flex: 1 1 auto;
  overflow: auto;
  border: 1px solid #e4e8ef;
  border-radius: 4px;
}

table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
}

th,
td {
  padding: 6px 8px;
  text-align: left;
  border-bottom: 1px solid #eef1f6;
  vertical-align: top;
  word-break: break-all;
}

th {
  position: sticky;
  top: 0;
  background: #f5f7fb;
  color: #5a6478;
  font-weight: 600;
}

.row--conflict {
  background: rgba(179, 38, 30, 0.06);
}

.accept {
  margin-top: 12px;
  font-size: 12px;
  color: #b3261e;
  display: flex;
  gap: 6px;
  align-items: flex-start;
}

.actions {
  margin-top: 16px;
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>
