import { describe, expect, it } from 'vitest'
import {
  chunkIds,
  MAX_NAME_IDS,
  operatorLabel,
  pageCount,
  renameError,
  sanitizeIds,
  sourceText,
  toNameMap,
} from '@/utils/userView'

/**
 * 用户姓名展示与维护页纯逻辑（4.15.1，S-39b）。
 *
 * <p>钉住三件会静默出错的事：脏编号混上去会让整批取名报 E10001（整页姓名全丢）、
 * 空白姓名比没有更糟（界面显出一段空气）、来源文案不能把 MANUAL 说成网关透传。
 */
describe('sanitizeIds / chunkIds', () => {
  it('脏编号与重复被洗掉，顺序保留', () => {
    expect(sanitizeIds([3, null, 3, -1, 0, 2.5, 1, undefined])).toEqual([3, 1])
  })

  it('按 200 上限分片：201 个编号分两片，首片满、次片剩 1', () => {
    const ids = Array.from({ length: MAX_NAME_IDS + 1 }, (_, i) => i + 1)
    const chunks = chunkIds(ids)
    expect(chunks.map((c) => c.length)).toEqual([200, 1])
    expect(chunks[1][0]).toBe(201)
  })

  it('空表不分片；非法分片大小回落默认上限', () => {
    expect(chunkIds([])).toEqual([])
    expect(chunkIds([1, 2, 3], 0)).toEqual([[1, 2, 3]])
  })
})

describe('toNameMap', () => {
  it('字符串键转数字键，空白姓名与非数字键丢弃', () => {
    expect(toNameMap({ '5001': '张三', '5002': '  ', 'x': '李四', '5003': ' 王五 ' }))
      .toEqual({ 5001: '张三', 5003: '王五' })
  })

  it('null / undefined 返回空表而不是抛', () => {
    expect(toNameMap(null)).toEqual({})
    expect(toNameMap(undefined)).toEqual({})
  })
})

describe('operatorLabel', () => {
  it('查得到显示姓名，查不到回落编号，无操作人返回空串', () => {
    const names = { 5001: '张三' }
    expect(operatorLabel(5001, names)).toBe('操作人 张三')
    expect(operatorLabel(5002, names)).toBe('操作人 #5002')
    expect(operatorLabel(5001, {})).toBe('操作人 #5001')
    expect(operatorLabel(null, names)).toBe('')
    expect(operatorLabel(undefined, names)).toBe('')
  })
})

describe('renameError', () => {
  it('空/全空白拒绝，64 字为界，65 字拒绝', () => {
    expect(renameError('')).toBe('姓名不能为空')
    expect(renameError('   ')).toBe('姓名不能为空')
    expect(renameError(null)).toBe('姓名不能为空')
    expect(renameError('张'.repeat(64))).toBe('')
    expect(renameError('张'.repeat(65))).toBe('姓名最长 64 个字符')
  })
})

describe('pageCount / sourceText', () => {
  it('空表也至少 1 页，非正 size 按 50 算', () => {
    expect(pageCount(0, 50)).toBe(1)
    expect(pageCount(-3, 50)).toBe(1)
    expect(pageCount(51, 50)).toBe(2)
    expect(pageCount(100, 50)).toBe(2)
    expect(pageCount(60, 0)).toBe(2)
  })

  it('来源文案：网关透传 / 人工改名 / 未知原样 / 缺省破折号', () => {
    expect(sourceText('GATEWAY')).toBe('网关透传')
    expect(sourceText('MANUAL')).toBe('人工改名')
    expect(sourceText('OTHER')).toBe('OTHER')
    expect(sourceText(null)).toBe('—')
  })
})
