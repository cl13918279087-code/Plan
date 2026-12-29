import { request } from './client'
import { chunkIds, sanitizeIds, toNameMap, type NameMap } from '@/utils/userView'

/**
 * 用户姓名接口（需求 4.15.1，切片 S-39b；对接后端 S-39a2 的 `/api/v1/users`）。
 *
 * <p>三个动作：批量取名、维护页分页列表、改名。没有新建/删除——姓名只由
 * 「请求头透传自动落库」与「维护页改名」两条路进来。
 *
 * <p>取名接口的 `ids` 是**逗号分隔**的一串编号，后端对非法/非正/重复超限一律
 * 报 E10001（整批失败）。所以前端先洗一遍编号（去重、去非正整数）、按 200 个
 * 上限分片，每片各自合并；不洗就把脏编号送上去会让整批人的姓名都取不到。
 */

/** 一条姓名映射（对应后端 `UserController.UserItem`）。 */
export interface UserItem {
  userId: number
  userName: string
  source: string
}

/** 分页响应（对应后端 `UserController.UserPageResponse`）。 */
export interface UserPageVO {
  items: UserItem[]
  total: number
  page: number
  size: number
}

/**
 * 批量取姓名。
 *
 * <p>空/脏编号不发请求直接返回空表（回落 `#编号`）；查不到的编号不出现在结果里。
 * 任一分片失败不吞：返回的错误让调用方决定（检查器面板会静默回落编号）。
 */
export async function fetchUserNames(ids: Array<number | null | undefined>): Promise<NameMap> {
  const clean = sanitizeIds(ids)
  if (clean.length === 0) {
    return {}
  }
  const merged: NameMap = {}
  for (const chunk of chunkIds(clean)) {
    const raw = await request<Record<string, string>>({
      url: '/users/names',
      method: 'GET',
      params: { ids: chunk.join(',') },
    })
    Object.assign(merged, toNameMap(raw))
  }
  return merged
}

/** 维护页分页列表（按编号升序，含来源）。page 从 1 起，size 1..200。 */
export function fetchUsers(page: number, size = 50): Promise<UserPageVO> {
  return request<UserPageVO>({ url: '/users', method: 'GET', params: { page, size } })
}

/**
 * 改名（PUT，整串姓名；后端置 `source='MANUAL'` 并写审计）。
 *
 * <p>操作人由客户端统一请求头 `X-User-Id` 带出，不在请求体里另传一份。
 */
export function renameUser(userId: number, name: string): Promise<UserItem> {
  return request<UserItem>({ url: `/users/${userId}`, method: 'PUT', data: { name } })
}
