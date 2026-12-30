<script setup lang="ts">
import { computed, ref } from 'vue'
import { useTaskStore } from '@/stores/taskStore'
import { useTaskFilter } from '@/composables/useTaskFilter'
import { customFieldInvalid, needsServerQuery } from '@/utils/taskServerFilter'
import { buildCfOptions, withCurrentCfOption } from '@/utils/customFieldOptions'
import type { FormulaColumnVO } from '@/api/formula'
import type { CustomFieldVO } from '@/api/customField'

/**
 * 任务筛选工具栏（需求 4.17.4，切片 S-07）。
 *
 * <p>三个能力：条件筛选（状态/负责人/阶段/锁定/关键词）、「我的视图」保存与切换、
 * 每页条数 + 翻页。条件与视图由 {@code useTaskFilter} 持有并存 sessionStorage，
 * 刷新后保持；行数据仍走 store 的 {@code flatRows}，虚拟滚动只是看到的行变少，机制没变。
 */
const props = withDefaults(defineProps<{
  planId: number
  /** 可显隐的附加列（公式列）；不传则不渲染列显隐区。 */
  formulaColumns?: FormulaColumnVO[]
  /** 自定义字段定义（S-36c）：有则列键给下拉，没有仍允许手填。 */
  customFields?: CustomFieldVO[]
}>(), {
  formulaColumns: () => [],
  customFields: () => [],
})

const taskStore = useTaskStore()
const ctl = useTaskFilter(props.planId)

const viewName = ref('')
const notice = ref('')
/** 刷新视图清单在飞：禁用按钮，防连点堆请求。 */
const refreshingViews = ref(false)

const viewList = computed(() => ctl.views)
/** 服务端筛选生效中：里程碑/关键两类条件必须下推服务端（S-30b）。 */
const serverMode = computed(() => needsServerQuery(ctl.state))
/** 自定义字段条件填了却不可用（列键超 50 / 值超 100）：服务端会 E10001，界面上说清楚 */
const cfInvalid = computed(() => customFieldInvalid(ctl.state))
/** 列键下拉选项；当前键已不存在时补一项，否则 select 显示空白但条件仍生效 */
const cfOptions = computed(() => withCurrentCfOption(
  buildCfOptions(props.customFields), ctl.state.cfKey))
/** 有定义才给下拉；取不到定义（接口失败/新计划）退回手填，不阻断筛选 */
const cfHasOptions = computed(() => buildCfOptions(props.customFields).length > 0)
const pageCount = computed(() => taskStore.pageCount)
const pageIndex = computed(() => Math.min(taskStore.page, pageCount.value - 1))

function messageOf(e: unknown): string {
  const code = (e as { code?: string } | null)?.code
  const msg = (e as { message?: string } | null)?.message
  if (msg && code) {
    return `${msg}（${code}）`
  }
  return msg || '请稍后重试'
}

async function onSaveView(): Promise<void> {
  if (!viewName.value.trim()) {
    notice.value = '视图名称不能为空'
    return
  }
  try {
    // 视图存服务端（S-30c3）：失败要看得见，不能只在本地静默留一条刷新就没的条目
    const saved = await ctl.saveView(viewName.value)
    notice.value = saved ? `已保存视图「${saved.name}」` : '视图名称不能为空'
    if (saved) {
      viewName.value = ''
    }
  } catch (e) {
    notice.value = `保存视图失败：${messageOf(e)}`
  }
}

function onSwitchView(event: Event): void {
  const id = (event.target as HTMLSelectElement).value
  if (!id) {
    ctl.activeViewId = null
    return
  }
  const ok = ctl.applyView(id)
  notice.value = ok ? '' : '视图不存在'
}

async function onRemoveView(id: string): Promise<void> {
  try {
    await ctl.removeView(id)
    notice.value = ''
  } catch (e) {
    notice.value = `删除视图失败：${messageOf(e)}`
  }
}

/**
 * 刷新服务端视图清单（S-30c4）。
 *
 * <p>视图存在服务端，「换台机器/别人改了清单」时下拉是打开页面那一刻的快照，
 * 只能退出重进才能看到——这里补一个显式刷新入口。失败要看得见（不能静默空着），
 * 但不抛：工具栏还得能用。
 */
async function onReloadViews(): Promise<void> {
  if (refreshingViews.value) {
    return
  }
  refreshingViews.value = true
  try {
    const ok = await ctl.reloadViews()
    notice.value = ok ? '视图清单已刷新' : '刷新视图清单失败：请稍后重试'
  } finally {
    refreshingViews.value = false
  }
}

function onReset(): void {
  ctl.reset()
  notice.value = ''
}

function prevPage(): void {
  taskStore.setPage(pageIndex.value - 1)
}

function nextPage(): void {
  taskStore.setPage(pageIndex.value + 1)
}
</script>

<template>
  <div class="filter-toolbar" data-test="filter-toolbar">
    <label>
      关键词
      <input v-model="ctl.state.keyword" data-test="filter-keyword" placeholder="名称/编号/WBS" />
    </label>
    <label>
      状态
      <select v-model="ctl.state.status" data-test="filter-status">
        <option value="">全部</option>
        <option value="NOT_STARTED">未开始</option>
        <option value="IN_PROGRESS">进行中</option>
        <option value="DONE">已完成</option>
        <option value="BLOCKED">受阻</option>
        <option value="CANCELLED">已取消</option>
      </select>
    </label>
    <label>
      负责人
      <input v-model="ctl.state.ownerId" data-test="filter-owner" placeholder="用户 ID" />
    </label>
    <label>
      阶段
      <input v-model="ctl.state.stageId" data-test="filter-stage" placeholder="阶段 ID" />
    </label>
    <label>
      <input v-model="ctl.state.lockedOnly" type="checkbox" data-test="filter-locked" />
      仅时间锁定
    </label>
    <label>
      <input v-model="ctl.state.milestoneOnly" type="checkbox" data-test="filter-milestone" />
      仅里程碑
    </label>
    <label>
      <input v-model="ctl.state.criticalOnly" type="checkbox" data-test="filter-critical" />
      仅关键任务
    </label>

    <label>
      时间范围
      <select v-model="ctl.state.timeRange" data-test="filter-time-range">
        <option value="">不限</option>
        <option value="dueThisWeek">本周到期</option>
        <option value="overdue">已逾期</option>
        <option value="startThisWeek">本周开始</option>
      </select>
    </label>

    <label>
      自定义字段
      <select v-if="cfHasOptions" v-model="ctl.state.cfKey" data-test="filter-cf-key">
        <option value="">不限</option>
        <option v-for="opt in cfOptions" :key="opt.fieldKey" :value="opt.fieldKey">
          {{ opt.label }}
        </option>
      </select>
      <input v-else v-model="ctl.state.cfKey" data-test="filter-cf-key" placeholder="字段列键" />
    </label>
    <label>
      字段值
      <input v-model="ctl.state.cfValue" data-test="filter-cf-value" placeholder="包含（留空=该列有值）" />
    </label>

    <label>
      每页
      <select v-model.number="ctl.state.pageSize" data-test="filter-page-size">
        <option :value="0">全部</option>
        <option :value="50">50</option>
        <option :value="100">100</option>
        <option :value="200">200</option>
      </select>
    </label>

    <span class="muted" data-test="filter-count">
      命中 {{ taskStore.filteredCount }} 条 / 共 {{ taskStore.total }} 条
    </span>
    <span v-if="cfInvalid" class="muted" data-test="filter-cf-invalid">
      自定义字段列键最多 50 字、值最多 100 字，当前条件未生效
    </span>
    <span v-if="serverMode" class="muted" data-test="filter-server-hint">
      里程碑/关键任务/时间范围/自定义字段由服务端筛出，父节点不在本页的挂在顶层
    </span>
    <template v-if="ctl.state.pageSize > 0">
      <button class="secondary" data-test="page-prev" :disabled="pageIndex <= 0" @click="prevPage">上一页</button>
      <span class="muted" data-test="page-info">第 {{ pageIndex + 1 }} / {{ pageCount }} 页</span>
      <button class="secondary" data-test="page-next" :disabled="pageIndex >= pageCount - 1" @click="nextPage">下一页</button>
    </template>

    <label>
      我的视图
      <select :value="ctl.activeViewId ?? ''" data-test="view-select" @change="onSwitchView">
        <option value="">（不选）</option>
        <option v-for="v in viewList" :key="v.id" :value="v.id">{{ v.name }}</option>
      </select>
    </label>
    <input v-model="viewName" data-test="view-name" placeholder="视图名称" />
    <button class="secondary" data-test="view-save" @click="onSaveView">保存视图</button>
    <button
      v-if="ctl.activeViewId"
      class="secondary"
      data-test="view-remove"
      @click="onRemoveView(ctl.activeViewId)"
    >删除视图</button>
    <button
      class="secondary"
      data-test="view-reload"
      :disabled="refreshingViews"
      @click="onReloadViews"
    >刷新</button>
    <button class="secondary" data-test="filter-reset" @click="onReset">清空条件</button>

    <template v-if="props.formulaColumns.length > 0">
      <span class="muted">列显隐：</span>
      <label v-for="col in props.formulaColumns" :key="col.fieldKey" class="muted">
        <input
          type="checkbox"
          :checked="!ctl.isHidden(col.fieldKey)"
          :data-test="`col-${col.fieldKey}`"
          @change="ctl.toggleColumn(col.fieldKey)"
        />
        {{ col.fieldName }}
      </label>
    </template>

    <span v-if="notice" class="muted" data-test="filter-notice">{{ notice }}</span>
  </div>
</template>

<style scoped>
.filter-toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  margin-bottom: 8px;
  font-size: 13px;
}

.filter-toolbar input,
.filter-toolbar select {
  font-size: 13px;
}
</style>
