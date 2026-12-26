<script setup lang="ts">
/**
 * 链路分析面板（需求 V2.0 · 4.16，切片 S-10c）。
 *
 * <p>只读：进来取一次路径结果。三件事必须做对：切换任务时晚到的响应不得覆盖新任务
 * （与检查器同一坑）；甘特高亮只在用户勾选时打开，离开面板/关抽屉必须关掉，
 * 否则下一个任务的图上会亮着上一个任务的链；链为空时不给高亮开关，免得亮了个寂寞。
 */
import { onBeforeUnmount, ref, watch } from 'vue'
import { fetchTaskPath, type TaskPathView } from '@/api/path'
import { chainSummaryText, drivingText, floatText, toPathRows } from '@/utils/pathView'
import { useTaskStore } from '@/stores/taskStore'

const props = defineProps<{
  planId: number
  taskPk: number
}>()

const emit = defineEmits<{
  /** 点上游/下游节点：外层把抽屉切到那个任务。 */
  (e: 'locate', taskPk: number): void
  /** 甘特高亮：传链路主键；关闭高亮传空数组。 */
  (e: 'highlight', pks: number[]): void
  /** 仅看链路（S-10d）：开启传整条链主键，关闭传空数组。 */
  (e: 'onlyChain', pks: number[]): void
}>()

const taskStore = useTaskStore()

const view = ref<TaskPathView | null>(null)
const loading = ref(false)
const error = ref('')
/** 甘特高亮开关（默认关：打开抽屉顺手把整张图染色是干扰）。 */
const highlightOn = ref(false)
/** 仅看链路开关（S-10d，默认关：把非链任务藏起来是强动作）。 */
const onlyChainOn = ref(false)
/** 请求序号：旧请求的晚到响应不得覆盖新任务的结果。 */
let seq = 0

function messageOf(e: unknown): string {
  return e instanceof Error && e.message ? e.message : '取链路结果失败'
}

function nameOf(pk: number): string | null {
  const t = taskStore.get(pk)
  return t ? `${t.taskId} ${t.name}` : null
}

/** 关掉高亮（幂等：本来没开就不发事件，避免父级被无意义地重绘）。 */
function clearHighlight(): void {
  if (highlightOn.value) {
    highlightOn.value = false
    emit('highlight', [])
  }
}

/** 关掉「仅看链路」（幂等：本来没开就不发事件）。 */
function clearOnlyChain(): void {
  if (onlyChainOn.value) {
    onlyChainOn.value = false
    emit('onlyChain', [])
  }
}

async function load(): Promise<void> {
  const mine = ++seq
  loading.value = true
  error.value = ''
  try {
    const res = await fetchTaskPath(props.planId, props.taskPk)
    if (mine !== seq) {
      return
    }
    view.value = res
  } catch (e) {
    if (mine !== seq) {
      return
    }
    view.value = null
    error.value = messageOf(e)
  } finally {
    if (mine === seq) {
      loading.value = false
    }
  }
}

watch(() => [props.planId, props.taskPk] as const, () => {
  clearHighlight()
  clearOnlyChain()
  view.value = null
  void load()
}, { immediate: true })

onBeforeUnmount(() => {
  clearHighlight()
  clearOnlyChain()
})

/** 勾选/取消：勾选时把整条链推给甘特。 */
function toggleHighlight(): void {
  const chain = view.value?.chain ?? []
  if (highlightOn.value && chain.length === 0) {
    // 空链没有可高亮的东西：开关不翻转
    return
  }
  highlightOn.value = !highlightOn.value
  emit('highlight', highlightOn.value ? [...chain] : [])
}

/** 勾选/取消「仅看链路」：空链时开关不翻转（没有链可看）。 */
function toggleOnlyChain(): void {
  const chain = view.value?.chain ?? []
  if (onlyChainOn.value && chain.length === 0) {
    return
  }
  onlyChainOn.value = !onlyChainOn.value
  emit('onlyChain', onlyChainOn.value ? [...chain] : [])
}
</script>

<template>
  <section class="path" data-test="path-panel">
    <p v-if="loading" class="path__hint" data-test="path-loading">加载中…</p>

    <p v-else-if="error" class="path__error" data-test="path-error">{{ error }}</p>

    <template v-else-if="view">
      <header class="path__head">
        <span class="path__title" data-test="path-summary">{{ chainSummaryText(view) }}</span>
        <span class="path__float" data-test="path-float">{{ floatText(view) }}</span>
      </header>

      <p class="path__driving" data-test="path-driving">{{ drivingText(view) }}</p>

      <p v-if="view.chain.length === 0" class="path__hint" data-test="path-empty">
        该任务暂无上下游链路。
      </p>

      <template v-else>
        <label class="path__toggle">
          <input type="checkbox" :checked="highlightOn" data-test="path-highlight"
            @change="toggleHighlight">
          <span>在甘特上高亮整条链路</span>
        </label>

        <label class="path__toggle">
          <input type="checkbox" :checked="onlyChainOn" data-test="path-only-chain"
            @change="toggleOnlyChain">
          <span>仅看链路（隐藏链外任务）</span>
        </label>

        <ul class="path__list" data-test="path-rows">
          <li v-for="row in toPathRows(view, nameOf)" :key="row.pk" class="path__item"
            data-test="path-row" :data-role="row.role" :data-driving="row.driving">
            <span class="tag" data-test="row-role">{{ row.roleText }}</span>
            <span class="path__name">{{ row.label }}</span>
            <span v-if="row.driving" class="path__tag" data-test="row-driving">关键</span>
            <button v-if="row.canLocate" class="btn btn--ghost" type="button"
              data-test="row-locate" @click="emit('locate', row.pk)">查看</button>
          </li>
        </ul>
      </template>
    </template>

    <p v-else class="path__hint" data-test="path-idle">未取到链路结果。</p>
  </section>
</template>

<style scoped>
.path {
  display: flex;
  flex-direction: column;
  gap: 8px;
  font-size: 13px;
}

.path__head {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.path__title {
  font-weight: 600;
}

.path__float,
.path__hint,
.path__driving {
  margin: 0;
  font-size: 12px;
  color: #5c6670;
}

.path__error {
  margin: 0;
  font-size: 12px;
  color: #b3261e;
}

.path__toggle {
  display: flex;
  align-items: center;
  gap: 6px;
}

.path__list {
  margin: 0;
  padding: 0;
  list-style: none;
}

.path__item {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 2px 0;
}

.path__name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.path__tag {
  padding: 0 4px;
  font-size: 11px;
  color: #fff;
  background: #b3261e;
  border-radius: 3px;
}

.tag {
  padding: 0 4px;
  font-size: 11px;
  color: #2e5496;
  background: #eaf0f9;
  border-radius: 3px;
}

.btn {
  padding: 2px 8px;
  font: inherit;
  background: transparent;
  border: 1px solid #c9d0d8;
  border-radius: 4px;
  cursor: pointer;
}
</style>
