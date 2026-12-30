<script setup lang="ts">
/**
 * 导入弹窗（A-17 / A-18，设计 §5.9）。
 *
 * <p>两步走，不允许一步到位：先上传解析拿差异，人看过差异再点「应用」。
 * 直接上传即写库的产品很多，问题是一旦文件里有一列错位，几千行任务就被改乱了，
 * 而改乱之后没有任何地方能还原——所以这里强制中间停一次。
 *
 * <p>{@code REPLACE} 还要额外勾一个确认框：它会把文件里没出现的任务标记删除，
 * 这是唯一一个「少写一行就丢数据」的策略。
 */
import { computed, ref } from 'vue'
import {
  applyImport,
  uploadImport,
  type ImportApplyResult,
  type ImportPreview,
  type ImportStrategy,
} from '@/api/io'
import { importColumnLabel } from '@/utils/importView'

const props = defineProps<{ planId: number }>()

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'applied', result: ImportApplyResult): void
}>()

const STRATEGIES: { value: ImportStrategy; label: string; hint: string }[] = [
  { value: 'SKIP', label: '跳过已有', hint: '只插入新编号，已存在的任务原样不动' },
  { value: 'UPDATE', label: '更新非空', hint: '已存在编号更新非空字段，空单元格不覆盖' },
  { value: 'REPLACE', label: '以文件为准', hint: '文件里没出现的任务将被删除（高危）' },
]

const file = ref<File | null>(null)
const strategy = ref<ImportStrategy>('SKIP')
const replaceConfirmed = ref(false)
const uploading = ref(false)
const applying = ref(false)
const preview = ref<ImportPreview | null>(null)
const result = ref<ImportApplyResult | null>(null)
const error = ref('')

/** 当前策略的说明文字，选完立刻能看到代价，免得上传完才后悔。 */
const strategyHint = computed(
  () => STRATEGIES.find((item) => item.value === strategy.value)?.hint ?? '',
)

/** 有行错误时不允许应用：宁可让用户改完文件重来，也不要把半份数据写进库。
 *
 * <p>同时看计数与清单长度：后端 apply 是按清单拦的（E30612），
 * 只信计数的话，一旦两个字段不一致，界面会放行然后弹一个莫名其妙的后端错。
 */
const hasRowErrors = computed(
  () => (preview.value?.errorCount ?? 0) > 0 || (preview.value?.errors?.length ?? 0) > 0,
)

const canUpload = computed(
  () => !!file.value && !uploading.value && !applying.value
    && (strategy.value !== 'REPLACE' || replaceConfirmed.value),
)

const canApply = computed(
  () => !!preview.value && !hasRowErrors.value && !applying.value,
)

function onPick(event: Event): void {
  const input = event.target as HTMLInputElement
  file.value = input.files?.[0] ?? null
  // 换了文件，之前那份差异就作废了——还留着预览，用户会以为新文件已经解析过
  preview.value = null
  result.value = null
  error.value = ''
}

async function doUpload(): Promise<void> {
  if (!file.value) {
    return
  }
  uploading.value = true
  error.value = ''
  result.value = null
  try {
    preview.value = await uploadImport(props.planId, file.value, strategy.value)
  } catch (e) {
    preview.value = null
    error.value = e instanceof Error ? e.message : '导入解析失败'
  } finally {
    uploading.value = false
  }
}

async function doApply(): Promise<void> {
  if (!preview.value) {
    return
  }
  applying.value = true
  error.value = ''
  try {
    const applied = await applyImport(preview.value.jobId, preview.value.previewToken, true)
    result.value = applied
    emit('applied', applied)
  } catch (e) {
    error.value = e instanceof Error ? e.message : '应用导入失败'
  } finally {
    applying.value = false
  }
}
</script>

<template>
  <div class="dialog-mask">
    <div class="dialog" data-test="import-dialog">
      <h3>导入任务</h3>

      <label class="field">
        <span>文件</span>
        <input type="file" accept=".xlsx" data-test="import-file" @change="onPick" />
      </label>

      <label class="field">
        <span>覆盖策略</span>
        <select v-model="strategy" data-test="import-strategy">
          <option v-for="item in STRATEGIES" :key="item.value" :value="item.value">
            {{ item.label }}
          </option>
        </select>
      </label>
      <p class="muted" data-test="strategy-hint">{{ strategyHint }}</p>

      <label v-if="strategy === 'REPLACE'" class="danger">
        <input v-model="replaceConfirmed" type="checkbox" data-test="replace-confirm" />
        我确认：文件里没出现的任务会被删除
      </label>

      <p v-if="error" class="error">{{ error }}</p>

      <section v-if="preview" class="summary" data-test="import-preview">
        <p>
          差异：新增 <b>{{ preview.creates }}</b> / 更新 <b>{{ preview.updates }}</b>
          / 忽略 <b>{{ preview.ignores }}</b>
          <template v-if="preview.deletes > 0"> / 删除 <b class="danger-text">{{ preview.deletes }}</b></template>
        </p>
        <p v-if="hasRowErrors" class="error">
          有 {{ preview.errorRows }} 行、{{ preview.errorCount }} 处错误，修正后重新导入
        </p>
        <table v-if="hasRowErrors" class="errors">
          <thead>
            <tr><th>行</th><th>列</th><th>说明</th></tr>
          </thead>
          <tbody>
            <tr v-for="(err, idx) in preview.errors" :key="idx">
              <td>{{ err.row }}</td><td>{{ importColumnLabel(err.column) }}</td><td>{{ err.message }}</td>
            </tr>
          </tbody>
        </table>
      </section>

      <p v-if="result" class="ok" data-test="import-result">
        已应用：新增 {{ result.created }}、更新 {{ result.updated }}、
        忽略 {{ result.ignored }}、删除 {{ result.deleted }}
      </p>

      <div class="actions">
        <button data-test="import-upload" :disabled="!canUpload" @click="doUpload">
          {{ uploading ? '解析中…' : '上传并预览差异' }}
        </button>
        <button data-test="import-apply" :disabled="!canApply" @click="doApply">
          {{ applying ? '应用中…' : '应用' }}
        </button>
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
  min-width: 420px;
  max-width: 640px;
}
.field {
  display: flex;
  gap: 8px;
  align-items: center;
  margin: 8px 0;
}
.field > span {
  width: 72px;
  color: #666;
}
.muted { color: #888; font-size: 12px; margin: 4px 0 8px; }
.error { color: #c0392b; }
.danger { color: #c0392b; display: block; margin: 8px 0; }
.danger-text { color: #c0392b; }
.ok { color: #1e8449; }
.summary { margin: 12px 0; border-top: 1px solid #eee; padding-top: 8px; }
.errors { width: 100%; border-collapse: collapse; font-size: 12px; }
.errors th, .errors td { border: 1px solid #eee; padding: 4px 6px; text-align: left; }
.actions { display: flex; gap: 8px; justify-content: flex-end; margin-top: 12px; }
</style>
