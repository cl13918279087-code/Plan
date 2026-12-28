<script setup lang="ts">
/**
 * 任务编辑抽屉（T-S3-09）。
 *
 * <p>字段严格按设计 §7.3：名称、工期（值 + 单位）、负责人、阶段、系统、
 * 计划起止、时间锁定、完成确认。编号与层级不放进来——编号创建后不可改（E30104），
 * 层级通过拖拽或移动接口改，放进表单只会给用户一条注定失败的路。
 *
 * <p>保存必须带 version：并发校验的唯一依据。保存成功后用服务端返回的
 * version 回填，否则第二次保存会被自己刚提交的旧版本号挡下来。
 */
import { computed, ref, watch } from 'vue'
import { EditLockError, VersionConflictError } from '@/api/client'
import { createDependency, removeDependency } from '@/api/schedule'
import { patchActual, setActive, updateTask,
  type ActualAction, type ActualPatch } from '@/api/task'
import { actualActions, validateCorrection } from '@/utils/actualView'
import NameSuggestInput from '@/components/common/NameSuggestInput.vue'
import { loadAdviceEnabled, loadNameHistory, rememberName, saveAdviceEnabled,
  suggestDependencyDirection } from '@/utils/autocomplete'
import EditLockHint from '@/components/gantt/EditLockHint.vue'
import TaskInspectorPanel from '@/components/gantt/TaskInspectorPanel.vue'
import TaskPathPanel from '@/components/gantt/TaskPathPanel.vue'
import TaskCustomFieldsPanel from '@/components/gantt/TaskCustomFieldsPanel.vue'
import { useEditLock, type LockView } from '@/composables/useEditLock'
import { useTaskStore } from '@/stores/taskStore'
import type { TaskConflictPayload, TaskVO } from '@/types'

/** 工期单位（与后端 DurationUnit 一致）。 */
const UNITS = [
  { value: 'MINUTE', label: '分钟', minutes: 1 },
  { value: 'HOUR', label: '小时', minutes: 60 },
  { value: 'DAY', label: '天', minutes: 1440 },
  { value: 'WEEK', label: '周', minutes: 10080 },
] as const

type UnitValue = typeof UNITS[number]['value']

const props = defineProps<{
  /** 要编辑的任务主键；为 null 时抽屉关闭。 */
  taskPk: number | null
  planId: number
  /** 保存成功后通知外部刷新（树、甘特、依赖线）。 */
}>()

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'saved', taskPk: number): void
  /** 「为什么排在这里」里点了驱动任务：外层把抽屉切到那个任务。 */
  (e: 'locate', taskPk: number): void
  /** 链路面板的甘特高亮（空数组＝关掉高亮）。 */
  (e: 'highlight', pks: number[]): void
  /**
   * 版本冲突：交给三列弹窗处理（T-S3-10）。
   *
   * <p>带上「本地待提交值」与「载入时基线」两份快照：弹窗要用它们和服务端当前值
   * 拼三列对比。抽屉自己不知道基线，它只是把当时载入的样子交出去。
   */
  (e: 'conflict', payload: TaskConflictPayload,
    mine: Record<string, unknown>, base: Record<string, unknown>): void
  /**
   * 激活落库且服务端要求重算（4.23/S-16c 的 `rescheduleRequired`）：
   * 重算是两步流程（预览→确认），抽屉不自己静默应用，交给外层跑预览。
   */
  (e: 'reactivated', taskPk: number): void
}>()

const taskStore = useTaskStore()

const task = computed<TaskVO | null>(() =>
  props.taskPk === null ? null : taskStore.get(props.taskPk) ?? null)

/** 标签页：编辑 / 为什么排在这里（4.15） / 链路（4.16）；切换任务时回到编辑。 */
const tab = ref<'edit' | 'inspect' | 'path' | 'fields'>('edit')

const saving = ref(false)
const error = ref('')
const conflictNotice = ref('')
/** 别人正持有这把锁：不禁止用户看（看不需要锁），只禁止保存。 */
const lockConflict = ref<LockView | null>(null)
/** 载入时的字段基线：三列弹窗的「当前值」列靠它，抽屉自身只负责记住它。 */
const baseSnapshot = ref<Record<string, unknown>>({})

/** 实际执行（4.14.2）的态：声明在切换 watcher 之前——immediate 回调在 setup 里就跑。 */
const actualBusy = ref(false)
const actualError = ref('')
const correctOpen = ref(false)
const correctForm = ref({ actualStart: '', actualFinish: '', reason: '' })

/** 停用/激活（4.23）的态：同样声明在切换 watcher 之前，immediate 回调要用。 */
const activeBusy = ref(false)
const activeError = ref('')

const actualState = computed(() => actualActions({
  status: task.value?.status ?? '',
  progress: task.value?.progress ?? 0,
}))

const { acquire: acquireLock, release: releaseLock } = useEditLock()

/** 表单模型：与任务分离，取消时直接丢弃。 */
interface FormModel {
  name: string
  durationValue: number
  durationUnit: UnitValue
  ownerId: number | null
  stageId: number | null
  systemId: number | null
  planStart: string
  planFinish: string
  timeLocked: boolean
  confirmFinished: boolean
}

const form = ref<FormModel>(blankForm())

function blankForm(): FormModel {
  return {
    name: '',
    durationValue: 0,
    durationUnit: 'MINUTE',
    ownerId: null,
    stageId: null,
    systemId: null,
    planStart: '',
    planFinish: '',
    timeLocked: false,
    confirmFinished: false,
  }
}

/** ISO → `datetime-local` 需要的本地无时区格式。 */
function toLocalInput(iso: string | null): string {
  if (!iso) {
    return ''
  }
  const d = new Date(iso)
  const pad = (n: number): string => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
    + `T${pad(d.getHours())}:${pad(d.getMinutes())}`
}

/** `datetime-local` → ISO（按浏览器本地时区解释，与展示一致）。 */
function fromLocalInput(value: string): string | null {
  if (!value) {
    return null
  }
  const d = new Date(value)
  return Number.isNaN(d.getTime()) ? null : d.toISOString()
}

/** 任务切换时重置表单：带着上一个任务的值打开是最容易改错数据的方式。 */
watch(() => props.taskPk, (pk, previousPk) => {
  const t = task.value
  tab.value = 'edit'
  error.value = ''
  conflictNotice.value = ''
  lockConflict.value = null
  actualError.value = ''
  activeError.value = ''
  correctOpen.value = false
  correctForm.value = { actualStart: '', actualFinish: '', reason: '' }
  if (previousPk !== null && previousPk !== undefined && previousPk !== pk) {
    void releaseLock(previousPk)
  }
  if (!t) {
    form.value = blankForm()
    baseSnapshot.value = {}
    return
  }
  form.value = {
    name: t.name ?? '',
    durationValue: t.durationMinutes ?? 0,
    // 打开时统一用分钟显示：把 1440 分钟猜成「1 天」会让人以为工期有单位换算
    durationUnit: 'MINUTE',
    ownerId: t.ownerId ?? null,
    stageId: t.stageId ?? null,
    systemId: t.systemId ?? null,
    planStart: toLocalInput(t.planStart),
    planFinish: toLocalInput(t.planFinish),
    timeLocked: !!t.timeLocked,
    confirmFinished: false,
  }
  baseSnapshot.value = snapshotOf(
    t.name, t.planStart, t.planFinish, t.durationMinutes,
    t.ownerId, t.stageId, t.systemId, t.timeLocked)
  lockConflict.value = null
  void openLock(t.taskPk)
}, { immediate: true })

/**
 * 打开抽屉时抢锁。
 *
 * <p>抢不到不拦截打开：用户得能看到任务内容才能判断「等一会儿再改」还是
 * 「这活儿本来就是我的」。拦的是保存，提示放在行内。
 */
async function openLock(taskPk: number): Promise<void> {
  const ok = await acquireLock(taskPk)
  lockConflict.value = ok ? null : (useEditLock().lockedByOther(taskPk) ?? null)
}

/** 抽屉的关闭动作：先还锁，再关。两个关闭按钮都走这里。 */
async function close(): Promise<void> {
  const pk = props.taskPk
  if (pk !== null) {
    await releaseLock(pk)
  }
  lockConflict.value = null
  emit('close')
}

/** 统一形状的字段快照，本地值与基线用同一个函数，行对行能比。 */
function snapshotOf(name: string, planStart: string | null, planFinish: string | null,
                    durationMinutes: number, ownerId: number | null, stageId: number | null,
                    systemId: number | null, timeLocked: boolean): Record<string, unknown> {
  return { name, planStart, planFinish, durationMinutes, ownerId, stageId, systemId, timeLocked }
}

/** 本地待提交值：工期要从「值 + 单位」合成分钟，与服务端同一个口径才能比对。 */
function pendingValues(): Record<string, unknown> {
  const unit = UNITS.find(u => u.value === form.value.durationUnit)
  const minutes = durationReadonly.value
    ? (task.value?.durationMinutes ?? 0)
    : form.value.durationValue * (unit?.minutes ?? 1)
  return snapshotOf(form.value.name.trim(), fromLocalInput(form.value.planStart),
    fromLocalInput(form.value.planFinish), minutes, form.value.ownerId,
    form.value.stageId, form.value.systemId, form.value.timeLocked)
}

/** 汇总任务工期自动汇总，工期输入必须禁用（E30204）。 */
const durationReadonly = computed(() => !!task.value?.isSummary)

const canSave = computed(() => !saving.value && !!task.value
  && form.value.name.trim().length > 0 && lockConflict.value === null)

/**
 * 依赖：入边（前置）与出边（后继）。
 *
 * <p>store 里的依赖表是「前置 → 后继」分组：key 是前置任务主键，value 是它的后继列表。
 * 取反了会得到一个看着合理、其实左右颠倒的依赖区（前置里列出的是后继）。
 */
const predecessors = computed(() => {
  const pk = task.value?.taskPk
  if (pk === undefined) {
    return []
  }
  const list: { pk: number; name: string }[] = []
  for (const [predPk, succPks] of taskStore.dependencies) {
    if (!succPks.includes(pk)) {
      continue
    }
    const t = taskStore.get(predPk)
    list.push({ pk: predPk, name: t ? `${t.taskId} ${t.name}` : String(predPk) })
  }
  return list
})

const successors = computed(() => {
  const pk = task.value?.taskPk
  if (pk === undefined) {
    return []
  }
  const out: { pk: number; name: string }[] = []
  for (const succPk of taskStore.dependencies.get(pk) ?? []) {
    const t = taskStore.get(succPk)
    out.push({ pk: succPk, name: t ? `${t.taskId} ${t.name}` : String(succPk) })
  }
  return out
})

/** 可选的前置任务：排除自己（自环）。成环交给服务端判。 */
const predecessorOptions = computed(() => {
  const self = task.value?.taskPk
  return taskStore.orderedPks
    .filter(pk => pk !== self && !predecessors.value.some(p => p.pk === pk))
    .map(pk => {
      const t = taskStore.get(pk)
      return { pk, name: t ? `${t.taskId} ${t.name}` : String(pk) }
    })
})

const newPredecessorPk = ref<number | null>(null)

/** 自动完成（4.22 / S-26）开关：默认开，关掉后名称建议与方向建议都不再打扰。 */
const suggestEnabled = ref(loadAdviceEnabled())
const nameHistory = ref<string[]>(loadNameHistory())

function dismissSuggestions(): void {
  suggestEnabled.value = false
  saveAdviceEnabled(false)
}

/** 名称建议的候选：本计划已有任务名（快照，不随表单变）。 */
const planTaskNames = computed<string[]>(() => {
  const out: string[] = []
  for (const pk of taskStore.orderedPks) {
    const t = taskStore.get(pk)
    if (t?.name) {
      out.push(t.name)
    }
  }
  return out
})

/**
 * 依赖方向建议（4.22）：选完前置任务就判「是不是填反了」。
 *
 * <p>只提示不拦截——判据是关键词与计划时间，可能不成立；用户仍可以直接点「添加」。
 */
const depAdvice = computed(() => {
  const self = task.value
  const predPk = newPredecessorPk.value
  if (!self || predPk === null || predPk === self.taskPk) {
    return null
  }
  const pred = taskStore.get(predPk)
  if (!pred) {
    return null
  }
  return suggestDependencyDirection(
    { name: pred.name, planStart: pred.planStart, planFinish: pred.planFinish },
    { name: self.name, planStart: self.planStart, planFinish: self.planFinish },
  )
})

async function addDependency(): Promise<void> {
  const self = task.value
  const predPk = newPredecessorPk.value
  if (!self || predPk === null) {
    return
  }
  error.value = ''
  try {
    await createDependency(self.taskPk, predPk)
    newPredecessorPk.value = null
    emit('saved', self.taskPk)
  } catch (e) {
    error.value = messageOf(e)
  }
}

async function dropDependency(predPk: number): Promise<void> {
  const self = task.value
  if (!self) {
    return
  }
  error.value = ''
  try {
    await removeDependency(self.taskPk, predPk)
    emit('saved', self.taskPk)
  } catch (e) {
    error.value = messageOf(e)
  }
}

/**
 * 实际时间（4.14.2）：开始 / 完成是自动打点（时间取服务端时钟），修正走同一条 PATCH。
 *
 * <p>成功后只 emit saved：外层会整棵重载，版本号随之刷新。
 * 这里不把 {@code TaskUpdated} 当任务快照 merge 进 store——它只有 taskPk/version，
 * 合并进去会把只有四个字段的半个对象冒充成任务（名称、日期全丢），界面直接空白。
 */

/** 当前是否活动：字段缺省（老数据）按活动处理，与树/甘特的置灰口径一致。 */
const isActive = computed<boolean>(() => task.value?.active !== false)

/**
 * 停用 / 激活（4.23）。
 *
 * <p>必须带 task.version：与保存同一条乐观锁，不带就会把别人刚改的版本号擦掉。
 * 汇总任务禁止停用（服务端也会拒），这里直接禁用按钮省一次注定失败的请求。
 * 成功后只 emit：外层整棵重载才拿得到服务端归一化后的快照与新版本号。
 */
async function toggleActive(): Promise<void> {
  const t = task.value
  if (!t || activeBusy.value || t.isSummary) {
    return
  }
  activeBusy.value = true
  activeError.value = ''
  try {
    const result = await setActive(t.taskPk, t.version, !isActive.value)
    emit('saved', t.taskPk)
    if (result.rescheduleRequired) {
      emit('reactivated', t.taskPk)
    }
  } catch (e) {
    activeError.value = messageOf(e)
  } finally {
    activeBusy.value = false
  }
}

/** 检查器里清空了截止日期（4.24，S-31）：只 emit saved，外层整棵重载拿新版本号。 */
function onDeadlineCleared(): void {
  const t = task.value
  if (t) {
    emit('saved', t.taskPk)
  }
}

function openCorrection(): void {
  actualError.value = ''
  correctForm.value = { actualStart: '', actualFinish: '', reason: '' }
  correctOpen.value = true
}

async function submitActual(action: ActualAction): Promise<void> {
  const t = task.value
  if (!t || actualBusy.value) {
    return
  }
  if (action === 'START' && !actualState.value.canStart) {
    return
  }
  if (action === 'FINISH' && !actualState.value.canFinish) {
    return
  }
  const payload: ActualPatch = { version: t.version, action }
  if (action === 'CORRECT') {
    const input = {
      reason: correctForm.value.reason,
      actualStart: fromLocalInput(correctForm.value.actualStart),
      actualFinish: fromLocalInput(correctForm.value.actualFinish),
    }
    const problem = validateCorrection(input)
    if (problem) {
      actualError.value = problem
      return
    }
    payload.actualStart = input.actualStart
    payload.actualFinish = input.actualFinish
    payload.reason = input.reason.trim()
  }
  actualBusy.value = true
  actualError.value = ''
  try {
    await patchActual(t.taskPk, payload)
    if (action === 'CORRECT') {
      correctOpen.value = false
    }
    emit('saved', t.taskPk)
  } catch (e) {
    actualError.value = messageOf(e)
  } finally {
    actualBusy.value = false
  }
}

async function save(): Promise<void> {
  const t = task.value
  if (!t || !canSave.value) {
    return
  }
  saving.value = true
  error.value = ''
  conflictNotice.value = ''
  try {
    const result = await updateTask(t.taskPk, {
      version: t.version,
      name: form.value.name.trim(),
      durationValue: durationReadonly.value ? undefined : form.value.durationValue,
      durationUnit: durationReadonly.value ? undefined : form.value.durationUnit,
      ownerId: form.value.ownerId,
      stageId: form.value.stageId,
      systemId: form.value.systemId,
      planStart: fromLocalInput(form.value.planStart),
      planFinish: fromLocalInput(form.value.planFinish),
      timeLocked: form.value.timeLocked,
      confirmFinished: form.value.confirmFinished,
    })
    // 服务端返回的是新快照，直接合并：拿本地改的值冒充服务端结果，
    // 一旦服务端做了归一化（比如按日历取整），界面就会显示一个库里的假时间
    if (result && typeof result === 'object' && 'taskPk' in result) {
      taskStore.merge([result as TaskVO])
    }
    // 起过的名字记进历史建议（下一次同类任务能少打几个字）
    nameHistory.value = rememberName(form.value.name)
    emit('saved', t.taskPk)
    emit('close')
  } catch (e) {
    if (e instanceof VersionConflictError) {
      conflictNotice.value = `该任务已被他人更新（服务端版本 ${e.conflict.currentVersion}），请逐项确认要保留的值。`
      emit('conflict', e.conflict, pendingValues(), baseSnapshot.value)
    } else if (e instanceof EditLockError) {
      // 打开抽屉到点保存之间锁被别人拿走：不弹窗，只提示并锁住保存按钮
      lockConflict.value = {
        taskPk: t.taskPk,
        holderName: e.holderName,
        holderId: e.holderId,
        mine: false,
        remainingSeconds: e.remainingSeconds,
      }
      error.value = `${e.holderName} 正在编辑该任务，你的修改暂时不能保存。`
    } else {
      error.value = messageOf(e)
    }
  } finally {
    saving.value = false
  }
}

function messageOf(e: unknown): string {
  return e instanceof Error && e.message ? e.message : '操作失败'
}
</script>

<template>
  <aside v-if="task" class="drawer" role="dialog" aria-label="任务编辑">
    <header class="drawer__head">
      <span class="drawer__title">编辑 {{ task.taskId }}</span>
      <button class="btn btn--ghost" type="button" data-test="close"
        @click="close">关闭</button>
    </header>

    <nav class="drawer__tabs" role="tablist">
      <button class="drawer__tab" :class="{ 'drawer__tab--on': tab === 'edit' }" type="button"
        role="tab" data-test="tab-edit" @click="tab = 'edit'">编辑</button>
      <button class="drawer__tab" :class="{ 'drawer__tab--on': tab === 'inspect' }" type="button"
        role="tab" data-test="tab-inspect" @click="tab = 'inspect'">为什么排在这里</button>
      <button class="drawer__tab" :class="{ 'drawer__tab--on': tab === 'path' }" type="button"
        role="tab" data-test="tab-path" @click="tab = 'path'">链路</button>
      <button class="drawer__tab" :class="{ 'drawer__tab--on': tab === 'fields' }" type="button"
        role="tab" data-test="tab-fields" @click="tab = 'fields'">自定义字段</button>
    </nav>

    <template v-if="tab === 'edit'">

    <div v-if="task.isSummary" class="notice">
      汇总任务的时间与工期由子任务汇总，不能直接修改。
    </div>

    <div class="active-row">
      <button class="btn" type="button" data-test="set-active"
        :disabled="activeBusy || task.isSummary"
        @click="toggleActive">{{ isActive ? '停用' : '激活' }}</button>
      <span class="muted">{{ isActive
        ? '停用后按零工期参与排程，不进关键路径与进度汇总'
        : '激活后原工期恢复，需重算下游' }}</span>
    </div>
    <p v-if="activeError" class="error" data-test="active-error">{{ activeError }}</p>

    <label class="field">
      <span class="field__label">名称</span>
      <NameSuggestInput
        v-if="suggestEnabled"
        v-model="form.name"
        test-id="name"
        :plan-names="planTaskNames"
        :history-names="nameHistory"
      />
      <input v-else v-model="form.name" class="input" type="text" maxlength="200" data-test="name">
    </label>

    <div class="field field--row">
      <label class="field__grow">
        <span class="field__label">工期</span>
        <input v-model.number="form.durationValue" class="input" type="number" min="0"
          :disabled="durationReadonly" data-test="duration">
      </label>
      <label class="field__unit">
        <span class="field__label">单位</span>
        <select v-model="form.durationUnit" class="input" :disabled="durationReadonly"
          data-test="unit">
          <option v-for="u in UNITS" :key="u.value" :value="u.value">{{ u.label }}</option>
        </select>
      </label>
    </div>

    <div class="field field--row">
      <label class="field__grow">
        <span class="field__label">开始</span>
        <input v-model="form.planStart" class="input" type="datetime-local" data-test="start">
      </label>
      <label class="field__grow">
        <span class="field__label">完成</span>
        <input v-model="form.planFinish" class="input" type="datetime-local" data-test="finish">
      </label>
    </div>

    <label class="field field--row">
      <input v-model="form.timeLocked" type="checkbox" data-test="locked">
      <span>锁定时间（重算不得移动此任务）</span>
    </label>

    <label v-if="task.progress >= 100" class="field field--row">
      <input v-model="form.confirmFinished" type="checkbox" data-test="confirm-finished">
      <span>该任务已完成，确认修改时间</span>
    </label>

    <section class="deps">
      <h4 class="deps__title">前置任务（{{ predecessors.length }}）</h4>
      <ul v-if="predecessors.length" class="deps__list">
        <li v-for="dep in predecessors" :key="dep.pk" class="deps__item">
          <span>{{ dep.name }}</span>
          <button class="btn btn--ghost" type="button" data-test="drop-dep"
            @click="dropDependency(dep.pk)">移除</button>
        </li>
      </ul>
      <p v-else class="deps__empty">无前置</p>

      <div class="deps__add">
        <select v-model="newPredecessorPk" class="input" data-test="dep-select">
          <option :value="null">选择任务…</option>
          <option v-for="opt in predecessorOptions" :key="opt.pk" :value="opt.pk">
            {{ opt.name }}
          </option>
        </select>
        <button class="btn" type="button" :disabled="newPredecessorPk === null"
          data-test="add-dep" @click="addDependency">添加</button>
      </div>
      <p v-if="suggestEnabled && depAdvice && depAdvice.verdict === 'suspicious'"
        class="deps__advice" data-test="dep-advice">
        {{ depAdvice.message }}
        <button class="btn btn--ghost" type="button" data-test="dep-advice-off"
          @click="dismissSuggestions">关闭建议</button>
      </p>

      <h4 class="deps__title">后继任务（{{ successors.length }}）</h4>
      <ul v-if="successors.length" class="deps__list">
        <li v-for="dep in successors" :key="dep.pk" class="deps__item">{{ dep.name }}</li>
      </ul>
      <p v-else class="deps__empty">无后继</p>
    </section>

    <section class="actual">
      <h4 class="deps__title">实际执行（{{ task.progress }}%）</h4>
      <div class="actual__row">
        <button class="btn" type="button" data-test="actual-start"
          :disabled="actualBusy || !actualState.canStart"
          @click="submitActual('START')">开始</button>
        <button class="btn" type="button" data-test="actual-finish"
          :disabled="actualBusy || !actualState.canFinish"
          @click="submitActual('FINISH')">完成</button>
        <button class="btn btn--ghost" type="button" data-test="actual-correct"
          :disabled="actualBusy" @click="openCorrection">修正</button>
      </div>

      <div v-if="correctOpen" class="actual__dialog" data-test="actual-dialog">
        <label class="field">
          <span class="field__label">实际开始</span>
          <input v-model="correctForm.actualStart" class="input" type="datetime-local"
            data-test="actual-start-input">
        </label>
        <label class="field">
          <span class="field__label">实际完成</span>
          <input v-model="correctForm.actualFinish" class="input" type="datetime-local"
            data-test="actual-finish-input">
        </label>
        <label class="field">
          <span class="field__label">修正原因（必填，进审计）</span>
          <textarea v-model="correctForm.reason" class="input" rows="2" maxlength="500"
            data-test="actual-reason" />
        </label>
        <div class="actual__row">
          <button class="btn" type="button" data-test="actual-cancel"
            @click="correctOpen = false">取消</button>
          <button class="btn btn--primary" type="button" data-test="actual-submit"
            :disabled="actualBusy" @click="submitActual('CORRECT')">提交修正</button>
        </div>
      </div>

      <p v-if="actualError" class="error" data-test="actual-error">{{ actualError }}</p>
    </section>

    <p v-if="lockConflict" class="lock-row" data-test="lock-row">
      <EditLockHint :lock="lockConflict" />
      <span class="muted">可先查看，等对方释放后再保存。</span>
    </p>

    <p v-if="error" class="error" data-test="error">{{ error }}</p>
    <p v-if="conflictNotice" class="conflict" data-test="conflict">{{ conflictNotice }}</p>

    <footer class="drawer__foot">
      <button class="btn btn--ghost" type="button" data-test="cancel" @click="close">取消</button>
      <button class="btn btn--primary" type="button" :disabled="!canSave"
        data-test="save" @click="save">{{ saving ? '保存中…' : '保存' }}</button>
    </footer>
    </template>

    <TaskInspectorPanel v-else-if="tab === 'inspect'" :plan-id="planId" :task-pk="task.taskPk"
      :version="task.version" :deadline="task.deadline ?? null"
      @locate="emit('locate', $event)" @cleared="onDeadlineCleared" />

    <TaskPathPanel v-else-if="tab === 'path'" :plan-id="planId" :task-pk="task.taskPk"
      @locate="emit('locate', $event)" @highlight="emit('highlight', $event)" />

    <TaskCustomFieldsPanel v-else :plan-id="planId" :task-pk="task.taskPk" />
  </aside>
</template>

<style scoped>
.drawer {
  position: absolute;
  top: 0;
  right: 0;
  bottom: 0;
  width: 360px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px;
  overflow-y: auto;
  background: #fff;
  border-left: 1px solid #dfe3e8;
  box-shadow: -2px 0 8px rgba(0, 0, 0, 0.06);
  z-index: 30;
}

.active-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.actual {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding-top: 8px;
  border-top: 1px solid #eef0f3;
}

.actual__row {
  display: flex;
  gap: 8px;
}

.actual__dialog {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 8px;
  border: 1px solid #dfe3e8;
  border-radius: 4px;
  background: #fafbfc;
}

.lock-row {
  display: flex;
  gap: 8px;
  align-items: center;
  margin: 0;
  padding: 6px 8px;
  background: #fff8e6;
  border-radius: 4px;
}

.drawer__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.drawer__title {
  font-weight: 600;
}

.drawer__tabs {
  display: flex;
  gap: 4px;
  border-bottom: 1px solid #e5e5e5;
  padding-bottom: 4px;
}

.drawer__tab {
  background: none;
  border: none;
  padding: 4px 8px;
  font-size: 13px;
  cursor: pointer;
  color: #666;
}

.drawer__tab--on {
  color: #1a4b8c;
  font-weight: 600;
  border-bottom: 2px solid #1a4b8c;
}

.notice {
  padding: 6px 8px;
  font-size: 12px;
  color: #8a5a00;
  background: #fff7e6;
  border-radius: 4px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.field--row {
  flex-direction: row;
  align-items: center;
  gap: 8px;
}

.field__grow {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.field__unit {
  display: flex;
  width: 96px;
  flex-direction: column;
  gap: 4px;
}

.field__label {
  font-size: 12px;
  color: #5c6670;
}

.input {
  width: 100%;
  padding: 4px 6px;
  font: inherit;
  color: inherit;
  border: 1px solid #c9d0d8;
  border-radius: 4px;
}

.deps {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding-top: 8px;
  border-top: 1px solid #eceff2;
}

.deps__title {
  margin: 0;
  font-size: 13px;
}

.deps__list {
  margin: 0;
  padding: 0;
  list-style: none;
}

.deps__item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 2px 0;
  font-size: 13px;
}

.deps__empty {
  margin: 0;
  font-size: 12px;
  color: #8b959e;
}

.deps__add {
  display: flex;
  gap: 6px;
}

.deps__advice {
  margin: 6px 0 0;
  padding: 6px 8px;
  border-radius: 4px;
  background: #fff7e6;
  border: 1px solid #ffd591;
  font-size: 12px;
  color: #ad4e00;
}

.drawer__foot {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: auto;
  padding-top: 8px;
  border-top: 1px solid #eceff2;
}

.btn {
  padding: 4px 10px;
  font: inherit;
  background: #f4f6f8;
  border: 1px solid #c9d0d8;
  border-radius: 4px;
  cursor: pointer;
}

.btn--primary {
  color: #fff;
  background: #2e5496;
  border-color: #2e5496;
}

.btn--ghost {
  background: transparent;
}

.btn:disabled {
  cursor: not-allowed;
  opacity: 0.5;
}

.error {
  margin: 0;
  font-size: 12px;
  color: #b3261e;
}

.conflict {
  margin: 0;
  font-size: 12px;
  color: #8a5a00;
}
</style>
