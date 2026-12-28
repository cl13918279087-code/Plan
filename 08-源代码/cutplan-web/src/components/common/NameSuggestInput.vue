<script setup lang="ts">
/**
 * 带名称建议的输入框（需求 4.22 自动完成 / S-26）。
 *
 * <p>三条底线：
 * - **不阻塞输入**：输入框就是普通 `<input>`，建议列表是附加层，算不出来（候选为空、
 *   拼音排序不可用）就什么都不显示，绝不拦键盘；
 * - 建议**可关闭**：`data-test="name-suggest-toggle"` 一键关（偏好存本地，见抽屉里的依赖建议）；
 * - 键盘可选：上下移动、回车选中、Esc 关掉；鼠标用 `mousedown.prevent` 防止 blur 先跑掉。
 */
import { computed, nextTick, ref, watch } from 'vue'
import { buildCandidates, suggestTaskNames, MAX_SUGGESTIONS } from '@/utils/autocomplete'

const props = withDefaults(defineProps<{
  modelValue: string
  /** 本计划已有任务名（权重高于历史名）。 */
  planNames: string[]
  /** 历史名字（上次记住的）。 */
  historyNames?: string[]
  testId?: string
  maxlength?: number
  disabled?: boolean
}>(), {
  historyNames: () => [],
  testId: 'name',
  maxlength: 200,
  disabled: false,
})

const emit = defineEmits<{
  (e: 'update:modelValue', value: string): void
  (e: 'pick', value: string): void
}>()

const open = ref(false)
const activeIndex = ref(-1)
const listRef = ref<HTMLUListElement | null>(null)

const candidates = computed(() => buildCandidates(props.planNames, props.historyNames))
const suggestions = computed(() =>
  (open.value && !props.disabled
    ? suggestTaskNames(props.modelValue, candidates.value, MAX_SUGGESTIONS)
    : []))
const show = computed(() => open.value && suggestions.value.length > 0)

function onInput(event: Event): void {
  emit('update:modelValue', (event.target as HTMLInputElement).value)
  open.value = true
  activeIndex.value = -1
}

function pick(name: string): void {
  emit('update:modelValue', name)
  emit('pick', name)
  open.value = false
  activeIndex.value = -1
}

/** 键盘移动时把当前项滚进视口（S-35）：列表最多 220px，不跟随的话第 6 条起看不见光标在哪。 */
watch(activeIndex, async (idx) => {
  if (idx < 0) {
    return
  }
  await nextTick()
  const el = listRef.value?.children[idx] as HTMLElement | undefined
  if (el && typeof el.scrollIntoView === 'function') {
    el.scrollIntoView({ block: 'nearest' })
  }
})

function move(step: number): void {
  const count = suggestions.value.length
  if (count === 0) {
    return
  }
  // 循环移动：从最后一条再按下回到第一条，比「卡住不动」更容易发现列表还在
  activeIndex.value = (activeIndex.value + step + count) % count
}

function onKeydown(event: KeyboardEvent): void {
  if (event.key === 'ArrowDown') {
    event.preventDefault()
    open.value = true
    move(1)
  } else if (event.key === 'ArrowUp') {
    event.preventDefault()
    open.value = true
    move(-1)
  } else if (event.key === 'Enter' && show.value && activeIndex.value >= 0) {
    event.preventDefault()
    const hit = suggestions.value[activeIndex.value]
    if (hit) {
      pick(hit.name)
    }
  } else if (event.key === 'Escape') {
    open.value = false
  }
}

function onBlur(): void {
  open.value = false
}

/** 给外部（抽屉）用的标签：前缀 / 拼音 / 包含。 */
function viaLabel(via: string): string {
  if (via === 'initials') {
    return '拼音'
  }
  if (via === 'contains') {
    return '包含'
  }
  return '前缀'
}
</script>

<template>
  <div class="suggest">
    <input
      class="input"
      type="text"
      autocomplete="off"
      :value="modelValue"
      :maxlength="maxlength"
      :disabled="disabled"
      :data-test="testId"
      @input="onInput"
      @keydown="onKeydown"
      @blur="onBlur"
    >
    <ul v-if="show" ref="listRef" class="suggest__list" data-test="name-suggestions">
      <li v-for="(s, i) in suggestions" :key="s.name">
        <button
          type="button"
          class="suggest__item"
          :class="{ 'suggest__item--active': i === activeIndex }"
          data-test="name-suggestion"
          @mousedown.prevent="pick(s.name)"
        >
          <span class="suggest__name">{{ s.name }}</span>
          <span class="suggest__via">{{ viaLabel(s.via) }}</span>
        </button>
      </li>
    </ul>
  </div>
</template>

<style scoped>
.suggest { position: relative; }
.suggest__list {
  position: absolute; z-index: 20; left: 0; right: 0; top: 100%;
  margin: 2px 0 0; padding: 2px; list-style: none;
  max-height: 220px; overflow-y: auto;
  background: #fff; border: 1px solid #d0d5dd; border-radius: 4px;
  box-shadow: 0 4px 12px rgba(16, 24, 40, 0.12);
}
.suggest__item {
  display: flex; justify-content: space-between; gap: 8px; width: 100%;
  padding: 4px 8px; border: 0; background: transparent; cursor: pointer;
  font-size: 13px; text-align: left;
}
.suggest__item--active, .suggest__item:hover { background: #eef4ff; }
.suggest__name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.suggest__via { flex: none; color: #98a2b3; font-size: 12px; }
</style>