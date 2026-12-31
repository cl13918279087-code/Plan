<script setup lang="ts">
import { reactive, ref } from 'vue'
import { savePlanTemplate, type SavedVersion } from '@/api/planTemplate'
import {
  describeSaveError,
  emptySaveForm,
  toSavePayload,
  validateTemplateSave,
  type SaveTemplateErrors,
  type SaveTemplateForm,
} from '@/utils/templateSaveView'

/**
 * 「存为模板」表单（需求 V2.0 · 4.22，切片 S-80）。
 *
 * <p>入口在计划列表每行的「存为模板」——模板是「某个计划的骨架快照」，
 * 必须先有源计划，所以不放全局按钮。
 */
const props = defineProps<{
  planId: number
  planLabel: string
}>()

const emit = defineEmits<{
  (e: 'saved', saved: SavedVersion): void
  (e: 'close'): void
}>()

const form = reactive<SaveTemplateForm>(emptySaveForm())
const errors = ref<SaveTemplateErrors>({})
const submitting = ref(false)
const submitError = ref('')

async function submit(): Promise<void> {
  if (submitting.value) {
    return
  }
  submitError.value = ''
  errors.value = validateTemplateSave(props.planId, form)
  if (Object.keys(errors.value).length > 0) {
    return
  }
  submitting.value = true
  try {
    const saved = await savePlanTemplate(toSavePayload(props.planId, form))
    emit('saved', saved)
  } catch (e) {
    submitError.value = describeSaveError(e)
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="save-template-dialog" data-test="save-template-dialog">
    <h3>存为模板：{{ planLabel }}</h3>
    <form @submit.prevent="submit">
      <label>
        模板标识
        <input v-model="form.templateKey" data-test="st-key" placeholder="如 cutover-std" />
      </label>
      <span v-if="errors.templateKey" class="error" data-test="st-key-error">{{ errors.templateKey }}</span>

      <label>
        模板名称
        <input v-model="form.templateName" data-test="st-name" />
      </label>
      <span v-if="errors.templateName" class="error" data-test="st-name-error">{{ errors.templateName }}</span>

      <label>
        备注
        <textarea v-model="form.remark" data-test="st-remark"></textarea>
      </label>
      <span v-if="errors.remark" class="error" data-test="st-remark-error">{{ errors.remark }}</span>

      <p v-if="submitError" class="error" data-test="st-submit-error">{{ submitError }}</p>
      <button type="submit" :disabled="submitting">
        {{ submitting ? '保存中…' : '保存模板' }}
      </button>
      <button type="button" :disabled="submitting" @click="emit('close')">取消</button>
    </form>
  </div>
</template>
