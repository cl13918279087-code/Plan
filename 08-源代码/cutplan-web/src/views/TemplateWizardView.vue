<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  fetchPlanTemplates,
  instantiateTemplate,
  type PlanTemplateSummary,
} from '@/api/planTemplate'
import {
  describeCreateError,
  emptyForm,
  templateOptionLabel,
  toInstantiatePayload,
  validateWizard,
  type WizardErrors,
  type WizardForm,
} from '@/utils/templateWizardView'

/**
 * 套用模板建计划向导（需求 V2.0 · 4.22，切片 S-20c2）。
 *
 * <p>一屏三步：选模板 → 填新计划编号/名称/批次 → 定投产窗口。提交只发一次
 * `instantiate`（服务端整链同事务），成功后直接跳新计划的甘特——用户接下来的
 * 第一件事就是看套出来的任务树排得对不对。
 */
const router = useRouter()
const templates = ref<PlanTemplateSummary[]>([])
const loading = ref(false)
const loadError = ref('')
const form = reactive<WizardForm>(emptyForm())
const errors = ref<WizardErrors>({})
const submitting = ref(false)
const submitError = ref('')

async function loadTemplates(): Promise<void> {
  loading.value = true
  loadError.value = ''
  try {
    templates.value = await fetchPlanTemplates()
  } catch (e) {
    loadError.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

onMounted(loadTemplates)

async function submit(): Promise<void> {
  // 防连点：双击会发两次 instantiate，第二次必撞号（E20005），但第一个计划已经建出来了
  if (submitting.value) {
    return
  }
  submitError.value = ''
  errors.value = validateWizard(form)
  if (Object.keys(errors.value).length > 0) {
    return
  }
  submitting.value = true
  try {
    const result = await instantiateTemplate(form.templateKey, toInstantiatePayload(form))
    await router.push({ name: 'gantt', params: { planId: String(result.planPk) } })
  } catch (e) {
    submitError.value = describeCreateError(e)
  } finally {
    submitting.value = false
  }
}

function back(): void {
  void router.push({ name: 'plan-list' })
}
</script>

<template>
  <section>
    <h2>从模板建计划</h2>
    <p v-if="loading" class="muted">模板加载中…</p>
    <p v-else-if="loadError" class="error">
      {{ loadError }}
      <button @click="loadTemplates">重试</button>
    </p>
    <div v-else-if="templates.length === 0" class="muted">
      <p>还没有可用模板（先从某个计划的「存为模板」导出骨架）</p>
      <button type="button" data-test="go-save-template" @click="back">去计划列表存为模板</button>
    </div>
    <form v-else @submit.prevent="submit">
      <label>
        模板
        <select v-model="form.templateKey">
          <option value="">请选择模板</option>
          <option v-for="t in templates" :key="t.templateKey" :value="t.templateKey">
            {{ templateOptionLabel(t) }}
          </option>
        </select>
      </label>
      <span v-if="errors.templateKey" class="error">{{ errors.templateKey }}</span>

      <label>
        新计划编号
        <input v-model="form.newPlanCode" placeholder="如 CP-2027-001" />
      </label>
      <span v-if="errors.newPlanCode" class="error">{{ errors.newPlanCode }}</span>

      <label>
        新计划名称
        <input v-model="form.newPlanName" />
      </label>
      <span v-if="errors.newPlanName" class="error">{{ errors.newPlanName }}</span>

      <label>
        批次
        <input v-model="form.batchNo" />
      </label>
      <span v-if="errors.batchNo" class="error">{{ errors.batchNo }}</span>

      <label>
        投产窗口起点
        <input v-model="form.startLocal" type="datetime-local" />
      </label>
      <span v-if="errors.startLocal" class="error">{{ errors.startLocal }}</span>

      <label>
        投产窗口终点
        <input v-model="form.finishLocal" type="datetime-local" />
      </label>
      <span v-if="errors.finishLocal" class="error">{{ errors.finishLocal }}</span>

      <p v-if="submitError" class="error">{{ submitError }}</p>
      <button type="submit" :disabled="submitting">
        {{ submitting ? '创建中…' : '套用模板建计划' }}
      </button>
      <button type="button" :disabled="submitting" @click="back">取消</button>
    </form>
  </section>
</template>
