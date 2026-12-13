import { beforeAll } from 'vitest'

/**
 * 测试环境补丁。
 *
 * <p>jsdom 没实现 {@code ResizeObserver}，而虚拟滚动用它监听容器尺寸变化。
 * 这里补一个空实现：测试只关心可见区间计算，不需要真的观察尺寸。
 */
beforeAll(() => {
  if (typeof globalThis.ResizeObserver === 'undefined') {
    globalThis.ResizeObserver = class {
      observe(): void { /* 测试环境不需要真的观察 */ }

      unobserve(): void { /* 同上 */ }

      disconnect(): void { /* 同上 */ }
    } as unknown as typeof ResizeObserver
  }
})
