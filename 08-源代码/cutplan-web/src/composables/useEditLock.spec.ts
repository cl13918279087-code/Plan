import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { EditLockError } from '@/api/client'
import { RENEW_INTERVAL_MS, resetEditLockState, useEditLock } from '@/composables/useEditLock'

/**
 * 编辑锁组合式（T-S3-10，设计 §8.3）。
 *
 * <p>锁是体验优化，所以每条失败路径都要单独确认「界面没被卡住」：
 * 服务挂了、锁被别人抢走、续期失败——这些情况下编辑必须照常进行，
 * 真正兜底的是保存时的乐观锁。
 */

const mockAcquire = vi.fn()
const mockRelease = vi.fn()
const mockStatus = vi.fn()
const mockBatch = vi.fn()

vi.mock('@/api/lock', () => ({
  acquireLock: (...args: unknown[]) => mockAcquire(...args),
  releaseLock: (...args: unknown[]) => mockRelease(...args),
  fetchLockStatus: (...args: unknown[]) => mockStatus(...args),
  fetchLockBatch: (...args: unknown[]) => mockBatch(...args),
}))

function held(over: Partial<{ ownerId: string; ttlSeconds: number }> = {}) {
  return {
    taskPk: 1000,
    ownerId: '1',
    expiresAt: '2026-12-20T00:00:30Z',
    ttlSeconds: 30,
    ...over,
  }
}

function conflictOf(name = '张三', seconds = 12) {
  return new EditLockError('E30221', `${name} 正在编辑该任务`, 409, '',
    { holderName: name, holderId: '1002', remainingSeconds: seconds })
}

describe('useEditLock', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.clearAllMocks()
    resetEditLockState()
    mockRelease.mockResolvedValue({ taskPk: 1000, released: true })
  })

  afterEach(() => {
    resetEditLockState()
    vi.useRealTimers()
  })

  it('拿到锁后标记为自己的，且不算「别人在编辑」', async () => {
    mockAcquire.mockResolvedValue(held())
    const lock = useEditLock()

    await expect(lock.acquire(1000)).resolves.toBe(true)

    expect(lock.lockedByOther(1000)).toBeNull()
    expect(lock.locks.get(1000)?.mine).toBe(true)
  })

  it('别人持有时返回 false，并把持有人写进共享锁表（供行级提示用）', async () => {
    mockAcquire.mockRejectedValue(conflictOf())
    const lock = useEditLock()

    await expect(lock.acquire(1000)).resolves.toBe(false)

    expect(lock.lockedByOther(1000)?.holderName).toBe('张三')
    expect(lock.holderNameOf(1000)).toBe('张三')
  })

  it('服务不可用等非锁冲突错误不阻断编辑', async () => {
    mockAcquire.mockRejectedValue(new Error('network down'))
    const lock = useEditLock()

    await expect(lock.acquire(1000)).resolves.toBe(true)
    expect(lock.lockedByOther(1000)).toBeNull()
  })

  it('持锁后按固定间隔自动续期（不改接口，重复 acquire 即续期）', async () => {
    mockAcquire.mockResolvedValue(held())
    const lock = useEditLock()
    await lock.acquire(1000)
    expect(mockAcquire).toHaveBeenCalledTimes(1)

    await vi.advanceTimersByTimeAsync(RENEW_INTERVAL_MS)
    expect(mockAcquire).toHaveBeenCalledTimes(2)

    await vi.advanceTimersByTimeAsync(RENEW_INTERVAL_MS)
    expect(mockAcquire).toHaveBeenCalledTimes(3)
  })

  it('续期时发现锁已被别人拿走：停掉续期，并把持有人显示出来', async () => {
    mockAcquire.mockResolvedValueOnce(held())
    const lock = useEditLock()
    await lock.acquire(1000)

    mockAcquire.mockRejectedValueOnce(conflictOf('李四', 8))
    await vi.advanceTimersByTimeAsync(RENEW_INTERVAL_MS)

    expect(lock.lockedByOther(1000)?.holderName).toBe('李四')
    // 已不再持有：再推进一个周期也不该再发续期请求
    const calls = mockAcquire.mock.calls.length
    await vi.advanceTimersByTimeAsync(RENEW_INTERVAL_MS)
    expect(mockAcquire.mock.calls.length).toBe(calls)
  })

  it('释放只对真正持有过的锁发请求，重复释放不再打扰后端', async () => {
    mockAcquire.mockResolvedValue(held())
    const lock = useEditLock()
    await lock.acquire(1000)

    await lock.release(1000)
    await lock.release(1000)

    expect(mockRelease).toHaveBeenCalledTimes(1)
    expect(lock.locks.get(1000)).toBeUndefined()
  })

  it('释放失败不影响界面状态（锁最多空转到 TTL 到点）', async () => {
    mockAcquire.mockResolvedValue(held())
    mockRelease.mockRejectedValue(new Error('boom'))
    const lock = useEditLock()
    await lock.acquire(1000)

    await expect(lock.release(1000)).resolves.toBeUndefined()
    expect(lock.locks.get(1000)).toBeUndefined()
  })

  it('状态查询：未锁时不显示徽标，自己锁的也不显示', async () => {
    const lock = useEditLock()

    mockStatus.mockResolvedValueOnce({ taskPk: 1000, locked: false })
    await lock.refresh(1000)
    expect(lock.lockedByOther(1000)).toBeNull()

    mockStatus.mockResolvedValueOnce({
      taskPk: 1000, locked: true, holderName: '我', mine: true,
    })
    await lock.refresh(1000)
    expect(lock.lockedByOther(1000)).toBeNull()

    mockStatus.mockResolvedValueOnce({
      taskPk: 1000, locked: true, holderName: '王五', holderId: '1009', mine: false,
    })
    await lock.refresh(1000)
    expect(lock.lockedByOther(1000)?.holderName).toBe('王五')
  })

  it('卸载时释放本会话全部锁', async () => {
    mockAcquire.mockResolvedValue(held())
    const lock = useEditLock()
    await lock.acquire(1000)
    await lock.acquire(1001)

    lock.releaseAll()
    await Promise.resolve()

    expect(mockRelease).toHaveBeenCalledWith(1000)
    expect(mockRelease).toHaveBeenCalledWith(1001)
  })

  it('批量刷新：只写回被占用的行，未返回的旧徽标要被清掉', async () => {
    const lock = useEditLock()
    // 先让 1000 有一枚旧徽标（曾经被别人锁过）
    mockStatus.mockResolvedValueOnce({
      taskPk: 1000, locked: true, holderName: '张三', holderId: '1002', mine: false,
    })
    await lock.refresh(1000)
    expect(lock.lockedByOther(1000)?.holderName).toBe('张三')

    // 这一轮批量只回了 1001：1000 的锁已经过期，徽标必须消失
    mockBatch.mockResolvedValueOnce([
      { taskPk: 1001, holderName: '李四', holderId: '1003', mine: false },
    ])
    await lock.refreshMany([1000, 1001])

    expect(mockBatch).toHaveBeenCalledWith([1000, 1001])
    expect(lock.lockedByOther(1000)).toBeNull()
    expect(lock.lockedByOther(1001)?.holderName).toBe('李四')
  })

  it('批量刷新：自己持有的锁不渲染成冲突', async () => {
    mockAcquire.mockResolvedValue(held())
    const lock = useEditLock()
    await lock.acquire(1000)

    mockBatch.mockResolvedValueOnce([
      { taskPk: 1000, holderName: '我', holderId: '1', mine: true },
    ])
    await lock.refreshMany([1000])

    expect(lock.lockedByOther(1000)).toBeNull()
  })
})
