<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import {
  NETWORK_NODE_SIZE,
  buildNetwork,
  type NetworkEdgeInput,
  type NetworkNode,
} from '@/utils/networkView'
import { useTaskStore } from '@/stores/taskStore'

/**
 * 网络图视图（S-23，需求 4.7）。
 *
 * <p>数据：`loadPlan` 取全量任务，再用 `loadGantt` 取全窗口依赖（依赖与关键标记只有甘特视窗接口下发）。
 * 依赖取数失败只提示「依赖未加载」，节点图照样画——不能因为连线接口挂了整页白屏。
 *
 * <p>聚合开关：默认按 120 节点阈值自动聚合（上千节点不聚合浏览器会卡死）；
 * 用户可手动展开看全量（自己承担卡顿）。
 */
const props = defineProps<{ planId: string }>()

const taskStore = useTaskStore()
const router = useRouter()
const loading = ref(false)
const error = ref('')
const depWarning = ref('')
const autoAggregate = ref(true)

const planIdNum = computed(() => Number(props.planId))

const model = computed(() => {
  const tasks = [...taskStore.byId.values()]
  const edges: NetworkEdgeInput[] = []
  for (const [from, successors] of taskStore.dependencies) {
    for (const to of successors) {
      edges.push({ from, to, critical: taskStore.isCriticalDep(from, to) })
    }
  }
  return buildNetwork(tasks, edges, autoAggregate.value ? {} : { maxNodes: Number.MAX_SAFE_INTEGER })
})

const nodeIndex = computed(() => {
  const map = new Map<number, NetworkNode>()
  for (const n of model.value.nodes) {
    map.set(n.id, n)
  }
  return map
})

/** 全量任务的时间窗，用于取依赖。无带日期任务时返回 null。 */
function fullWindow(): { start: string; end: string } | null {
  let min = Infinity
  let max = -Infinity
  for (const t of taskStore.byId.values()) {
    for (const raw of [t.planStart, t.planFinish]) {
      if (!raw) {
        continue
      }
      const ms = Date.parse(raw)
      if (!Number.isNaN(ms)) {
        min = Math.min(min, ms)
        max = Math.max(max, ms)
      }
    }
  }
  if (!Number.isFinite(min) || !Number.isFinite(max)) {
    return null
  }
  return { start: new Date(min).toISOString(), end: new Date(max).toISOString() }
}

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  depWarning.value = ''
  try {
    taskStore.reset()
    await taskStore.loadPlan(planIdNum.value)
    const window = fullWindow()
    if (window) {
      try {
        await taskStore.loadGantt(planIdNum.value, window.start, window.end, 1, 2000)
      } catch (e) {
        depWarning.value = `依赖加载失败：${e instanceof Error ? e.message : String(e)}`
      }
    }
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

onMounted(load)
watch(() => props.planId, load)

function edgePath(fromId: number, toId: number): string {
  const from = nodeIndex.value.get(fromId)
  const to = nodeIndex.value.get(toId)
  if (!from || !to) {
    return ''
  }
  const x1 = from.x + NETWORK_NODE_SIZE.width
  const y1 = from.y + NETWORK_NODE_SIZE.height / 2
  const x2 = to.x
  const y2 = to.y + NETWORK_NODE_SIZE.height / 2
  const mid = (x1 + x2) / 2
  return `M ${x1} ${y1} C ${mid} ${y1}, ${mid} ${y2}, ${x2} ${y2}`
}

function nodeTitle(n: NetworkNode): string {
  const parts = [`${n.wbsCode ? `${n.wbsCode} ` : ''}${n.name}`]
  if (n.memberCount > 1) {
    parts.push(`聚合 ${n.memberCount} 个任务`)
  }
  if (n.critical) {
    parts.push('关键路径')
  }
  return parts.join(' · ')
}
</script>

<template>
  <section>
    <h2>网络图 · 计划 {{ planId }}</h2>

    <div class="toolbar">
      <button class="secondary" data-test="open-gantt" @click="router.push({ name: 'gantt', params: { planId } })">
        返回甘特
      </button>
      <label class="muted">
        <input type="checkbox" data-test="auto-aggregate" v-model="autoAggregate" />
        超过 120 节点自动聚合
      </label>
      <span class="legend-critical" data-test="legend-critical">● 关键路径</span>
      <span class="muted" data-test="node-count">节点 {{ model.nodes.length }} · 连线 {{ model.edges.length }}</span>
    </div>

    <p v-if="loading" class="muted">加载中…</p>
    <p v-else-if="error" class="error" data-test="error">{{ error }}</p>
    <p v-else-if="model.empty" class="muted" data-test="empty">计划内暂无任务。</p>
    <div v-else class="net-wrap">
      <p v-if="depWarning" class="muted" data-test="dep-warning">{{ depWarning }}</p>
      <p v-if="model.warning" class="muted" data-test="warning">{{ model.warning }}</p>
      <svg class="net-svg" data-test="network" :viewBox="`0 0 ${model.width} ${model.height}`"
        :width="model.width" :height="model.height">
        <defs>
          <marker id="net-arrow" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7"
            orient="auto-start-reverse">
            <path d="M 0 0 L 10 5 L 0 10 z" fill="#94a3b8" />
          </marker>
          <marker id="net-arrow-critical" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7"
            markerHeight="7" orient="auto-start-reverse">
            <path d="M 0 0 L 10 5 L 0 10 z" fill="#dc2626" />
          </marker>
        </defs>
        <path v-for="(e, i) in model.edges" :key="`e-${i}`" :d="edgePath(e.from, e.to)"
          class="net-edge" :class="{ 'net-edge--critical': e.critical }" fill="none"
          :marker-end="e.critical ? 'url(#net-arrow-critical)' : 'url(#net-arrow)'" data-test="edge" />
        <g v-for="n in model.nodes" :key="`n-${n.id}`" :transform="`translate(${n.x}, ${n.y})`"
          :data-test="n.critical ? 'node-critical' : 'node'">
          <title>{{ nodeTitle(n) }}</title>
          <rect class="net-node" :class="{ 'net-node--critical': n.critical, 'net-node--milestone': n.milestone }"
            :width="NETWORK_NODE_SIZE.width" :height="NETWORK_NODE_SIZE.height" rx="6" />
          <text class="net-label" x="10" y="18">{{ n.wbsCode }} {{ n.name }}</text>
          <text v-if="n.memberCount > 1" class="net-sub" x="10" y="34">聚合 {{ n.memberCount }} 个任务</text>
          <text v-else-if="n.milestone" class="net-sub" x="10" y="34">◆ 里程碑</text>
        </g>
      </svg>
    </div>
  </section>
</template>

<style scoped>
.toolbar { display: flex; gap: 12px; align-items: center; margin-bottom: 8px; flex-wrap: wrap; }
.net-wrap { overflow: auto; max-height: 78vh; border: 1px solid #e2e8f0; border-radius: 6px; }
.net-svg { display: block; background: #fff; }
.net-node { fill: #eff6ff; stroke: #3b82f6; stroke-width: 1.5; }
.net-node--critical { fill: #fef2f2; stroke: #dc2626; stroke-width: 2; }
.net-node--milestone { stroke-dasharray: 4 2; }
.net-label { font-size: 12px; fill: #1e293b; }
.net-sub { font-size: 10px; fill: #64748b; }
.net-edge { stroke: #94a3b8; stroke-width: 1.5; }
.net-edge--critical { stroke: #dc2626; stroke-width: 2; }
.legend-critical { color: #dc2626; font-size: 12px; }
</style>
