<script setup lang="ts">
/**
 * 任务级自定义字段录入面板（需求 4.19.3，S-18d）。
 *
 * <p>放抽屉里当第四个标签页：录入属于某个任务的属性编辑，单开弹窗会丢失「在改哪个任务」。
 *
 * <p>提交只带「改过的键」（`buildPayload` 的口径），未改的键由服务端保持原值；
 * 清空提交 `null`。服务端返回合并后的完整取值，直接回填草稿，不自己拼。
 *
 * <p>本面板**不取编辑锁、不带 version**：元数据录入不是排程改动（S-18c2 的口径），
 * 表上也没有 version 列。
 */
import { ref, watch } from 'vue'
import {
  fetchCustomFields,
  fetchTaskCustomValues,
  saveTaskCustomValues,
  type CustomFieldValues,
  type CustomFieldVO,
} from '@/api/customField'
import {
  buildPayload,
  enumOptionsOf,
  inputTypeOf,
  toDrafts,
  type FieldDraft,
} from '@/utils/customFieldView'

const props = defineProps<{
  planId: number
  taskPk: number
}>()

const loaded = ref(false)
const loading = ref(false)
const busy = ref(false)
const fields = ref<CustomFieldVO[]>([])
const drafts = ref<FieldDraft[]>([])
const original = ref<CustomFieldValues>({})
const error = ref('')
const notice = ref('')

/** 请求序号：切任务时旧响应必须丢弃，否则会把 A 的值填进 B 的行。 */
let seq = 0

watch(() => [props.planId, props.taskPk] as const, () => {
  void load()
}, { immediate: true })

async function load(): Promise<void> {
  const mine = ++seq
  loading.value = true
  loaded.value = false
  error.value = ''
  notice.value = ''
  try {
    const [defs, values] = await Promise.all([
      fetchCustomFields(props.planId),
      fetchTaskCustomValues(props.planId, props.taskPk),
    ])
    if (mine !== seq) {
      return
    }
    fields.value = defs
    original.value = values ?? {}
    drafts.value = toDrafts(defs, original.value)
    loaded.value = true
  } catch (e) {
    if (mine !== seq) {
      return
    }
    error.value = e instanceof Error && e.message ? e.message : '读取自定义字段失败'
  } finally {
    if (mine === seq) {
      loading.value = false
    }
  }
}

async function save(): Promise<void> {
  const { payload, errors } = buildPayload(drafts.value, original.value)
  if (errors.length) {
    error.value = errors.join('；')
    return
  }
  if (Object.keys(payload).length === 0) {
    notice.value = '没有改动'
    return
  }
  busy.value = true
  error.value = ''
  notice.value = ''
  const mine = seq
  try {
    const merged = await saveTaskCustomValues(props.planId, props.taskPk, payload)
    if (mine !== seq) {
      return
    }
    original.value = merged ?? {}
    drafts.value = toDrafts(fields.value, original.value)
    notice.value = '已保存'
  } catch (e) {
    if (mine !== seq) {
      return
    }
    // E30506（取值不合法）的服务端文案会点名字段，原样转述，前端不复制一套校验
    error.value = e instanceof Error && e.message ? e.message : '保存失败'
  } finally {
    if (mine === seq) {
      busy.value = false
    }
  }
}

function optionsOf(draft: FieldDraft): string[] {
  return enumOptionsOf(draft.options, original.value?.[draft.fieldKey])
}
</script>

<template>
  <section class="cf" data-test="task-custom-fields">
    <p v-if="loading" class="muted" data-test="cf-loading">读取中…</p>

    <template v-else-if="loaded">
      <p v-if="drafts.length === 0" class="muted" data-test="cf-none">
        该计划还没有配置自定义字段
      </p>

      <label v-for="draft in drafts" :key="draft.fieldKey" class="field"
        :data-test="`cf-field-${draft.fieldKey}`">
        <span class="field__label">
          {{ draft.fieldName }}<em v-if="draft.required" class="req">*</em>
        </span>
        <select v-if="draft.fieldType === 'ENUM'" v-model="draft.raw" class="input"
          :data-test="`cf-input-${draft.fieldKey}`">
          <option value="">（未填）</option>
          <option v-for="opt in optionsOf(draft)" :key="opt" :value="opt">{{ opt }}</option>
        </select>
        <input v-else v-model="draft.raw" class="input" :type="inputTypeOf(draft.fieldType)"
          :data-test="`cf-input-${draft.fieldKey}`">
      </label>

      <p v-if="error" class="error" data-test="cf-error">{{ error }}</p>
      <p v-if="notice" class="ok" data-test="cf-notice">{{ notice }}</p>

      <div v-if="drafts.length > 0" class="actions">
        <button class="btn" type="button" data-test="cf-save" :disabled="busy" @click="save">
          {{ busy ? '保存中…' : '保存字段值' }}
        </button>
        <button class="btn btn--ghost" type="button" data-test="cf-reload" :disabled="busy"
          @click="load">重新读取</button>
      </div>
    </template>

    <p v-else class="error" data-test="cf-error">{{ error }}</p>
  </section>
</template>

<style scoped>
.cf { padding: 8px 0; }
.muted { color: #888; font-size: 12px; }
.error { color: #c0392b; }
.ok { color: #1e8449; }
.req { color: #c0392b; font-style: normal; margin-left: 2px; }
.field { display: block; margin-bottom: 10px; }
.field__label { display: block; font-size: 12px; color: #666; margin-bottom: 2px; }
.actions { display: flex; gap: 8px; margin-top: 8px; }
</style>