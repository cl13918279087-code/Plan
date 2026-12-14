import { describe, expect, it } from 'vitest'
import {
  ApiError,
  ConflictError,
  ConstraintConflictError,
  EditLockError,
  PreviewExpiredError,
  ValidationError,
  VersionConflictError,
  toApiError,
} from '@/api/client'
import type { TaskConflictPayload } from '@/types'

/**
 * 错误映射（T-S3-10 验收：三类冲突必须能分别处理）。
 *
 * <p>为什么值得单独测：映射错了不会报错，只会让界面用错的处理方式——
 * 编辑锁冲突弹出三列选值框、预览过期弹出红色错误，功能「看着能用」但流程是错的。
 */

const payload: TaskConflictPayload = {
  baseVersion: 3,
  currentVersion: 9,
  current: {
    taskPk: 1000, taskId: '100001', wbsCode: '1', name: '他改的',
    planStart: null, planFinish: null, durationMinutes: 60,
    ownerId: null, stageId: null, systemId: null, timeLocked: false,
    status: 'NOT_STARTED', progress: 0,
  },
}

describe('toApiError', () => {
  it('E30220 带载荷时是 VersionConflictError，且能取到服务端快照', () => {
    const err = toApiError('E30220', '已被他人修改', 409, 't', payload)

    expect(err).toBeInstanceOf(VersionConflictError)
    expect(err).toBeInstanceOf(ConflictError)
    const conflict = err as VersionConflictError
    expect(conflict.conflict.currentVersion).toBe(9)
    expect(conflict.currentVersion).toBe(9)
  })

  it('E30220 没有载荷时退回普通冲突（不能假装手上有快照）', () => {
    const err = toApiError('E30220', '已被他人修改', 409, 't', null)

    expect(err).toBeInstanceOf(ConflictError)
    expect(err).not.toBeInstanceOf(VersionConflictError)
  })

  it('E30221 是 EditLockError，带持有人与剩余秒数', () => {
    const err = toApiError('E30221', '张三 正在编辑该任务', 409, 't',
      { holderName: '张三', holderId: '1002', remainingSeconds: 12 })

    expect(err).toBeInstanceOf(EditLockError)
    const lock = err as EditLockError
    expect(lock.holderName).toBe('张三')
    expect(lock.remainingSeconds).toBe(12)
  })

  it('E30413 是约束冲突，与版本冲突区分开', () => {
    const err = toApiError('E30413', '时间已锁定', 409, 't', null)

    expect(err).toBeInstanceOf(ConstraintConflictError)
    expect(err).not.toBeInstanceOf(VersionConflictError)
  })

  it('E30410 是预览过期（410），不是普通冲突', () => {
    const err = toApiError('E30410', '预览已失效', 410, 't', null)

    expect(err).toBeInstanceOf(PreviewExpiredError)
    expect(err).not.toBeInstanceOf(ConflictError)
    expect(err.httpStatus).toBe(410)
  })

  it('未知码按 HTTP 状态兜底：400 参数不合法、409 普通冲突、其余通用异常', () => {
    expect(toApiError('E30101', '参数有误', 400, 't', null)).toBeInstanceOf(ValidationError)
    expect(toApiError('E39999', '冲突', 409, 't', null)).toBeInstanceOf(ConflictError)
    expect(toApiError('E50000', '服务异常', 500, 't', null)).toBeInstanceOf(ApiError)
  })

  it('载荷挂在 data 上，调用方不解析 message 也能拿到结构化信息', () => {
    const err = toApiError('E30220', '已被他人修改', 409, 't9', payload)

    expect(err.data).toBe(payload)
    expect(err.traceId).toBe('t9')
  })
})
