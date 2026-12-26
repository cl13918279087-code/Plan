<script setup lang="ts">
/**
 * 内置报告面板（需求 V2.0 · 4.21.1，切片 S-17c）。
 *
 * <p>四张只读报告共用一个面板：顶部页签切 kind，打开/切页签即取数；
 * 汇总卡片可点（再点取消）把下方明细表收窄到该数字对应的贡献者。
 *
 * <p>两处静默错必须挡住：
 * <ul>
 *   <li>切页签很快时，旧请求晚到会把新页签的数据覆盖掉 → 用请求序号丢弃晚到响应；</li>
 *   <li>偏差看板无基线时后端报 E30222（文案是通用的「任务不存在或已删除」，L-87），
 *       按错误码判成「尚无生效基线」的空态，其它错误照常报错，不能都当成空。</li>
 * </ul>
 */
import { computed, onMounted, ref, watch } from 'vue'
import { ApiError } from '@/api/client'
import {
  fetchReport,
  type CriticalReport,
  type CriticalRow,
  type DeviationReport,
  type DeviationRow,
  type OverdueReport,
  type OverdueRow,
  type ReportData,
  type ReportKind,
  type WeeklyReport,
} from '@/api/report'
import {
  REPORT_KINDS,
  cardsFor,
  filterCritical,
  filterDeviation,
  filterOverdue,
  formatMinutes,
  formatSignedMinutes,
  formatTime,
  nextCard,
  reasonLabel,
  weeklySections,
  type ReportCard,
  type WeeklySection,
} from '@/utils/reportView'

const props = defineProps<{ planId: number }>()
const emit = defineEmits<{ (e: 'close'): void }>()

const kind = ref<ReportKind>('overdue')
const activeCard = ref('')
const data = ref<ReportData | null>(null)
const loading = ref(false)
const error = ref('')
/** 偏差看板无生效基线（E30222）是业务空态，不是错误。 */
const empty = ref(false)
/** 请求序号：只认最后一次发出的请求。 */
let seq = 0

const cards = computed<ReportCard[]>(() =>
  data.value ? cardsFor(kind.value, data.value) : [],
)

const overdue = computed<OverdueReport | null>(() =>
  kind.value === 'overdue' ? (data.value as OverdueReport) : null,
)
const overdueRows = computed<OverdueRow[]>(() =>
  filterOverdue(overdue.value?.rows, activeCard.value),
)

const weekly = computed<WeeklyReport | null>(() =>
  kind.value === 'weekly' ? (data.value as WeeklyReport) : null,
)
const weeklyVisible = computed<WeeklySection[]>(() =>
  weekly.value ? weeklySections(weekly.value, activeCard.value) : [],
)

const critical = computed<CriticalReport | null>(() =>
  kind.value === 'critical' ? (data.value as CriticalReport) : null,
)
const criticalRows = computed<CriticalRow[]>(() =>
  filterCritical(critical.value?.rows, activeCard.value),
)

const deviation = computed<DeviationReport | null>(() =>
  kind.value === 'deviation' ? (data.value as DeviationReport) : null,
)
const deviationRows = computed<DeviationRow[]>(() =>
  filterDeviation(
    deviation.value?.top,
    deviation.value?.affectedTaskPks,
    activeCard.value,
  ),
)

const emptyHint = computed(() => {
  switch (kind.value) {
    case 'overdue':
      return '没有逾期任务。'
    case 'weekly':
      return '本周没有开始、完成或里程碑任务。'
    case 'critical':
      return activeCard.value === 'negativeFloat'
        ? '没有时差为负的关键任务。'
        : '当前没有关键任务（或尚未重算）。'
    default:
      return '当前筛选下没有偏差明细。'
  }
})

async function load(): Promise<void> {
  const my = ++seq
  loading.value = true
  error.value = ''
  empty.value = false
  try {
    const r = await fetchReport(props.planId, kind.value)
    if (my !== seq) {
      return
    }
    data.value = r
  } catch (e) {
    if (my !== seq) {
      return
    }
    data.value = null
    if (e instanceof ApiError && e.code === 'E30222' && kind.value === 'deviation') {
      empty.value = true
    } else {
      error.value = (e instanceof Error ? e.message : String(e)) || '取报告失败'
    }
  } finally {
    if (my === seq) {
      loading.value = false
    }
  }
}

function selectKind(k: ReportKind): void {
  if (kind.value === k) {
    return
  }
  kind.value = k
}

function clickCard(c: ReportCard): void {
  if (!c.drill) {
    return
  }
  activeCard.value = nextCard(activeCard.value, c.key)
}

watch(kind, () => {
  activeCard.value = ''
  data.value = null
  void load()
})

onMounted(load)
</script>

<template>
  <section class="report-panel" data-test="report-panel">
    <header class="report-panel__head">
      <h3>内置报告（计划 {{ planId }}）</h3>
      <button class="secondary" data-test="report-close" @click="emit('close')">关闭</button>
    </header>

    <div class="report-tabs">
      <button
        v-for="k in REPORT_KINDS"
        :key="k.kind"
        class="secondary"
        :class="{ 'report-tab--active': kind === k.kind }"
        :data-test="`report-tab-${k.kind}`"
        @click="selectKind(k.kind)"
      >
        {{ k.label }}
      </button>
    </div>

    <p v-if="loading" class="muted" data-test="report-loading">加载中…</p>
    <p v-else-if="empty" class="muted" data-test="report-empty">
      当前计划尚无生效基线，无法生成偏差看板——请先在「基线」面板发布一条。
    </p>
    <p v-else-if="error" class="error" data-test="report-error">{{ error }}</p>

    <template v-else-if="data">
      <div class="report-cards">
        <template v-for="c in cards" :key="c.key">
          <button
            v-if="c.drill"
            class="report-card"
            :class="{ 'report-card--active': activeCard === c.key }"
            data-test="report-card"
            :data-key="c.key"
            :data-active="activeCard === c.key ? '1' : '0'"
            @click="clickCard(c)"
          >
            <span class="report-card__label">{{ c.label }}</span>
            <span class="report-card__value">{{ c.value }}</span>
          </button>
          <div v-else class="report-card report-card--static" data-test="report-card"
            :data-key="c.key" data-drill="0">
            <span class="report-card__label">{{ c.label }}</span>
            <span class="report-card__value">{{ c.value }}</span>
          </div>
        </template>
      </div>
      <p v-if="activeCard" class="muted" data-test="report-drill-hint">
        已按卡片收窄明细（再点一次取消）
      </p>

      <!-- ① 逾期任务 -->
      <template v-if="overdue">
        <p v-if="overdueRows.length === 0" class="muted" data-test="report-no-rows">
          {{ emptyHint }}
        </p>
        <table v-else class="report-table">
          <thead>
            <tr>
              <th>WBS</th><th>任务</th><th>计划完成</th><th>进度</th><th>延误</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="r in overdueRows" :key="r.taskPk" data-test="report-row">
              <td>{{ r.wbsCode ?? '—' }}</td>
              <td>{{ r.name }}</td>
              <td>{{ formatTime(r.planFinish) }}</td>
              <td>{{ r.progress }}%</td>
              <td>{{ formatMinutes(r.delayMinutes) }}</td>
            </tr>
          </tbody>
        </table>
      </template>

      <!-- ② 本周工作 -->
      <template v-if="weekly">
        <p v-if="weeklyVisible.every((s) => s.rows.length === 0)" class="muted"
          data-test="report-no-rows">
          {{ emptyHint }}
        </p>
        <template v-else>
          <div v-for="s in weeklyVisible" :key="s.key" data-test="weekly-section"
            :data-key="s.key">
            <h4>{{ s.title }}（{{ s.rows.length }} 条）</h4>
            <p v-if="s.rows.length === 0" class="muted">无</p>
            <table v-else class="report-table">
              <thead>
                <tr><th>WBS</th><th>任务</th><th>时间</th><th>进度</th></tr>
              </thead>
              <tbody>
                <tr v-for="r in s.rows" :key="`${s.key}-${r.taskPk}`" data-test="report-row">
                  <td>{{ r.wbsCode ?? '—' }}</td>
                  <td>{{ r.name }}</td>
                  <td>{{ formatTime(r.time) }}</td>
                  <td>{{ r.progress }}%</td>
                </tr>
              </tbody>
            </table>
          </div>
        </template>
      </template>

      <!-- ③ 关键任务看板 -->
      <template v-if="critical">
        <p v-if="criticalRows.length === 0" class="muted" data-test="report-no-rows">
          {{ emptyHint }}
        </p>
        <table v-else class="report-table">
          <thead>
            <tr>
              <th>WBS</th><th>任务</th><th>计划开始</th><th>计划完成</th><th>总时差</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="r in criticalRows" :key="r.taskPk" data-test="report-row">
              <td>{{ r.wbsCode ?? '—' }}</td>
              <td>{{ r.name }}</td>
              <td>{{ formatTime(r.planStart) }}</td>
              <td>{{ formatTime(r.planFinish) }}</td>
              <td>{{ formatMinutes(r.totalFloatMinutes) }}</td>
            </tr>
          </tbody>
        </table>
      </template>

      <!-- ④ 偏差看板 -->
      <template v-if="deviation">
        <p class="muted" data-test="report-baseline-no">
          对比基线 #{{ deviation.baselineNo }} · 可比 {{ deviation.summary.comparableCount }} 条
        </p>
        <p v-if="deviationRows.length === 0" class="muted" data-test="report-no-rows">
          {{ emptyHint }}
        </p>
        <table v-else class="report-table">
          <thead>
            <tr>
              <th>WBS</th><th>任务</th><th>完成偏差</th><th>传导</th><th>自身</th><th>原因</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(r, i) in deviationRows" :key="r.taskPk ?? `row-${i}`" data-test="report-row">
              <td>{{ r.wbsCode ?? '—' }}</td>
              <td>{{ r.name }}</td>
              <td>{{ formatSignedMinutes(r.finishMinutes) }}</td>
              <td>{{ formatMinutes(r.propagatedMinutes) }}</td>
              <td>{{ formatMinutes(r.selfMinutes) }}</td>
              <td>{{ reasonLabel(r.reason) }}</td>
            </tr>
          </tbody>
        </table>
      </template>
    </template>
  </section>
</template>

<style scoped>
.report-panel {
  border: 1px solid #d9d9d9;
  border-radius: 6px;
  padding: 12px 16px;
  margin: 12px 0;
  background: #fff;
}
.report-panel__head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.report-tabs {
  display: flex;
  gap: 8px;
  margin: 8px 0 12px;
}
.report-tab--active {
  font-weight: 600;
  border-color: #1677ff;
  color: #1677ff;
}
.report-cards {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 8px;
}
.report-card {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  padding: 8px 14px;
  border: 1px solid #d9d9d9;
  border-radius: 6px;
  background: #fafafa;
  cursor: pointer;
  text-align: left;
}
.report-card--static {
  cursor: default;
}
.report-card--active {
  border-color: #1677ff;
  background: #e6f4ff;
}
.report-card__label {
  font-size: 12px;
  color: #666;
}
.report-card__value {
  font-size: 16px;
  font-weight: 600;
}
.report-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}
.report-table th,
.report-table td {
  border-bottom: 1px solid #eee;
  padding: 4px 6px;
  text-align: left;
}
</style>
