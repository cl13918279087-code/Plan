<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { buildCalendar, shiftWindow, type CalendarItem, type CalendarMode } from '@/utils/calendarView'
import { useTaskStore } from '@/stores/taskStore'
import { useRouter } from 'vue-router'

/**
 * 日历视图（S-21，需求 4.7）。
 *
 * <p>数据与甘特同源：一次 `taskStore.loadPlan` 取全量叶子任务，本地按月 / 周归格
 * （`utils/calendarView`）。不新开后端接口，也不复用甘特的分页视窗——
 * 日历要的是「当月有哪些天有活」，分页会把同一天的任务切到两页。
 *
 * <p>折叠：每格直排上限 `MAX_PER_DAY` 条，其余折成「+N 更多」；点它就地展开该格，
 * 不去请求后端（数据本来就在手里）。
 */
const props = defineProps<{ planId: string }>()

const taskStore = useTaskStore()
const router = useRouter()
const mode = ref<CalendarMode>('month')
/** 窗口锚点（毫秒）；翻页与「回到今天」改它。 */
const anchor = ref<number>(Date.now())
const expanded = ref<Set<string>>(new Set())
const loading = ref(false)
const error = ref('')

const planIdNum = computed(() => Number(props.planId))

const model = computed(() => buildCalendar(anchor.value, [...taskStore.byId.values()], mode.value))

const WEEK_HEADERS = ['周一', '周二', '周三', '周四', '周五', '周六', '周日']

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    taskStore.reset()
    await taskStore.loadPlan(planIdNum.value)
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

onMounted(load)
watch(() => props.planId, load)

function go(delta: number): void {
  anchor.value = shiftWindow(anchor.value, mode.value, delta)
  expanded.value = new Set()
}

function today(): void {
  anchor.value = Date.now()
  expanded.value = new Set()
}

function switchMode(next: CalendarMode): void {
  mode.value = next
  expanded.value = new Set()
}

function toggleDay(key: string): void {
  const next = new Set(expanded.value)
  if (next.has(key)) {
    next.delete(key)
  } else {
    next.add(key)
  }
  expanded.value = next
}

/** 一格直排的条数上限：展开后不再截断。 */
function isExpanded(key: string): boolean {
  return expanded.value.has(key)
}

function itemLabel(item: CalendarItem): string {
  return `${item.kind === 'milestone' ? '◆ ' : ''}${item.name}（${item.wbsCode}）${item.timeText}`
}
</script>

<template>
  <section>
    <h2>日历视图 · 计划 {{ planId }}</h2>

    <div class="toolbar">
      <button class="secondary" data-test="open-timeline" @click="router.push({ name: 'timeline', params: { planId } })">时间线</button>
      <button class="secondary" data-test="prev" @click="go(-1)">上一{{ mode === 'month' ? '月' : '周' }}</button>
      <button class="secondary" data-test="today" @click="today">今天</button>
      <button class="secondary" data-test="next" @click="go(1)">下一{{ mode === 'month' ? '月' : '周' }}</button>
      <button class="secondary" :class="{ active: mode === 'month' }" data-test="mode-month"
        @click="switchMode('month')">月</button>
      <button class="secondary" :class="{ active: mode === 'week' }" data-test="mode-week"
        @click="switchMode('week')">周</button>
      <span class="muted" data-test="title">{{ model.title }}</span>
      <span class="muted">窗口内 {{ model.taskCount }} 个任务</span>
    </div>

    <p class="muted">◆ 里程碑；红框为截止日期；每格最多直排 3 条，超出点「+N 更多」就地展开。</p>
    <p v-if="loading" class="muted">加载中…</p>
    <p v-else-if="error" class="error" data-test="error">{{ error }}</p>
    <div v-else class="cal-grid" :data-mode="mode">
      <div v-for="h in WEEK_HEADERS" :key="h" class="cal-head">{{ h }}</div>
      <div v-for="day in model.days" :key="day.key" class="cal-cell"
        :class="{ 'cal-cell--out': !day.inMonth, 'cal-cell--deadline': day.deadlines.length > 0 }"
        :data-day="day.key" :data-deadline="day.deadlines.length || undefined">
        <div class="cal-date">{{ day.key.slice(8) }}</div>
        <div v-if="day.deadlines.length > 0" class="cal-deadline"
          :title="day.deadlines.map((d) => `截止：${d.name}（${d.wbsCode}）${d.timeText}`).join('\n')">
          截止 {{ day.deadlines.length }}
        </div>

        <div v-for="item in day.starts" :key="`s-${item.taskPk}`" class="cal-item cal-item--start"
          :title="itemLabel(item)">{{ itemLabel(item) }}</div>
        <div v-for="item in day.finishes" :key="`f-${item.taskPk}`" class="cal-item cal-item--finish"
          :title="itemLabel(item)">{{ itemLabel(item) }}</div>
        <div v-for="item in day.ongoing" :key="`o-${item.taskPk}`" class="cal-item cal-item--ongoing"
          :title="itemLabel(item)">{{ itemLabel(item) }}</div>

        <div v-if="mode === 'week'" class="cal-hours" data-test="hours">
          <span v-for="h in 24" :key="h" class="cal-hour"
            :class="{ 'cal-hour--busy': day.busyHours.includes(h - 1) }"
            :title="`${h - 1}:00`" />
        </div>

        <button v-if="day.overflow > 0 && !isExpanded(day.key)" class="cal-more" data-test="more"
          @click="toggleDay(day.key)">+{{ day.overflow }} 更多</button>
        <button v-else-if="isExpanded(day.key)" class="cal-more" data-test="collapse"
          @click="toggleDay(day.key)">收起</button>
      </div>
    </div>
  </section>
</template>

<style scoped>
.cal-grid {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  gap: 4px;
}

.cal-head {
  font-weight: 600;
  font-size: 12px;
  color: #666;
  text-align: center;
}

.cal-cell {
  border: 1px solid #e5e5e5;
  border-radius: 4px;
  min-height: 96px;
  padding: 4px;
  overflow: hidden;
}

.cal-cell--deadline {
  border-color: #d4380d;
  box-shadow: inset 0 0 0 1px #d4380d;
}

.cal-deadline {
  font-size: 11px;
  color: #d4380d;
  margin-bottom: 2px;
}

.cal-cell--out {
  background: #fafafa;
  color: #aaa;
}

.cal-date {
  font-size: 12px;
  font-weight: 600;
  margin-bottom: 2px;
}

.cal-item {
  font-size: 12px;
  line-height: 1.5;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  padding: 0 3px;
  border-radius: 2px;
  margin-bottom: 2px;
}

.cal-item--start {
  background: #e6f4ff;
}

.cal-item--finish {
  background: #e6ffed;
}

.cal-item--ongoing {
  background: #fff7e6;
}

.cal-hours {
  display: flex;
  gap: 1px;
  margin: 2px 0;
}

.cal-hour {
  flex: 1;
  height: 6px;
  background: #f0f0f0;
  border-radius: 1px;
}

.cal-hour--busy {
  background: #fa8c16;
}

.cal-more {
  font-size: 12px;
  padding: 0 4px;
  cursor: pointer;
}
</style>