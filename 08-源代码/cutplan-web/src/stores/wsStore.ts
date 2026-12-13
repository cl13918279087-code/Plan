import { defineStore } from 'pinia'
import { ref } from 'vue'

/**
 * WebSocket 连接状态（设计 §7.4 / §9.1）。
 *
 * <p>存三件事：连接状态、服务端事件序号 {@code seq}、订阅的处理器。
 *
 * <p>{@code seq} 单调递增是协同刷新正确性的关键：服务端每条事件带一个序号，
 * 前端只接受比当前更大的序号。乱序到达的旧事件直接丢弃——
 * 甘特上出现「任务跳回旧时间」比晚刷新半秒严重得多。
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

export const useWsStore = defineStore('ws', () => {
  const status = ref<WsStatus>('IDLE')
  /** 已接收的最大事件序号。 */
  const seq = ref(0)
  /** 当前订阅的处理函数。 */
  const handlers = new Map<string, (event: WsEvent) => void>()
  let socket: WebSocket | null = null
  let retryCount = 0
  let retryTimer: number | null = null

  /** 订阅某类事件。 */
  function on(type: string, handler: (event: WsEvent) => void): void {
    handlers.set(type, handler)
  }

  /** 断开并清理。 */
  function close(): void {
    if (retryTimer !== null) {
      window.clearTimeout(retryTimer)
      retryTimer = null
    }
    socket?.close()
    socket = null
    status.value = 'CLOSED'
  }

  /** 连接。断线按退避重连（1s/2s/4s/8s…最多 30s）。 */
  function connect(planId: number): void {
    const protocol = location.protocol === 'https:' ? 'wss' : 'ws'
    const url = `${protocol}://${location.host}/ws/plan/${planId}`
    status.value = 'CONNECTING'
    socket = new WebSocket(url)
    socket.onopen = () => {
      status.value = 'OPEN'
      retryCount = 0
    }
    socket.onclose = () => {
      status.value = 'CLOSED'
      scheduleRetry(planId)
    }
    socket.onmessage = (raw) => {
      const event = JSON.parse(raw.data as string) as WsEvent
      // 序号必须单调：乱序到达的旧事件直接丢
      if (event.seq <= seq.value) {
        return
      }
      seq.value = event.seq
      handlers.get(event.type)?.(event)
    }
  }

  function scheduleRetry(planId: number): void {
    const delay = Math.min(30_000, 1000 * 2 ** retryCount)
    retryCount += 1
    retryTimer = window.setTimeout(() => connect(planId), delay)
  }

  return { status, seq, on, connect, close }
})
