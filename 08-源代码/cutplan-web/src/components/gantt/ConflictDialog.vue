<script setup lang="ts">
/**
 * 三列冲突处理弹窗（T-S3-10，设计 §9.5）。
 *
 * <p>三列分别是「你的值（本地待提交）」「他的值（服务端当前）」「当前值（你载入时的基线）」。
 * 基线这一列不是摆设：没有它，用户看不出到底谁改了什么，只能盲选；
 * 有了它，「他改工期、我改名称」这种互不干扰的情况一眼就能分辨。
 *
 * <p>**默认一个都不选**：冲突处理的本质是让人承担选择的责任，
 * 预选任何一方等于替用户做了决定，而代价（覆盖别人的改动）由用户承担。
 * 全部字段都选完，「应用」才可点。
 */
import { computed, reactive } from 'vue'
import type { TaskConflictPayload } from '@/types'

/** 参与对比的字段：只放抽屉里能改的那些，别的字段冲突了也无从选择。 */
interface FieldDef {
  key: string
  label: string
  kind: 'text' | 'time' | 'number' | 'bool'
}

const FIELDS: FieldDef[] = [
  { key: 'name', label: '任务名称', kind: 'text' },
  { key: 'planStart', label: '计划开始', kind: 'time' },
  { key: 'planFinish', label: '计划完成', kind: 'time' },
  { key: 'durationMinutes', label: '工期(分钟)', kind: 'number' },
  { key: 'ownerId', label: '负责人', kind: 'number' },
  { key: 'stageId', label: '阶段', kind: 'number' },
  { key: 'systemId', label: '系统', kind: 'number' },
  { key: 'timeLocked', label: '时间锁定', kind: 'bool' },
]

const props = defineProps<{
  /** 服务端返回的冲突载荷（E30220 的 data）。 */
  conflict: TaskConflictPayload
  /** 本地待提交的值（用户在抽屉里改成的样子）。 */
  mine: Record<string, unknown>
  /** 用户载入时的基线快照。 */
  base: Record<string, unknown>
  busy?: boolean
}>()

const emit = defineEmits<{
  /** 应用：只带需要提交的字段（合并后的结果）。 */
  (e: 'apply', patch: Record<string, unknown>): void
  (e: 'cancel'): void
}>()

/** null 表示尚未选择——与「选了空值」区分开，所以用 ref + undefined。 */
type Pick = 'mine' | 'his' | null

const picks = reactive<Record<string, Pick>>({})

function normalize(def: FieldDef, value: unknown): string {
  if (value === null || value === undefined || value === '') {
    return ''
  }
  if (def.kind === 'bool') {
    return value ? '是' : '否'
  }
  if (def.kind === 'time') {
    // 后端给 ISO 串，直接比较会因毫秒/时区写法不同产生假冲突
    const date = new Date(String(value))
    return Number.isNaN(date.getTime()) ? String(value) : date.toISOString()
  }
  if (def.kind === 'number') {
    return String(Number(value))
  }
  return String(value)
}

function display(def: FieldDef, value: unknown): string {
  if (value === null || value === undefined || value === '') {
    return '—'
  }
  if (def.kind === 'bool') {
    return value ? '是' : '否'
  }
  if (def.kind === 'time') {
    const date = new Date(String(value))
    if (Number.isNaN(date.getTime())) {
      return String(value)
    }
    // 本地时区的「年-月-日 时:分」，后端存 UTC，展示不换算会差 8 小时
    const pad = (n: number) => String(n).padStart(2, '0')
    return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} `
      + `${pad(date.getHours())}:${pad(date.getMinutes())}`
  }
  return String(value)
}

interface Row {
  def: FieldDef
  mine: unknown
  his: unknown
  base: unknown
}

/** 他改过的字段（不论我是否也改了）。 */
const hisChanges = computed<Row[]>(() => FIELDS
  .map((def) => ({
    def,
    mine: props.mine[def.key],
    his: (props.conflict.current as unknown as Record<string, unknown>)[def.key],
    base: props.base[def.key],
  }))
  .filter((row) => normalize(row.def, row.his) !== normalize(row.def, row.base)))

/** 双方都改了同一字段——这才是需要用户选的。 */
const rows = computed<Row[]>(() => hisChanges.value
  .filter((row) => normalize(row.def, row.mine) !== normalize(row.def, row.base)
    && normalize(row.def, row.mine) !== normalize(row.def, row.his)))

/** 他改了我没改：直接采用他的（提示一下，不用选）。 */
const autoTaken = computed(() => hisChanges.value.length - rows.value.length)

/**
 * 全部选完才允许提交。
 *
 * <p>没有冲突行时视为「已完成」：逐字段看确实没有分歧，此时唯一可做的
 * 就是采用服务端值并带上新版本号重新提交，没必要逼用户先点一下。
 */
const allChosen = computed(() => rows.value
  .every((row) => picks[row.def.key] === 'mine' || picks[row.def.key] === 'his'))

function choose(key: string, who: 'mine' | 'his'): void {
  picks[key] = who
}

function chooseAll(who: 'mine' | 'his'): void {
  for (const row of rows.value) {
    picks[row.def.key] = who
  }
}

/** 合并结果：冲突字段按选择，其余按「谁改了就取谁」。 */
function mergedPatch(): Record<string, unknown> {
  const patch: Record<string, unknown> = {}
  for (const row of hisChanges.value) {
    const picked = picks[row.def.key]
    patch[row.def.key] = picked === 'mine' ? row.mine : row.his
  }
  for (const def of FIELDS) {
    if (def.key in patch) {
      continue
    }
    const mineValue = props.mine[def.key]
    if (normalize(def, mineValue) !== normalize(def, props.base[def.key])) {
      patch[def.key] = mineValue
    }
  }
  // 版本用服务端当前值：带上它才有机会提交成功，否则必然再冲突一次
  patch.version = props.conflict.currentVersion
  return patch
}

function onApply(): void {
  if (!allChosen.value || props.busy) {
    return
  }
  emit('apply', mergedPatch())
}
</script>

<template>
  <div class="conflict-mask" data-test="conflict-dialog">
    <div class="conflict" role="dialog" aria-modal="true" aria-label="任务已被他人修改">
      <header class="conflict__head">
        <h3>这条任务已被他人修改</h3>
        <p class="muted">
          你基于版本 {{ conflict.baseVersion }} 编辑，服务端已是版本
          {{ conflict.currentVersion }}。请逐项确认要保留哪个值。
        </p>
      </header>

      <div class="conflict__scroll">
        <table class="conflict__table">
          <thead>
            <tr>
              <th class="col-field">字段</th>
              <th class="col-mine">你的值</th>
              <th class="col-his">他的值（服务端当前）</th>
              <th class="col-base">当前值（你载入时）</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in rows" :key="row.def.key" :data-test="`row-${row.def.key}`">
              <th class="col-field">{{ row.def.label }}</th>
              <td class="col-mine">
                <button type="button" class="pick" :class="{ 'pick--on': picks[row.def.key] === 'mine' }"
                  :aria-pressed="picks[row.def.key] === 'mine'"
                  :data-test="`pick-mine-${row.def.key}`"
                  @click="choose(row.def.key, 'mine')">
                  {{ display(row.def, row.mine) }}
                </button>
              </td>
              <td class="col-his">
                <button type="button" class="pick" :class="{ 'pick--on': picks[row.def.key] === 'his' }"
                  :aria-pressed="picks[row.def.key] === 'his'"
                  :data-test="`pick-his-${row.def.key}`"
                  @click="choose(row.def.key, 'his')">
                  {{ display(row.def, row.his) }}
                </button>
              </td>
              <td class="col-base muted">{{ display(row.def, row.base) }}</td>
            </tr>
            <tr v-if="rows.length === 0">
              <td colspan="4" class="muted" data-test="no-field-conflict">
                逐字段看没有冲突：他改的字段你没有改，直接采用他的值即可。
              </td>
            </tr>
          </tbody>
        </table>

        <p v-if="autoTaken > 0" class="muted hint" data-test="auto-taken">
          另有 {{ autoTaken }} 项他改过、你没有改的字段，将直接采用他的值。
        </p>
      </div>

      <footer class="conflict__foot">
        <div class="bulk">
          <button type="button" class="secondary" :disabled="rows.length === 0"
            data-test="all-mine" @click="chooseAll('mine')">全部用我的</button>
          <button type="button" class="secondary" :disabled="rows.length === 0"
            data-test="all-his" @click="chooseAll('his')">全部用他的</button>
        </div>
        <div class="actions">
          <span v-if="!allChosen && rows.length > 0" class="muted" data-test="hint-unpicked">
            还有 {{ rows.filter((r) => !picks[r.def.key]).length }} 项未选择
          </span>
          <button type="button" class="secondary" data-test="cancel" @click="emit('cancel')">取消</button>
          <button type="button" :disabled="!allChosen || busy" data-test="apply" @click="onApply">
            {{ busy ? '提交中…' : '应用' }}
          </button>
        </div>
      </footer>
    </div>
  </div>
</template>

<style scoped>
.conflict-mask {
  position: fixed;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgb(15 23 42 / 45%);
  z-index: 60;
}

.conflict {
  width: min(860px, 92vw);
  max-height: 86vh;
  display: flex;
  flex-direction: column;
  background: #fff;
  border-radius: 6px;
  box-shadow: 0 12px 32px rgb(15 23 42 / 25%);
}

.conflict__head {
  padding: 16px 20px 8px;
  border-bottom: 1px solid #e5e8ef;
}

.conflict__head h3 {
  margin: 0 0 6px;
  font-size: 16px;
}

.conflict__scroll {
  padding: 12px 20px;
  overflow: auto;
}

.conflict__table {
  width: 100%;
  border-collapse: collapse;
}

.conflict__table th,
.conflict__table td {
  padding: 8px 10px;
  text-align: left;
  border-bottom: 1px solid #eef1f6;
  font-size: 13px;
  vertical-align: top;
}

.col-field {
  width: 120px;
  font-weight: 500;
  color: #475569;
}

.pick {
  width: 100%;
  padding: 6px 8px;
  text-align: left;
  background: #f8fafc;
  border: 1px solid #d7dce5;
  border-radius: 4px;
  cursor: pointer;
  font-size: 13px;
}

.pick--on {
  background: #e8f0ff;
  border-color: #3b6fd4;
  box-shadow: inset 0 0 0 1px #3b6fd4;
}

.conflict__foot {
  display: flex;
  gap: 12px;
  align-items: center;
  justify-content: space-between;
  padding: 12px 20px;
  border-top: 1px solid #e5e8ef;
}

.bulk,
.actions {
  display: flex;
  gap: 8px;
  align-items: center;
}

.hint {
  margin: 8px 0 0;
}
</style>
