import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import GanttLegend from '@/components/gantt/GanttLegend.vue'
import { LEGEND_ITEMS } from '@/utils/ganttLegend'

/**
 * 甘特图例组件（S-30a3，需求 4.13.3）。
 *
 * <p>只钉会静默出错的分支：隐藏时不渲染任何条目（不能留空壳占位）；
 * 关闭按钮必须 emit close（组件不自己改 props，否则父级持久化会漏掉）。
 */

describe('GanttLegend', () => {
  it('显示时按顺序渲染全部条目，里程碑为菱形', () => {
    const wrapper = mount(GanttLegend, { props: { visible: true } })
    const items = wrapper.findAll('[data-test="legend-item"]')
    expect(items).toHaveLength(LEGEND_ITEMS.length)
    expect(items.map(i => i.attributes('data-key'))).toEqual(LEGEND_ITEMS.map(i => i.key))
    expect(wrapper.text()).toContain('关键路径')
    expect(wrapper.text()).toContain('里程碑')
    expect(wrapper.find('[data-key="milestone"] .gantt-legend__swatch').classes())
      .toContain('gantt-legend__swatch--diamond')
  })

  it('隐藏时不渲染；点关闭 emit close 且不自行隐藏', async () => {
    const hidden = mount(GanttLegend, { props: { visible: false } })
    expect(hidden.find('[data-test="gantt-legend"]').exists()).toBe(false)
    expect(hidden.findAll('[data-test="legend-item"]')).toHaveLength(0)

    const wrapper = mount(GanttLegend, { props: { visible: true } })
    await wrapper.find('[data-test="legend-close"]').trigger('click')
    expect(wrapper.emitted('close')).toHaveLength(1)
    expect(wrapper.find('[data-test="gantt-legend"]').exists()).toBe(true)
  })
})
