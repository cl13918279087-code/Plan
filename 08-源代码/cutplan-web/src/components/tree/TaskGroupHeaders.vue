<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { fetchTaskGroups, type TaskGroupBy } from '@/api/task'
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
const props = defineProps<{ planId: number }>()

const groupBy = ref<TaskGroupBy | ''>('')
const rows = ref<GroupHeaderRow[]>([])
/** 折叠的组 id（默认全部展开）。 */
const collapsed = ref<Set<string>>(new Set())
const loading = ref(false)
const error = ref('')
/** 后端未下发 groups（旧版本/未接线的部署）：与「筛选后无任务」不是一回事。 */
const unsupported = ref(false)

/** 晚到的响应丢弃：连切两次维度时，先发的响应可能后到，会把新维度的小计覆盖掉。 */
let seq = 0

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
  loading.value = true
  try {
    const groups = await fetchTaskGroups(props.planId, dim)
    if (mySeq !== seq) {
      return
    }
    if (groups === null) {
      unsupported.value = true
      rows.value = []
    } else {
      rows.value = toGroupHeaders(groups, dim)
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
  void load()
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

    <span v-if="loading" class="muted" data-test="group-loading">加载中…</span>
    <span v-else-if="error" class="error" data-test="group-error">{{ error }}</span>
    <span v-else-if="unsupported" class="muted" data-test="group-unsupported">
      当前服务端未返回分组小计
    </span>
    <span v-else-if="groupBy !== '' && rows.length === 0" class="muted" data-test="group-empty">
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
