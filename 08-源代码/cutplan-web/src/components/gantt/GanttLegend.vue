<script setup lang="ts">
/**
 * 甘特图例（S-30a3，需求 4.13.3）。
 *
 * <p>纯展示组件：条目来自 `LEGEND_ITEMS`，显示与否由父级传入（存的住就记住，存不住也不拦渲染）。
 * 关闭只 emit，不自己改 props。
 */
import { LEGEND_ITEMS } from '@/utils/ganttLegend'

defineProps<{ visible: boolean }>()
const emit = defineEmits<{ (e: 'close'): void }>()
</script>

<template>
  <div v-if="visible" class="gantt-legend" data-test="gantt-legend">
    <span v-for="item in LEGEND_ITEMS" :key="item.key" class="gantt-legend__item"
      data-test="legend-item" :data-key="item.key">
      <span class="gantt-legend__swatch" :class="{ 'gantt-legend__swatch--diamond': item.diamond }"
        :style="{
          background: item.fill,
          borderColor: item.stroke ?? item.fill,
          borderStyle: item.stroke ? 'dashed' : 'solid',
        }" aria-hidden="true" />
      <span class="gantt-legend__label">{{ item.label }}</span>
    </span>
    <button class="gantt-legend__close" type="button" data-test="legend-close"
      title="关闭图例" @click="emit('close')">×</button>
  </div>
</template>

<style scoped>
.gantt-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  padding: 4px 8px;
  font-size: 12px;
  color: #3a4353;
  background: #f8fafc;
  border: 1px solid #e4e8ef;
  border-radius: 4px;
}

.gantt-legend__item {
  display: inline-flex;
  gap: 4px;
  align-items: center;
}

.gantt-legend__swatch {
  display: inline-block;
  width: 18px;
  height: 10px;
  border: 1px solid;
  border-radius: 2px;
}

.gantt-legend__swatch--diamond {
  width: 10px;
  height: 10px;
  margin: 0 4px;
  transform: rotate(45deg);
}

.gantt-legend__close {
  margin-left: auto;
  padding: 0 4px;
  font-size: 14px;
  line-height: 1;
  color: #6b7385;
  cursor: pointer;
  background: transparent;
  border: none;
}
</style>
