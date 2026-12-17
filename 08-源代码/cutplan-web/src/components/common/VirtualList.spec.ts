import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import VirtualList from './VirtualList.vue'

/**
 * E-05 回归：虚拟列表必须随滚动换行。
 *
 * <p>踩过的坑：渲染区间写成「setup 阶段算一次的普通数组」，结果无论怎么滚，
 * DOM 里永远是首屏那几行，下面是 5000 行高的空白。这种缺陷单看首屏完全正常，
 * 只有在真数据 + 真滚动时才露出来，所以必须有单测盯着。
 */
function mountList (itemCount: number) {
  return mount(VirtualList, {
    props: { itemCount, rowHeight: 32, overscan: 2 },
    slots: { default: '<span class="row-stub" />' },
    attachTo: document.body,
  })
}

describe('VirtualList', () => {
  it('首屏只渲染视口附近的行，不把全量行塞进 DOM', () => {
    const wrapper = mountList(5000)
    const rows = wrapper.findAll('.virtual-list__row').length
    expect(rows).toBeGreaterThan(0)
    expect(rows).toBeLessThan(100)
    wrapper.unmount()
  })

  it('spacer 高度 = 总行数 × 行高（滚动条长度要对得上数据量）', () => {
    const wrapper = mountList(5000)
    // jsdom 不做布局，取 style 而不是 getBoundingClientRect
    const style = wrapper.find('.virtual-list__spacer').attributes('style')
    expect(style).toContain('height: 160000px')
    wrapper.unmount()
  })

  it('滚动后渲染的行跟着换——不换就是「滚下去一片空白」', async () => {
    const wrapper = mountList(5000)
    const box = wrapper.find('.virtual-list').element as HTMLElement
    // jsdom 不布局，手动给出视口高度
    Object.defineProperty(box, 'clientHeight', { value: 320, configurable: true })

    box.scrollTop = 0
    box.dispatchEvent(new Event('scroll'))
    await nextTick()
    const firstBefore = wrapper.find('.virtual-list__window').attributes('style')

    box.scrollTop = 32000
    box.dispatchEvent(new Event('scroll'))
    await nextTick()
    await nextTick()
    const firstAfter = wrapper.find('.virtual-list__window').attributes('style')

    expect(firstBefore).toContain('translateY(0px)')
    expect(firstAfter).not.toContain('translateY(0px)')
    // 1000 行下移，减去 overscan 两行
    expect(firstAfter).toContain('translateY(31936px)')
    wrapper.unmount()
  })
})
