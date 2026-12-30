<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { fetchTaskGroups, type TaskGroupBy } from '@/api/task'
import { fetchUserNames } from '@/api/user'
import type { CustomFieldVO } from '@/api/customField'
import type { TaskGroupVO } from '@/types'
import type { NameMap } from '@/utils/userView'
import { buildCfOptions } from '@/utils/customFieldOptions'
import {
  GROUP_BY_OPTIONS,
  toGroupHeaders,
  type GroupHeaderRow,
} from '@/utils/taskGroupView'

/**
 * 任务列表分组头与小计（S-06d3，需求 4.17.3）。
 *
 * <p>小计基数是「筛选后的全部任务」，与列表 total 同基数——所以这里自己按 groupBy
 * 取一次 `groups`（size=1，不白拉整页任务），不复用树的行数据。
 * 小计不受前端筛选影响（筛选口径在后端），这一点与后端一致。
 */
const props = withDefaults(defineProps<{ planId: number; customFields?: CustomFieldVO[] }>(), {
  // 列定义由视图（已调 useCustomFieldDefs）传入：同一个数据源，不在这里再发一次取数
  customFields: () => [],
})

const groupBy = ref<TaskGroupBy | ''>('')
/** 自定义字段维度的列键（其他维度忽略）；空 = 还没选列键。 */
const fieldKey = ref('')
const cfOptions = computed(() => buildCfOptions(props.customFields))
/** 选了自定义字段维度但还没有可选列键：不请求（后端会 E10001），也不报「筛选结果为空」。 */
const awaitingField = computed(() => groupBy.value === 'customField' && fieldKey.value === '')
const rows = ref<GroupHeaderRow[]>([])
/** 折叠的组 id（默认全部展开）。 */
const collapsed = ref<Set<string>>(new Set())
const loading = ref(false)
const error = ref('')
/** 后端未下发 groups（旧版本/未接线的部署）：与「筛选后无任务」不是一回事。 */
const unsupported = ref(false)

/** 晚到的响应丢弃：连切两次维度时，先发的响应可能后到，会把新维度的小计覆盖掉。 */
let seq = 0

/** 负责人编号→姓名（S-73）：取不到就回落 `#编号`，不能让分组小计整块报错。 */
const names = ref<NameMap>({})
const rawGroups = ref<TaskGroupVO[]>([])

async function loadOwnerNames(mine: number, dim: TaskGroupBy, groups: TaskGroupVO[]): Promise<void> {
  const ids = groups
    .map((g) => Number(g.key))
    .filter((id) => Number.isInteger(id) && id > 0)
  if (ids.length === 0) {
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
    // 取名失败静默回落编号：小计本身是好了的，不能因锦上添花的姓名把整行变错误态
    names.value = {}
  }
  rows.value = toGroupHeaders(rawGroups.value, dim, names.value)
}

async function load(): Promise<void> {
  const mySeq = ++seq
  const dim = groupBy.value
  unsupported.value = false
  error.value = ''
  if (dim === '') {
    rows.value = []
    loading.value = false
    return
  }
  if (dim === 'customField' && fieldKey.value === '') {
    rows.value = []
    loading.value = false
    return
  }
  loading.value = true
  names.value = {}
  rawGroups.value = []
  try {
    const groups = dim === 'customField'
      ? await fetchTaskGroups(props.planId, dim, fieldKey.value)
      : await fetchTaskGroups(props.planId, dim)
    if (mySeq !== seq) {
      return
    }
    if (groups === null) {
      unsupported.value = true
      rows.value = []
    } else {
      rawGroups.value = groups
      rows.value = toGroupHeaders(groups, dim, names.value)
      if (dim === 'owner') {
        void loadOwnerNames(mySeq, dim, groups)
      }
    }
  } catch (e) {
    if (mySeq !== seq) {
      return
    }
    rows.value = []
    error.value = e instanceof Error ? e.message : '分组小计加载失败'
  } finally {
    if (mySeq === seq) {
      loading.value = false
    }
  }
}

function toggle(id: string): void {
  const next = new Set(collapsed.value)
  if (next.has(id)) {
    next.delete(id)
  } else {
    next.add(id)
  }
  collapsed.value = next
}

watch(groupBy, () => {
  // 换维度后折叠状态作废：旧维度的 id 不会再出现，留着只会让新组意外是折叠的
  collapsed.value = new Set()
  if (groupBy.value === 'customField'
    && !cfOptions.value.some((o) => o.fieldKey === fieldKey.value)) {
    // 没选过列键、或上次选的列键已被删：默认取第一个，由 fieldKey 的 watch 去取数
    // （这里再调 load 会与 watch 撞成两次请求）
    const first = cfOptions.value[0]?.fieldKey ?? ''
    if (first !== fieldKey.value) {
      fieldKey.value = first
      return
    }
  }
  void load()
})

watch(fieldKey, (next, prev) => {
  if (next === prev || groupBy.value !== 'customField') {
    return
  }
  collapsed.value = new Set()
  void load()
})

watch(cfOptions, (list) => {
  if (groupBy.value !== 'customField') {
    return
  }
  if (!list.some((o) => o.fieldKey === fieldKey.value)) {
    // 字段被删：不能继续拿已删的列键去分组（后端会当合法列键返回一个全空桶的假结果）
    fieldKey.value = list[0]?.fieldKey ?? ''
  }
})

onMounted(() => {
  if (groupBy.value !== '') {
    void load()
  }
})
</script>

<template>
  <div class="group-headers" data-test="task-group-headers">
    <label class="group-headers__pick">
      分组
      <select v-model="groupBy" data-test="group-by-select">
        <option v-for="o in GROUP_BY_OPTIONS" :key="o.value" :value="o.value">{{ o.label }}</option>
      </select>
    </label>

    <label v-if="groupBy === 'customField'" class="group-headers__pick">
      字段
      <select v-model="fieldKey" data-test="group-field-select" :disabled="cfOptions.length === 0">
        <option v-for="o in cfOptions" :key="o.fieldKey" :value="o.fieldKey">{{ o.label }}</option>
      </select>
    </label>

    <span v-if="groupBy === 'customField' && cfOptions.length === 0" class="muted"
      data-test="group-no-fields">该计划尚无自定义字段</span>
    <span v-if="loading" class="muted" data-test="group-loading">加载中…</span>
    <span v-else-if="error" class="error" data-test="group-error">{{ error }}</span>
    <span v-else-if="unsupported" class="muted" data-test="group-unsupported">
      当前服务端未返回分组小计
    </span>
    <span v-else-if="groupBy !== '' && !awaitingField && rows.length === 0" class="muted"
      data-test="group-empty">
      筛选结果为空，无分组小计
    </span>

    <ul v-if="rows.length > 0" class="group-headers__list">
      <li v-for="r in rows" :key="r.id" class="group-headers__item" data-test="group-item">
        <button class="group-headers__toggle" type="button" @click="toggle(r.id)">
          <span>{{ collapsed.has(r.id) ? '▸' : '▾' }}</span>
          <span class="group-headers__label" data-test="group-label">{{ r.label }}</span>
          <span class="group-headers__count" data-test="group-count">{{ r.count }} 条</span>
        </button>
        <div v-if="!collapsed.has(r.id)" class="group-headers__detail" data-test="group-detail">
          <span data-test="group-duration">工期和 {{ r.durationText }}</span>
          <span data-test="group-progress">加权进度 {{ r.progressText }}</span>
        </div>
      </li>
    </ul>
  </div>
</template>
