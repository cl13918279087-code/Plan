import axios, { type AxiosInstance, type AxiosRequestConfig } from 'axios'
import type {
  ApiEnvelope,
  EditLockConflictPayload,
  TaskConflictPayload,
} from '@/types'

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
  /** 后端附带的结构化载荷（冲突上下文、冲突字段等）。 */
  readonly data?: unknown

  constructor(code: string, message: string, httpStatus: number, traceId: string,
              data?: unknown) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.httpStatus = httpStatus
    this.traceId = traceId
    this.data = data
  }
}

/**
 * 版本冲突（409 / E30220）：别人改过同一行。
 *
 * <p>冲突不是「失败」，而是「你看到的数据已经不是最新的」，界面要给出
 * 「用我的 / 用他的 / 取消」三种处理（设计 §9.5），而不是一句错误提示。
 * 载荷里带服务端当前快照，三列对比表直接用它渲染。
 */
export class ConflictError extends ApiError {
  constructor(code: string, message: string, httpStatus: number, traceId: string,
              data?: unknown) {
    super(code, message, httpStatus, traceId, data)
    this.name = 'ConflictError'
  }

  /** 兼容旧调用点：服务端当前版本（无载荷时为 undefined）。 */
  get currentVersion(): number | undefined {
    return (this.data as TaskConflictPayload | undefined)?.currentVersion
  }
}

/** 版本冲突（E30220）：带完整冲突载荷。 */
export class VersionConflictError extends ConflictError {
  readonly conflict: TaskConflictPayload

  constructor(code: string, message: string, httpStatus: number, traceId: string,
              conflict: TaskConflictPayload) {
    super(code, message, httpStatus, traceId, conflict)
    this.name = 'VersionConflictError'
    this.conflict = conflict
  }
}

/**
 * 编辑锁冲突（E30221）：别人正在编辑。
 *
 * <p>与版本冲突分开：这里的正确反应是「别进入编辑态」并给出行级提示，
 * 而不是让用户选值——两人还没产生分叉，先到先得就够了（设计 §8.3）。
 */
export class EditLockError extends ConflictError {
  readonly holderName: string
  readonly holderId: string | null
  readonly remainingSeconds: number

  constructor(code: string, message: string, httpStatus: number, traceId: string,
              payload: EditLockConflictPayload) {
    super(code, message, httpStatus, traceId, payload)
    this.name = 'EditLockError'
    this.holderName = payload.holderName
    this.holderId = payload.holderId
    this.remainingSeconds = payload.remainingSeconds
  }
}

/** 约束冲突（E30413）：时间锁定、里程碑、日历越界等业务规则不让改。 */
export class ConstraintConflictError extends ConflictError {
  constructor(code: string, message: string, httpStatus: number, traceId: string,
              data?: unknown) {
    super(code, message, httpStatus, traceId, data)
    this.name = 'ConstraintConflictError'
  }
}

/**
 * 预览令牌失效（E30410，HTTP 410）。
 *
 * <p>不是用户错误：预览期间计划被改了，正确反应是「静默重算一次」并提示一句，
 * 所以单独一个类型，让界面能自动重跑而不弹错误框。
 */
export class PreviewExpiredError extends ApiError {
  constructor(code: string, message: string, httpStatus: number, traceId: string,
              data?: unknown) {
    super(code, message, httpStatus, traceId, data)
    this.name = 'PreviewExpiredError'
  }
}

/** 请求参数不合法（400）。 */
export class ValidationError extends ApiError {
  constructor(code: string, message: string, httpStatus: number, traceId: string,
              data?: unknown) {
    super(code, message, httpStatus, traceId, data)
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

/**
 * 按错误码造对应的错误实例。
 *
 * <p>先看 code 再看 HTTP 状态：409 有三种（版本、编辑锁、约束），
 * 只看状态码会把它们当成同一件事，界面就无法分别处理。
 */
export function toApiError(code: string, message: string, httpStatus: number,
                           traceId: string, data: unknown): ApiError {
  switch (code) {
    case 'E30220':
      // 没有载荷就不冒充 VersionConflictError：宁可是普通冲突，不能让界面以为
      // 手上有服务端快照，渲染出一张空的三列表
      if (data && typeof data === 'object' && 'current' in data) {
        return new VersionConflictError(code, message, httpStatus, traceId,
          data as TaskConflictPayload)
      }
      return new ConflictError(code, message, httpStatus, traceId, data)
    case 'E30221': {
      const payload = (data ?? {
        holderName: '其他用户',
        holderId: null,
        remainingSeconds: 0,
      }) as EditLockConflictPayload
      return new EditLockError(code, message, httpStatus, traceId, payload)
    }
    case 'E30413':
      return new ConstraintConflictError(code, message, httpStatus, traceId, data)
    case 'E30410':
      return new PreviewExpiredError(code, message, httpStatus, traceId, data)
    default:
      if (httpStatus === 400) {
        return new ValidationError(code, message, httpStatus, traceId, data)
      }
      if (httpStatus === 409) {
        return new ConflictError(code, message, httpStatus, traceId, data)
      }
      return new ApiError(code, message, httpStatus, traceId, data)
  }
}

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
    throw toApiError(envelope.code, envelope.message, response.status,
      envelope.traceId, envelope.data)
  },
  (error) => {
    const response = error?.response
    if (!response) {
      // 网络层错误：没有响应就没有后端错误码
      return Promise.reject(new ApiError('E10005', error?.message ?? '网络异常', 0, ''))
    }
    const envelope = response.data as ApiEnvelope<unknown> | undefined
    return Promise.reject(toApiError(
      envelope?.code ?? 'E10005',
      envelope?.message ?? '服务异常',
      response.status,
      envelope?.traceId ?? '',
      envelope?.data,
    ))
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
