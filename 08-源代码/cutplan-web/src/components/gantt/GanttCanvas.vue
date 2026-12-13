<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useGanttStore } from '@/stores/ganttStore'
import { useTaskStore } from '@/stores/taskStore'
import { computeLayout, hitTest, type LayoutResult, type LayoutTask } from '@/utils/layout'
import { parseTime } from '@/utils/time'
import TimeAxis from './TimeAxis.vue'
import { drawBackground, drawInteraction } from './draw'
import { drawBars } from './BarRenderer'
import { buildDependencyPath, drawDependencies, type DependencyPath } from './DependencyLayer'

/**
 * 甘特画布（T-S3-03，设计 §9.3）。
 *
 * <p>四层 Canvas 叠放，**只重绘变化的那层**：
 * <ul>
 *   <li>背景层：网格、非工作时段底纹、今天竖线 —— 视窗/缩放变化时重绘</li>
 *   <li>条层：任务条、进度、里程碑 —— 数据变化或纵向滚动时重绘</li>
 *   <li>依赖层：折线 + 箭头 —— 依赖或布局变化时重绘（T-S3-06 细化路径形态）</li>
 *   <li>交互层：选框、hover 高亮、拖拽预览 —— 鼠标事件（高频）</li>
 * </ul>
 *
 * <p>横向滚动不重算布局：条的位置相对一个<b>固定原点</b>算，
 * 绘制时用一个整体偏移把原点挪到视窗左边界。这样横向滚动退化成一次平移，
 * 而纵向滚动只重画可见的三十几行。
 */
const props = withDefaults(defineProps<{
  planId: number
  rowHeight?: number
  /** 左侧行号列宽度（像素）。 */
  rowHeaderWidth?: number
  /** 视口外预渲染行数。 */
  overscan?: number
}>(), {
  rowHeight: 28,
  rowHeaderWidth: 0,
  overscan: 5,
})

const emit = defineEmits<{
  (e: 'scroll-sync', offset: number): void
  (e: 'hit', result: ReturnType<typeof hitTest>): void
}>()

/** 时间轴高度（两档刻度各 18px）。画布区要从它下面开始。 */
const AXIS_HEIGHT = 36

const ganttStore = useGanttStore()
const taskStore = useTaskStore()

const root = ref<HTMLElement | null>(null)
const scroller = ref<HTMLElement | null>(null)
const bgCanvas = ref<HTMLCanvasElement | null>(null)
const barCanvas = ref<HTMLCanvasElement | null>(null)
const depCanvas = ref<HTMLCanvasElement | null>(null)
const interCanvas = ref<HTMLCanvasElement | null>(null)

const width = ref(0)
const height = ref(0)
const scrollTop = ref(0)
const hoverPk = ref<number | null>(null)
const layout = shallowRef<LayoutResult>({ bars: [], byPk: new Map(), rowHeight: props.rowHeight,
  totalHeight: 0, originTime: 0 })

/** 可见行区间（含预渲染）。 */
const startRow = computed(() => Math.max(0,
  Math.floor(scrollTop.value / props.rowHeight) - props.overscan))
const endRow = computed(() => Math.min(
  Math.max(0, taskStore.flatRows.length - 1),
  Math.ceil((scrollTop.value + height.value) / props.rowHeight) + props.overscan))

/** 横向偏移：把布局原点挪到视窗左边界，再让出左侧行号列。 */
const offsetX = computed(() => {
  const scale = ganttStore.scaleSpec
  const deltaHours = (ganttStore.viewStart - layout.value.originTime) / 3_600_000
  return deltaHours * scale.pixelsPerHour - props.rowHeaderWidth
})

/** 当前可见区的行主键（命中测试用）。 */
const visiblePks = computed(() => taskStore.flatRows.slice(startRow.value, endRow.value + 1))

// ------------------------------------------------------------------
// 布局
// ------------------------------------------------------------------

function layoutTasks(): LayoutTask[] {
  return taskStore.flatRows.map((pk) => {
    const task = taskStore.get(pk)
    return {
      pk,
      start: parseTime(task?.planStart ?? null),
      finish: parseTime(task?.planFinish ?? null),
      isSummary: task?.isSummary ?? false,
      isMilestone: task?.isMilestone ?? false,
      progress: task?.progress ?? 0,
      timeLocked: task?.timeLocked ?? false,
      hasConflict: taskStore.conflictPks.has(pk),
    }
  })
}

function recomputeLayout(): void {
  layout.value = computeLayout({
    tasks: layoutTasks(),
    rowHeight: props.rowHeight,
    originTime: ganttStore.viewStart,
    pixelsPerHour: ganttStore.scaleSpec.pixelsPerHour,
  })
  drawBarLayer()
  drawDependencyLayer()
}

// ------------------------------------------------------------------
// 绘制
// ------------------------------------------------------------------

function sizeCanvas(canvas: HTMLCanvasElement | null): CanvasRenderingContext2D | null {
  if (!canvas) {
    return null
  }
  const dpr = window.devicePixelRatio || 1
  canvas.width = Math.max(1, Math.floor(width.value * dpr))
  canvas.height = Math.max(1, Math.floor(height.value * dpr))
  canvas.style.width = `${width.value}px`
  canvas.style.height = `${height.value}px`
  const ctx = canvas.getContext('2d')
  if (ctx) {
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
  }
  return ctx
}

function drawBackgroundLayer(): void {
  const ctx = sizeCanvas(bgCanvas.value)
  if (!ctx) {
    return
  }
  const scale = ganttStore.scaleSpec
  drawBackground(ctx, {
    width: width.value,
    height: height.value,
    viewStart: ganttStore.viewStart,
    pixelsPerHour: scale.pixelsPerHour,
    majorStepHours: scale.majorUnitDays * 24,
    minorStepHours: scale.minorUnitHours,
    nonWorkingRanges: [],
    today: Date.now(),
  })
}

function drawBarLayer(): void {
  const ctx = sizeCanvas(barCanvas.value)
  if (!ctx) {
    return
  }
  drawBars(ctx, layout.value.bars, {
    width: width.value,
    height: height.value,
    scrollTop: scrollTop.value,
    rowHeight: props.rowHeight,
    startRow: startRow.value,
    endRow: endRow.value,
    offsetX: offsetX.value,
  })
}

function drawDependencyLayer(): void {
  const ctx = sizeCanvas(depCanvas.value)
  if (!ctx) {
    return
  }
  drawDependencies(ctx, buildPaths(), {
    width: width.value,
    height: height.value,
    scrollTop: scrollTop.value,
    offsetX: offsetX.value,
  })
}

/**
 * 由布局与依赖关系生成折线路径。
 *
 * <p>只有两端都在当前布局里的依赖才画得出来（另一端不在视窗里，
 * 前端拿不到它的条）。跨视窗的依赖由后端按视窗裁剪后自然排除。
 */
function buildPaths(): DependencyPath[] {
  const paths: DependencyPath[] = []
  for (const [predecessorPk, successors] of taskStore.dependencies) {
    const from = layout.value.byPk.get(predecessorPk)
    if (!from) {
      continue
    }
    for (const successorPk of successors) {
      const to = layout.value.byPk.get(successorPk)
      if (!to) {
        continue
      }
      const path = buildDependencyPath(
        { x: from.x, width: from.width, y: from.y + props.rowHeight / 2 },
        { x: to.x, width: to.width, y: to.y + props.rowHeight / 2 },
        props.rowHeight)
      paths.push({ ...path, fromPk: predecessorPk, toPk: successorPk })
    }
  }
  return paths
}

/** 交互层：鼠标移动只重绘这一层（约 1ms），其余三层不动。 */
function drawInteractionLayer(): void {
  const ctx = sizeCanvas(interCanvas.value)
  if (!ctx) {
    return
  }
  drawInteraction(ctx, {
    width: width.value,
    height: height.value,
    selectedPk: ganttStore.selectedPk,
    hoverPk: hoverPk.value,
    dragPreview: null,
    scrollTop: scrollTop.value,
    rowHeight: props.rowHeight,
    offsetX: offsetX.value,
    byPk: layout.value.byPk,
  })
}

// ------------------------------------------------------------------
// 视窗取数（A-14）
// ------------------------------------------------------------------

/**
 * 按当前视窗取甘特数据（任务排程字段 + 依赖）。
 *
 * <p>依赖不跟任务走：任务树是懒加载的，依赖要从视窗里取才完整。
 * 横向滚动改变视窗 → 重新取一次 → 依赖层重画。
 *
 * <p>防抖：拖动滚动条会连续触发视窗变化，每次都发请求会把库打满。
 * 300ms 内只发最后一次。
 */
let windowTimer: ReturnType<typeof setTimeout> | null = null

function scheduleWindowLoad(): void {
  if (windowTimer) {
    clearTimeout(windowTimer)
  }
  windowTimer = setTimeout(() => {
    windowTimer = null
    void taskStore.loadGantt(props.planId,
      new Date(ganttStore.viewStart).toISOString(),
      new Date(ganttStore.viewEnd).toISOString())
      .then(() => drawDependencyLayer())
      .catch(() => {
        // 取数失败不打断界面：依赖线留着上一次的画布内容，只是不更新
      })
  }, 300)
}

// ------------------------------------------------------------------
// 事件
// ------------------------------------------------------------------

function onScroll(): void {
  scrollTop.value = scroller.value?.scrollTop ?? 0
  emit('scroll-sync', scrollTop.value)
  // 纵向滚动：可见行变了，条层与依赖层要重画（只画可见的三十几行）
  drawBarLayer()
  drawDependencyLayer()
}

function onMouseMove(event: MouseEvent): void {
  const rect = scroller.value?.getBoundingClientRect()
  if (!rect) {
    return
  }
  const x = event.clientX - rect.left - props.rowHeaderWidth
  const y = event.clientY - rect.top + scrollTop.value
  const hit = hitTest(x, y, props.rowHeight, visiblePks.value, layout.value.byPk)
  const nextHover = hit.type === 'bar' ? hit.pk : null
  if (nextHover !== hoverPk.value) {
    hoverPk.value = nextHover
    drawInteractionLayer()
  }
  emit('hit', hit)
}

function measure(): void {
  const el = root.value
  if (!el) {
    return
  }
  width.value = el.clientWidth
  height.value = Math.max(0, el.clientHeight - AXIS_HEIGHT)
  drawBackgroundLayer()
  drawBarLayer()
  drawDependencyLayer()
  drawInteractionLayer()
}

let observer: ResizeObserver | null = null

onMounted(() => {
  measure()
  recomputeLayout()
  scheduleWindowLoad()
  if (typeof ResizeObserver !== 'undefined' && root.value) {
    observer = new ResizeObserver(measure)
    observer.observe(root.value)
  }
})

onBeforeUnmount(() => {
  observer?.disconnect()
  observer = null
  if (windowTimer) {
    clearTimeout(windowTimer)
    windowTimer = null
  }
})

// 数据或缩放变了才重算布局；纵向滚动不重算（只重画）
watch(() => taskStore.flatRows.length, recomputeLayout)
watch(() => taskStore.dependencies, recomputeLayout)
watch(() => ganttStore.scale, () => {
  recomputeLayout()
  drawBackgroundLayer()
})
watch(() => ganttStore.viewStart, () => {
  // 横向滚动：布局不变（条相对固定原点），只需重画
  drawBackgroundLayer()
  drawBarLayer()
  drawDependencyLayer()
  drawInteractionLayer()
  // 视窗变了，按新视窗重取依赖
  scheduleWindowLoad()
})

/** 对外暴露：测试与父组件可触发重绘与滚动。 */
defineExpose({
  drawBackgroundLayer,
  drawBarLayer,
  drawDependencyLayer,
  drawInteractionLayer,
  recomputeLayout,
  layout,
})
</script>

<template>
  <div ref="root" class="gantt" @mousemove="onMouseMove">
    <div class="gantt__axis">
      <TimeAxis
        :view-start="ganttStore.viewStart"
        :view-end="ganttStore.viewEnd"
        :scale="ganttStore.scale"
      />
    </div>
    <canvas ref="bgCanvas" class="gantt__layer gantt__layer--bg"></canvas>
    <canvas ref="barCanvas" class="gantt__layer gantt__layer--bar"></canvas>
    <canvas ref="depCanvas" class="gantt__layer gantt__layer--dep"></canvas>
    <canvas ref="interCanvas" class="gantt__layer gantt__layer--inter"></canvas>
    <div ref="scroller" class="gantt__scroll" @scroll="onScroll">
      <div class="gantt__spacer" :style="{ height: `${layout.totalHeight}px` }"></div>
    </div>
  </div>
</template>

<style scoped>
.gantt {
  position: relative;
  width: 100%;
  height: 100%;
  overflow: hidden;
  background: #fff;
}

.gantt__axis {
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
  height: 36px;
  z-index: 2;
}

.gantt__layer {
  position: absolute;
  top: 36px;
  left: 0;
  right: 0;
  bottom: 0;
  pointer-events: none;
}

.gantt__layer--inter {
  /* 交互层在最上面，但仍然不接管鼠标事件（事件由 scroll 层处理） */
  pointer-events: none;
}

.gantt__scroll {
  position: absolute;
  top: 36px;
  left: 0;
  right: 0;
  bottom: 0;
  overflow: auto;
}

.gantt__spacer {
  width: 1px;
}
</style>
