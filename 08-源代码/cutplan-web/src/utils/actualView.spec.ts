import { describe, expect, it } from 'vitest'
import { actualActions, actualTimeText, validateCorrection } from '@/utils/actualView'

/**
 * 实际时间展示层口径（S-15c）。
 *
 * <p>只钉「静默出错」的分支：已完成判定漏一边会放出一个必被 E30229 挡回的点，
 * 原因空白放行会让一条无原因的审计记录落库（4.14.2 要求注明原因）。
 */
describe('actualView', () => {
  it('未开始/进行中都可打点', () => {
    expect(actualActions({ status: 'NOT_STARTED', progress: 0 }))
      .toEqual({ canStart: true, canFinish: true })
    expect(actualActions({ status: 'IN_PROGRESS', progress: 42 }))
      .toEqual({ canStart: true, canFinish: true })
  })

  it('状态或进度任一说已完成就都禁用（不能只信 progress）', () => {
    // 状态值必须是后端 TaskStatus 真枚举值 DONE（S-70：原夹具写的是不存在的 FINISHED，把缺陷遮住了）
    expect(actualActions({ status: 'DONE', progress: 0 }))
      .toEqual({ canStart: false, canFinish: false })
    expect(actualActions({ status: 'IN_PROGRESS', progress: 100 }))
      .toEqual({ canStart: false, canFinish: false })
  })

  it('DONE 但进度未到 100 仍两键禁用（旧缺陷：FINISHED 永不命中，界面放行必撞 E30229）', () => {
    expect(actualActions({ status: 'DONE', progress: 60 }))
      .toEqual({ canStart: false, canFinish: false })
  })

  it('已取消任务只禁「完成」（后端 E10001 直拒），「开始」不替服务端加严', () => {
    expect(actualActions({ status: 'CANCELLED', progress: 0 }))
      .toEqual({ canStart: true, canFinish: false })
  })

  it('空白原因（含全空格）不通过', () => {
    expect(validateCorrection({ reason: '   ', actualStart: null, actualFinish: null }))
      .toBe('修正原因不能为空')
  })

  it('原因超 500 字不通过（与后端 @Size 同口径，前后空格不算字数）', () => {
    expect(validateCorrection({ reason: '啊'.repeat(500), actualStart: null, actualFinish: null }))
      .toBe('')
    expect(validateCorrection({ reason: `  ${'啊'.repeat(501)}`, actualStart: null, actualFinish: null }))
      .toBe('修正原因不能超过 500 字')
  })

  it('实际开始晚于实际完成不通过（同时给两项时才判）', () => {
    expect(validateCorrection({
      reason: '补录', actualStart: '2026-12-20T02:00:00.000Z', actualFinish: '2026-12-20T01:00:00.000Z',
    })).toBe('实际开始不能晚于实际完成')
    expect(validateCorrection({
      reason: '补录', actualStart: '2026-12-20T02:00:00.000Z', actualFinish: null,
    })).toBe('')
  })

  it('已打点时间按本地时区展示，未打点/非法值一律「未打点」', () => {
    expect(actualTimeText('2026-12-20T01:30:00.000Z'))
      .toBe(new Date('2026-12-20T01:30:00.000Z')
        .toLocaleString('sv-SE', { hour12: false }).slice(0, 16).replace('T', ' '))
    expect(actualTimeText(null)).toBe('未打点')
    expect(actualTimeText(undefined)).toBe('未打点')
    expect(actualTimeText('not-a-time')).toBe('未打点')
    // 约定格式：没有 T、没有秒（否则 datetime-local 的写法会直接湿在界面上）
    expect(actualTimeText('2026-12-20T01:30:00.000Z')).not.toContain('T')
  })
})
