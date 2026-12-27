<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useGanttStore } from '@/stores/ganttStore'
import { useTaskStore } from '@/stores/taskStore'
import { computeLayout, hitTest, type LayoutResult, type LayoutTask } from '@/utils/layout'
import { parseTime } from '@/utils/time'
import { DEFAULT_TIME_ZONE, zoneOffsetMs } from '@/utils/time'
import TimeAxis from './TimeAxis.vue'
import { drawBackground, drawInteraction, type DragPreviewShape } from './draw'
import { drawBars } from './BarRenderer'
import { buildDependencyPath, drawDependencies, type DependencyPath } from './DependencyLayer'
import { linkDotPosition } from './HitTester'
import { snapToGrid } from './snap'
import { useDrag, type DragCommand, type DragPreview, type DragTaskInfo } from './useDrag'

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
  /** 链路高亮主键（4.16，切片 S-10c）：空数组＝不高亮。 */
  highlightPks?: number[]
  /**
   * 基线幽灵条（4.18，S-12）：基线侧窗口的毫秒区间，空数组＝不画。
   *
   * <p>传毫秒而不是像素：像素要换算到画布坐标系，换算得用本组件的 layout 原点，
   * 外面算早了/算错了都不会报错，只会画到别处。
   */
  ghostBars?: Array<{ taskPk: number; start: number; finish: number }>
}>(), {
  rowHeight: 28,
  rowHeaderWidth: 0,
  overscan: 5,
  highlightPks: () => [],
  ghostBars: () => [],
})

const emit = defineEmits<{
  (e: 'scroll-sync', offset: number): void
  (e: 'hit', result: ReturnType<typeof hitTest>): void
  /** 拖拽松手后发出的命令（T-S3-07）。改时间/结构/依赖三类由父级分派。 */
  (e: 'drag-command', command: DragCommand): void
  /** 单击任务条（非拖拽）：打开任务编辑抽屉（T-S3-09）。 */
  (e: 'task-click', taskPk: number): void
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
// 拖拽状态机（T-S3-07，设计 §9.4）
// ------------------------------------------------------------------

/** 把 TaskVO 转成状态机要的最小信息。 */
function dragTaskInfo(pk: number): DragTaskInfo | undefined {
  const task = taskStore.get(pk)
  if (!task) {
    return undefined
  }
  return {
    pk,
    start: parseTime(task.planStart ?? null),
    finish: parseTime(task.planFinish ?? null),
    isSummary: task.isSummary,
    isMilestone: task.isMilestone,
    timeLocked: task.timeLocked,
    version: task.version,
  }
}

/** 取后代主键（结构拖拽防环用）。 */
function descendantsOf(pk: number): Set<number> {
  const result = new Set<number>()
  const stack = [...(taskStore.childrenIndex.get(pk) ?? [])]
  while (stack.length > 0) {
    const next = stack.pop() as number
    if (result.has(next)) {
      continue
    }
    result.add(next)
    stack.push(...(taskStore.childrenIndex.get(next) ?? []))
  }
  return result
}

/**
 * 预估受影响条数（下游节点数 × 1）。
 *
 * <p>前端只是给个量级，真实条数以服务端预览为准：前端算的那一份
 * 一旦与服务端不一致，用户看到的就是「说 3 条却变 5 条」。
 */
function estimateAffected(pk: number): number {
  const successors: number[] = []
  const seen = new Set<number>()
  const stack = [...(taskStore.dependencies.get(pk) ?? [])]
  while (stack.length > 0) {
    const next = stack.pop() as number
    if (seen.has(next)) {
      continue
    }
    seen.add(next)
    successors.push(next)
    stack.push(...(taskStore.dependencies.get(next) ?? []))
  }
  return successors.length
}

/** 按住 Alt = 精确模式（关闭吸附，精确到分钟）。 */
const altPressed = ref(false)

/**
 * 当前吸附配置。
 *
 * <p>粒度跟档位走（不硬编码），偏移取计划时区：不取时区的话，
 * 非整点时区下吸附出来的时间会带一个奇怪的分钟尾数。
 */
function currentSnapConfig() {
  return {
    snapMinutes: ganttStore.scaleSpec.snapMinutes,
    utcOffsetMinutes: zoneOffsetMs(ganttStore.viewStart, DEFAULT_TIME_ZONE) / 60_000,
    enabled: !altPressed.value,
  }
}

const drag = useDrag({
  getLayout: () => layout.value,
  getVisiblePks: () => visiblePks.value,
  getTask: dragTaskInfo,
  getDescendants: descendantsOf,
  rowHeight: props.rowHeight,
  pixelsPerHour: () => ganttStore.scaleSpec.pixelsPerHour,
  // 吸附粒度取当前档位：L5 15 分钟、L4 1 小时（设计 §9.4），按住 Alt 暂停吸附
  snapTime: time => snapToGrid(time, currentSnapConfig()),
  onPreview: () => drawInteractionLayer(),
  onCommit: (command) => {
    drawInteractionLayer()
    emit('drag-command', command)
  },
  estimateAffected,
})

/** 最近一次鼠标位置（LINKING 画橡皮筋线用）。 */
let lastPointer: { x: number; y: number } | null = null

/** 按下时的命中信息：用来区分「单击」与「拖拽」。 */
let pressInfo: { pos: { x: number; y: number }; pk: number | null } | null = null

/** 命中的任务条主键（依赖点与行首不返回）。 */
function barPkAt(x: number, y: number): number | null {
  const hit = hitTest(x, y, props.rowHeight, visiblePks.value, layout.value.byPk)
  return hit.type === 'bar' ? hit.pk : null
}

/**
 * 单击任务条：打开编辑抽屉。
 *
 * <p>用位移阈值区分单击与拖拽：拖过就是拖拽，没拖动就是单击。
 * 拖拽后松手也会触发 click，所以不能只看 click 事件本身。
 */
function onCanvasClick(event: MouseEvent): void {
  const rect = scroller.value?.getBoundingClientRect()
  if (!rect || !pressInfo) {
    return
  }
  const pos = {
    x: event.clientX - rect.left - props.rowHeaderWidth,
    y: event.clientY - rect.top + scrollTop.value,
  }
  const moved = Math.abs(pos.x - pressInfo.pos.x) > 4 || Math.abs(pos.y - pressInfo.pos.y) > 4
  const pk = pressInfo.pk
  pressInfo = null
  if (moved || pk === null) {
    return
  }
  emit('task-click', pk)
}

/** 拖拽预览 → 交互层的绘制形状。 */
function dragPreviewShape(): DragPreviewShape | null {
  const preview: DragPreview | null = drag.preview.value
  if (!preview) {
    return null
  }
  const bar = layout.value.byPk.get(preview.pk)
  const rowIndex = bar?.rowIndex ?? 0
  if (preview.mode === 'LINKING') {
    if (!bar || !lastPointer) {
      return null
    }
    const dot = linkDotPosition(bar, props.rowHeight)
    return {
      kind: 'LINK',
      x: 0,
      width: 0,
      rowIndex,
      blocked: preview.blocked !== null,
      from: { x: dot.x, y: dot.y },
      to: { x: lastPointer.x - offsetX.value, y: lastPointer.y - scrollTop.value },
    }
  }
  if (preview.mode === 'STRUCTURE_DRAG') {
    const targetPk = preview.parentPk
    const targetBar = targetPk === null ? undefined : layout.value.byPk.get(targetPk)
    return {
      kind: 'STRUCTURE',
      x: 0,
      width: 0,
      rowIndex,
      blocked: preview.blocked !== null,
      dropRowIndex: targetBar ? targetBar.rowIndex : null,
    }
  }
  if (preview.start === null || preview.finish === null) {
    return null
  }
  const origin = layout.value.originTime
  const pph = ganttStore.scaleSpec.pixelsPerHour
  const x = ((preview.start - origin) / 3_600_000) * pph
  const width = Math.max(2, ((preview.finish - preview.start) / 3_600_000) * pph)
  return {
    kind: 'TIME',
    x,
    width,
    rowIndex,
    blocked: preview.blocked !== null,
  }
}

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
      isCritical: task?.isCritical === true,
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
    highlight: new Set(props.highlightPks ?? []),
    ghosts: ghostGeometry.value,
  })
}

/** 基线窗口→画布横向几何（与 layout 同一原点、同一像素/小时）。 */
const ghostGeometry = computed<Map<number, { x: number; width: number }>>(() => {
  const out = new Map<number, { x: number; width: number }>()
  const pph = ganttStore.scaleSpec.pixelsPerHour
  const origin = layout.value.originTime
  for (const g of props.ghostBars ?? []) {
    if (!Number.isFinite(g.start) || !Number.isFinite(g.finish) || g.finish < g.start) {
      continue
    }
    out.set(g.taskPk, {
      x: ((g.start - origin) / 3_600_000) * pph,
      width: Math.max(2, ((g.finish - g.start) / 3_600_000) * pph),
    })
  }
  return out
})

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
      // 前置已停用（4.23）：线改虚线并标「前置已停用」——只看箭头看不出它不再约束后继
      const inactive = taskStore.get(predecessorPk)?.active === false
      // 关键依赖（4.13.3，S-30a2）：两端都在关键路径上时线标红加粗；停用优先
      const critical = taskStore.isCriticalDep(predecessorPk, successorPk)
      paths.push({ ...path, fromPk: predecessorPk, toPk: successorPk, inactive, critical })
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
    dragPreview: dragPreviewShape(),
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
  if (drag.active.value) {
    // 拖拽中：光标与 hover 交给状态机，并且不要让浏览器顺手做文本选择
    lastPointer = { x, y }
    drag.move({ x, y })
    event.preventDefault()
    return
  }
  const nextHover = hit.type === 'bar' ? hit.pk : null
  if (nextHover !== hoverPk.value) {
    hoverPk.value = nextHover
    drawInteractionLayer()
  }
  emit('hit', hit)
}

// ------------------------------------------------------------------
// 拖动手势（T-S3-07）
// ------------------------------------------------------------------

/**
 * 按下：先交给状态机判定意图，拖不起来就什么都别干。
 *
 * <p>按键监听挂在 window 上而不是画布上：鼠标拖出画布再松手（很常见），
 * 如果只监听画布，状态机会卡在“拖拽中”不动，用户以为界面死了。
 */
function onMouseDown(event: MouseEvent): void {
  if (event.button !== 0) {
    return
  }
  const rect = scroller.value?.getBoundingClientRect()
  if (!rect) {
    return
  }
  const pos = {
    x: event.clientX - rect.left - props.rowHeaderWidth,
    y: event.clientY - rect.top + scrollTop.value,
  }
  lastPointer = pos
  altPressed.value = event.altKey
  // 记住按下时命中了什么：拖拽与否都要用（拖不动的时候也得能打开抽屉）
  pressInfo = { pos, pk: barPkAt(pos.x, pos.y) }
  if (!drag.start(pos)) {
    return
  }
  event.preventDefault()
  window.addEventListener('mousemove', onDragMove)
  window.addEventListener('mouseup', onDragUp)
  window.addEventListener('keydown', onDragKey)
  window.addEventListener('keyup', onDragKeyUp)
}

function onDragMove(event: MouseEvent): void {
  const rect = scroller.value?.getBoundingClientRect()
  if (!rect) {
    return
  }
  const pos = {
    x: event.clientX - rect.left - props.rowHeaderWidth,
    y: event.clientY - rect.top + scrollTop.value,
  }
  lastPointer = pos
  syncAlt(event.altKey)
  drag.move(pos)
}

function onDragUp(): void {
  detachDragListeners()
  drag.end()
  drawInteractionLayer()
}

/** Esc 取消：拖到一半发现拖错了，得有个不发命令的退路。 */
function onDragKey(event: KeyboardEvent): void {
  syncAlt(event.altKey || event.key === 'Alt')
  if (event.key !== 'Escape') {
    return
  }
  detachDragListeners()
  drag.cancel()
  drawInteractionLayer()
}

function onDragKeyUp(event: KeyboardEvent): void {
  syncAlt(event.altKey)
}

/**
 * Alt 状态变化后必须重算预览。
 *
 * <p>不重算的话，拖拽中按住 Alt 松手，落点按精确模式算，
 * 而用户眼前还是吸附后的虚线框——屏上看到的和实际提交的不一致。
 */
function syncAlt(pressed: boolean): void {
  if (pressed === altPressed.value) {
    return
  }
  altPressed.value = pressed
  if (drag.active.value && lastPointer) {
    drag.move(lastPointer)
  }
}

/** 右键取消：与 Esc 同义（右键在画布上本来就是取消的意思）。 */
function onContextMenu(event: MouseEvent): void {
  if (drag.active.value) {
    event.preventDefault()
    detachDragListeners()
    drag.cancel()
    drawInteractionLayer()
  }
}

function detachDragListeners(): void {
  window.removeEventListener('mousemove', onDragMove)
  window.removeEventListener('mouseup', onDragUp)
  window.removeEventListener('keydown', onDragKey)
  window.removeEventListener('keyup', onDragKeyUp)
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
  detachDragListeners()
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
// 链路高亮只换条层的框：布局不用重算（主键集合与坐标无关）
watch(() => props.highlightPks, () => {
  drawBarLayer()
})
// 基线幽灵条同理：只换条层，不重算布局（基线坐标与行布局无关）
watch(() => props.ghostBars, () => {
  drawBarLayer()
}, { deep: true })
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
  drag,
})
</script>

<template>
  <div ref="root" class="gantt" @mousemove="onMouseMove" @contextmenu="onContextMenu">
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
    <div ref="scroller" class="gantt__scroll" @scroll="onScroll" @mousedown="onMouseDown"
      @click="onCanvasClick">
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
