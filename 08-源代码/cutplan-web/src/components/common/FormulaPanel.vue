<script setup lang="ts">
/**
 * 公式列配置面板（A-18，F-4.5.3）。
 *
 * <p>整表保存：列表顺序就是甘特上的展示顺序，所以只做「加一行 / 删一行 / 上下移」，
 * 不做单列增删改接口——那会让「顺序变了」这件事没有一个地方能一次说清。
 *
 * <p>保存后才做校验并落库：语法错、引用非法、成环都在后端一次判完并给出列名，
 * 前端不重复实现一套规则（重复实现必然与后端漂移，最后两边都不可信）。
 *
 * <p>超过 10 列只告警不阻断：那是性能边界，不是正确性边界。
 */
import { computed, onMounted, ref } from 'vue'
import {
  fetchFormulaColumns,
  saveFormulaColumns,
  type FormulaColumnInput,
  type FormulaColumnVO,
} from '@/api/formula'

const props = defineProps<{ planId: number }>()

const emit = defineEmits<{
  (e: 'close'): void
  /** 配置已落库：调用方应重拉公式值所在的数据。 */
  (e: 'saved'): void
}>()

/** 可直接引用的基础字段（与后端白名单一致，只作提示，服务端仍会校验）。 */
const BASE_FIELDS = [
  { key: 'duration_minutes', label: '工期（分钟）', kind: '数值' },
  { key: 'progress', label: '完成百分比', kind: '数值' },
  { key: 'plan_start', label: '计划开始', kind: '日期' },
  { key: 'plan_finish', label: '计划完成', kind: '日期' },
]

const rows = ref<FormulaColumnInput[]>([])
const loading = ref(false)
const saving = ref(false)
const warning = ref('')
const error = ref('')
const notice = ref('')

const canSave = computed(() => !saving.value && !loading.value)

onMounted(load)

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    const columns = await fetchFormulaColumns(props.planId)
    rows.value = columns.map((column: FormulaColumnVO) => ({
      fieldKey: column.fieldKey,
      fieldName: column.fieldName,
      expression: column.expression,
      decimals: column.decimals,
      summaryRule: column.summaryRule ?? 'SELF',
      summaryAggregation: column.summaryAggregation ?? 'SUM',
    }))
  } catch (e) {
    error.value = e instanceof Error ? e.message : '读取公式列失败'
  } finally {
    loading.value = false
  }
}

function addRow(): void {
  rows.value.push({
    fieldKey: '',
    fieldName: '',
    expression: '',
    decimals: 0,
    summaryRule: 'SELF',
    summaryAggregation: 'SUM',
  })
}

function removeRow(index: number): void {
  rows.value.splice(index, 1)
}

/** 上移/下移只改顺序；顺序即展示顺序，所以它本身就是要提交的内容。 */
function move(index: number, delta: -1 | 1): void {
  const target = index + delta
  if (target < 0 || target >= rows.value.length) {
    return
  }
  const list = rows.value
  const [item] = list.splice(index, 1)
  list.splice(target, 0, item)
}

async function save(): Promise<void> {
  saving.value = true
  error.value = ''
  notice.value = ''
  warning.value = ''
  try {
    const result = await saveFormulaColumns(props.planId, rows.value.map((row) => ({
      fieldKey: row.fieldKey.trim(),
      fieldName: row.fieldName.trim(),
      expression: row.expression.trim(),
      decimals: Number(row.decimals) || 0,
      summaryRule: row.summaryRule ?? 'SELF',
      summaryAggregation: row.summaryAggregation ?? 'SUM',
    })))
    warning.value = result.warning ?? ''
    notice.value = `已保存 ${result.columns.length} 个公式列`
    emit('saved')
  } catch (e) {
    // 后端会一次性说清是哪一列、哪种错（键格式/语法/引用/成环），原样展示
    error.value = e instanceof Error ? e.message : '保存公式列失败'
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="dialog-mask">
    <div class="dialog" data-test="formula-panel">
      <h3>公式列 · 计划 {{ planId }}</h3>

      <p class="hint">
        引用字段要加花括号：
        <code v-for="field in BASE_FIELDS" :key="field.key" class="field-chip">
          {{ '{' + field.key + '}' }}（{{ field.kind }}）
        </code>
        ；日期差用 <code>DAYS({{ '{plan_finish}' }}, {{ '{plan_start}' }})</code>。
        公式列之间也可互相引用（如 <code>{{ '{float_days}' }} * 24</code>），保存时会检查成环。
      </p>

      <p v-if="loading" class="muted">读取中…</p>

      <table v-else class="list" data-test="formula-list">
        <thead>
          <tr>
            <th class="col-key">列键</th>
            <th class="col-name">标题</th>
            <th>表达式</th>
            <th class="col-dec">小数位</th>
            <th class="col-rule">摘要取值</th>
            <th class="col-agg">聚合方式</th>
            <th class="col-act">操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(row, index) in rows" :key="index" :data-test="`formula-row-${index}`">
            <td>
              <input v-model="row.fieldKey" data-test="formula-key" maxlength="50"
                placeholder="如 float_days" />
            </td>
            <td>
              <input v-model="row.fieldName" data-test="formula-name" maxlength="100"
                placeholder="如 浮动天数" />
            </td>
            <td>
              <input v-model="row.expression" data-test="formula-expression"
                placeholder="如 DAYS({plan_finish}, {plan_start})" />
            </td>
            <td>
              <select v-model.number="row.decimals" data-test="formula-decimals">
                <option :value="0">0</option>
                <option :value="1">1</option>
                <option :value="2">2</option>
              </select>
            </td>
            <td>
              <select v-model="row.summaryRule" data-test="formula-rule">
                <option value="SELF">自身字段</option>
                <option value="AGGREGATE">聚合子任务</option>
              </select>
            </td>
            <td>
              <select v-model="row.summaryAggregation" data-test="formula-agg"
                :disabled="(row.summaryRule ?? 'SELF') !== 'AGGREGATE'">
                <option value="SUM">求和 SUM</option>
                <option value="AVG">平均 AVG</option>
                <option value="MIN">最小 MIN</option>
                <option value="MAX">最大 MAX</option>
                <option value="COUNT">计数 COUNT</option>
              </select>
            </td>
            <td class="ops">
              <button class="secondary" data-test="formula-up" :disabled="index === 0"
                @click="move(index, -1)">↑</button>
              <button class="secondary" data-test="formula-down"
                :disabled="index === rows.length - 1" @click="move(index, 1)">↓</button>
              <button class="secondary" data-test="formula-remove"
                @click="removeRow(index)">删除</button>
            </td>
          </tr>
        </tbody>
      </table>

      <p v-if="!loading && rows.length === 0" class="muted" data-test="formula-empty">
        暂无公式列，点「新增一列」开始配置
      </p>

      <p v-if="error" class="error" data-test="formula-error">{{ error }}</p>
      <p v-if="warning" class="warn" data-test="formula-warning">{{ warning }}</p>
      <p v-if="notice" class="ok" data-test="formula-notice">{{ notice }}</p>

      <div class="actions">
        <button class="secondary" data-test="formula-add" @click="addRow">新增一列</button>
        <span class="spacer"></span>
        <button data-test="formula-save" :disabled="!canSave" @click="save">
          {{ saving ? '保存中…' : '保存' }}
        </button>
        <button class="secondary" @click="emit('close')">关闭</button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.dialog-mask {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.35);
  display: flex;
  align-items: center;
  justify-content: center;
}
.dialog {
  background: #fff;
  border-radius: 8px;
  padding: 16px 20px;
  min-width: 640px;
  max-width: 880px;
}
.hint { color: #666; font-size: 12px; line-height: 1.9; }
.field-chip { background: #f4f6fa; padding: 1px 4px; border-radius: 3px; margin-right: 4px; }
.muted { color: #888; font-size: 12px; }
.error { color: #c0392b; }
.warn { color: #b9770e; }
.ok { color: #1e8449; }
.list { width: 100%; border-collapse: collapse; font-size: 13px; }
.list th, .list td { border: 1px solid #eee; padding: 4px 6px; text-align: left; }
.list input { width: 100%; box-sizing: border-box; }
.col-key { width: 120px; }
.col-name { width: 120px; }
.col-dec { width: 72px; }
.col-rule { width: 110px; }
.col-agg { width: 110px; }
.col-act { width: 150px; }
.ops { display: flex; gap: 4px; }
.actions { display: flex; gap: 8px; align-items: center; margin-top: 12px; }
.spacer { flex: 1 1 auto; }
</style>