import { describe, expect, it } from 'vitest'
import { fromLocalInput, toLocalInput } from '@/utils/deadlineInput'

/**
 * 截止日期输入框的时区往返（S-31b）。
 *
 * <p>唯一会静默出错的地方是时区：`datetime-local` 给的是本地墙钟时间，
 * 裸传给后端会被当 UTC，整段偏 8 小时——不会报错，只会让预警时间全错。
 */
describe('deadlineInput', () => {
  it('本地时间往返不漂移（同机同区，分钟级一致）', () => {
    const iso = fromLocalInput('2026-12-21T23:00')
    expect(iso).not.toBeNull()
    expect(toLocalInput(iso)).toBe('2026-12-21T23:00')
  })

  it('按本地时区解释，不当作 UTC', () => {
    const iso = fromLocalInput('2026-12-21T23:00') as string
    // 本地时间 23:00 一定与该时刻的 UTC 表示等价
    expect(new Date(iso).getTime()).toBe(new Date('2026-12-21T23:00').getTime())
    // 若被当 UTC 解析，月份/日期会在东八区提前 8 小时，这里顺带钉住小时不回退
    expect(new Date(iso).getHours()).toBe(23)
  })

  it('空值与非法值给空串 / null（渲染与提交都不出脏数据）', () => {
    expect(toLocalInput(null)).toBe('')
    expect(toLocalInput(undefined)).toBe('')
    expect(toLocalInput('not-a-date')).toBe('')
    expect(fromLocalInput('')).toBeNull()
    expect(fromLocalInput('2026-13-45T99:99')).toBeNull()
  })
})