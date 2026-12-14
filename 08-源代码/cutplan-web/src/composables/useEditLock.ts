import { computed, reactive, readonly } from 'vue'
import { EditLockError } from '@/api/client'
import { acquireLock, fetchLockBatch, fetchLockStatus, releaseLock } from '@/api/lock'

/**
 * 编辑锁的组合式封装（T-S3-10，A-19 / A-20，设计 §8.3）。
 *
 * <p>锁的作用是**别让人白干**，不是保证数据正确：真正防覆盖的是保存时的乐观锁。
 * 所以这里的每条路径都允许失败，失败时只是少了个提示，不能让界面卡住。
 *
 * <p>状态放模块级而不是组件内：树上的行徽标、抽屉里的提示、甘特的行头
 * 看的是同一份锁状态，各存一份会互相矛盾（树上说没人编辑，抽屉说张三在编辑）。
 */

/** 续期间隔：TTL 30s、10s 一续，留出两次失败的余地。 */
export const RENEW_INTERVAL_MS = 10_000
/** 行级提示里剩余秒数低于这个值就不再显示「还剩 N 秒」，避免闪成 0。 */
const MIN_DISPLAY_SECONDS = 1

/** 一条锁的展示态。 */
export interface LockView {
  taskPk: number
  holderName: string
  holderId: string | null
  /** 是否是自己持有的——自己的锁不算冲突，界面上不该提示。 */
  mine: boolean
  remainingSeconds: number
}

const locks = reactive(new Map<number, LockView>())
/** 本会话真正拿到过的锁：只有这些能释放，也只需要给这些续期。 */
const held = new Set<number>()
const timers = new Map<number, ReturnType<typeof setInterval>>()

function stopRenew(taskPk: number): void {
  const timer = timers.get(taskPk)
  if (timer !== undefined) {
    clearInterval(timer)
    timers.delete(taskPk)
  }
}

/**
 * 续期靠「再获取一次」实现：服务端把「自己已持有时再 POST」当成续期，
 * 这样不用多一个接口，也不会出现「续期成功但锁已过期」的空窗。
 */
async function renew(taskPk: number): Promise<boolean> {
  try {
    const result = await acquireLock(taskPk)
    locks.set(taskPk, {
      taskPk,
      holderName: '我',
      holderId: result.ownerId,
      mine: true,
      remainingSeconds: result.ttlSeconds,
    })
    return true
  } catch (e) {
    if (e instanceof EditLockError) {
      // 续期失败说明锁被别人拿走了：停掉定时器并让界面显示新持有人
      stopRenew(taskPk)
      held.delete(taskPk)
      locks.set(taskPk, {
        taskPk,
        holderName: e.holderName,
        holderId: e.holderId,
        mine: false,
        remainingSeconds: Math.max(MIN_DISPLAY_SECONDS, e.remainingSeconds),
      })
      return false
    }
    return false
  }
}

/**
 * 获取编辑锁。
 *
 * <p>成功返回 true；别人持有时返回 false 并把持有人写进共享状态，
 * 由界面渲染行级提示——**不弹窗**（设计 §9.5：锁冲突是「换个任务先做」，
 * 弹窗会打断整个操作流）。
 */
async function acquire(taskPk: number): Promise<boolean> {
  try {
    const result = await acquireLock(taskPk)
    held.add(taskPk)
    locks.set(taskPk, {
      taskPk,
      holderName: '我',
      holderId: result.ownerId,
      mine: true,
      remainingSeconds: result.ttlSeconds,
    })
    stopRenew(taskPk)
    // 定时器不参与 reactivity，放 Map 里就够；页面卸载时统一清
    timers.set(taskPk, setInterval(() => {
      void renew(taskPk)
    }, RENEW_INTERVAL_MS))
    return true
  } catch (e) {
    if (e instanceof EditLockError) {
      locks.set(taskPk, {
        taskPk,
        holderName: e.holderName,
        holderId: e.holderId,
        mine: false,
        remainingSeconds: Math.max(MIN_DISPLAY_SECONDS, e.remainingSeconds),
      })
      return false
    }
    // 服务不可用等：不阻断编辑，乐观锁仍然兜底
    return true
  }
}

/** 释放编辑锁；不是自己持有的就不发请求。 */
async function release(taskPk: number): Promise<void> {
  stopRenew(taskPk)
  if (!held.delete(taskPk)) {
    return
  }
  locks.delete(taskPk)
  try {
    await releaseLock(taskPk)
  } catch {
    // 释放失败只会让锁空转到 TTL 到点，不值得打扰用户
  }
}

/** 刷新某个任务的锁状态（树上渲染徽标时用）。 */
async function refresh(taskPk: number): Promise<void> {
  try {
    const status = await fetchLockStatus(taskPk)
    if (!status.locked) {
      locks.delete(taskPk)
      return
    }
    locks.set(taskPk, {
      taskPk,
      holderName: status.mine ? '我' : (status.holderName ?? '其他用户'),
      holderId: status.holderId ?? null,
      mine: !!status.mine,
      remainingSeconds: MIN_DISPLAY_SECONDS,
    })
  } catch {
    // 状态查询失败不产生任何界面状态：宁可不显示，也不显示过时的「正在编辑」
  }
}

/**
 * 批量刷新一屏任务的锁状态（树行徽标用）。
 *
 * <p>三个细节不能省：
 * <ul>
 *   <li>结果里**没出现**的 pk 要清掉旧徽标——锁 TTL 到了服务端不再返回它，
 *       不清就会一直挂着「张三正在编辑」，比不显示更糟</li>
 *   <li>本会话自己持有的跳过：自己锁的锁不该渲染成冲突</li>
 *   <li>失败时什么都不改：宁可短暂显示旧状态，也不要把满屏徽标抹掉再闪回来</li>
 * </ul>
 */
async function refreshMany(taskPks: number[]): Promise<void> {
  if (taskPks.length === 0) {
    return
  }
  try {
    const rows = await fetchLockBatch(taskPks)
    const shown = new Set(rows.map(row => row.taskPk))
    for (const taskPk of taskPks) {
      if (!shown.has(taskPk) && !held.has(taskPk)) {
        locks.delete(taskPk)
      }
    }
    for (const row of rows) {
      if (held.has(row.taskPk)) {
        continue
      }
      locks.set(row.taskPk, {
        taskPk: row.taskPk,
        holderName: row.mine ? '我' : (row.holderName ?? '其他用户'),
        holderId: row.holderId ?? null,
        mine: !!row.mine,
        remainingSeconds: MIN_DISPLAY_SECONDS,
      })
    }
  } catch {
    // 同 refresh：查询失败不产生界面状态
  }
}

/** 当前任务被谁锁着（自己锁的不算）。 */
function lockedByOther(taskPk: number): LockView | null {
  const view = locks.get(taskPk)
  return view && !view.mine ? view : null
}

function holderNameOf(taskPk: number): string {
  return lockedByOther(taskPk)?.holderName ?? ''
}

/** 释放本会话全部锁（页面卸载时调用）。 */
function releaseAll(): void {
  for (const taskPk of Array.from(held)) {
    void release(taskPk)
  }
}

/** 测试用：清空模块级状态，避免用例之间互相污染。 */
export function resetEditLockState(): void {
  for (const taskPk of Array.from(timers.keys())) {
    stopRenew(taskPk)
  }
  held.clear()
  locks.clear()
}

export function useEditLock() {
  return {
    /** 只读的锁表：key 是任务主键。 */
    locks: readonly(locks),
    /** 已持有锁的任务数（判断「是否还会续期」用）。 */
    heldCount: computed(() => held.size),
    acquire,
    release,
    refresh,
    refreshMany,
    renew,
    lockedByOther,
    holderNameOf,
    releaseAll,
  }
}
