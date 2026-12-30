import { describe, expect, it } from 'vitest'
import { importColumnLabel } from '@/utils/importView'

/**
 * 导入列名映射（切片 S-71）。
 *
 * <p>中文名必须与后端 `ImportHeaders.displayLabel` 的首个别名逐字一致：
 * 同一张错误表里「缺失表头」已经是中文（后端出），「列」这一格不能是内部键。
 */

describe('importColumnLabel', () => {
  it('后端会产出的五个字段键都给中文', () => {
    expect(importColumnLabel('task_id')).toBe('编号')
    expect(importColumnLabel('parent_task_id')).toBe('父任务编号')
    expect(importColumnLabel('plan_start')).toBe('计划开始')
    expect(importColumnLabel('duration_minutes')).toBe('工期')
    expect(importColumnLabel('row')).toBe('整行')
  })

  it('与后端 displayLabel 同名的其余字段也对齐', () => {
    expect(importColumnLabel('name')).toBe('名称')
    expect(importColumnLabel('wbs_code')).toBe('WBS')
    expect(importColumnLabel('plan_finish')).toBe('计划结束')
    expect(importColumnLabel('progress')).toBe('进度')
    expect(importColumnLabel('is_milestone')).toBe('是否里程碑')
    expect(importColumnLabel('time_locked')).toBe('锁定时间')
  })

  it('未知键原样返回，不猜成某个已知列', () => {
    expect(importColumnLabel('custom_field_a')).toBe('custom_field_a')
  })

  it('空值与纯空白给「—」，不出 undefined', () => {
    expect(importColumnLabel('')).toBe('—')
    expect(importColumnLabel('   ')).toBe('—')
    expect(importColumnLabel(null)).toBe('—')
    expect(importColumnLabel(undefined)).toBe('—')
  })
})