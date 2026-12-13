import axios, { type AxiosInstance, type AxiosRequestConfig } from 'axios'
import type { ApiEnvelope } from '@/types'

/**
 * 统一 HTTP 客户端（T-S3-01，设计 §9.1）。
 *
 * <p>三个拦截器各管一件事：
 * <ul>
 *   <li>请求：带 {@code X-User-Id} 与 {@code X-Trace-Id}（前端生成 traceId，
 *       后端回写同一个值，两端日志能对账）</li>
 *   <li>响应：拆掉统一包装，把 {@code data} 直接交给调用方</li>
 *   <li>错误：把 {@code code} 映射成可分支判断的错误类型——尤其是 409 冲突，
 *       前端要能区分「别人改过同一行」与「参数不合法」，两者的界面完全不同</li>
 * </ul>
 */

/** 基址：设计 §7.1 约定为 /api/v1。 */
export const API_BASE = '/api/v1'

/** 业务异常：后端返回了非 0 的错误码。 */
export class ApiError extends Error {
  readonly code: string
  readonly httpStatus: number
  readonly traceId: string

  constructor(code: string, message: string, httpStatus: number, traceId: string) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.httpStatus = httpStatus
    this.traceId = traceId
  }
}

/**
 * 版本冲突（409）。
 *
 * <p>单独一个类型：冲突不是「失败」，而是「你看到的数据已经不是最新的」，
 * 界面要给出「用我的 / 用他的 / 取消」三种处理，而不是一句错误提示。
 */
export class ConflictError extends ApiError {
  readonly currentVersion?: number

  constructor(code: string, message: string, httpStatus: number, traceId: string,
              currentVersion?: number) {
    super(code, message, httpStatus, traceId)
    this.name = 'ConflictError'
    this.currentVersion = currentVersion
  }
}

/** 请求参数不合法（400）。 */
export class ValidationError extends ApiError {
  constructor(code: string, message: string, httpStatus: number, traceId: string) {
    super(code, message, httpStatus, traceId)
    this.name = 'ValidationError'
  }
}

/** 生成 32 位无横线 traceId（与后端 TraceIdFilter 的格式一致）。 */
function newTraceId(): string {
  const bytes = new Uint8Array(16)
  crypto.getRandomValues(bytes)
  return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('')
}

/** 当前操作人。真实环境由网关注入，这里从会话存储取，便于本地联调。 */
function currentUserId(): string {
  return sessionStorage.getItem('cutplan.userId') ?? '1'
}

export const http: AxiosInstance = axios.create({
  baseURL: API_BASE,
  timeout: 15_000,
  headers: { 'Content-Type': 'application/json' },
})

http.interceptors.request.use((config) => {
  config.headers.set('X-User-Id', currentUserId())
  config.headers.set('X-Trace-Id', newTraceId())
  return config
})

http.interceptors.response.use(
  (response) => {
    const envelope = response.data as ApiEnvelope<unknown>
    // 后端所有接口都走统一包装；不是包装体说明走到了非预期路径，直接原样返回
    if (!envelope || typeof envelope.code !== 'string') {
      return response
    }
    if (envelope.code === '0') {
      return { ...response, data: envelope.data }
    }
    throw new ApiError(envelope.code, envelope.message, response.status, envelope.traceId)
  },
  (error) => {
    const response = error?.response
    if (!response) {
      // 网络层错误：没有响应就没有后端错误码
      return Promise.reject(new ApiError('E10005', error?.message ?? '网络异常', 0, ''))
    }
    const envelope = response.data as ApiEnvelope<unknown> | undefined
    const code = envelope?.code ?? 'E10005'
    const message = envelope?.message ?? '服务异常'
    const traceId = envelope?.traceId ?? ''
    if (response.status === 409) {
      const data = envelope?.data as { currentVersion?: number } | undefined
      return Promise.reject(new ConflictError(code, message, response.status, traceId,
        data?.currentVersion))
    }
    if (response.status === 400) {
      return Promise.reject(new ValidationError(code, message, response.status, traceId))
    }
    return Promise.reject(new ApiError(code, message, response.status, traceId))
  },
)

/**
 * 发请求并取回 {@code data}。
 *
 * <p>拦截器已经把包装拆掉了，这里再取一次 {@code data} 是因为 axios 的
 * 响应拦截器返回的是「改写过的 response」，类型上仍是 AxiosResponse。
 */
export async function request<T>(config: AxiosRequestConfig): Promise<T> {
  const response = await http.request<unknown>(config)
  return response.data as T
}
