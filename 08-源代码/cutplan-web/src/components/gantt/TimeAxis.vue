<script setup lang="ts">
import { computed } from 'vue'
import { generateTicks, SCALES, type ScaleLevel } from '@/utils/time'

/**
 * 时间刻度轴（T-S3-04，设计 §9.3.2）。
 *
 * <p>两档刻度：上层主刻度（档位决定的主单位），下层次刻度。
 * L3 的主刻度是「天」、次刻度是「6 小时」，两者边界不同，
 * 所以不能由主刻度推次刻度，必须各自按日历边界生成。
 *
 * <p>刻度用 DOM 而不是画在 Canvas 上：一屏的刻度只有几十个，
 * DOM 标签可以选中、可以给读屏软件读，Canvas 里的字只是像素。
 */
const props = withDefaults(defineProps<{
  /** 视窗左边界（毫秒时间戳）。 */
  viewStart: number
  /** 视窗右边界（毫秒时间戳）。 */
  viewEnd: number
  /** 当前档位。 */
  scale?: ScaleLevel
  /** 计划所在时区：刻度边界按它算，与浏览器时区无关。 */
  timeZone?: string
}>(), {
  scale: 'L3',
  timeZone: 'Asia/Shanghai',
})

const spec = computed(() => SCALES[props.scale])

const ticks = computed(() => generateTicks(props.viewStart, props.viewEnd, spec.value,
  props.timeZone))

/** 刻度时刻 → 横向像素。与背景层的网格用同一套换算，两边必然对齐。 */
function xOf(time: number): number {
  return ((time - props.viewStart) / 3_600_000) * spec.value.pixelsPerHour
}
</script>

<template>
  <div class="time-axis" :data-scale="scale">
    <div class="time-axis__tier time-axis__tier--major">
      <span
        v-for="tick in ticks.major"
        :key="`m-${tick.time}`"
        class="time-axis__tick"
        :style="{ left: `${xOf(tick.time)}px` }"
      >{{ tick.label }}</span>
    </div>
    <div class="time-axis__tier time-axis__tier--minor">
      <span
        v-for="tick in ticks.minor"
        :key="`n-${tick.time}`"
        class="time-axis__tick"
        :style="{ left: `${xOf(tick.time)}px` }"
      >{{ tick.label }}</span>
    </div>
  </div>
</template>

<style scoped>
.time-axis {
  position: relative;
  font-size: 11px;
  color: #5b6472;
  background: #fbfcfe;
  border-bottom: 1px solid #d7dce5;
  user-select: none;
}

.time-axis__tier {
  position: relative;
  height: 18px;
  overflow: hidden;
}

.time-axis__tier--major {
  border-bottom: 1px solid #eef1f6;
  font-weight: 600;
  color: #1f3864;
}

.time-axis__tick {
  position: absolute;
  top: 0;
  transform: translateX(-50%);
  white-space: nowrap;
  line-height: 18px;
}
</style>
