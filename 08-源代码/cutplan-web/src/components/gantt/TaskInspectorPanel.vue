<script setup lang="ts">
/**
 * 「为什么排在这里」面板（需求 V2.0 · 4.15，切片 S-09）。
 *
 * <p>只读：进来就取一次检查结果，不改任务、不参与保存。三件事必须做对：
 * 未排期不是错误（服务端返回 scheduled=false、factors 为空，要显示说明而不是报错）；
 * 五类因素按服务端顺序渲染（顺序即优先级，前端不得重排）；
 * 只有带 relatedTaskPk 的前置因素才有跳转按钮（其余因素点了只会跳到自己）。
 * 截止三级预警（4.24，S-14f）独立于排期状态：服务端给多少就渲染多少，标题不重算。
 */
import { ref, watch } from 'vue'
import { fetchInspection, type InspectionView } from '@/api/inspection'
import { atText, kindLabel, summaryText, toFactorRows, toWarningRows } from '@/utils/inspectorView'

const props = defineProps<{
  planId: number
  taskPk: number
}>()

const emit = defineEmits<{
  /** 跳转到驱动任务（由外层把抽屉切到那个任务）。 */
  (e: 'locate', taskPk: number): void
}>()

const view = ref<InspectionView | null>(null)
const loading = ref(false)
const error = ref('')
/** 请求序号：切换任务时旧请求的晚到响应不得覆盖新任务的结果。 */
let seq = 0

function messageOf(e: unknown): string {
  return e instanceof Error && e.message ? e.message : '取检查结果失败'
}

async function load(): Promise<void> {
  const mine = ++seq
  loading.value = true
  error.value = ''
  try {
    const res = await fetchInspection(props.planId, props.taskPk)
    if (mine !== seq) {
      return
    }
    view.value = res
  } catch (e) {
    if (mine !== seq) {
      return
    }
    view.value = null
    error.value = messageOf(e)
  } finally {
    if (mine === seq) {
      loading.value = false
    }
  }
}

watch(() => [props.planId, props.taskPk] as const, () => {
  view.value = null
  void load()
}, { immediate: true })
</script>

<template>
  <section class="inspect" data-test="inspect-panel">
    <p v-if="loading" class="inspect__hint" data-test="inspect-loading">加载中…</p>

    <p v-else-if="error" class="inspect__error" data-test="inspect-error">{{ error }}</p>

    <template v-else-if="view">
      <ul v-if="toWarningRows(view).length" class="inspect__warnings" data-test="inspect-warnings">
        <li v-for="(w, idx) in toWarningRows(view)" :key="idx" class="inspect__warning"
          data-test="inspect-warning" :data-level="w.level">
          <span class="tag tag--warn" data-test="warning-level">{{ w.levelText }}</span>
          <span data-test="warning-message">{{ w.message }}</span>
        </li>
      </ul>

      <p v-if="!view.scheduled" class="inspect__hint" data-test="inspect-unscheduled">
        该任务尚未排期，暂无驱动因素。
      </p>

      <template v-else>
        <header class="inspect__head">
          <span class="inspect__title" data-test="inspect-summary">{{ summaryText(view) }}</span>
          <span class="inspect__times" data-test="inspect-times">
            {{ atText(view.plannedStart) }} → {{ atText(view.plannedFinish) }}
          </span>
        </header>

        <p v-if="!view.factors || view.factors.length === 0" class="inspect__hint"
          data-test="inspect-empty">
          未找到驱动因素：该任务的时间不受约束、依赖或日历影响。
        </p>

        <ul v-else class="inspect__list" data-test="inspect-factors">
          <li v-for="(row, idx) in toFactorRows(view)" :key="idx" class="inspect__item"
            data-test="inspect-factor" :data-kind="row.kind">
            <div class="inspect__row">
              <span class="tag" data-test="factor-kind">{{ row.kindText }}</span>
              <span class="inspect__at" data-test="factor-at">{{ row.at }}</span>
              <span v-if="row.gainText" class="inspect__gain" data-test="factor-gain">
                {{ row.gainText }}
              </span>
              <span v-if="row.operatorText" class="inspect__operator" data-test="factor-operator">
                {{ row.operatorText }}
              </span>
              <button v-if="row.relatedTaskPk" class="btn btn--ghost" type="button"
                data-test="factor-locate" @click="emit('locate', row.relatedTaskPk)">
                查看驱动任务
              </button>
            </div>
            <p v-if="row.detail" class="inspect__detail" data-test="factor-detail">
              {{ row.detail }}
            </p>
            <p v-if="row.nonWorkingText" class="inspect__dates" data-test="factor-dates">
              {{ row.nonWorkingText }}
            </p>
          </li>
        </ul>
      </template>
    </template>

    <p v-else class="inspect__hint" data-test="inspect-idle">{{ kindLabel(null) }}</p>
  </section>
</template>

<style scoped>
.inspect {
  display: flex;
  flex-direction: column;
  gap: 10px;
  font-size: 13px;
}

.inspect__head {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.inspect__title {
  font-weight: 600;
}

.inspect__times {
  color: #666;
}

.inspect__hint {
  color: #666;
  margin: 0;
}

.inspect__error {
  color: #c0392b;
  margin: 0;
}

.inspect__list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.inspect__item {
  border: 1px solid #e5e5e5;
  border-radius: 4px;
  padding: 8px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.inspect__row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.tag {
  background: #eef3fb;
  border-radius: 3px;
  padding: 1px 6px;
}

.inspect__gain {
  color: #1a6b3c;
}

.inspect__operator {
  color: #666;
}

.inspect__detail,
.inspect__dates {
  margin: 0;
  color: #444;
}

.inspect__warnings {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.inspect__warning {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  border: 1px solid #f0c8c0;
  background: #fdf5f3;
  border-radius: 4px;
  padding: 6px 8px;
  color: #8a2b1c;
}

.tag--warn {
  background: #f7dcd4;
}
</style>
