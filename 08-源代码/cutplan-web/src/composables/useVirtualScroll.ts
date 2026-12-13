import { computed, onBeforeUnmount, onMounted, ref, type ComputedRef, type Ref } from 'vue'

/**
 * 虚拟滚动（T-S3-02）。
 *
 * <p>5000 行全量渲染会创建 5000 个 DOM 节点，滚动时浏览器每帧都要重新计算
 * 这些节点的布局——表现就是「滚一下卡一下」与「白屏」。
 * 虚拟滚动只渲染视口内的那几十行，DOM 数量与总行数无关。
 *
 * <p>为什么不用现成的虚拟列表组件：甘特图与任务树要共享同一套行序与行高，
 * 而且甘特要自己控制四层 Canvas 的重绘节奏。现成组件把布局接管了，
 * 反而要在它的插槽里绕回去做我们自己的事。
 *
 * <p>{@code overscan} 是视口外多渲染的行数：滚动时先渲染下一屏，
 * 用户快速滚动才不会看到空白。太小会露白，太大浪费渲染。
 */
export interface VirtualScrollOptions {
  /** 滚动容器。 */
  container: Ref<HTMLElement | null>
  /** 总行数。 */
  itemCount: Ref<number>
  /** 行高（像素），必须与实际渲染一致。 */
  rowHeight: number
  /** 视口外预渲染行数。 */
  overscan?: number
}

export interface VirtualScroll {
  /** 视口内第一条可见行的下标（含预渲染）。 */
  startIndex: ComputedRef<number>  /** 视口内最后一条可见行的下标（含预渲染）。 */
  endIndex: ComputedRef<number>
  /** 可见行数（含预渲染）。 */
  visibleCount: ComputedRef<number>
  /** 渲染区相对滚动内容的偏移（像素）。 */
  offsetY: ComputedRef<number>
  /** 滚动内容的总高度（像素）。 */
  totalHeight: ComputedRef<number>
  /** 滚动位置。 */
  scrollTop: Ref<number>
  /** 手动滚动到指定行。 */
  scrollToIndex: (index: number) => void
  /** 手动滚动到指定像素偏移。 */
  scrollTo: (offset: number) => void
}

export function useVirtualScroll(options: VirtualScrollOptions): VirtualScroll {
  const overscan = options.overscan ?? 5
  const scrollTop = ref(0)
  const viewportHeight = ref(0)
  let observer: ResizeObserver | null = null

  const itemCount = computed(() => Math.max(0, options.itemCount.value))

  const startIndex = computed(() => {
    if (itemCount.value === 0) {
      return 0
    }
    const first = Math.floor(scrollTop.value / options.rowHeight) - overscan
    return Math.max(0, Math.min(first, itemCount.value - 1))
  })

  const endIndex = computed(() => {
    if (itemCount.value === 0) {
      return -1
    }
    const last = Math.ceil((scrollTop.value + viewportHeight.value) / options.rowHeight) + overscan
    return Math.max(-1, Math.min(last, itemCount.value - 1))
  })

  const visibleCount = computed(() => (endIndex.value < 0 ? 0 : endIndex.value - startIndex.value + 1))

  /** 渲染区整体下移的行数 × 行高：滚动时内容不跳。 */
  const offsetY = computed(() => startIndex.value * options.rowHeight)

  const totalHeight = computed(() => itemCount.value * options.rowHeight)

  function onScroll(): void {
    const el = options.container.value
    if (el) {
      scrollTop.value = el.scrollTop
    }
  }

  function measure(): void {
    const el = options.container.value
    if (el) {
      viewportHeight.value = el.clientHeight
    }
  }

  function scrollToIndex(index: number): void {
    const el = options.container.value
    if (!el) {
      return
    }
    el.scrollTop = Math.max(0, index * options.rowHeight)
  }

  /** 手动滚动到指定像素偏移（与甘特区纵向对齐用）。 */
  function scrollTo(offset: number): void {
    const el = options.container.value
    if (!el) {
      return
    }
    el.scrollTop = Math.max(0, offset)
  }

  onMounted(() => {
    const el = options.container.value
    if (!el) {
      return
    }
    el.addEventListener('scroll', onScroll, { passive: true })
    measure()
    // ResizeObserver 不是所有环境都有（jsdom、部分旧内核）：
    // 没有它只是少了个「容器尺寸变了重新量一次」的兜底，不该让整个组件挂掉
    if (typeof ResizeObserver !== 'undefined') {
      observer = new ResizeObserver(measure)
      observer.observe(el)
    }
  })

  onBeforeUnmount(() => {
    options.container.value?.removeEventListener('scroll', onScroll)
    observer?.disconnect()
    observer = null
  })

  return {
    startIndex, endIndex, visibleCount, offsetY, totalHeight, scrollTop, scrollTo, scrollToIndex,
  }
}

