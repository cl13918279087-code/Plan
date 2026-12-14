<script setup lang="ts">
/**
 * 行级编辑锁提示（T-S3-10，设计 §9.5）。
 *
 * <p>刻意做成行内小字而不是弹窗：锁冲突的正确反应是「换个任务先做」，
 * 弹窗会打断整个操作流，而树上一行一个小徽标既说清了原因，
 * 又不用用户点「知道了」才能继续。
 */
import { computed } from 'vue'
import type { LockView } from '@/composables/useEditLock'

const props = defineProps<{
  lock: LockView | null
  /** 紧凑模式：只显示名字，放在树行里。 */
  compact?: boolean
}>()

const text = computed(() => {
  if (!props.lock) {
    return ''
  }
  const who = props.lock.holderName || '其他用户'
  if (props.compact) {
    return `${who} 正在编辑`
  }
  return props.lock.remainingSeconds > 0
    ? `${who} 正在编辑（约剩 ${props.lock.remainingSeconds} 秒）`
    : `${who} 正在编辑`
})
</script>

<template>
  <span v-if="lock" class="lock-hint" :class="{ 'lock-hint--compact': compact }"
    data-test="edit-lock-hint" :title="text">
    <span class="lock-hint__dot" aria-hidden="true" />
    {{ text }}
  </span>
</template>

<style scoped>
.lock-hint {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  font-size: 12px;
  color: #8a5a00;
}

.lock-hint--compact {
  font-size: 11px;
}

.lock-hint__dot {
  width: 6px;
  height: 6px;
  background: #d99400;
  border-radius: 50%;
}
</style>
