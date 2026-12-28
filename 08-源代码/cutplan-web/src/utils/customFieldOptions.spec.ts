import { describe, expect, it } from 'vitest'
import { buildCfOptions, withCurrentCfOption } from '@/utils/customFieldOptions'
import type { CustomFieldVO } from '@/api/customField'

function field(over: Partial<CustomFieldVO> = {}): CustomFieldVO {
  return {
    id: 1, planId: 7, fieldKey: 'cutover_window', fieldName: '割接窗口',
    fieldType: 'TEXT',
    validation: { required: false, minLength: null, maxLength: null,
      pattern: null, minimum: null, maximum: null, options: [] },
    sortNo: 1, ...over,
  }
}

describe('customFieldOptions', () => {
  it('空/缺定义返空表，字段名与列键同名时不写两遍', () => {
    expect(buildCfOptions(null)).toEqual([])
    expect(buildCfOptions([])).toEqual([])
    expect(buildCfOptions([field({ fieldKey: 'owner_team', fieldName: 'owner_team' })]))
      .toEqual([{ fieldKey: 'owner_team', label: 'owner_team' }])
  })

  it('空列键丢弃、同键去重（防止下拉出两个同值 option 选中态错位）', () => {
    const opts = buildCfOptions([
      field({ fieldKey: '  ' }),
      field({ fieldKey: 'a', fieldName: '甲' }),
      field({ fieldKey: ' a ', fieldName: '乙' }),
    ])
    expect(opts).toEqual([{ fieldKey: 'a', label: '甲（a）' }])
  })

  it('当前列键不在选项里时补「已不存在」一项，在选项里则原样返回', () => {
    const opts = [{ fieldKey: 'a', label: '甲（a）' }]
    expect(withCurrentCfOption(opts, '')).toBe(opts)
    expect(withCurrentCfOption(opts, 'a')).toBe(opts)
    expect(withCurrentCfOption(opts, 'gone'))
      .toEqual([{ fieldKey: 'gone', label: 'gone（已不存在）' }, ...opts])
  })
})
