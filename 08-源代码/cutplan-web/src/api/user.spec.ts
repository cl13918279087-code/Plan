import { describe, expect, it } from 'vitest'
import { http } from '@/api/client'
import { fetchUserNames, fetchUsers, renameUser } from '@/api/user'

/**
 * 用户姓名接口封装（4.15.1，S-39b）。
 *
 * <p>两个真风险：ids 是逗号串且服务端对**任一脏编号**整批报 E10001——前端必须
 * 先洗再发，并且超过 200 个要分片（不分片会让第 201 个人之后全部取不到姓名）；
 * 空编号清单不能发请求（真发出去服务端返空表，白跑一趟）。
 */

interface Call {
  url?: string
  method?: string
  params?: Record<string, unknown>
  data?: unknown
}

function stub(responses: unknown[]): Call[] {
  const calls: Call[] = []
  let i = 0
  http.defaults.adapter = async (config: any) => {
    calls.push({ url: config.url, method: config.method, params: config.params, data: config.data })
    const body = responses[Math.min(i, responses.length - 1)]
    i += 1
    return { data: body, status: 200, statusText: 'OK', headers: {}, config }
  }
  return calls
}

describe('fetchUserNames', () => {
  it('洗掉脏编号后按逗号串发送，取回的姓名合成为数字键映射', async () => {
    const calls = stub([{ '5001': '张三', '5002': '李四' }])

    const names = await fetchUserNames([5001, null, 5002, 5001, -1])

    expect(calls).toHaveLength(1)
    expect(calls[0].url).toBe('/users/names')
    expect(calls[0].params).toEqual({ ids: '5001,5002' })
    expect(names).toEqual({ 5001: '张三', 5002: '李四' })
  })

  it('全是脏编号不发请求，直接空表（界面回落 #编号）', async () => {
    const calls = stub([{}])

    expect(await fetchUserNames([null, undefined, 0, -2])).toEqual({})
    expect(calls).toHaveLength(0)
  })

  it('超过 200 个编号分两次请求，结果合并', async () => {
    const calls = stub([{ '1': '甲' }, { '201': '乙' }])
    const ids = Array.from({ length: 201 }, (_, i) => i + 1)

    const names = await fetchUserNames(ids)

    expect(calls).toHaveLength(2)
    expect(String(calls[0].params?.ids).split(',')).toHaveLength(200)
    expect(calls[1].params).toEqual({ ids: '201' })
    expect(names).toEqual({ 1: '甲', 201: '乙' })
  })

  it('空白姓名不塞进映射（否则界面显出一段空气）', async () => {
    stub([{ '5001': '  ', '5002': '王五' }])

    expect(await fetchUserNames([5001, 5002])).toEqual({ 5002: '王五' })
  })
})

describe('fetchUsers / renameUser', () => {
  it('列表带 page/size 参数', async () => {
    const page = { items: [], total: 0, page: 2, size: 50 }
    const calls = stub([page])

    expect(await fetchUsers(2, 50)).toEqual(page)
    expect(calls[0].url).toBe('/users')
    expect(calls[0].params).toEqual({ page: 2, size: 50 })
  })

  it('改名走 PUT，路径带编号、体里只有姓名', async () => {
    const saved = { userId: 5001, userName: '张三', source: 'MANUAL' }
    const calls = stub([saved])

    expect(await renameUser(5001, '张三')).toEqual(saved)
    expect(calls[0].method).toBe('put')
    expect(calls[0].url).toBe('/users/5001')
    // 适配器看到的是 axios 已序列化的字符串
    expect(JSON.parse(String(calls[0].data))).toEqual({ name: '张三' })
  })
})