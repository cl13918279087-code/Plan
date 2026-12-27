import { describe, expect, it } from 'vitest'
import { ApiError } from '@/api/client'
import type { PlanTemplateSummary } from '@/api/planTemplate'
import {
  describeCreateError,
  emptyForm,
  templateOptionLabel,
  toInstantiatePayload,
  toIso,
  validateWizard,
} from '@/utils/templateWizardView'

/**
 * 套用模板建计划向导展示层（S-20c2）。
 *
 * <p>钉住会静默出错的分支：本地墙钟时间被当 UTC（整段偏 8 小时）、
 * 首尾空格建出带空格名字的计划、「格式错」被再盖一条「起点晚于终点」、
 * 网络超时被说成「创建失败，重试即可」（重试会撞号）。
 */

const OK = {
  templateKey: 'cutover-std',
  newPlanCode: 'CP-2027-001',
  newPlanName: '2027 年第一次投产',
  batchNo: 'B202701',
  startLocal: '2027-01-04T20:00',
  finishLocal: '2027-01-05T06:00',
}

function template(over: Partial<PlanTemplateSummary> = {}): PlanTemplateSummary {
  return {
    templateKey: 'cutover-std',
    templateName: '标准割接',
    version: 3,
    remark: '',
    taskCount: 12,
    dependencyCount: 9,
    ...over,
  }
}

describe('templateWizardView', () => {
  it('toIso 按本地时区换算成 UTC，空串与非法值给空串', () => {
    expect(toIso('2027-01-04T20:00')).toBe(new Date('2027-01-04T20:00').toISOString())
    expect(toIso(' 2027-01-04T20:00 ')).toBe(new Date('2027-01-04T20:00').toISOString())
    expect(toIso('')).toBe('')
    expect(toIso('   ')).toBe('')
    expect(toIso('不是时间')).toBe('')
  })

  it('空表单逐字段报错，模板未选也拦', () => {
    const errors = validateWizard(emptyForm())
    expect(Object.keys(errors).sort()).toEqual(
      ['batchNo', 'finishLocal', 'newPlanCode', 'newPlanName', 'startLocal', 'templateKey'],
    )
  })

  it('合法表单无错误', () => {
    expect(validateWizard(OK)).toEqual({})
  })

  it('纯空格文本视为未填', () => {
    const errors = validateWizard({ ...OK, newPlanCode: '   ', batchNo: ' ' })
    expect(errors.newPlanCode).toBe('计划编号必填')
    expect(errors.batchNo).toBe('批次必填')
  })

  it('长度上限与后端 @Size 对齐（用 trim 后的长度判定）', () => {
    expect(validateWizard({ ...OK, newPlanCode: 'C'.repeat(32) }).newPlanCode).toBeUndefined()
    expect(validateWizard({ ...OK, newPlanCode: 'C'.repeat(33) }).newPlanCode)
      .toBe('计划编号最多 32 个字符')
    expect(validateWizard({ ...OK, newPlanName: 'N'.repeat(201) }).newPlanName)
      .toBe('计划名称最多 200 个字符')
    expect(validateWizard({ ...OK, batchNo: 'B'.repeat(65) }).batchNo)
      .toBe('批次最多 64 个字符')
    // 首尾空格不计入长度
    expect(validateWizard({ ...OK, batchNo: ` ${'B'.repeat(64)} ` }).batchNo).toBeUndefined()
  })

  it('时间格式错只报格式，不再叠报起点晚于终点', () => {
    const errors = validateWizard({ ...OK, startLocal: '坏值', finishLocal: '2027-01-05T06:00' })
    expect(errors.startLocal).toBe('投产窗口起点格式不正确')
    expect(errors.finishLocal).toBeUndefined()
  })

  it('起点晚于终点报在终点字段上', () => {
    const errors = validateWizard({ ...OK, startLocal: '2027-01-05T06:01' })
    expect(errors.finishLocal).toBe('投产窗口起点不能晚于终点')
    expect(errors.startLocal).toBeUndefined()
  })

  it('起止相等不算反了（零时长窗口由后端业务规则决定）', () => {
    const errors = validateWizard({ ...OK, finishLocal: OK.startLocal })
    expect(errors.finishLocal).toBeUndefined()
  })

  it('toInstantiatePayload 三处文本 trim、时间转 ISO', () => {
    const payload = toInstantiatePayload({
      ...OK,
      newPlanCode: ' CP-2027-001 ',
      newPlanName: ' 2027 年第一次投产 ',
      batchNo: ' B202701 ',
    })
    expect(payload.newPlanCode).toBe('CP-2027-001')
    expect(payload.newPlanName).toBe('2027 年第一次投产')
    expect(payload.batchNo).toBe('B202701')
    expect(payload.start).toBe(new Date('2027-01-04T20:00').toISOString())
    expect(payload.finish).toBe(new Date('2027-01-05T06:00').toISOString())
  })

  it('templateOptionLabel 带版本与规模', () => {
    expect(templateOptionLabel(template())).toBe('标准割接（v3 · 12 个任务 / 9 条依赖）')
  })

  it('describeCreateError：业务码原样展示，网络错误提示结果未知', () => {
    expect(describeCreateError(new ApiError('E20005', '计划编号 CP-1 已存在，请换一个编号', 409, 't')))
      .toBe('计划编号 CP-1 已存在，请换一个编号')
    expect(describeCreateError(new ApiError('E30226', '时间区间起点不能晚于终点（x）', 400, 't')))
      .toBe('时间区间起点不能晚于终点（x）')
    expect(describeCreateError(new ApiError('E30509', '模板骨架解析失败', 400, 't')))
      .toBe('模板骨架解析失败')
    expect(describeCreateError(new ApiError('E10005', 'timeout of 15000ms exceeded', 0, '')))
      .toBe('网络异常：创建结果未知，请先刷新计划列表确认，再决定是否重试')
    expect(describeCreateError(new ApiError('E10005', '服务异常', 500, 't')))
      .toBe('创建计划失败：服务异常')
    expect(describeCreateError(new Error('boom'))).toBe('创建计划失败：boom')
    expect(describeCreateError('坏东西')).toBe('创建计划失败：坏东西')
  })
})
