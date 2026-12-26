<script setup lang="ts">
/**
 * 基线偏差面板（需求 V2.0 · 4.18，切片 S-12）。
 *
 * <p>只读：打开即取当前生效基线的对比结果。展示三块——汇总卡片（项目起止偏差、
 * 受影响数、传导 vs 自身）、逐任务偏差列、不可比/新增/删除的类别。
 *
 * <p>两处静默错必须挡住：后端无基线是**报错**（E30222），不能吞成一张全 0 的
 * 汇总卡片；不可比任务的偏差是 null，不能显示成「0」。
 */
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { fetchBaselineDiff, type BaselineDiffView } from '@/api/baseline'
import { ApiError } from '@/api/client'
import {
  ghostCandidates,
  kindLabel,
  summaryCards,
  toDiffRows,
  type DiffRow,
  type SummaryCard,
} from '@/utils/baselineDiffView'

const props = defineProps<{ planId: number }>()

const emit = defineEmits<{
  (e: 'close'): void
  /** 双层条（S-12b）：传基线幽灵条窗口；关闭传空数组。 */
  (e: 'ghost', bars: Array<{ taskPk: number; start: number; finish: number }>): void
}>()

const view = ref<BaselineDiffView | null>(null)
const cards = ref<SummaryCard[]>([])
const rows = ref<DiffRow[]>([])
const loading = ref(false)
const error = ref('')
/** 无基线是业务空态，不是错误（后端报错也要说人话）。 */
const empty = ref(false)
/** 双层条开关（默认关：基线色带是强视觉信号，不该一打开面板就覆上去）。 */
const ghostOn = ref(false)

onMounted(load)
// 离开面板必须把幽灵条关掉：否则关掉面板后图上还挂着旧的基线带，
// 用户会以为那就是当前计划的一部分。
onBeforeUnmount(() => {
  if (ghostOn.value) {
    emit('ghost', [])
  }
})

function toggleGhost(): void {
  ghostOn.value = !ghostOn.value
  if (!ghostOn.value || !view.value) {
    emit('ghost', [])
    return
  }
  emit('ghost', ghostCandidates(view.value))
}

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  empty.value = false
  try {
    const v = await fetchBaselineDiff(props.planId)
    view.value = v
    cards.value = summaryCards(v.summary)
    rows.value = toDiffRows(v.tasks ?? [])
  } catch (e) {
    view.value = null
    cards.value = []
    rows.value = []
    const msg = e instanceof Error ? e.message : String(e)
    // 按错误码判空态，不按文案：E30222 的文案是通用的「任务不存在或已删除」
    // （L-87，自定义说明被吞），按文案判会把无基线显示成「任务不存在」这种错误提示
    if (e instanceof ApiError && e.code === 'E30222') {
      empty.value = true
    } else {
      error.value = msg || '取基线对比失败'
    }
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <section class="diff-panel" data-test="baseline-diff-panel">
    <header class="diff-panel__head">
      <h3>
        基线偏差
        <span v-if="view" class="muted" data-test="diff-baseline-no">基线 #{{ view.baselineNo }}</span>
      </h3>
      <button class="secondary" data-test="diff-close" @click="emit('close')">关闭</button>
    </header>

    <p v-if="loading" class="muted">加载中…</p>
    <p v-else-if="empty" class="muted" data-test="diff-empty">
      当前计划尚无生效基线，无法对比——请先在「基线」面板发布一条。
    </p>
    <p v-else-if="error" class="error" data-test="diff-error">{{ error }}</p>

    <template v-else-if="view">
      <div class="diff-cards">
        <div v-for="c in cards" :key="c.key" class="diff-card"
          data-test="diff-card" :data-key="c.key" :data-tone="c.tone">
          <span class="diff-card__label">{{ c.label }}</span>
          <span class="diff-card__value">{{ c.value }}</span>
        </div>
      </div>

      <p v-if="rows.length === 0" class="muted" data-test="diff-no-task">基线与当前都没有可比任务。</p>      <label class="diff-ghost">
        <input type="checkbox" data-test="diff-ghost-toggle" :checked="ghostOn" @change="toggleGhost">
        在甘特上显示基线（双层条）
      </label>
      <table v-if="rows.length > 0" class="diff-table">
        <thead>
          <tr>
            <th>WBS</th><th>任务</th><th>类别</th>
            <th>基线</th><th>当前</th>
            <th>开始偏差</th><th>完成偏差</th><th>工期偏差</th><th>自身 / 传导</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="r in rows" :key="r.taskPk" data-test="diff-row"
            :data-kind="r.kind" :data-tone="r.tone">
            <td>{{ r.wbs }}</td>
            <td>{{ r.name }}</td>
            <td>{{ r.kindText }}</td>
            <td>{{ r.baselineText }}</td>
            <td>{{ r.currentText }}</td>
            <td data-test="diff-start">{{ r.start }}</td>
            <td data-test="diff-finish">{{ r.finish }}</td>
            <td>{{ r.duration }}</td>
            <td data-test="diff-breakdown">{{ r.breakdown }}</td>
          </tr>
        </tbody>
      </table>
      <p class="muted diff-legend">正数＝比基线晚；不可比任务显示「—」而非 0。类别：{{ kindLabel('ADDED') }}/{{ kindLabel('REMOVED') }}/{{ kindLabel('UNCOMPARABLE') }} 不计入偏差合计。</p>
    </template>
  </section>
</template>

<style scoped>
.diff-panel { padding: 8px 0; }
.diff-panel__head { display: flex; justify-content: space-between; align-items: center; }
.diff-cards { display: flex; flex-wrap: wrap; gap: 8px; margin: 8px 0; }
.diff-card { display: flex; flex-direction: column; min-width: 96px; padding: 6px 10px;
  border: 1px solid #d7dce5; border-radius: 4px; }
.diff-card__label { font-size: 12px; color: #6b7280; }
.diff-card__value { font-size: 16px; font-weight: 600; }
.diff-card[data-tone='late'] .diff-card__value { color: #b45309; }
.diff-card[data-tone='severe'] .diff-card__value { color: #b91c1c; }
.diff-card[data-tone='early'] .diff-card__value { color: #15803d; }
.diff-card[data-tone='ontime'] .diff-card__value { color: #15803d; }
.diff-table { width: 100%; border-collapse: collapse; font-size: 13px; }
.diff-table th, .diff-table td { border-bottom: 1px solid #eef1f6; padding: 4px 6px; text-align: left; }
tr[data-tone='late'] [data-test='diff-start'] { color: #b45309; }
tr[data-tone='severe'] [data-test='diff-start'] { color: #b91c1c; }
tr[data-tone='early'] [data-test='diff-start'] { color: #15803d; }
.diff-legend { font-size: 12px; }
</style>
