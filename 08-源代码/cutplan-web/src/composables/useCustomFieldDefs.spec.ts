import { describe, expect, it, vi } from 'vitest'
import { useCustomFieldDefs } from '@/composables/useCustomFieldDefs'
import type { CustomFieldVO } from '@/api/customField'

const mockFetch = vi.fn()

vi.mock('@/api/customField', () => ({
  fetchCustomFields: (...args: unknown[]) => mockFetch(...args),
}))

const field = (id: number, key: string): CustomFieldVO =>
  ({ id, fieldKey: key, fieldName: key, fieldType: 'TEXT', required: false, sortNo: id }) as unknown as CustomFieldVO

/**
 * 列定义取数的三条口径（S-36d）：
 * <ol>
 *   <li>字段面板新建/删除后再取一次，下拉跟着变（否则删了列还能选，选中筛出空表）</li>
 *   <li>取数失败不抛、清空表（退回手填，不保留可能已被删掉的列键）</li>
 *   <li>晚到的响应不覆盖后发的结果（面板连点会连发多次）</li>
 * </ol>
 */
describe('自定义字段定义取数', () => {
  it('首次取到定义；面板改动后再取一次并覆盖为新定义', async () => {
    mockFetch.mockResolvedValueOnce([field(1, 'level'), field(2, 'owner_org')])
    const state = useCustomFieldDefs()
    await state.load(9)
    expect(mockFetch).toHaveBeenCalledWith(9)
    expect(state.fields.value.map((f) => f.fieldKey)).toEqual(['level', 'owner_org'])

    // 面板里删掉了 owner_org
    mockFetch.mockResolvedValueOnce([field(1, 'level')])
    await state.load(9)
    expect(state.fields.value.map((f) => f.fieldKey)).toEqual(['level'])
  })

  it('取数失败不抛：清空表并清掉旧定义，退回手填', async () => {
    mockFetch.mockResolvedValueOnce([field(1, 'level')])
    const state = useCustomFieldDefs()
    await state.load(9)
    mockFetch.mockRejectedValueOnce(new Error('boom'))
    await expect(state.load(9)).resolves.toBeUndefined()
    expect(state.fields.value).toEqual([])
  })

  it('晚到的响应不覆盖后发的结果', async () => {
    let resolveFirst: (v: CustomFieldVO[]) => void = () => {}
    mockFetch.mockImplementationOnce(() => new Promise<CustomFieldVO[]>((r) => { resolveFirst = r }))
    const state = useCustomFieldDefs()

    const first = state.load(9)
    mockFetch.mockResolvedValueOnce([field(3, 'cost_center')])
    await state.load(9)
    expect(state.fields.value.map((f) => f.fieldKey)).toEqual(['cost_center'])

    resolveFirst([field(1, 'level')])
    await first
    expect(state.fields.value.map((f) => f.fieldKey)).toEqual(['cost_center'])
  })

  it('晚到的失败响应也不清空后发成功的定义', async () => {
    let rejectFirst: (e: Error) => void = () => {}
    mockFetch.mockImplementationOnce(() => new Promise<CustomFieldVO[]>((_, rej) => { rejectFirst = rej }))
    const state = useCustomFieldDefs()

    const first = state.load(9)
    mockFetch.mockResolvedValueOnce([field(3, 'cost_center')])
    await state.load(9)

    rejectFirst(new Error('boom'))
    await first
    expect(state.fields.value.map((f) => f.fieldKey)).toEqual(['cost_center'])
  })

  it('reset 清空并作废在飞请求', async () => {
    let resolveFirst: (v: CustomFieldVO[]) => void = () => {}
    mockFetch.mockImplementationOnce(() => new Promise<CustomFieldVO[]>((r) => { resolveFirst = r }))
    const state = useCustomFieldDefs()

    const first = state.load(9)
    state.reset()
    resolveFirst([field(1, 'level')])
    await first
    expect(state.fields.value).toEqual([])
  })
})
