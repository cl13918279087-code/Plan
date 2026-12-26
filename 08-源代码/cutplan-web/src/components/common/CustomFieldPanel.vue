<script setup lang="ts">
/**
 * 自定义字段配置面板（需求 4.19.1/4.19.2/4.19.4，S-18d）。
 *
 * <p>只有「列定义 / 新建 / 软删」：服务端没有 PUT，改类型会让存量任务值变成脏数据，
 * 要改只能删旧建新（被公式列引用时服务端会用 E30507 拦下，这里原样转述）。
 *
 * <p>校验配置按字段类型只暴露有意义的几项：文本给长度、数值给范围、枚举给选项，
 * 日期只要必填开关。用不上的项不提交，避免服务端二次裁剪口径不一。
 */
import { computed, onMounted, ref } from 'vue'
import {
  createCustomField,
  deleteCustomField,
  fetchCustomFields,
  type CustomFieldInput,
  type CustomFieldType,
  type CustomFieldVO,
} from '@/api/customField'

const props = defineProps<{ planId: number }>()

const emit = defineEmits<{
  (e: 'close'): void
  /** 定义变了：调用方应刷新字段列/录入面板。 */
  (e: 'changed'): void
}>()

const TYPE_OPTIONS: Array<{ value: CustomFieldType; label: string }> = [
  { value: 'TEXT', label: '文本' },
  { value: 'NUMBER', label: '数值' },
  { value: 'DATE', label: '日期' },
  { value: 'ENUM', label: '枚举' },
]

const fields = ref<CustomFieldVO[]>([])
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const notice = ref('')

const draft = ref({
  fieldKey: '',
  fieldName: '',
  fieldType: 'TEXT' as CustomFieldType,
  required: false,
  minLength: '' as string | number,
  maxLength: '' as string | number,
  minimum: '' as string | number,
  maximum: '' as string | number,
  optionsText: '',
})

const typeLabel = computed(() => (type: string) =>
  TYPE_OPTIONS.find((item) => item.value === type)?.label ?? type)

onMounted(load)

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    fields.value = await fetchCustomFields(props.planId)
  } catch (e) {
    error.value = messageOf(e, '读取自定义字段失败')
  } finally {
    loading.value = false
  }
}

/**
 * 数字输入框的 v-model 在 Vue 里会自动按 number 修饰（拿到的是数字不是字符串），
 * 所以这里两种都接，不能直接 `raw.trim()`。
 */
function numberOrUndefined(raw: string | number): number | undefined {
  const text = String(raw ?? '').trim()
  if (text === '') {
    return undefined
  }
  const num = Number(text)
  return Number.isFinite(num) ? num : undefined
}

/** 按类型组装提交体；用不上的项一概不带。 */
function buildInput(): CustomFieldInput {
  const d = draft.value
  const validation: Record<string, unknown> = { required: d.required }
  if (d.fieldType === 'TEXT') {
    validation.minLength = numberOrUndefined(d.minLength)
    validation.maxLength = numberOrUndefined(d.maxLength)
  } else if (d.fieldType === 'NUMBER') {
    validation.minimum = numberOrUndefined(d.minimum)
    validation.maximum = numberOrUndefined(d.maximum)
  } else if (d.fieldType === 'ENUM') {
    validation.options = d.optionsText.split(/[,，\n]/).map((s) => s.trim()).filter((s) => s !== '')
  }
  return {
    fieldKey: d.fieldKey.trim(),
    fieldName: d.fieldName.trim(),
    fieldType: d.fieldType,
    validation: validation as CustomFieldInput['validation'],
  }
}

async function submit(): Promise<void> {
  const input = buildInput()
  // 本地只拦「必写字段为空」这种明知 400 的情况；重键/引用保护等一律听服务端的
  if (input.fieldKey === '' || input.fieldName === '') {
    error.value = '字段键与字段名称不能为空'
    return
  }
  if (input.fieldType === 'ENUM' && !(input.validation?.options ?? []).length) {
    error.value = '枚举字段至少要有一个选项'
    return
  }
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    const created = await createCustomField(props.planId, input)
    fields.value = [...fields.value, created].sort((a, b) => a.sortNo - b.sortNo || a.id - b.id)
    notice.value = `已新建字段「${created.fieldName}」`
    draft.value = {
      fieldKey: '', fieldName: '', fieldType: 'TEXT', required: false,
      minLength: '', maxLength: '', minimum: '', maximum: '', optionsText: '',
    }
    emit('changed')
  } catch (e) {
    error.value = messageOf(e, '新建字段失败')
  } finally {
    busy.value = false
  }
}

async function remove(field: CustomFieldVO): Promise<void> {
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await deleteCustomField(props.planId, field.id)
    fields.value = fields.value.filter((item) => item.id !== field.id)
    notice.value = `已删除字段「${field.fieldName}」`
    emit('changed')
  } catch (e) {
    // 被公式列引用（E30507）时服务端文案会点名引用它的列，原样展示
    error.value = messageOf(e, '删除字段失败')
  } finally {
    busy.value = false
  }
}

function messageOf(e: unknown, fallback: string): string {
  return e instanceof Error && e.message ? e.message : fallback
}

function validationSummary(field: CustomFieldVO): string {
  const v = field.validation
  if (!v) {
    return ''
  }
  const parts: string[] = []
  if (v.required) {
    parts.push('必填')
  }
  if (v.minLength != null || v.maxLength != null) {
    parts.push(`长度 ${v.minLength ?? ''}~${v.maxLength ?? ''}`)
  }
  if (v.minimum != null || v.maximum != null) {
    parts.push(`范围 ${v.minimum ?? ''}~${v.maximum ?? ''}`)
  }
  if (v.pattern) {
    parts.push(`正则 ${v.pattern}`)
  }
  if (v.options && v.options.length) {
    parts.push(`选项：${v.options.join(' / ')}`)
  }
  return parts.join('；')
}
</script>

<template>
  <div class="dialog-mask">
    <div class="dialog" data-test="custom-field-panel">
      <h3>自定义字段 · 计划 {{ planId }}</h3>

      <p v-if="loading" class="muted">读取中…</p>

      <table v-else class="list" data-test="custom-field-list">
        <thead>
          <tr>
            <th>字段键</th>
            <th>名称</th>
            <th>类型</th>
            <th>校验</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="field in fields" :key="field.id" :data-test="`custom-field-row-${field.fieldKey}`">
            <td><code>{{ field.fieldKey }}</code></td>
            <td>{{ field.fieldName }}</td>
            <td>{{ typeLabel(field.fieldType) }}</td>
            <td class="muted">{{ validationSummary(field) }}</td>
            <td>
              <button class="secondary" data-test="custom-field-delete" :disabled="busy"
                @click="remove(field)">删除</button>
            </td>
          </tr>
        </tbody>
      </table>

      <p v-if="!loading && fields.length === 0" class="muted" data-test="custom-field-empty">
        暂无自定义字段
      </p>

      <div class="new-field">
        <h4>新建字段</h4>
        <div class="row">
          <input v-model="draft.fieldKey" data-test="cf-key" maxlength="50" placeholder="字段键，如 cost_center" />
          <input v-model="draft.fieldName" data-test="cf-name" maxlength="100" placeholder="名称，如 成本中心" />
          <select v-model="draft.fieldType" data-test="cf-type">
            <option v-for="item in TYPE_OPTIONS" :key="item.value" :value="item.value">
              {{ item.label }}
            </option>
          </select>
          <label class="inline">
            <input v-model="draft.required" type="checkbox" data-test="cf-required" />必填
          </label>
        </div>

        <div v-if="draft.fieldType === 'TEXT'" class="row">
          <input v-model="draft.minLength" type="number" min="0" data-test="cf-min-length"
            placeholder="最小长度" />
          <input v-model="draft.maxLength" type="number" min="0" data-test="cf-max-length"
            placeholder="最大长度" />
        </div>
        <div v-else-if="draft.fieldType === 'NUMBER'" class="row">
          <input v-model="draft.minimum" type="number" data-test="cf-minimum" placeholder="最小值" />
          <input v-model="draft.maximum" type="number" data-test="cf-maximum" placeholder="最大值" />
        </div>
        <div v-else-if="draft.fieldType === 'ENUM'" class="row">
          <input v-model="draft.optionsText" data-test="cf-options" class="wide"
            placeholder="选项以逗号分隔，如 高,中,低" />
        </div>

        <div class="actions">
          <button data-test="cf-submit" :disabled="busy" @click="submit">
            {{ busy ? '处理中…' : '新建字段' }}
          </button>
        </div>
      </div>

      <p v-if="error" class="error" data-test="cf-error">{{ error }}</p>
      <p v-if="notice" class="ok" data-test="cf-notice">{{ notice }}</p>

      <div class="actions">
        <span class="spacer"></span>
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
.muted { color: #888; font-size: 12px; }
.error { color: #c0392b; }
.ok { color: #1e8449; }
.list { width: 100%; border-collapse: collapse; font-size: 13px; }
.list th, .list td { border: 1px solid #eee; padding: 4px 6px; text-align: left; }
.new-field { margin-top: 14px; border-top: 1px solid #eee; padding-top: 10px; }
.new-field h4 { margin: 0 0 8px; font-size: 13px; }
.row { display: flex; gap: 6px; align-items: center; margin-bottom: 6px; }
.row input { flex: 0 0 auto; width: 150px; }
.row input.wide { width: 100%; }
.inline { display: inline-flex; gap: 4px; align-items: center; font-size: 13px; }
.actions { display: flex; gap: 8px; align-items: center; margin-top: 10px; }
.spacer { flex: 1 1 auto; }
</style>