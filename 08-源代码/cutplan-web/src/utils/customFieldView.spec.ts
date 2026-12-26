import { describe, expect, it } from 'vitest'
import {
  buildPayload,
  displayValue,
  enumOptionsOf,
  inputTypeOf,
  toDrafts,
  toInputValue,
} from '@/utils/customFieldView'
import type { CustomFieldVO } from '@/api/customField'

/**
 * 自定义字段录入的转换层（S-18d）。
 *
 * <p>钉住「可能静默出错」的分支：日期带时间被 date 输入框吞掉、枚举值不在选项里被
 * 静默改成第一项、未改的键被当成改动提交、清空被当成「没写」。
 */

function field(over: Partial<CustomFieldVO>): CustomFieldVO {
  return {
    id: 1,
    planId: 7,
    fieldKey: 'f',
    fieldName: '字段',
    fieldType: 'TEXT',
    validation: {
      required: false, minLength: null, maxLength: null, pattern: null,
      minimum: null, maximum: null, options: [],
    },
    sortNo: 1,
    ...over,
  }
}

describe('customFieldView', () => {
  it('toDrafts 按 sortNo 排序并把各类值转成输入框字符串', () => {
    const defs = [
      field({ id: 2, fieldKey: 'b', fieldType: 'NUMBER', sortNo: 2, validation: { required: true, minLength: null, maxLength: null, pattern: null, minimum: null, maximum: null, options: [] } }),
      field({ id: 1, fieldKey: 'a', fieldType: 'DATE', sortNo: 1 }),
      field({ id: 3, fieldKey: 'c', fieldType: 'ENUM', sortNo: 3, validation: { required: false, minLength: null, maxLength: null, pattern: null, minimum: null, maximum: null, options: ['高', '低'] } }),
    ]
    const drafts = toDrafts(defs, { a: '2026-12-27T00:00:00Z', b: 12, c: '高' })
    expect(drafts.map((d) => d.fieldKey)).toEqual(['a', 'b', 'c'])
    expect(drafts[0].raw).toBe('2026-12-27')
    expect(drafts[1].raw).toBe('12')
    expect(drafts[1].required).toBe(true)
    expect(drafts[2].options).toEqual(['高', '低'])
  })

  it('toInputValue 缺省/空白为 空串，显示值 null 给空串', () => {
    const f = field({ fieldType: 'NUMBER' })
    expect(toInputValue(f, null)).toBe('')
    expect(toInputValue(f, undefined)).toBe('')
    expect(toInputValue(f, '  ')).toBe('')
    expect(displayValue(null)).toBe('')
    expect(displayValue(0)).toBe('0')
  })

  it('inputTypeOf 映射三类输入框', () => {
    expect(inputTypeOf('NUMBER')).toBe('number')
    expect(inputTypeOf('DATE')).toBe('date')
    expect(inputTypeOf('TEXT')).toBe('text')
    expect(inputTypeOf('ENUM')).toBe('text')
  })

  it('enumOptionsOf 把库里不在选项集的旧值补进去（否则下拉静默改成第一项）', () => {
    expect(enumOptionsOf(['高', '低'], '高')).toEqual(['高', '低'])
    expect(enumOptionsOf(['高', '低'], '中')).toEqual(['高', '低', '中'])
    expect(enumOptionsOf(['高'], null)).toEqual(['高'])
    expect(enumOptionsOf(['高'], ' ')).toEqual(['高'])
  })

  it('buildPayload 未改/原来空的键不提交；改过的数值转 Number', () => {
    const drafts = toDrafts(
      [
        field({ id: 1, fieldKey: 't', fieldType: 'TEXT' }),
        field({ id: 2, fieldKey: 'n', fieldType: 'NUMBER' }),
        field({ id: 3, fieldKey: 'empty', fieldType: 'TEXT' }),
      ],
      { t: '原值', n: 1 },
    )
    drafts[1].raw = ' 2.5 '
    const result = buildPayload(drafts, { t: '原值', n: 1 })
    expect(result.errors).toEqual([])
    expect(result.payload).toEqual({ n: 2.5 })
  })

  it('buildPayload 原来有值后来清空 → 提交 null；原来就空 → 不提交', () => {
    const drafts = toDrafts(
      [
        field({ id: 1, fieldKey: 'a' }),
        field({ id: 2, fieldKey: 'b' }),
      ],
      { a: '有值' },
    )
    drafts[0].raw = ''
    const result = buildPayload(drafts, { a: '有值' })
    expect(result.errors).toEqual([])
    expect(result.payload).toEqual({ a: null })
  })

  it('buildPayload 必填清空与 NUMBER 非数字都拦下且不提交该键', () => {
    const req = field({
      id: 1, fieldKey: 'a', fieldName: '成本', validation: {
        required: true, minLength: null, maxLength: null, pattern: null,
        minimum: null, maximum: null, options: [],
      },
    })
    const num = field({ id: 2, fieldKey: 'n', fieldName: '数量', fieldType: 'NUMBER' })
    const drafts = toDrafts([req, num], { a: '10' })
    drafts[0].raw = ''
    drafts[1].raw = 'abc'
    const result = buildPayload(drafts, { a: '10' })
    expect(result.payload).toEqual({})
    expect(result.errors).toEqual(['成本为必填', '数量必须是数字'])
  })

  it('buildPayload 日期带时间部分的原值按前 10 位比，不被当成改过', () => {
    const defs = [field({ id: 1, fieldKey: 'd', fieldType: 'DATE' })]
    const original = { d: '2026-12-27T00:00:00' }
    const drafts = toDrafts(defs, original)
    expect(drafts[0].raw).toBe('2026-12-27')
    const result = buildPayload(drafts, original)
    expect(result.payload).toEqual({})
  })
})