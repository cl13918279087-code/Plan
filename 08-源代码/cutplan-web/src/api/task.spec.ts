import { describe, expect, it } from 'vitest'
import { http } from '@/api/client'
import { fetchTaskGroups } from '@/api/task'

/**
 * 分组小计接口封装（4.17.3，S-44 关闭 G-40b-1）。
 *
 * <p>这层会静默出错的两处：
 * ① 自定义字段维度漏发 `groupFieldKey`（或把别的维度的列键也带上）——后端要么按
 * 参数非法报 E10001、要么当多余参数忽略，前端看到的是「没有分组」而不是「请求发错」；
 * ② `groups` 缺失（旧后端）与 `groups: []`（筛选后无任务）都吞成同一个值，
 * 界面会把「不支持分组」画成「暂无分组」，反之亦然。
 */

function stub(data: unknown): Array<{ url?: string; params?: Record<string, unknown> }> {
  const calls: Array<{ url?: string; params?: Record<string, unknown> }> = []
  http.defaults.adapter = async (config: any) => {
    calls.push({ url: config.url, params: config.params })
    return {
      data: typeof data === 'object' && data !== null && '__envelope' in (data as object)
        ? data
        : { code: '0', message: 'ok', traceId: 't', data },
      status: 200,
      statusText: 'OK',
      headers: {},
      config,
    }
  }
  return calls
}

describe('fetchTaskGroups', () => {
  it('自定义字段维度：下发 trim 后的列键，且只带 groupBy/page/size', async () => {
    const calls = stub({ total: 0, items: [], groups: [] })

    await fetchTaskGroups(1024, 'customField', '  vendor  ')

    expect(calls[0].url).toBe('/plans/1024/tasks')
    expect(calls[0].params).toEqual({
      groupBy: 'customField',
      page: 1,
      size: 1,
      groupFieldKey: 'vendor',
    })
  })

  it('自定义字段维度但列键缺失/空白：仍下发空串，不静默省略该参数', async () => {
    const calls = stub({ total: 0, items: [], groups: [] })

    await fetchTaskGroups(7, 'customField')
    await fetchTaskGroups(7, 'customField', '   ')

    expect(calls[0].params).toHaveProperty('groupFieldKey', '')
    expect(calls[1].params).toHaveProperty('groupFieldKey', '')
  })

  it('非自定义维度即便传了列键也不下发（避免多余参数被后端当非法/忽略）', async () => {
    const calls = stub({ total: 0, items: [], groups: [] })

    await fetchTaskGroups(9, 'stage', 'vendor')
    await fetchTaskGroups(9, 'status')

    expect(calls[0].params).toEqual({ groupBy: 'stage', page: 1, size: 1 })
    expect(calls[1].params).toEqual({ groupBy: 'status', page: 1, size: 1 })
  })

  it('groups 缺失（旧后端）返回 null，groups 为空数组返回 []，两者不混', async () => {
    stub({ total: 2, items: [] })
    expect(await fetchTaskGroups(3, 'owner')).toBeNull()

    stub({ total: 0, items: [], groups: [] })
    expect(await fetchTaskGroups(3, 'owner')).toEqual([])
  })

  it('后端报 E10001（列键为空）原样抛出，不吞成 null 冒充「不支持」', async () => {
    http.defaults.adapter = async (config: any) => ({
      data: { code: 'E10001', message: 'groupFieldKey 不能为空', traceId: 't', data: null },
      status: 200,
      statusText: 'OK',
      headers: {},
      config,
    })

    await expect(fetchTaskGroups(3, 'customField', '')).rejects.toMatchObject({
      code: 'E10001',
      message: 'groupFieldKey 不能为空',
    })
  })
})
