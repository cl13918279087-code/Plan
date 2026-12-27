<script setup lang="ts">
/**
 * 公式列汇总行（4.20，A-20）。
 *
 * <p>范围必须由用户显式选（ALL / VISIBLE），前端不替后端猜默认值：
 * 「全计划」与「当前筛选」的合计数字在同一屏上含义完全不同。
 *
 * <p>只展示后端回传的数值/基数/失败数：前端不重算聚合，也不把缺失值显示成 0。
 */
import { computed, onMounted, ref, watch } from 'vue'
import {
  fetchFormulaSummary,
  type FormulaColumnVO,
  type FormulaSummaryVO,
  type SummaryScope,
} from '@/api/formula'
import { projectSummary } from '@/utils/formulaView'
import { alignSummarySpans, type TreeColumnLayout } from '@/utils/treeColumnLayout'

const props = defineProps<{
  planId: number
  columns: FormulaColumnVO[]
  /** 当前筛选/展开后的可见任务（VISIBLE 范围用） */
  visibleTaskPks: number[]
  /**
   * 任务树量到的公式列布局（S-19c2c）。
   * 未传/未量到时汇总格回到自适应排列（不报错、不错位，只是不对齐树列）。
   */
  columnLayout?: TreeColumnLayout | null
}>()

const scope = ref<SummaryScope>('ALL')
const summary = ref<FormulaSummaryVO | null>(null)
const loading = ref(false)
const error = ref('')

let seq = 0

const cells = computed(() => projectSummary(summary.value, props.columns))

/**
 * 按树列布局定位后的格子（null = 还没量到，走原来的 inline 排列）。
 * 只算有布局的行：列宽变了但还没重新量时马上回退，不让新旧坐标混用。
 */
const spans = computed(() =>
  alignSummarySpans(props.columnLayout, cells.value.map((c) => c.key)))

const positionedStyle = computed(() => {
  const width = props.columnLayout?.treeWidth ?? 0
  return width > 0 ? { width: `${width}px` } : {}
})

/** 每列按配置里的聚合方式提交；未配置的列交给后端默认（SUM）。 */
const aggregations = computed<Record<string, 'SUM' | 'AVG' | 'MIN' | 'MAX' | 'COUNT'>>(() => {
  const map: Record<string, 'SUM' | 'AVG' | 'MIN' | 'MAX' | 'COUNT'> = {}
  for (const column of props.columns) {
    if (column.summaryAggregation) {
      map[column.fieldKey] = column.summaryAggregation
    }
  }
  return map
})

const columnKey = computed(() => props.columns.map((c) => c.fieldKey).join(','))

async function load(): Promise<void> {
  if (props.columns.length === 0) {
    summary.value = null
    error.value = ''
    return
  }
  const mine = ++seq
  loading.value = true
  error.value = ''
  try {
    const result = await fetchFormulaSummary(
      props.planId,
      scope.value,
      scope.value === 'VISIBLE' ? props.visibleTaskPks : undefined,
      aggregations.value,
    )
    if (mine !== seq) {
      return
    }
    summary.value = result
  } catch (e) {
    if (mine !== seq) {
      return
    }
    // 汇总失败不拖垮主视图：清空数字并提示，任务树照常可用
    summary.value = null
    error.value = e instanceof Error ? e.message : '汇总行加载失败'
  } finally {
    if (mine === seq) {
      loading.value = false
    }
  }
}

onMounted(load)

watch(() => [props.planId, columnKey.value, scope.value], () => {
  void load()
})

watch(() => props.visibleTaskPks.length, () => {
  if (scope.value === 'VISIBLE') {
    void load()
  }
})
</script>

<template>
  <div v-if="columns.length > 0" class="summary-row" data-test="formula-summary">
    <div class="summary-row__head">
      <span class="summary-row__label">汇总行</span>
      <span class="scope">
        <button class="secondary" data-test="summary-scope-all"
          :class="{ active: scope === 'ALL' }" @click="scope = 'ALL'">全计划</button>
        <button class="secondary" data-test="summary-scope-visible"
          :class="{ active: scope === 'VISIBLE' }" @click="scope = 'VISIBLE'">当前筛选</button>
      </span>
      <span v-if="loading" class="muted">汇总中…</span>
      <span v-else-if="error" class="error" data-test="formula-summary-error">{{ error }}</span>
      <span v-else-if="summary" class="muted">
        <span data-test="formula-summary-total">共 {{ summary.totalRows }} 行</span>
      </span>
    </div>
    <div v-if="!loading && !error && cells.length > 0" class="cells"
      :class="{ 'cells--aligned': spans !== null }" :style="positionedStyle" data-test="summary-cells">
      <span v-for="(cell, index) in cells" :key="cell.key"
        class="cell"
        :class="{ 'cell--positioned': spans !== null }"
        :style="spans !== null ? { left: `${spans[index].left}px`, width: `${spans[index].width}px` } : {}"
        :data-test="`summary-cell-${cell.key}`">
        <span class="cell__value" :data-test="`summary-value-${cell.key}`">
          {{ cell.text === '' ? '—' : cell.text }}
        </span>
        <span class="cell__meta" :data-test="`summary-counted-${cell.key}`">基数 {{ cell.counted }}</span>
        <span v-if="cell.failed > 0" class="cell__failed"
          :data-test="`summary-failed-${cell.key}`">失败 {{ cell.failed }}</span>
      </span>
    </div>
  </div>
</template>

<style scoped>
.summary-row {
  display: flex;
  flex-direction: column;
  gap: 4px;
  border-top: 1px solid #eee;
  background: #fafbfd;
  font-size: 12px;
}
.summary-row__head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  padding: 6px 8px 0;
}
.summary-row__label { font-weight: 600; }
.scope { display: flex; gap: 4px; }
.scope .active { background: #2d5cff; color: #fff; }
/* 未量到列布局：保持原来的自适应排列 */
.cells { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; padding: 0 8px 6px; }
/* 已量到：与任务树同宽同原点，格子按树里量到的 left/width 绝对定位 */
.cells--aligned {
  position: relative;
  display: block;
  height: 40px;
  padding: 0;
  margin-bottom: 6px;
}
.cell { display: inline-flex; gap: 4px; align-items: baseline; }
.cell--positioned {
  position: absolute;
  top: 0;
  flex-direction: column;
  align-items: flex-end;
  gap: 0;
  overflow: hidden;
  white-space: nowrap;
  text-align: right;
}
.cell__value { font-weight: 600; }
.cell__meta { color: #888; }
.cell__failed { color: #c0392b; }
.muted { color: #888; }
.error { color: #c0392b; }
</style>
