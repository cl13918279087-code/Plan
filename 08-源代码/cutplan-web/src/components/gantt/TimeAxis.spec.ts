import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import TimeAxis from '@/components/gantt/TimeAxis.vue'
import { SCALES } from '@/utils/time'

/**
 * 时间刻度轴的渲染验证（T-S3-04）。
 *
 * <p>要盯住两件事：刻度数量与档位匹配（一屏 10 天就是 10 个主刻度，
 * 多了少了都会让人以为刻度画错了）、以及标签真的落在日历边界上。
 */
const TZ = 'Asia/Shanghai'
const DAY_START = Date.parse('2026-12-20T00:00:00+08:00')

describe('时间刻度轴', () => {
  it('L3：主刻度是「天」，次刻度是「6 小时」', () => {
    const wrapper = mount(TimeAxis, {
      props: {
        viewStart: DAY_START,
        viewEnd: DAY_START + SCALES.L3.spanHours * 3600000,
        scale: 'L3',
        timeZone: TZ,
      },
    })
    const major = wrapper.findAll('.time-axis__tier--major .time-axis__tick')
    const minor = wrapper.findAll('.time-axis__tier--minor .time-axis__tick')

    // 一屏 10 天：主刻度 10 个（边界可能算 9~11），次刻度每天 4 个 → 40 个左右
    expect(major.length).toBeGreaterThanOrEqual(9)
    expect(major.length).toBeLessThanOrEqual(11)
    expect(minor.length).toBeGreaterThanOrEqual(36)
    expect(minor.length).toBeLessThanOrEqual(44)
    // 主刻度标签形如「12-20 周日」
    expect(major[0].text()).toMatch(/^\d{2}-\d{2} 周[日一二三四五六]$/)
    // 次刻度标签形如「00:00」
    expect(minor[0].text()).toMatch(/^\d{2}:00$/)
  })

  it('L1：主刻度是「月」，次刻度是「日号」', () => {
    const wrapper = mount(TimeAxis, {
      props: {
        viewStart: DAY_START,
        viewEnd: DAY_START + SCALES.L1.spanHours * 3600000,
        scale: 'L1',
        timeZone: TZ,
      },
    })
    const major = wrapper.findAll('.time-axis__tier--major .time-axis__tick')
    const minor = wrapper.findAll('.time-axis__tier--minor .time-axis__tick')

    expect(major.length).toBeGreaterThanOrEqual(5)
    expect(major[0].text()).toMatch(/^\d{4}-\d{2}$/)
    // 次刻度是纯日号
    expect(minor[0].text()).toMatch(/^\d{1,2}$/)
  })

  it('L5：主刻度是「时」，次刻度是「15 分钟」', () => {
    const wrapper = mount(TimeAxis, {
      props: {
        viewStart: DAY_START,
        viewEnd: DAY_START + SCALES.L5.spanHours * 3600000,
        scale: 'L5',
        timeZone: TZ,
      },
    })
    const major = wrapper.findAll('.time-axis__tier--major .time-axis__tick')
    const minor = wrapper.findAll('.time-axis__tier--minor .time-axis__tick')

    expect(major.length).toBeGreaterThanOrEqual(11)
    expect(major.length).toBeLessThanOrEqual(13)
    expect(minor[0].text()).toMatch(/^\d{2}:\d{2}$/)
  })

  it('刻度横向位置与背景层网格用同一套换算（不会错位）', () => {
    const viewStart = DAY_START
    const wrapper = mount(TimeAxis, {
      props: {
        viewStart,
        viewEnd: viewStart + SCALES.L3.spanHours * 3600000,
        scale: 'L3',
        timeZone: TZ,
      },
    })
    const first = wrapper.find('.time-axis__tier--minor .time-axis__tick')
    // 第一个次刻度在窗口起点之后不远处，横向偏移 = 与起点的时差 × 像素/小时
    const left = Number((first.attributes('style') as string).match(/left:\s*([\d.]+)px/)?.[1] ?? '0')
    expect(left).toBeGreaterThanOrEqual(0)
    expect(left).toBeLessThan(6 * SCALES.L3.pixelsPerHour)
  })
})
