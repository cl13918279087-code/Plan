<script setup lang="ts">
/**
 * 撤销弹窗（A-12 / A-12b，F-4.4.4，验收 AC-21）。
 *
 * <p>撤销回退的是「计划的最近一步变更」，不是「我自己的上一步」——多人协同时
 * 栈是全局的。所以打开时先把「谁的哪一步、影响几个任务、这之后还有几次他人修订」
 * 摆出来，点确认才真的回退。用户必须先看见代价，再决定。
 *
 * <p>令牌只有 3 分钟、且与 changeSet 绑定：过期就重新打开，不自动重试。
 * 自动重试会跳过一次用户确认——那正是这个弹窗存在的理由。
 */
import { computed, onMounted, ref } from 'vue'
import { PreviewExpiredError } from '@/api/client'
import { executeUndo, previewUndo } from '@/api/schedule'
import { fetchUserNames } from '@/api/user'
import { operatorLabel, type NameMap } from '@/utils/userView'
import { changeCauseLabel, changeFieldLabel, changeSummaryText } from '@/utils/changeLabels'
import type { UndoPreviewVO, UndoResultVO } from '@/types'

const props = defineProps<{ planId: number }>()

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'undone', result: UndoResultVO): void
}>()

const preview = ref<UndoPreviewVO | null>(null)
/** 操作人编号 → 姓名（S-68）：取不到回落 `操作人 #编号`，取名接口挂了不拖住预览。 */
const names = ref<NameMap>({})
const loading = ref(false)
const submitting = ref(false)
const done = ref<UndoResultVO | null>(null)
const error = ref('')

/** 时间展示统一到本地时区；后端给的是带时区的 ISO 串。 */
function showTime(raw: string): string {
  const ts = Date.parse(raw)
  if (Number.isNaN(ts)) {
    return raw
  }
  return new Date(ts).toLocaleString('zh-CN', { hour12: false })
}

onMounted(load)

/** 元信息行里的操作人（「操作人 张三」/「操作人 #5001」/ 无操作人空串）。 */
const operatorText = computed(() => operatorLabel(preview.value?.operatorId, names.value))

/** 成因与摘要（S-69）：成因翻中文，自动摘要里重复的 `{cause}：` 头剥掉，不出现中英并列。 */
const causeText = computed(() => changeCauseLabel(preview.value?.cause))
const summaryText = computed(() =>
  changeSummaryText(preview.value?.summary, preview.value?.cause))

/**
 * 取操作人姓名（S-68）。
 *
 * <p>**不 await**：姓名是锦上添花，不能因为取名接口慢或挂了就把「谁的哪一步」
 * 这一步代价挡在门外（确认按钮随预览一起就绪）。失败静默回落 `操作人 #编号`。
 */
async function loadNames(operatorId: number | null | undefined): Promise<void> {
  if (operatorId === null || operatorId === undefined) {
    return
  }
  try {
    names.value = await fetchUserNames([operatorId])
  } catch {
    names.value = {}
  }
}

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  done.value = null
  names.value = {}
  try {
    const got = await previewUndo(props.planId)
    preview.value = got
    void loadNames(got.operatorId)
  } catch (e) {
    preview.value = null
    // 「没有可撤销的变更」是正常状态：后端原话已足够清楚，不另编一套文案。
    error.value = e instanceof Error ? e.message : '无法获取撤销预览'
  } finally {
    loading.value = false
  }
}

async function confirm(): Promise<void> {
  const current = preview.value
  if (!current) {
    return
  }
  submitting.value = true
  error.value = ''
  try {
    const result = await executeUndo(props.planId, current.previewToken,
      current.changeSetId, true)
    done.value = result
    preview.value = null
    emit('undone', result)
  } catch (e) {
    if (e instanceof PreviewExpiredError) {
      // 令牌过期不自动重取：重取会跳过用户确认，而确认正是本弹窗的意义
      error.value = '撤销预览已过期，请关闭后重新打开'
      preview.value = null
    } else {
      error.value = e instanceof Error ? e.message : '撤销失败'
    }
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="dialog-mask">
    <div class="dialog" data-test="undo-dialog">
      <h3>撤销上一步</h3>

      <p v-if="loading" class="muted">读取可撤销记录…</p>

      <section v-else-if="preview" data-test="undo-preview">
        <p>
          将回退 <b>{{ causeText }}</b><template v-if="summaryText">：{{ summaryText }}</template>
        </p>
        <p class="muted" data-test="undo-meta">
          <template v-if="operatorText">{{ operatorText }} · </template>{{ showTime(preview.operatedAt) }}
          · 影响 {{ preview.affectedCount }} 个任务
        </p>
        <p v-if="preview.interveningCount > 0" class="warn" data-test="undo-intervening">
          该步之后还有 {{ preview.interveningCount }} 次他人修订，回退将一并影响
        </p>
        <details v-if="preview.items.length > 0">
          <summary>逐项变更（{{ preview.items.length }} 项）</summary>
          <table class="items">
            <thead>
              <tr><th>任务</th><th>字段</th><th>当前</th><th>回退为</th></tr>
            </thead>
            <tbody>
              <tr v-for="(item, idx) in preview.items" :key="idx">
                <td>{{ item.taskId }}</td>
                <td data-test="undo-item-field">{{ changeFieldLabel(item.field) }}</td>
                <td>{{ item.after ?? '—' }}</td>
                <td>{{ item.before ?? '—' }}</td>
              </tr>
            </tbody>
          </table>
        </details>
      </section>

      <p v-else-if="done" class="ok" data-test="undo-result">
        已回退：影响 {{ done.affectedTaskCount }} 个任务、{{ done.affectedItemCount }} 项字段
      </p>

      <p v-if="error" class="error" data-test="undo-error">{{ error }}</p>

      <div class="actions">
        <button
          data-test="undo-confirm"
          :disabled="!preview || submitting"
          @click="confirm"
        >{{ submitting ? '回退中…' : '确认回退' }}</button>
        <button class="secondary" data-test="undo-close" @click="emit('close')">关闭</button>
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
.muted { color: #888; font-size: 12px; }
.warn { color: #b9770e; }
.error { color: #c0392b; }
.ok { color: #1e8449; }
.items { width: 100%; border-collapse: collapse; font-size: 12px; margin-top: 6px; }
.items th, .items td { border: 1px solid #eee; padding: 4px 6px; text-align: left; }
.actions { display: flex; gap: 8px; justify-content: flex-end; margin-top: 12px; }
</style>
