import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { RETRY_DELAYS, STALE_MS, useWsStore } from '@/stores/wsStore'

/**
 * 协同刷新客户端（设计 §7.4 / §9.6）。
 *
 * <p>这些用例守的是「不会静默过期」：序号倒退要丢、断线要带 lastSeq 重连、
 * 补不齐要整页重拉。写错的话页面照样能显示，只是显示的是旧数据——最难发现的错。
 */
class FakeSocket {
  static last: FakeSocket | null = null
  url: string
  sent: string[] = []
  onopen: (() => void) | null = null
  onclose: (() => void) | null = null
  onerror: (() => void) | null = null
  onmessage: ((raw: { data: string }) => void) | null = null

  constructor(url: string) {
    this.url = url
    FakeSocket.last = this
  }

  send(text: string): void {
    this.sent.push(text)
  }

  close(): void {
    this.onclose?.()
  }

  /** 模拟服务端下发。 */
  emit(type: string, seq: number, payload: Record<string, unknown> = {}): void {
    this.onmessage?.({ data: JSON.stringify({ type, planId: 1024, seq, payload, ts: '' }) })
  }

  emitRaw(text: string): void {
    this.onmessage?.({ data: text })
  }
}

describe('wsStore', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.useFakeTimers()
    vi.stubGlobal('WebSocket', FakeSocket)
    vi.stubGlobal('location', { protocol: 'http:', host: 'localhost:8080' })
  })

  it('连接地址带计划号与 lastSeq，首次为 0', () => {
    const ws = useWsStore()
    ws.connect(1024)

    expect(FakeSocket.last?.url).toContain('/ws/plan/1024')
    expect(FakeSocket.last?.url).toContain('lastSeq=0')
    expect(ws.status).toBe('CONNECTING')
  })

  it('序号单调：乱序到达的旧事件被丢弃', () => {
    const ws = useWsStore()
    const handler = vi.fn()
    ws.on('TASK_UPDATED', handler)
    ws.connect(1024)
    FakeSocket.last?.onopen?.()

    FakeSocket.last?.emit('TASK_UPDATED', 5)
    FakeSocket.last?.emit('TASK_UPDATED', 3)

    expect(handler).toHaveBeenCalledTimes(1)
    expect(ws.seq).toBe(5)
  })

  it('RESYNC 事件触发整页重拉，并把序号对齐到服务端', () => {
    const ws = useWsStore()
    const resync = vi.fn()
    ws.onResync(resync)
    ws.connect(1024)
    FakeSocket.last?.onopen?.()

    FakeSocket.last?.emit('RESYNC', 900, { lastSeq: 12 })

    expect(resync).toHaveBeenCalledTimes(1)
    expect(ws.seq).toBe(900)
  })

  it('断线按下标退避重连，重连时带上已收到的 seq', () => {
    const ws = useWsStore()
    ws.connect(1024)
    FakeSocket.last?.onopen?.()
    FakeSocket.last?.emit('TASK_UPDATED', 7)

    FakeSocket.last?.onclose?.()
    expect(ws.status).toBe('CLOSED')
    // 第一次退避 = RETRY_DELAYS[0]
    vi.advanceTimersByTime(RETRY_DELAYS[0] - 1)
    expect(FakeSocket.last?.url).toContain('lastSeq=0')
    vi.advanceTimersByTime(1)

    expect(FakeSocket.last?.url).toContain('lastSeq=7')
  })

  it('重连成功后发 RESUME 帧，让服务端补发断线期间的断档', () => {
    const ws = useWsStore()
    ws.connect(1024)
    FakeSocket.last?.onopen?.()
    FakeSocket.last?.emit('TASK_UPDATED', 11)
    FakeSocket.last?.onclose?.()
    vi.advanceTimersByTime(RETRY_DELAYS[0])

    FakeSocket.last?.onopen?.()

    expect(FakeSocket.last?.sent[0]).toBe(JSON.stringify({ type: 'RESUME', lastSeq: 11 }))
  })

  it('断连超过 60 秒视为过期，需整页重拉而不是补发', () => {
    const ws = useWsStore()
    ws.connect(1024)
    FakeSocket.last?.onopen?.()

    expect(ws.shouldResyncOnReconnect(Date.now() + STALE_MS + 1)).toBe(true)
    expect(ws.shouldResyncOnReconnect(Date.now() + 1000)).toBe(false)
  })

  it('脏报文不打断连接状态机', () => {
    const ws = useWsStore()
    const handler = vi.fn()
    ws.on('TASK_UPDATED', handler)
    ws.connect(1024)
    FakeSocket.last?.onopen?.()

    FakeSocket.last?.emitRaw('not-json')
    FakeSocket.last?.emit('TASK_UPDATED', 2)

    expect(handler).toHaveBeenCalledTimes(1)
    expect(ws.status).toBe('OPEN')
  })

  it('close 之后不再重连（离开页面不该继续占连接）', () => {
    const ws = useWsStore()
    ws.connect(1024)
    ws.close()

    vi.advanceTimersByTime(RETRY_DELAYS[RETRY_DELAYS.length - 1])

    expect(FakeSocket.last?.url).toContain('lastSeq=0')
  })
})
