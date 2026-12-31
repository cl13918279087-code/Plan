import { describe, expect, it } from 'vitest'
import { ApiError } from '@/api/client'
import {
  describeSaveError,
  emptySaveForm,
  toSavePayload,
  validateTemplateSave,
} from '@/utils/templateSaveView'

describe('templateSaveView 校验', () => {
  it('标识/名称空白与超长、备注超长逐字段报错', () => {
    const errors = validateTemplateSave(7, {
      templateKey: '  ',
      templateName: ' ',
      remark: 'x'.repeat(1001),
    })
    expect(errors.templateKey).toBe('模板标识必填')
    expect(errors.templateName).toBe('模板名称必填')
    expect(errors.remark).toBe('模板备注最多 1000 个字符')
  })

  it('标识含中文或斜杠被本地拦下，不落到后端 E30509', () => {
    expect(validateTemplateSave(7, { ...emptySaveForm(), templateKey: '割接', templateName: '标准' }).templateKey)
      .toBe('模板标识只能含字母数字下划线短横')
    expect(validateTemplateSave(7, { templateKey: 'a/b', templateName: '标准', remark: '' }).templateKey)
      .toBe('模板标识只能含字母数字下划线短横')
    expect(validateTemplateSave(7, { templateKey: 'x'.repeat(65), templateName: '标准', remark: '' }).templateKey)
      .toBe('模板标识最多 64 个字符')
  })

  it('名称按 trim 后长度判 200，正常表单无错', () => {
    expect(validateTemplateSave(7, { templateKey: 'cutover-std', templateName: '名'.repeat(200), remark: '' }))
      .toEqual({})
    expect(validateTemplateSave(7, { templateKey: 'cutover-std', templateName: '名'.repeat(201), remark: '' }).templateName)
      .toBe('模板名称最多 200 个字符')
  })

  it('计划主键非法时拦下（不发明 planId=0 的模板）', () => {
    expect(validateTemplateSave(0, { templateKey: 'k', templateName: 'n', remark: '' }).planId)
      .toBe('请选择要存为模板的计划')
  })
})

describe('templateSaveView 载荷与文案', () => {
  it('标识/名称 trim，备注留空发 null，不含 version', () => {
    const payload = toSavePayload(9, { templateKey: ' cutover-std ', templateName: ' 标准割接 ', remark: '  ' })
    expect(payload).toEqual({ planId: 9, templateKey: 'cutover-std', templateName: '标准割接', remark: null })
    expect('version' in payload).toBe(false)
  })

  it('E30509 原样透出后端中文提示，网络层错误提示先确认再重试', () => {
    const biz = new ApiError('E30509', '模板标识只能含字母数字下划线短横', 409, 't1')
    expect(describeSaveError(biz)).toBe('模板标识只能含字母数字下划线短横')
    const net = new ApiError('E10005', '网络超时', 0, 't1')
    expect(describeSaveError(net)).toContain('请先返回向导刷新模板列表确认')
    expect(describeSaveError(new ApiError('E99999', '炸了', 500, 't1'))).toBe('保存模板失败：炸了')
    expect(describeSaveError(new Error('断了'))).toBe('保存模板失败：断了')
  })
})
