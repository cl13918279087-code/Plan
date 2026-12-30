<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import GanttCanvas from '@/components/gantt/GanttCanvas.vue'
import ConflictDialog from '@/components/gantt/ConflictDialog.vue'
import TaskTree from '@/components/tree/TaskTree.vue'
import VirtualList from '@/components/common/VirtualList.vue'
import ImpactDialog from '@/components/gantt/ImpactDialog.vue'
import TaskDrawer from '@/components/gantt/TaskDrawer.vue'
import ImportDialog from '@/components/common/ImportDialog.vue'
import ExportDialog from '@/components/common/ExportDialog.vue'
import UndoDialog from '@/components/common/UndoDialog.vue'
import BaselinePanel from '@/components/common/BaselinePanel.vue'
import BaselineDiffPanel from '@/components/gantt/BaselineDiffPanel.vue'
import FormulaPanel from '@/components/common/FormulaPanel.vue'
import FormulaSummaryRow from '@/components/common/FormulaSummaryRow.vue'
import type { TreeColumnLayout } from '@/utils/treeColumnLayout'
import { fetchBaselineDiff } from '@/api/baseline'
import { toDiffRows, type DiffRow } from '@/utils/baselineDiffView'
import CustomFieldPanel from '@/components/common/CustomFieldPanel.vue'
import ReportPanel from '@/components/common/ReportPanel.vue'
import FilterToolbar from '@/components/common/FilterToolbar.vue'
import { useCustomFieldDefs } from '@/composables/useCustomFieldDefs'
import TaskGroupHeaders from '@/components/tree/TaskGroupHeaders.vue'
import GanttLegend from '@/components/gantt/GanttLegend.vue'
import { loadLegendVisible, saveLegendVisible } from '@/utils/ganttLegend'
import { useGanttStore } from '@/stores/ganttStore'
import { useTaskStore } from '@/stores/taskStore'
import type { DragCommand } from '@/components/gantt/useDrag'
import { createDependency } from '@/api/schedule'
import type { TaskConflictPayload } from '@/types'
import { moveTask, updateTask } from '@/api/task'
import { ApiError } from '@/api/client'
import { downloadPlanPdf } from '@/api/pdf'
import { describePdfExportError, pdfExportSavedText } from '@/utils/pdfExportView'
import { scaleLabel } from '@/utils/time'
import { useEditLock } from '@/composables/useEditLock'
import { useFormulaValues } from '@/composables/useFormulaValues'
import { useReschedule } from '@/composables/useReschedule'
import { useWsStore, type WsEvent } from '@/stores/wsStore'
import { useTaskFilter } from '@/composables/useTaskFilter'

/**
 * 甘特视图（T-S3-01 ~ T-S3-10）。
 *
 * <p>布局：左侧任务树、右侧甘特画布，两者共享 {@code taskStore.flatRows}，
 * 树里第 N 行与甘特第 N 行必然是同一个任务；纵向滚动由甘特发起、树跟随。
 *
 * <p>三类冲突在这里汇合：结构拖拽与依赖走直接提交（可能返回版本冲突），
 * 改时间走预览/应用两步（可能返回预览过期），编辑抽屉可能返回编辑锁冲突。
 * 三者界面反应不同——弹窗选值、自动重算、行级提示——所以必须分开接。
 */
const props = defineProps<{ planId: string }>()

const ganttStore = useGanttStore()
const taskStore = useTaskStore()
const router = useRouter()

/** 切到日历视图（S-21）：视图之间只带 planId，筛选不跨视图传递（日历按日归格）。 */
function openCalendar(): void {
  void router.push({ name: 'calendar', params: { planId: props.planId } })
}

/** 切到时间线视图（S-22）：里程碑视图，同样只带 planId。 */
function openTimeline(): void {
  void router.push({ name: 'timeline', params: { planId: props.planId } })
}

/** 切到网络图视图（S-23）：节点-连线图，同样只带 planId。 */
function openNetwork(): void {
  void router.push({ name: 'network', params: { planId: props.planId } })
}

// PDF 导出（S-24c）：同步接口，没有 jobId 可轮询，所以只做「禁用 + 一行结果」。
const pdfExporting = ref(false)
const pdfExportTip = ref('')
const pdfExportFailed = ref(false)

/**
 * 下载甘特图 PDF。
 *
 * <p>失败要按错误码给人话（见 utils/pdfExportView）：E20002 刷新、E10001 去排期、
 * E10005 重试/找管理员。一律显示「导出失败」会让用户分不清该做什么。
 */
async function exportPdf(): Promise<void> {
  if (pdfExporting.value) {
    return
  }
  pdfExporting.value = true
  pdfExportTip.value = ''
  pdfExportFailed.value = false
  try {
    const file = await downloadPlanPdf(Number(props.planId))
    const url = URL.createObjectURL(file.blob)
    const a = document.createElement('a')
    a.href = url
    a.download = file.fileName
    a.click()
    // 不撤销会一直占着这份字节，反复导出能把标签页内存撑爆
    URL.revokeObjectURL(url)
    pdfExportTip.value = pdfExportSavedText(file.fileName, file.blob.size)
  } catch (e) {
    pdfExportFailed.value = true
    const code = e instanceof ApiError ? e.code : 'E10005'
    pdfExportTip.value = describePdfExportError(code, e instanceof Error ? e.message : undefined)
  } finally {
    pdfExporting.value = false
  }
}
const { columns: formulaColumns, values: formulaValues, failures: formulaFailures,
  load: loadFormulaValues } = useFormulaValues()

// 甘特图例（S-30a3）：开关存 localStorage，存不下也照常切换界面
const legendVisible = ref(loadLegendVisible())
function toggleLegend(): void {
  legendVisible.value = !legendVisible.value
  saveLegendVisible(legendVisible.value)
}
const treeList = ref<InstanceType<typeof VirtualList> | null>(null)
/** 任务树量到的公式列布局（S-19c2c）：汇总行按它定位，与树列对齐 */
const treeColumnLayout = ref<TreeColumnLayout | null>(null)
const loading = ref(false)
const error = ref('')

const planId = computed(() => Number(props.planId))

// 筛选态（S-07）：控制器自己把条件推给 store（树与甘特同源过滤，行序不会错位），
// 这里只取「哪些公式列被隐藏」用于列显隐
const filterCtl = useTaskFilter(planId.value)

/** 列显隐：被隐藏的公式列不传给任务树，行里自然少一列。 */
const visibleFormulaColumns = computed(() =>
  formulaColumns.value.filter((c) => !filterCtl.isHidden(c.fieldKey)))

const { releaseAll } = useEditLock()
const reschedule = useReschedule(() => planId.value)

/**
 * 自定义字段定义（S-36c/S-36d）：仅用于筛选栏的列键下拉；取不到就退回手填，不拦主流程。
 * 字段面板新建/删除后要再取一次，否则删掉的列键还能在下拉里选中（筛出空表）。
 */
const { fields: customFields, load: loadCustomFields } = useCustomFieldDefs()

onMounted(async () => {
  loading.value = true
  try {
    await taskStore.loadPlan(planId.value)
    // 公式列值单独取：它只影响树里的附加列，算不出来也不该拖住甘特
    void loadFormulaValues(planId.value)
    // 基线偏差单独取（S-34）：无基线是常态，取不到就不挂徽标，不拦主流程
    void loadDeviations()
    void loadCustomFields(planId.value)
    // 真实计划很少就在今天：视窗若不跟着任务走，用户打开甘特只能看到空时间轴。
    ganttStore.focusOn(
      taskStore.flatRows
        .map((pk) => taskStore.get(pk))
        .filter((t) => t !== undefined && t !== null)
        .map((t) => ({
          start: Date.parse(String(t!.planStart)),
          finish: Date.parse(String(t!.planFinish)),
        })),
    )
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
  startRealtime()
})

// 锁是有 TTL 的：不主动还也只是拖到过期，但正常关闭页面时没理由让别人干等 30 秒
onBeforeUnmount(() => {
  stopRealtime()
  releaseAll()
})

// ------------------------------------------------------------------
// 协同刷新（T-S3-11）
// ------------------------------------------------------------------

const ws = useWsStore()
/** 聚合窗口：重算一次会连发多条事件，100ms 内只重拉一次（设计 §9.6 第 3 条）。 */
const RELOAD_DEBOUNCE_MS = 100
let reloadTimer: number | null = null

/** 结构变了才整页重拉；单个字段改动走补丁，否则一个人改名全组掉滚动位置。 */
function scheduleReload(): void {
  if (reloadTimer !== null) {
    return
  }
  reloadTimer = window.setTimeout(() => {
    reloadTimer = null
    void taskStore.loadPlan(planId.value)
      .then(() => {
        // 公式值跟着任务数据走：时间/工期/进度一变，算出来的值就变了。
        // 不在这里重取的话，撤销或重排之后树里会挂着一屏「昨天的数」，
        // 而界面又刚刚整体刷新过——这种「看起来是新的、其实是旧数」最难被发现。
        void loadFormulaValues(planId.value)
        // 偏差是「基线 vs 当前」：当前时间变了，徽标必须跟着重算（S-34）
        void loadDeviations()
      })
      .catch((e: unknown) => {
        error.value = e instanceof Error ? e.message : String(e)
      })
  }, RELOAD_DEBOUNCE_MS)
}

/**
 * 单条任务变更：只重拉它所在的兄弟层（A-01 接口按父节点返回）。
 *
 * <p>本地没有这条任务，说明是别人新建的——那属于结构变化，老老实实整页重拉。
 */
async function patchTask(event: WsEvent): Promise<void> {
  const pk = Number(event.payload?.taskPk)
  if (!Number.isFinite(pk)) {
    scheduleReload()
    return
  }
  const local = taskStore.get(pk)
  if (!local) {
    scheduleReload()
    return
  }
  // 本地有未提交改动时同时打冲突角标：正在编辑的人要能看到「别人已经改过了」
  if (taskStore.dirtyIds.has(pk)) {
    taskStore.setConflicts([...taskStore.conflictPks, pk])
  }
  try {
    await taskStore.loadChildren(planId.value, local.parentPk ?? null)
  } catch {
    scheduleReload()
  }
}

function startRealtime(): void {
  ws.onResync(scheduleReload)
  ws.on('TASK_UPDATED', (event) => void patchTask(event))
  ws.on('TASK_STRUCTURE_CHANGED', scheduleReload)
  ws.on('TASKS_BULK_UPDATED', scheduleReload)
  // 锁事件不在这里处理：行级「正在编辑」由 TaskTree 的可见行轮询负责，
  // 两条路都刷同一张锁表，多一路推送只会让徽标闪
  ws.connect(planId.value)
}

function stopRealtime(): void {
  if (reloadTimer !== null) {
    window.clearTimeout(reloadTimer)
    reloadTimer = null
  }
  ws.close()
}

/** 甘特纵向滚动 → 任务树跟随。 */
function onScrollSync(offset: number): void {
  treeList.value?.scrollTo(offset)
}

// ------------------------------------------------------------------
// 拖拽命令分派（T-S3-07）
// ------------------------------------------------------------------

/** 影响面板数据与提交态都由 useReschedule 持有（预览过期要能自动重算）。 */
const impact = reschedule.preview
const committing = ref(false)
const commandError = ref('')
/** banner：一句「计划已变化，正在重新计算…」这类说明，不是错误。 */
const banner = computed(() => reschedule.notice.value || reschedule.error.value)

/**
 * 松手后的命令分派。
 *
 * <p>三类改时间走预览（用户必须先看到"会动哪些条"才落库），
 * 结构拖拽直接发（不动时间，不触发重算），建依赖直接发（服务端判环）。
 */
async function onDragCommand(command: DragCommand): Promise<void> {
  commandError.value = ''
  try {
    if (command.kind === 'MOVE') {
      committing.value = true
      await moveTask(command.pk, command.newParentPk, command.newSortNo, command.expectedVersion)
      await taskStore.loadPlan(planId.value)
      return
    }
    if (command.kind === 'LINK') {
      committing.value = true
      await createDependency(command.successorPk, command.predecessorPk)
      await taskStore.loadGantt(planId.value,
        new Date(ganttStore.viewStart).toISOString(),
        new Date(ganttStore.viewEnd).toISOString())
      return
    }
    // RESCHEDULE：先预览，拿到影响面板再让用户确认
    const seed = {
      taskPk: command.pk,
      planStart: new Date(command.planStart).toISOString(),
      planFinish: new Date(command.planFinish).toISOString(),
    }
    committing.value = true
    await reschedule.run([seed])
  } catch (e) {
    commandError.value = e instanceof Error ? e.message : String(e)
  } finally {
    committing.value = false
  }
}

/** 确认应用：预览令牌换落库；令牌过期时由 useReschedule 自动重算。 */
async function confirmImpact(acceptConflicts: boolean): Promise<void> {
  committing.value = true
  commandError.value = ''
  try {
    const applied = await reschedule.confirm(acceptConflicts)
    if (applied) {
      await taskStore.loadPlan(planId.value)
      // 重算改的是起止/工期：公式列值与基线偏差徽标都跟着变（S-58）。
      // 只重载任务不重取这两项，界面整体刷新过却挂着旧数——最难被发现的那种错。
      void loadFormulaValues(planId.value)
      void loadDeviations()
    }
  } catch (e) {
    commandError.value = e instanceof Error ? e.message : String(e)
  } finally {
    committing.value = false
  }
}

/** 放弃：不发应用请求，预览令牌自然过期。 */
function cancelImpact(): void {
  reschedule.cancel()
}

// ------------------------------------------------------------------
// 任务编辑抽屉（T-S3-09）
// ------------------------------------------------------------------

/** 正在编辑的任务主键；null 表示抽屉关闭。 */
const editingPk = ref<number | null>(null)
/** 链路高亮主键（4.16，S-10c）：由链路面板推上来，关抽屉/切任务即清空。 */
const highlightPks = ref<number[]>([])

// 导入 / 导出弹窗。导入落库后必须重拉树：不重拉，用户看到的还是导入前那张甘特，
// 会以为导入没生效并重复导一遍。
const showImport = ref(false)
const showExport = ref(false)
// 撤销栈是计划维度的：多人协同时回退的可能不是我自己的上一步，
// 所以入口只负责打开弹窗，回退前必须由用户在弹窗里确认一次。
const showUndo = ref(false)
// 基线决定计划能不能结构性变更（E30212），所以面板打开/变更后都要重拉一次。
const showBaseline = ref(false)
const showFormula = ref(false)
/** 自定义字段配置面板（S-18d）：字段定义是计划级配置，不随任务切换。 */
const showCustomFields = ref(false)
/** 基线偏差面板（S-12）：与基线管理面板互斥，两个同时开着时快照刚发就变成旧数。 */
const showDiff = ref(false)
/** 内置报告面板（S-17c）：纯只读，可与其它面板并存，不互斥。 */
const showReport = ref(false)
/** 双层条的基线幽灵条（S-12b）：面板勾选后推上来，关面板/关开关推空数组。 */
const ghostBars = ref<Array<{ taskPk: number; start: number; finish: number }>>([])
/**
 * 树行基线偏差（S-34，4.18.2）：key=taskPk。
 *
 * <p>无基线（E30222）是常态，空表即可——不能当错误弹给用户。
 * 偏差只对「可比」任务有意义，不可比行由 `deviationBadge` 返回 null。
 */
const deviations = ref<Map<number, DiffRow>>(new Map())
/** 取数序号：晚到的响应直接丢，不能拿旧计划的偏差去标新计划的行。 */
let deviationSeq = 0

async function loadDeviations(): Promise<void> {
  const seq = ++deviationSeq
  try {
    const view = await fetchBaselineDiff(planId.value)
    if (seq !== deviationSeq) {
      return
    }
    deviations.value = new Map(toDiffRows(view.tasks).map(row => [row.taskPk, row]))
  } catch {
    // 无基线/网络失败都不报错（已有错误提示由主流程给）：清空徽标
    if (seq !== deviationSeq) {
      return
    }
    deviations.value = new Map()
  }
}

function onImported(): void {
  // 弹窗本身不关：里面还显示着「新增 12、更新 3」的结果，关不关由用户决定
  scheduleReload()
}

/** 基线发布/撤销后：整页重拉（结构锁随之变化）并按新基线重算树行偏差。 */
function onBaselineChanged(): void {
  scheduleReload()
  loadDeviations()
}

/** 回退成功：变更集已落库，整页重拉；WS 广播最多再来一次，被防抖吃掉。 */
function onUndone(): void {
  scheduleReload()
}

function onTaskClick(taskPk: number): void {
  editingPk.value = taskPk
}

function closeDrawer(): void {
  editingPk.value = null
  highlightPks.value = []
  filterCtl.setPathFilter(null)
}

/** 链路面板开关高亮：只存主键，画不画由甘特条层决定。 */
function onPathHighlight(pks: number[]): void {
  highlightPks.value = [...pks]
}

/**
 * 「仅看链路」：与筛选条件合流到同一个 store 谓词（S-10d）。
 *
 * <p>不自己做一套行过滤：树与甘特都读 {@code flatRows}，另起一份投影必然出现
 * 「树里少了 3 行、甘特行号还对不上」。关掉时清回空数组，谓词回到只看筛选条件。
 */
function onPathOnlyChain(pks: number[]): void {
  filterCtl.setPathFilter(pks.length > 0 ? pks : null)
}

/** 检查器里点「查看驱动任务」：抽屉切到那个任务（回到编辑页避免困在链上）。 */
function onDrawerLocate(taskPk: number): void {
  editingPk.value = taskPk
  // 切到别的任务后，上一个任务的链路框留在图上会指错链
  highlightPks.value = []
  // 「仅看链路」也要退：否则跳过去的目标任务可能正好不在旧链里，用户会以为没跳
  filterCtl.setPathFilter(null)
}

/** 保存成功后重载：服务端可能做了归一化（按日历取整等），本地值不算数。 */
async function onDrawerSaved(): Promise<void> {
  try {
    await taskStore.loadPlan(planId.value)
    // 抽屉里改的多半就是工期/进度/起止时间——正是公式列的输入。
    // 用户改完抬头看树里那列还挂着旧值，会直接怀疑「保存没生效」。
    void loadFormulaValues(planId.value)
  } catch (e) {
    commandError.value = e instanceof Error ? e.message : String(e)
  }
}

/**
 * 抽屉里激活了任务且服务端要求重算（4.23）：先重载拿到新快照，再用它当前的
 * 起止时间作种子跑一次预览（A-10）。
 *
 * <p>不直接用抽屉里那份旧快照：激活后服务端会恢复原工期，拿旧的 planFinish 作种子
 * 等于把刚恢复的工期又改回去。也不用「抽屉交上来的 pks」自行拼种子。
 * 无排期（未排期任务）不能作种子 → 直接返回，等用户自己排。
 */
async function onDrawerReactivated(taskPk: number): Promise<void> {
  try {
    await taskStore.loadPlan(planId.value)
    const t = taskStore.get(taskPk)
    if (!t || !t.planStart || !t.planFinish) {
      return
    }
    committing.value = true
    await reschedule.run([{
      taskPk,
      planStart: new Date(t.planStart).toISOString(),
      planFinish: new Date(t.planFinish).toISOString(),
    }])
  } catch (e) {
    commandError.value = e instanceof Error ? e.message : String(e)
  } finally {
    committing.value = false
  }
}

// ------------------------------------------------------------------
// 版本冲突三列表格（T-S3-10）
// ------------------------------------------------------------------

/** 冲突上下文：抽屉交来的服务端载荷 + 本地待提交值 + 载入时基线。 */
const conflictCtx = ref<{
  payload: TaskConflictPayload
  mine: Record<string, unknown>
  base: Record<string, unknown>
} | null>(null)
const applyingConflict = ref(false)

function onDrawerConflict(payload: TaskConflictPayload, mine: Record<string, unknown>,
                          base: Record<string, unknown>): void {
  conflictCtx.value = { payload, mine, base }
}

/** 逐项选完后的提交：带服务端当前版本，才不会一提交又冲突一次。 */
async function onConflictApply(patch: Record<string, unknown>): Promise<void> {
  const ctx = conflictCtx.value
  if (!ctx) {
    return
  }
  applyingConflict.value = true
  commandError.value = ''
  try {
    await updateTask(ctx.payload.current.taskPk, patch)
    conflictCtx.value = null
    editingPk.value = null
    await taskStore.loadPlan(planId.value)
  } catch (e) {
    // 提交又撞上新的版本：保持弹窗打开，让用户重新载入后的界面再选一次
    commandError.value = e instanceof Error ? e.message : String(e)
  } finally {
    applyingConflict.value = false
  }
}

function onConflictCancel(): void {
  conflictCtx.value = null
}
</script>

<template>
  <section>
    <h2>甘特视图 · 计划 {{ planId }}</h2>

    <div class="toolbar">
      <button class="secondary" @click="ganttStore.zoomOut()">缩小</button>
      <button class="secondary" @click="ganttStore.zoomIn()">放大</button>
      <span class="muted" data-test="scale-current">当前档位 {{ scaleLabel(ganttStore.scale) }}
        （{{ ganttStore.scaleSpec.pixelsPerHour }} 像素/小时）</span>
      <span class="muted">共 {{ taskStore.total }} 个任务，展开后 {{ taskStore.flatRows.length }} 行</span>
      <span v-if="committing" class="muted">处理中…</span>
      <button class="secondary" data-test="open-import" @click="showImport = true">导入</button>
      <button class="secondary" data-test="open-export" @click="showExport = true">导出</button>
      <button class="secondary" data-test="export-pdf" :disabled="pdfExporting"
        @click="exportPdf">{{ pdfExporting ? '生成 PDF…' : '导出 PDF' }}</button>
      <button class="secondary" data-test="open-undo" @click="showUndo = true">撤销上一步</button>
      <button class="secondary" data-test="open-baseline"
        @click="showBaseline = true; showDiff = false">基线</button>
      <button class="secondary" data-test="open-diff"
        @click="showDiff = true; showBaseline = false">基线偏差</button>
      <button class="secondary" data-test="open-formula" @click="showFormula = true">公式列</button>
      <button class="secondary" data-test="open-report" @click="showReport = true">报告</button>
      <button class="secondary" data-test="open-custom-fields"
        @click="showCustomFields = true">自定义字段</button>
      <button class="secondary" data-test="open-calendar" @click="openCalendar">日历视图</button>
      <button class="secondary" data-test="open-timeline" @click="openTimeline">时间线</button>
      <button class="secondary" data-test="open-network" @click="openNetwork">网络图</button>
      <button class="secondary" data-test="toggle-legend" @click="toggleLegend">
        {{ legendVisible ? '隐藏图例' : '显示图例' }}</button>
      <span v-if="pdfExportTip" data-test="pdf-export-tip"
        :class="pdfExportFailed ? 'error' : 'ok'">{{ pdfExportTip }}</span>
    </div>

    <GanttLegend :visible="legendVisible" @close="toggleLegend" />

    <TaskGroupHeaders :plan-id="planId" :custom-fields="customFields" />

    <FilterToolbar :plan-id="planId" :formula-columns="formulaColumns"
      :custom-fields="customFields" />

    <FormulaSummaryRow
      :plan-id="planId"
      :columns="visibleFormulaColumns"
      :visible-task-pks="taskStore.flatRows"
      :column-layout="treeColumnLayout"
    />

    <p v-if="banner" class="banner" data-test="reschedule-banner">{{ banner }}</p>
    <p v-if="commandError" class="error">{{ commandError }}</p>

    <p v-if="loading" class="muted">加载中…</p>
    <p v-else-if="error" class="error">{{ error }}</p>

    <div v-else class="gantt-layout">
      <aside class="gantt-layout__tree">
        <TaskTree
          :plan-id="planId"
          :formula-columns="visibleFormulaColumns"
          :formula-values="formulaValues"
          :formula-failures="formulaFailures"
          :deviations="deviations"
          @layout-change="treeColumnLayout = $event"
        />
      </aside>
      <div class="gantt-layout__body">
        <GanttCanvas :plan-id="planId" :highlight-pks="highlightPks" :ghost-bars="ghostBars"
          @scroll-sync="onScrollSync"
          @drag-command="onDragCommand" @task-click="onTaskClick" />
      </div>
    </div>

    <TaskDrawer
      v-if="editingPk !== null"
      :task-pk="editingPk"
      :plan-id="planId"
      @close="closeDrawer"
      @saved="onDrawerSaved"
      @reactivated="onDrawerReactivated"
      @locate="onDrawerLocate"
      @highlight="onPathHighlight"
      @only-chain="onPathOnlyChain"
      @conflict="onDrawerConflict"
    />

    <ImpactDialog
      v-if="impact"
      :preview="impact"
      :busy="committing"
      @confirm="confirmImpact"
      @cancel="cancelImpact"
    />

    <ImportDialog
      v-if="showImport"
      :plan-id="planId"
      @close="showImport = false"
      @applied="onImported"
    />

    <ExportDialog v-if="showExport" :plan-id="planId" @close="showExport = false" />

    <UndoDialog
      v-if="showUndo"
      :plan-id="planId"
      @close="showUndo = false"
      @undone="onUndone"
    />

    <BaselinePanel
      v-if="showBaseline"
      :plan-id="planId"
      @close="showBaseline = false"
      @changed="onBaselineChanged"
    />

    <BaselineDiffPanel v-if="showDiff" :plan-id="planId"
      @ghost="ghostBars = $event" @close="showDiff = false; ghostBars = []" />

    <FormulaPanel
      v-if="showFormula"
      :plan-id="planId"
      @close="showFormula = false"
      @saved="loadFormulaValues(planId)"
    />

    <ReportPanel v-if="showReport" :plan-id="planId" @close="showReport = false" />

    <CustomFieldPanel v-if="showCustomFields" :plan-id="planId"
      @close="showCustomFields = false"
      @changed="loadCustomFields(planId)" />

    <ConflictDialog
      v-if="conflictCtx"
      :conflict="conflictCtx.payload"
      :mine="conflictCtx.mine"
      :base="conflictCtx.base"
      :busy="applyingConflict"
      @apply="onConflictApply"
      @cancel="onConflictCancel"
    />
  </section>
</template>

<style scoped>
/* PDF 导出结果一行提示：成功绿 / 失败红（.error 是全局样式） */
.ok {
  color: #1e8449;
}

.gantt-layout {
  display: flex;
  gap: 12px;
  align-items: stretch;
  height: 560px;
}

.gantt-layout__tree {
  flex: 0 0 340px;
  height: 100%;
}

.gantt-layout__body {
  flex: 1 1 auto;
  height: 100%;
  border: 1px solid #d7dce5;
  border-radius: 4px;
  overflow: hidden;
}

.banner {
  margin: 0 0 8px;
  padding: 6px 10px;
  font-size: 13px;
  color: #8a5a00;
  background: #fff8e6;
  border-radius: 4px;
}
</style>
