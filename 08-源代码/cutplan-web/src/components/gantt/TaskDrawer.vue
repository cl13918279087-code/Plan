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
import { createDependency, removeDependency } from '@/api/schedule'
import { updateTask } from '@/api/task'
import { useTaskStore } from '@/stores/taskStore'
import type { TaskVO } from '@/types'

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
  /** 版本冲突：交给 T-S3-10 的三列弹窗处理（任务主键 + 本地快照 + 服务端版本）。 */
  (e: 'conflict', taskPk: number, local: TaskVO, serverVersion: number): void
}>()

const taskStore = useTaskStore()

const task = computed<TaskVO | null>(() =>
  props.taskPk === null ? null : taskStore.get(props.taskPk) ?? null)

const saving = ref(false)
const error = ref('')
const conflictNotice = ref('')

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
watch(() => props.taskPk, () => {
  const t = task.value
  error.value = ''
  conflictNotice.value = ''
  if (!t) {
    form.value = blankForm()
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
}, { immediate: true })

/** 汇总任务工期自动汇总，工期输入必须禁用（E30204）。 */
const durationReadonly = computed(() => !!task.value?.isSummary)

const canSave = computed(() => !saving.value && !!task.value
  && form.value.name.trim().length > 0)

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
    emit('saved', t.taskPk)
    emit('close')
  } catch (e) {
    const conflictVersion = conflictVersionOf(e)
    if (conflictVersion !== null) {
      conflictNotice.value = `该任务已被他人更新（服务端版本 ${conflictVersion}），请重新载入后再改。`
      emit('conflict', t.taskPk, t, conflictVersion)
    } else {
      error.value = messageOf(e)
    }
  } finally {
    saving.value = false
  }
}

function messageOf(e: unknown): string {
  const anyErr = e as { response?: { data?: { message?: string } }; message?: string }
  return anyErr?.response?.data?.message || anyErr?.message || '操作失败'
}

/** 从 409 响应里取服务端版本号；不是版本冲突则返回 null。 */
function conflictVersionOf(e: unknown): number | null {
  const anyErr = e as {
    response?: { status?: number; data?: { code?: string; data?: { version?: number } } }
  }
  const resp = anyErr?.response
  if (resp?.status !== 409 || resp.data?.code !== 'E30220') {
    return null
  }
  return resp.data?.data?.version ?? null
}
</script>

<template>
  <aside v-if="task" class="drawer" role="dialog" aria-label="任务编辑">
    <header class="drawer__head">
      <span class="drawer__title">编辑 {{ task.taskId }}</span>
      <button class="btn btn--ghost" type="button" @click="emit('close')">关闭</button>
    </header>

    <div v-if="task.isSummary" class="notice">
      汇总任务的时间与工期由子任务汇总，不能直接修改。
    </div>

    <label class="field">
      <span class="field__label">名称</span>
      <input v-model="form.name" class="input" type="text" maxlength="200" data-test="name">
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

      <h4 class="deps__title">后继任务（{{ successors.length }}）</h4>
      <ul v-if="successors.length" class="deps__list">
        <li v-for="dep in successors" :key="dep.pk" class="deps__item">{{ dep.name }}</li>
      </ul>
      <p v-else class="deps__empty">无后继</p>
    </section>

    <p v-if="error" class="error" data-test="error">{{ error }}</p>
    <p v-if="conflictNotice" class="conflict" data-test="conflict">{{ conflictNotice }}</p>

    <footer class="drawer__foot">
      <button class="btn btn--ghost" type="button" @click="emit('close')">取消</button>
      <button class="btn btn--primary" type="button" :disabled="!canSave"
        data-test="save" @click="save">{{ saving ? '保存中…' : '保存' }}</button>
    </footer>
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

.drawer__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.drawer__title {
  font-weight: 600;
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
