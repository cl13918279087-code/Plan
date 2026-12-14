import { request } from './client'
import type { EditLockVO, LockBatchRowVO, LockStatusVO, ReleaseLockVO } from '@/types'

/**
 * 编辑锁接口封装（A-19 / A-20，设计 §8.3）。
 *
 * <p>锁是「体验优化」：拿到锁只说明此刻没人正在编辑，拿不到也不代表数据不一致。
 * 真正防覆盖的是保存时的乐观锁（E30220），所以这里的失败都用 409 表达，
 * 由界面转成「张三正在编辑」的行级提示，而不是错误弹窗。
 */

/** A-19：获取编辑锁。已被他人持有时抛 {@code EditLockError}。 */
export function acquireLock(taskPk: number): Promise<EditLockVO> {
  return request<EditLockVO>({ url: `/tasks/${taskPk}/lock`, method: 'POST' })
}

/** A-20：释放编辑锁。别人持有时不报错，返回 released=false。 */
export function releaseLock(taskPk: number): Promise<ReleaseLockVO> {
  return request<ReleaseLockVO>({ url: `/tasks/${taskPk}/lock`, method: 'DELETE' })
}

/** 锁状态：树上一排任务一次问一个，用于渲染行级「正在编辑」徽标。 */
export function fetchLockStatus(taskPk: number): Promise<LockStatusVO> {
  return request<LockStatusVO>({ url: `/tasks/${taskPk}/lock`, method: 'GET' })
}

/**
 * 批量锁状态：只要被占用的行。
 *
 * <p>为什么不用 {@code fetchLockStatus} 循环：树一屏几十行，10s 轮一次就是
 * 每秒几次请求，网络与后端白白浪费；批量接口一个请求就能拿到全屏状态。
 * 只回被占用的行，所以「没锁」= 不在结果里，前端据此清掉旧徽标。
 */
export function fetchLockBatch(taskPks: number[]): Promise<LockBatchRowVO[]> {
  if (taskPks.length === 0) {
    return Promise.resolve([])
  }
  return request<LockBatchRowVO[]>({
    url: '/tasks/locks',
    method: 'GET',
    params: { taskPks: taskPks.join(',') },
  })
}
