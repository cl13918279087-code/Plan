<script setup lang="ts">
import { computed, ref, toRef, watch } from 'vue'
import { useVirtualScroll } from '@/composables/useVirtualScroll'

/**
 * 通用虚拟列表（T-S3-02）。
 *
 * <p>只负责「算出该渲染哪几行」与「把渲染区摆到正确的位置」，
 * 行的内容由插槽决定——任务树与甘特都用它，但两者画的东西完全不同。
 */
const props = withDefaults(defineProps<{
  /** 总行数。 */
  itemCount: number
  /** 行高（像素）。 */
  rowHeight?: number
  /** 视口外预渲染行数。 */
  overscan?: number
}>(), {
  rowHeight: 32,
  overscan: 5,
})

const container = ref<HTMLElement | null>(null)
const count = toRef(props, 'itemCount')
const scroll = useVirtualScroll({
  container,
  itemCount: count,
  rowHeight: props.rowHeight,
  overscan: props.overscan,
})

/** 当前渲染的行区间（含预渲染）。
 *
 * <p>必须是 computed：写成 setup 阶段算一次的普通数组时，滚动或尺寸变化都不会重算，
 * 结果是「永远只渲染首屏那几行，滚下去一片空白」。（E-05 在 5010 行数据上实测到过） */
const visibleIndexes = computed(() => {
  const out: number[] = []
  for (let i = scroll.startIndex.value; i <= scroll.endIndex.value; i++) {
    out.push(i)
  }
  return out
})

/** 对外暴露滚动能力：甘特与任务树要能互相带纵向滚动。 */
defineExpose({
  scrollTo: scroll.scrollTo,
  scrollToIndex: scroll.scrollToIndex,
  visibleCount: scroll.visibleCount,
})

/**
 * 可见区间变化（含预渲染）。
 *
 * <p>为什么要把内部计算暴露出去：任务树要按「当前这一屏」去查编辑锁，
 * 如果只能拿到全量行，滚动到第 3000 行时就不知道该查哪些了——
 * 查全量既浪费请求，又会把屏外的锁也渲染成提示。
 */
const emit = defineEmits<{ (e: 'visible-change', range: { startIndex: number; endIndex: number }): void }>()

watch(
  [() => scroll.startIndex.value, () => scroll.endIndex.value],
  ([start, end]) => emit('visible-change', { startIndex: start, endIndex: end }),
  { immediate: true },)
</script>

<template>
  <div ref="container" class="virtual-list" :style="{ overflowY: 'auto', height: '100%' }">
    <div class="virtual-list__spacer" :style="{ height: `${scroll.totalHeight.value}px`, position: 'relative' }">
      <div class="virtual-list__window" :style="{ transform: `translateY(${scroll.offsetY.value}px)` }">
        <div
          v-for="index in visibleIndexes"
          :key="index"
          class="virtual-list__row"
          :style="{ height: `${rowHeight}px` }"
        >
          <slot :index="index" />
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.virtual-list {
  position: relative;
  contain: strict;
}

.virtual-list__window {
  position: absolute;
  left: 0;
  right: 0;
  top: 0;
  will-change: transform;
}

.virtual-list__row {
  box-sizing: border-box;
  overflow: hidden;
}
</style>
