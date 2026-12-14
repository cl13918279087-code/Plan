import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ConflictDialog from '@/components/gantt/ConflictDialog.vue'
import type { TaskConflictPayload } from '@/types'

/**
 * 三列冲突弹窗（T-S3-10 验收，设计 §9.5）。
 *
 * <p>要钉住的是「不替用户做决定」这条：初始一个都不选、未选完不能提交、
 * 提交出去的值必须逐字段等于用户点的那一列。这三条任何一条松掉，
 * 弹窗就变成了一个自动覆盖别人改动的按钮。
 */

const BASE = {
  name: '切换数据库',
  planStart: '2026-12-20T00:00:00.000Z',
  planFinish: '2026-12-20T01:00:00.000Z',
  durationMinutes: 60,
  ownerId: 7,
  stageId: null,
  systemId: null,
  timeLocked: false,
}

const PAYLOAD: TaskConflictPayload = {
  baseVersion: 3,
  currentVersion: 9,
  current: {
    taskPk: 1000,
    taskId: '100001',
    wbsCode: '1',
    name: '切换数据库-他改的',
    planStart: '2026-12-20T00:00:00.000Z',
    planFinish: '2026-12-20T02:00:00.000Z',
    durationMinutes: 120,
    ownerId: 8,
    stageId: null,
    systemId: null,
    timeLocked: false,
    status: 'NOT_STARTED',
    progress: 0,
  },
}

/** 本地只改了名称与工期；他改了名称、工期、负责人。 */
const MINE = { ...BASE, name: '切换数据库-我改的', durationMinutes: 90 }

function mountDialog(mine: Record<string, unknown> = MINE) {
  return mount(ConflictDialog, {
    props: { conflict: PAYLOAD, mine, base: BASE },
  })
}

describe('ConflictDialog', () => {
  it('三列都在：我的值、服务端当前、我载入时的基线', () => {
    const wrapper = mountDialog()

    const head = wrapper.find('thead').text()
    expect(head).toContain('你的值')
    expect(head).toContain('他的值')
    expect(head).toContain('当前值')

    const row = wrapper.find('[data-test="row-name"]')
    expect(row.text()).toContain('切换数据库-我改的')
    expect(row.text()).toContain('切换数据库-他改的')
    expect(row.text()).toContain('切换数据库')
  })

  it('初始一个都不选中，未选完「应用」禁用', () => {
    const wrapper = mountDialog()

    expect(wrapper.findAll('.pick--on')).toHaveLength(0)
    expect((wrapper.find('[data-test="apply"]').element as HTMLButtonElement).disabled).toBe(true)
    expect(wrapper.find('[data-test="hint-unpicked"]').text()).toContain('2')
  })

  it('只选了部分字段时仍不能应用', async () => {
    const wrapper = mountDialog()

    await wrapper.find('[data-test="pick-mine-name"]').trigger('click')

    expect((wrapper.find('[data-test="apply"]').element as HTMLButtonElement).disabled).toBe(true)
  })

  it('逐字段选择后可应用，提交的是合并结果（含服务端当前版本）', async () => {
    const wrapper = mountDialog()

    await wrapper.find('[data-test="pick-mine-name"]').trigger('click')
    await wrapper.find('[data-test="pick-his-durationMinutes"]').trigger('click')
    await wrapper.find('[data-test="apply"]').trigger('click')

    const [patch] = wrapper.emitted('apply')?.[0] as [Record<string, unknown>]
    expect(patch.name).toBe('切换数据库-我改的')
    expect(patch.durationMinutes).toBe(120)
    // 冲突字段之外、他改过而我没改的直接采用他的
    expect(patch.ownerId).toBe(8)
    // 带上服务端当前版本，否则一提交又冲突一次
    expect(patch.version).toBe(9)
    // 两边都没改的字段不该出现在补丁里
    expect(patch).not.toHaveProperty('timeLocked')
  })

  it('「全部用我的」一次选完并全部取本地值', async () => {
    const wrapper = mountDialog()

    await wrapper.find('[data-test="all-mine"]').trigger('click')
    await wrapper.find('[data-test="apply"]').trigger('click')

    const [patch] = wrapper.emitted('apply')?.[0] as [Record<string, unknown>]
    expect(patch.name).toBe('切换数据库-我改的')
    expect(patch.durationMinutes).toBe(90)
    expect(patch.ownerId).toBe(8)
  })

  it('「全部用他的」全部取服务端值', async () => {
    const wrapper = mountDialog()

    await wrapper.find('[data-test="all-his"]').trigger('click')
    await wrapper.find('[data-test="apply"]').trigger('click')

    const [patch] = wrapper.emitted('apply')?.[0] as [Record<string, unknown>]
    expect(patch.name).toBe('切换数据库-他改的')
    expect(patch.durationMinutes).toBe(120)
  })

  it('取消不发提交，只上报 cancel', async () => {
    const wrapper = mountDialog()

    await wrapper.find('[data-test="cancel"]').trigger('click')

    expect(wrapper.emitted('apply')).toBeFalsy()
    expect(wrapper.emitted('cancel')).toBeTruthy()
  })

  it('只改了不同字段时没有冲突行，直接说明将采用他的值', () => {
    const wrapper = mountDialog({ ...BASE, ownerId: 7 })

    expect(wrapper.find('[data-test="no-field-conflict"]').exists()).toBe(true)
    // 他改了名称、完成时间、工期、负责人四项，我一个都没改
    expect(wrapper.find('[data-test="auto-taken"]').text()).toContain('4')
    // 没有需要选的字段，应用按钮直接可用（此时提交的就是「全部采用他的」）
    expect((wrapper.find('[data-test="apply"]').element as HTMLButtonElement).disabled).toBe(false)
  })
})
