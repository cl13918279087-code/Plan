<script setup lang="ts">
/**
 * 「为什么排在这里」面板（需求 V2.0 · 4.15，切片 S-09）。
 *
 * <p>只读：进来就取一次检查结果，不改任务、不参与保存。三件事必须做对：
 * 未排期不是错误（服务端返回 scheduled=false、factors 为空，要显示说明而不是报错）；
 * 五类因素按服务端顺序渲染（顺序即优先级，前端不得重排）；
 * 只有带 relatedTaskPk 的前置因素才有跳转按钮（其余因素点了只会跳到自己）。
 * 截止三级预警（4.24，S-14f）独立于排期状态：服务端给多少就渲染多少，标题不重算。
 * 清空截止日期（4.24，S-31）是唯一写操作：必须带 version（同一把乐观锁），
 * 清空成功后本面板立刻隐藏按钮并抛 cleared 让外层重载——否则用旧版本号再点一次
 * 必然撞 E30220，用户看到的是「保存冲突」而不是「已经清空了」。
 */
import { ref, watch } from 'vue'
import { fetchInspection, type InspectionView } from '@/api/inspection'
import { fetchUserNames } from '@/api/user'
import { clearDeadline, updateTask } from '@/api/task'
import { fromLocalInput, toLocalInput } from '@/utils/deadlineInput'
import { atText, kindLabel, summaryText, toFactorRows, toWarningRows } from '@/utils/inspectorView'
import type { NameMap } from '@/utils/userView'

const props = defineProps<{
  planId: number
  taskPk: number
  /** 乐观锁版本（A-03 同一把锁）：清空截止日期必带。 */
  version: number
  /** 当前截止日期；null/缺省＝未设，不渲染清空按钮（点了也不会有任何变化）。 */
  deadline?: string | null
}>()

const emit = defineEmits<{
  /** 跳转到驱动任务（由外层把抽屉切到那个任务）。 */
  (e: 'locate', taskPk: number): void
  /** 截止日期已清空：外层据此整棵重载（拿新版本号与消失的预警）。 */
  (e: 'cleared'): void
  /** 截止日期已设置/修改（S-31b）：外层同样整棵重载，防用旧版本号再提交。 */
  (e: 'deadline-set'): void
}>()

const view = ref<InspectionView | null>(null)
/** 操作人编号 → 姓名（S-39b）；取不到就是空表，界面回落「操作人 #编号」。 */
const names = ref<NameMap>({})
const loading = ref(false)
const error = ref('')
const clearing = ref(false)
const clearError = ref('')
/** 本次挂载内已清空成功：按钮不再渲染，防用旧 version 二次提交撞乐观锁。 */
const cleared = ref(false)
/** 设置/修改截止日期的内联表单（S-31b）。 */
const editing = ref(false)
const draft = ref('')
const saving = ref(false)
const saveError = ref('')
/** 请求序号：切换任务时旧请求的晚到响应不得覆盖新任务的结果。 */
let seq = 0

function messageOf(e: unknown): string {
  return e instanceof Error && e.message ? e.message : '取检查结果失败'
}

async function load(): Promise<void> {
  const mine = ++seq
  loading.value = true
  error.value = ''
  // 换了任务先把上一份姓名清掉：否则新任务的因素会挂上旧任务操作人的姓名
  names.value = {}
  try {
    const res = await fetchInspection(props.planId, props.taskPk)
    if (mine !== seq) {
      return
    }
    view.value = res
    void loadNames(mine, res)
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

/**
 * 取操作人姓名（S-39b）。
 *
 * <p>失败静默回落编号：姓名是锦上添花，不能因为取名接口挂了就把「为什么排在这里」整页
 * 报错挡住。晚到的响应（已切别的任务）丢弃。
 */
async function loadNames(mine: number, res: InspectionView): Promise<void> {
  const ids = (res.factors ?? []).map((f) => f.operatorId)
  if (ids.every((id) => id === null || id === undefined)) {
    return
  }
  try {
    const got = await fetchUserNames(ids)
    if (mine !== seq) {
      return
    }
    names.value = got
  } catch {
    if (mine !== seq) {
      return
    }
    names.value = {}
  }
}

async function onClearDeadline(): Promise<void> {
  if (clearing.value || cleared.value) {
    return
  }
  clearing.value = true
  clearError.value = ''
  try {
    await clearDeadline(props.taskPk, props.version)
    cleared.value = true
    emit('cleared')
    // 预警是服务端按截止日期算的：清空后不重取，界面上还挂着「超出任务截止」
    await load()
  } catch (e) {
    clearError.value = messageOf(e)
  } finally {
    clearing.value = false
  }
}

/** 打开设置表单：带着现有截止日期（本地时区）预填，没有就留空。 */
function openDeadlineEditor(): void {
  draft.value = toLocalInput(props.deadline ?? null)
  saveError.value = ''
  editing.value = true
}

function closeDeadlineEditor(): void {
  editing.value = false
  saveError.value = ''
}

/**
 * 保存截止日期（4.24）。只发 `{version, deadline}`：A-03 的 PATCH 里 null 是「本次不改」，
 * 少传字段不会动到时间/工期；deadline 按本地时区转 ISO，否则用户填的 23:00 会偏 8 小时。
 */
async function onSaveDeadline(): Promise<void> {
  if (saving.value) {
    return
  }
  const iso = fromLocalInput(draft.value)
  if (!iso) {
    saveError.value = '请选择截止日期与时间'
    return
  }
  saving.value = true
  saveError.value = ''
  try {
    await updateTask(props.taskPk, { version: props.version, deadline: iso })
    editing.value = false
    cleared.value = false
    emit('deadline-set')
    // 预警与因素是服务端按截止日期算的：不重取，界面上还是旧的预警
    await load()
  } catch (e) {
    saveError.value = e instanceof Error && e.message ? e.message : '保存截止日期失败'
  } finally {
    saving.value = false
  }
}

watch(() => [props.planId, props.taskPk] as const, () => {
  view.value = null
  cleared.value = false
  clearError.value = ''
  editing.value = false
  saveError.value = ''
  void load()
}, { immediate: true })

// 外层重载后截止日期可能变了（含被清空）：表单须跟着重置，否则用旧值再提交一次
watch(() => props.deadline, () => {
  if (!saving.value) {
    editing.value = false
    saveError.value = ''
  }
})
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

      <p v-if="props.deadline && !cleared" class="inspect__deadline" data-test="inspect-deadline">
        <span data-test="deadline-text">截止日期：{{ atText(props.deadline) }}</span>
        <button v-if="!editing" class="btn btn--ghost" type="button" data-test="edit-deadline"
          :disabled="clearing" @click="openDeadlineEditor">修改截止日期</button>
        <button class="btn btn--ghost" type="button" data-test="clear-deadline"
          :disabled="clearing" @click="onClearDeadline">
          {{ clearing ? '清空中…' : '清空截止日期' }}
        </button>
      </p>
      <p v-if="clearError" class="inspect__error" data-test="clear-error">{{ clearError }}</p>

      <div class="inspect__deadline" data-test="deadline-form">
        <button v-if="!editing && (!props.deadline || cleared)" class="btn btn--ghost" type="button"
          data-test="open-deadline" @click="openDeadlineEditor">设置截止日期</button>
        <template v-else>
          <input v-model="draft" class="input" type="datetime-local" data-test="deadline-input">
          <button class="btn btn--primary" type="button" data-test="save-deadline"
            :disabled="saving" @click="onSaveDeadline">{{ saving ? '保存中…' : '保存' }}</button>
          <button class="btn btn--ghost" type="button" data-test="cancel-deadline"
            :disabled="saving" @click="closeDeadlineEditor">取消</button>
        </template>
      </div>
      <p v-if="saveError" class="inspect__error" data-test="deadline-error">{{ saveError }}</p>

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
          <li v-for="(row, idx) in toFactorRows(view, names)" :key="idx" class="inspect__item"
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

.inspect__deadline {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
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
