import { describe, expect, it } from 'vitest'
import {
  attachOrphans, customFieldInvalid, customFieldParam, isoWithOffset, MAX_CF_KEY_LENGTH,
  MAX_CF_VALUE_LENGTH, MAX_KEYWORD_LENGTH, needsServerQuery, residualFilter, serverKeyword,
  toServerParams, zonedWeekRange,
} from '@/utils/taskServerFilter'
import type { TaskVO } from '@/types'

function task(overrides: Partial<TaskVO> = {}): TaskVO {
  return {
    taskPk: 1,
    taskId: '000001',
    parentPk: null,
    wbsCode: '1',
    level: 1,
    isSummary: false,
    isMilestone: false,
    timeLocked: false,
    name: '任务 1',
    durationMinutes: 60,
    progress: 0,
    status: 'NOT_STARTED',
    version: 1,
    ...overrides,
  } as TaskVO
}

const base = { milestoneOnly: false, criticalOnly: false }

describe('taskServerFilter', () => {
  it('只有里程碑/关键两类条件需要下推服务端，状态/负责人等仍走本地', () => {
    expect(needsServerQuery(base)).toBe(false)
    expect(needsServerQuery({ ...base, milestoneOnly: true })).toBe(true)
    expect(needsServerQuery({ ...base, criticalOnly: true })).toBe(true)
  })

  it('参数名与后端 TaskListQueryParser 对齐，非法数字不发给服务端', () => {
    expect(toServerParams({ ...base, milestoneOnly: true })).toEqual({ milestone: 'true' })
    expect(toServerParams({ ...base, criticalOnly: true, status: 'IN_PROGRESS' }))
      .toEqual({ critical: 'true', status: 'IN_PROGRESS' })
    expect(toServerParams({ ...base, criticalOnly: true, ownerId: ' 12 ', stageId: '3', lockedOnly: true }))
      .toEqual({ critical: 'true', ownerId: '12', stageId: '3', timeLocked: 'true' })
    // 拼错的数字发出去会让整页报 E10001；这里丢掉，交由本地残余过滤出 0 条
    expect(toServerParams({ ...base, criticalOnly: true, ownerId: 'abc', stageId: '-1' }))
      .toEqual({ critical: 'true' })
  })

  it('时间区间三类翻成带偏移的 ISO 区间，本周按计划时区（Q30-2）', () => {
    // 2026-12-28 14:00 北京 = 周一；本周 = [12-28 00:00, 01-03 23:59:59.999] 北京时间
    const nowMs = Date.parse('2026-12-28T06:00:00Z')
    expect(needsServerQuery(base)).toBe(false)
    expect(needsServerQuery({ ...base, timeRange: '' })).toBe(false)
    expect(needsServerQuery({ ...base, timeRange: 'dueThisWeek' })).toBe(true)
    expect(toServerParams({ ...base, timeRange: 'dueThisWeek' }, { nowMs })).toEqual({
      deadlineFrom: '2026-12-28T00:00:00.000+08:00',
      deadlineTo: '2027-01-03T23:59:59.999+08:00',
    })
    expect(toServerParams({ ...base, timeRange: 'startThisWeek' }, { nowMs })).toEqual({
      startFrom: '2026-12-28T00:00:00.000+08:00',
      startTo: '2027-01-03T23:59:59.999+08:00',
    })
    // 已逾期：只给上界 = now（带偏移）；不能把下界写成 1970 或拿浏览器时区算
    expect(toServerParams({ ...base, timeRange: 'overdue' }, { nowMs })).toEqual({
      deadlineTo: '2026-12-28T14:00:00.000+08:00',
    })
    // 换了时区就是另一周：纽约今天还是周日，本周从 12-28 00:00 EST 算
    expect(toServerParams({ ...base, timeRange: 'dueThisWeek' },
      { nowMs, timeZone: 'America/New_York' })).toEqual({
      deadlineFrom: '2026-12-28T00:00:00.000-05:00',
      deadlineTo: '2027-01-03T23:59:59.999-05:00',
    })
    // 与其它条件共存时不能互相覆盖
    expect(toServerParams({ ...base, milestoneOnly: true, timeRange: 'overdue' }, { nowMs }))
      .toEqual({ milestone: 'true', deadlineTo: '2026-12-28T14:00:00.000+08:00' })
  })

  it('周区间与偏移格式化：跨年周、负偏移、周日属于本周末尾', () => {
    // 2027-01-01 周五：本周仍是 12-28 ~ 01-03（跨年不能算成下一周）
    const { from, to } = zonedWeekRange(Date.parse('2027-01-01T04:00:00Z'))
    expect(isoWithOffset(from)).toBe('2026-12-28T00:00:00.000+08:00')
    expect(isoWithOffset(to)).toBe('2027-01-03T23:59:59.999+08:00')
    // 周日 23:59 仍属同一周，周一 00:00 才翻周
    expect(isoWithOffset(zonedWeekRange(Date.parse('2027-01-03T15:59:00Z')).from))
      .toBe('2026-12-28T00:00:00.000+08:00')
    expect(isoWithOffset(zonedWeekRange(Date.parse('2027-01-03T16:00:00Z')).from))
      .toBe('2027-01-04T00:00:00.000+08:00')
    expect(isoWithOffset(Date.parse('2027-01-03T16:00:00Z'), 'Asia/Kolkata'))
      .toBe('2027-01-03T21:30:00.000+05:30')
  })

  it('父不在本页的行挂虚拟根，父在页内的保持真实层级', () => {
    const rows = [
      task({ taskPk: 10, parentPk: 9 }),
      task({ taskPk: 11, parentPk: 10 }),
      task({ taskPk: 12, parentPk: null }),
    ]
    const out = attachOrphans(rows)
    expect(out.map((t) => t.parentPk)).toEqual([0, 10, null])
    // 不改原数组元素（store 里按新对象建索引）
    expect(rows[0].parentPk).toBe(9)
  })

  it('关键词下推服务端（S-32b）：去空白、空串不推、超 100 字不推也不截断', () => {
    expect(toServerParams({ ...base, criticalOnly: true, keyword: ' 验收 ' }))
      .toEqual({ keyword: '验收', critical: 'true' })
    expect(toServerParams({ ...base, milestoneOnly: true, keyword: '   ' }))
      .toEqual({ milestone: 'true' })
    expect(serverKeyword('x'.repeat(MAX_KEYWORD_LENGTH))).toHaveLength(MAX_KEYWORD_LENGTH)
    // 超长不截断：截断会悄悄扩大命中范围；交给本地过滤
    expect(serverKeyword('x'.repeat(MAX_KEYWORD_LENGTH + 1))).toBe('')
    expect(toServerParams({ ...base, milestoneOnly: true, keyword: 'x'.repeat(101) }))
      .toEqual({ milestone: 'true' })
    // 关键词单独不切服务端态（本地态已是全量，无翻页残缺）；空白/超长也不影响判定
    expect(needsServerQuery({ ...base, keyword: ' 验收 ' })).toBe(false)
    expect(needsServerQuery({ ...base, milestoneOnly: true, keyword: ' 验收 ' })).toBe(true)
  })

  it('残余过滤只管服务端表达不了的：关键词 + 非法数字，合法数字与空条件不重复判', () => {
    expect(residualFilter('', '', '')).toBeNull()
    expect(residualFilter('', '12', '3')).toBeNull()
    const kw = residualFilter('验收', '', '')!
    expect(kw(task({ name: '上线验收' }))).toBe(true)
    expect(kw(task({ name: '需求评审' }))).toBe(false)
    const bad = residualFilter('', 'abc', '')!
    expect(bad(task({ name: '任意' }))).toBe(false)
  })

  it('自定义字段下推（S-36b）：列键去空白、值为空只要求该列有值、超长不截断而是显式报无效', () => {
    // 列键去空白；值留空 = 只要求该列有值（不传 cfValue，服务端按「非空列值」判）
    expect(toServerParams({ ...base, cfKey: '  vendor ', cfValue: '  ' })).toEqual({ cfKey: 'vendor' })
    expect(toServerParams({ ...base, cfKey: 'vendor', cfValue: ' 华为 ' }))
      .toEqual({ cfKey: 'vendor', cfValue: '华为' })
    // 列键为空 = 无该条件：绝不能只推 cfValue（服务端会 400 把整页打成空表）
    expect(toServerParams({ ...base, cfKey: '  ', cfValue: '华为' })).toEqual({})
    expect(customFieldParam({ ...base, cfValue: '华为' })).toBeNull()
    expect(needsServerQuery({ ...base, cfValue: '华为' })).toBe(false)
    // 有可用条件即切服务端态（自定义字段在库内 jsonb，前端行上根本没有该值，不能本地判）
    expect(needsServerQuery({ ...base, cfKey: 'vendor' })).toBe(true)
    // 超长不截断（截断会命中别的列/别的值），也不下推
    const longKey = 'k'.repeat(MAX_CF_KEY_LENGTH + 1)
    const longVal = 'v'.repeat(MAX_CF_VALUE_LENGTH + 1)
    expect(toServerParams({ ...base, cfKey: longKey })).toEqual({})
    expect(toServerParams({ ...base, cfKey: 'vendor', cfValue: longVal })).toEqual({})
    expect(needsServerQuery({ ...base, cfKey: longKey })).toBe(false)
    // 但必须显式告知用户条件未生效，不能静默出全部行
    expect(customFieldInvalid({ ...base, cfKey: longKey })).toBe(true)
    expect(customFieldInvalid({ ...base, cfKey: 'vendor', cfValue: longVal })).toBe(true)
    expect(customFieldInvalid({ ...base, cfKey: 'vendor', cfValue: '华为' })).toBe(false)
    expect(customFieldInvalid({ ...base, cfKey: '  ' })).toBe(false)
  })
})
