import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ImpactDialog from '@/components/gantt/ImpactDialog.vue'
import type { PreviewResultVO } from '@/types'

/**
 * 变更影响确认弹窗（S-59 / 关闭 G-58-1）。
 *
 * <p>服务端在预览里回 warnings（负 lag 被压到前置开始 / 约束被违反），此前弹窗一字不显示：
 * 那些任务在清单里与正常变动长得一模一样，用户点「确认应用」时不知道自己同意了夹取。
 * 这里钉住「警告要列出来、要能对上任务、没有就不渲染空壳」，以及
 * 「警告不改变确认门槛」——只有冲突才需要勾选，别把警告也变成阻断（用户无路可走）。
 */

function previewOf(over: Partial<PreviewResultVO> = {}): PreviewResultVO {
  return {
    previewToken: 'tk',
    expiresInSeconds: 300,
    summary: { changed: 1, conflicts: 0, totalDurationDeltaMinutes: 60 },
    items: [
      { taskPk: 11, taskId: 'T-11', field: 'plan_start', before: '2026-01-01T00:00:00+08:00', after: '2026-01-02T00:00:00+08:00' },
    ] as PreviewResultVO['items'],
    conflicts: [],
    warnings: [],
    metrics: { closureMs: 0, topoMs: 0, forwardMs: 0, serializeMs: 0, totalMs: 0 },
    ...over,
  }
}

describe('ImpactDialog 排程警告', () => {
  it('无警告时不渲染警告区（不出现空壳提示）', () => {
    const wrapper = mount(ImpactDialog, { props: { preview: previewOf() } })
    expect(wrapper.find('[data-test="impact-warnings"]').exists()).toBe(false)
  })

  it('有警告时列出任务编号与说明，主键对不上时回落 #主键', () => {
    const wrapper = mount(ImpactDialog, {
      props: {
        preview: previewOf({
          warnings: [
            { taskPk: 11, code: 'SCHEDULE_NEGATIVE_LAG_CLAMPED', detail: '负 lag 超过前置工期' },
            { taskPk: 99, code: 'SCHEDULE_CONSTRAINT_VIOLATED', detail: '违反开始不早于约束' },
          ],
        }),
      },
    })
    const items = wrapper.findAll('[data-test="impact-warnings"] li')
    expect(items).toHaveLength(2)
    expect(items[0].text()).toContain('T-11')
    expect(items[0].text()).toContain('负 lag 超过前置工期')
    expect(items[1].text()).toContain('#99')
    expect(items[1].text()).toContain('违反开始不早于约束')
  })

  it('detail 为空时回落错误码（不渲染成空白行）', () => {
    const wrapper = mount(ImpactDialog, {
      props: {
        preview: previewOf({
          warnings: [{ taskPk: 11, code: 'SCHEDULE_CONSTRAINT_VIOLATED', detail: '' }],
        }),
      },
    })
    expect(wrapper.find('[data-test="impact-warnings"] li').text()).toContain('SCHEDULE_CONSTRAINT_VIOLATED')
  })

  it('警告不改变确认门槛：无冲突即可直接确认并回传 acceptConflicts=false', async () => {
    const wrapper = mount(ImpactDialog, {
      props: {
        preview: previewOf({
          warnings: [{ taskPk: 11, code: 'SCHEDULE_NEGATIVE_LAG_CLAMPED', detail: '负 lag 超过前置工期' }],
        }),
      },
    })
    const confirm = wrapper.findAll('button').at(-1)
    expect(confirm?.attributes('disabled')).toBeUndefined()
    await confirm?.trigger('click')
    expect(wrapper.emitted('confirm')?.[0]).toEqual([false])
  })
})
