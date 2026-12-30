<script setup lang="ts">
/**
 * 基线面板（A-13 / A-13b，F-4.9.1）。
 *
 * <p>基线只有一条 ACTIVE，发布即「以现在为准」：后端同事务撤销旧基线，
 * 所以界面不做「先撤销再发布」的两步引导——那只是多点两次，还会让人以为系统坏了。
 *
 * <p>撤销必须写理由：撤销会解除结构锁（E30212 不再拦），等于允许改动冻结的计划，
 * 没有理由的撤销在审计里等于没发生。
 */
import { onMounted, ref } from 'vue'
import {
  listBaselines,
  publishBaseline,
  revokeBaseline,
  type BaselineSummary,
} from '@/api/baseline'
import { fetchUserNames } from '@/api/user'
import { personLabel, type NameMap } from '@/utils/userView'

const props = defineProps<{ planId: number }>()

const emit = defineEmits<{
  (e: 'close'): void
  /** 基线状态变了（发布/撤销）：结构锁随之变化，调用方应重拉计划。 */
  (e: 'changed'): void
}>()

const baselines = ref<BaselineSummary[]>([])
const loading = ref(false)
const publishing = ref(false)
const publishReason = ref('')
const revokingId = ref<number | null>(null)
const revokeReason = ref('')
const error = ref('')
const notice = ref('')
/** 发布人编号 → 姓名（S-67）：取不到就回落 `#编号`，取名接口挂了不让整个面板报错。 */
const names = ref<NameMap>({})
/** 取数序号：晚到的旧响应（已重新 load 过）必须丢弃，否则会把上一份名单的姓名挂到新行上。 */
let seq = 0

onMounted(load)

function showTime(raw: string | null): string {
  if (!raw) {
    return '—'
  }
  const ts = Date.parse(raw)
  return Number.isNaN(ts) ? raw : new Date(ts).toLocaleString('zh-CN', { hour12: false })
}

async function load(): Promise<void> {
  const mine = ++seq
  loading.value = true
  error.value = ''
  try {
    const rows = await listBaselines(props.planId)
    if (mine !== seq) {
      return
    }
    baselines.value = rows
    void loadNames(rows, mine)
  } catch (e) {
    if (mine !== seq) {
      return
    }
    error.value = e instanceof Error ? e.message : '读取基线失败'
  } finally {
    if (mine === seq) {
      loading.value = false
    }
  }
}

/**
 * 取发布人姓名（S-67）。
 *
 * <p>失败静默回落编号：发布人是「谁做的这条基线」的锦上添花，不能因为取名接口挂了
 * 就把基线列表整块报错挡住（撤销按钮也跟着没了）。
 */
async function loadNames(rows: BaselineSummary[], mine: number): Promise<void> {
  const ids = rows.map((r) => r.publishedBy)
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

async function publish(): Promise<void> {
  publishing.value = true
  error.value = ''
  notice.value = ''
  try {
    const result = await publishBaseline(props.planId, publishReason.value.trim() || undefined)
    // 后端 non_null 序列化：没有旧基线时 revokedBaselineNo 整个字段缺席
    const revoked = result.revokedBaselineNo
    notice.value = `已发布基线 B${result.baselineNo}（${result.taskCount} 个任务）`
      + (revoked === undefined || revoked === null ? '' : `，同时撤销了 B${revoked}`)
    publishReason.value = ''
    await load()
    emit('changed')
  } catch (e) {
    // 典型：计划下没有任务（E30222）。原样展示后端原因，不猜。
    error.value = e instanceof Error ? e.message : '发布基线失败'
  } finally {
    publishing.value = false
  }
}

function startRevoke(baseline: BaselineSummary): void {
  revokingId.value = baseline.baselineId
  revokeReason.value = ''
  error.value = ''
}

function cancelRevoke(): void {
  revokingId.value = null
  revokeReason.value = ''
}

async function confirmRevoke(): Promise<void> {
  const id = revokingId.value
  if (id === null) {
    return
  }
  const reason = revokeReason.value.trim()
  if (!reason) {
    // 前后端都拦：这里拦是为了不白跑一次请求，后端拦是审计底线
    error.value = '撤销基线必须填写理由'
    return
  }
  publishing.value = true
  error.value = ''
  notice.value = ''
  try {
    await revokeBaseline(props.planId, id, reason)
    notice.value = '基线已撤销，计划结构锁已解除'
    cancelRevoke()
    await load()
    emit('changed')
  } catch (e) {
    error.value = e instanceof Error ? e.message : '撤销基线失败'
  } finally {
    publishing.value = false
  }
}
</script>

<template>
  <div class="dialog-mask">
    <div class="dialog" data-test="baseline-panel">
      <h3>基线管理 · 计划 {{ planId }}</h3>

      <section class="publish">
        <input
          v-model="publishReason"
          type="text"
          maxlength="500"
          placeholder="撤销旧基线的理由（可空，默认「发布新基线时自动撤销」）"
          data-test="baseline-reason"
        />
        <button data-test="baseline-publish" :disabled="publishing" @click="publish">
          {{ publishing ? '处理中…' : '发布基线' }}
        </button>
      </section>

      <p v-if="error" class="error" data-test="baseline-error">{{ error }}</p>
      <p v-if="notice" class="ok" data-test="baseline-notice">{{ notice }}</p>

      <p v-if="loading" class="muted">读取中…</p>
      <p v-else-if="baselines.length === 0" class="muted" data-test="baseline-empty">
        尚未发布基线
      </p>

      <table v-else class="list" data-test="baseline-list">
        <thead>
          <tr>
            <th>编号</th><th>任务数</th><th>状态</th><th>发布人</th><th>发布时间</th><th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="item in baselines" :key="item.baselineId">
            <td>B{{ item.baselineNo }}</td>
            <td>{{ item.taskCount }}</td>
            <td>
              <span :class="item.status === 'ACTIVE' ? 'active' : 'revoked'">
                {{ item.status === 'ACTIVE' ? '生效中' : '已撤销' }}
              </span>
            </td>
            <td data-test="baseline-publisher">{{ personLabel(item.publishedBy, names) }}</td>
            <td>{{ showTime(item.publishedAt) }}</td>
            <td>
              <button
                v-if="item.status === 'ACTIVE' && revokingId !== item.baselineId"
                class="secondary"
                data-test="baseline-revoke"
                @click="startRevoke(item)"
              >撤销</button>
              <span v-else-if="item.status !== 'ACTIVE'" class="muted">
                {{ item.revokeReason ?? '—' }}
              </span>

              <span v-if="revokingId === item.baselineId" class="revoke-form">
                <input
                  v-model="revokeReason"
                  type="text"
                  maxlength="500"
                  placeholder="撤销理由（必填）"
                  data-test="baseline-revoke-reason"
                />
                <button data-test="baseline-revoke-confirm" :disabled="publishing"
                  @click="confirmRevoke">确认撤销</button>
                <button class="secondary" data-test="baseline-revoke-cancel"
                  @click="cancelRevoke">取消</button>
              </span>
            </td>
          </tr>
        </tbody>
      </table>

      <div class="actions">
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
  min-width: 560px;
  max-width: 820px;
}
.publish { display: flex; gap: 8px; margin: 8px 0 12px; }
.publish input { flex: 1 1 auto; }
.muted { color: #888; font-size: 12px; }
.error { color: #c0392b; }
.ok { color: #1e8449; }
.list { width: 100%; border-collapse: collapse; font-size: 13px; }
.list th, .list td { border: 1px solid #eee; padding: 4px 6px; text-align: left; }
.active { color: #1e8449; }
.revoked { color: #999; }
.revoke-form { display: inline-flex; gap: 6px; align-items: center; }
.actions { display: flex; justify-content: flex-end; margin-top: 12px; }
</style>
