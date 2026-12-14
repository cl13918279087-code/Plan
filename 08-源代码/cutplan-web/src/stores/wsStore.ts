import { defineStore } from 'pinia'
import { ref } from 'vue'

/**
 * WebSocket 协同刷新（设计 §7.4 / §9.6）。
 *
 * <p>存四件事：连接状态、已接收的最大事件序号 {@code seq}、事件订阅、补不齐时的整页重拉回调。
 *
 * <p>{@code seq} 单调递增是协同刷新正确性的关键：服务端每条事件带一个序号，
 * 前端只接受比当前更大的序号。乱序到达的旧事件直接丢弃——
 * 甘特上出现「任务跳回旧时间」比晚刷新半秒严重得多。
 *
 * <p>重连不是「无脑重连」：带上 {@code lastSeq} 让服务端补发断线期间的事件。
 * 服务端缓冲只有 500 条，补不齐会下发 {@code RESYNC}，此时才整页重拉——
 * 整页重拉会丢掉用户当前的滚动位置和正在拖拽的现场，能不用就不用。
 */

/** 连接状态。 */
export type WsStatus = 'IDLE' | 'CONNECTING' | 'OPEN' | 'CLOSED'

/** 服务端事件。 */
export interface WsEvent {
  type: string
  planId: number
  seq: number
  payload: Record<string, unknown>
  ts: string
}

/** 断线重连退避（设计 §9.6 第 2 条：1s/2s/5s/10s/30s 后封顶）。 */
export const RETRY_DELAYS = [1000, 2000, 5000, 10000, 30000]

/** 断连超过这个时长，即使服务端还能补发也整页重拉：用户已经离开太久，现场没有保留价值。 */
export const STALE_MS = 60_000

export const useWsStore = defineStore('ws', () => {
  const status = ref<WsStatus>('IDLE')
  /** 已接收的最大事件序号。 */
  const seq = ref(0)
  /** 最近一次收到事件/连接建立的时刻（毫秒），用来判断断连时长。 */
  const lastSeenAt = ref(0)

  const handlers = new Map<string, (event: WsEvent) => void>()
  /** 补不齐或断连过久时的整页重拉回调，由视图注册。 */
  let resyncHandler: (() => void) | null = null

  let socket: WebSocket | null = null
  let retryCount = 0
  let retryTimer: number | null = null
  let currentPlanId: number | null = null

  /** 订阅某类事件（同类型后注册的覆盖先注册的，事件只有一个消费者）。 */
  function on(type: string, handler: (event: WsEvent) => void): void {
    handlers.set(type, handler)
  }

  /** 注册整页重拉回调。 */
  function onResync(handler: () => void): void {
    resyncHandler = handler
  }

  /** 断开并清理；不再自动重连。 */
  function close(): void {
    if (retryTimer !== null) {
      window.clearTimeout(retryTimer)
      retryTimer = null
    }
    currentPlanId = null
    socket?.close()
    socket = null
    status.value = 'CLOSED'
  }

  /** 连接。首次连接带 lastSeq=0（只订阅未来事件）。 */
  function connect(planId: number): void {
    currentPlanId = planId
    const protocol = location.protocol === 'https:' ? 'wss' : 'ws'
    const url = `${protocol}://${location.host}/ws/plan/${planId}?lastSeq=${seq.value}`
    status.value = 'CONNECTING'
    const ws = new WebSocket(url)
    socket = ws

    ws.onopen = () => {
      status.value = 'OPEN'
      retryCount = 0
      lastSeenAt.value = Date.now()
      // 浏览器无法在握手时带自定义头，lastSeq 已拼进 URL；这条帧是兜底：
      // 某些代理会丢掉查询串，多一条 RESUME 不会有副作用（服务端按 seq 去重）
      if (seq.value > 0) {
        ws.send(JSON.stringify({ type: 'RESUME', lastSeq: seq.value }))
      }
    }

    ws.onclose = () => {
      status.value = 'CLOSED'
      if (currentPlanId !== null) {
        scheduleRetry()
      }
    }

    ws.onerror = () => {
      // 错误之后必然 onclose，重连统一在 onclose 处理，避免重复排程
      status.value = 'CLOSED'
    }

    ws.onmessage = (raw) => handleMessage(raw.data as string, planId)
  }

  /** 处理一条下行报文。 */
  function handleMessage(text: string, planId: number): void {
    let event: WsEvent
    try {
      event = JSON.parse(text) as WsEvent
    } catch {
      // 服务端理论上只发 JSON；解析不了就丢，不能让一条脏报文打断连接状态机
      return
    }
    lastSeenAt.value = Date.now()

    if (event.type === 'RESYNC') {
      // 断档补不齐：服务端已经表示「你落后的太多」，这里只负责把号对齐并重拉
      seq.value = Math.max(seq.value, event.seq ?? 0)
      resyncHandler?.()
      return
    }
    // 序号必须单调：乱序到达的旧事件直接丢
    if (typeof event.seq === 'number' && event.seq <= seq.value) {
      return
    }
    if (typeof event.seq === 'number') {
      seq.value = event.seq
    }
    handlers.get(event.type)?.(event)
    handlers.get('*')?.(event)
    void planId
  }

  function scheduleRetry(): void {
    const delay = RETRY_DELAYS[Math.min(retryCount, RETRY_DELAYS.length - 1)]
    retryCount += 1
    retryTimer = window.setTimeout(() => {
      retryTimer = null
      if (currentPlanId !== null) {
        connect(currentPlanId)
      }
    }, delay)
  }

  /** 重连前判断：断连超过 STALE_MS 就不指望补发，先整页重拉再连。 */
  function shouldResyncOnReconnect(now = Date.now()): boolean {
    return lastSeenAt.value > 0 && now - lastSeenAt.value > STALE_MS
  }

  /** 测试用：重置内部计数，避免用例之间互相影响。 */
  function reset(): void {
    close()
    seq.value = 0
    lastSeenAt.value = 0
    retryCount = 0
    handlers.clear()
    resyncHandler = null
    status.value = 'IDLE'
  }

  return {
    status,
    seq,
    lastSeenAt,
    on,
    onResync,
    connect,
    close,
    shouldResyncOnReconnect,
    reset
  }
})
