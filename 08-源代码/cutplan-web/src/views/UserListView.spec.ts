import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import UserListView from '@/views/UserListView.vue'
import type { UserItem, UserPageVO } from '@/api/user'

/**
 * 用户姓名维护页（4.15.1，S-39b 缺口 G-39b-1 补测，S-45）。
 *
 * <p>只钉会静默出错的分支：翻页太快时旧响应覆盖新页（用户看到的是别人的名单）、
 * 加载失败仍留着上一页（以为库里就是这些人）、同名人工改名白跑一次请求、
 * 改名失败却把编辑框收起（用户辛苦打的字没了）。
 */

const fetchUsers = vi.fn()
const renameUser = vi.fn()
vi.mock('@/api/user', () => ({
  fetchUsers: (...args: unknown[]) => fetchUsers(...args),
  renameUser: (...args: unknown[]) => renameUser(...args),
}))

function user(userId: number, userName: string, source = 'GATEWAY'): UserItem {
  return { userId, userName, source }
}

function pageOf(items: UserItem[], total: number): UserPageVO {
  return { items, total, page: 1, size: 50 }
}

interface Deferred<T> {
  promise: Promise<T>
  resolve: (v: T) => void
  reject: (e: unknown) => void
}

function deferred<T>(): Deferred<T> {
  let resolve: (v: T) => void = () => {}
  let reject: (e: unknown) => void = () => {}
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

async function mountView() {
  const wrapper = mount(UserListView)
  await flushPromises()
  return wrapper
}

beforeEach(() => {
  fetchUsers.mockReset()
  renameUser.mockReset()
})

describe('UserListView 取数', () => {
  it('挂载即取第一页并显示来源文案与分页文案', async () => {
    fetchUsers.mockResolvedValue(pageOf([user(5001, '张三'), user(5002, '李四', 'MANUAL')], 120))

    const wrapper = await mountView()

    expect(fetchUsers).toHaveBeenCalledWith(1, 50)
    const rows = wrapper.findAll('[data-test="user-row"]')
    expect(rows).toHaveLength(2)
    expect(rows[0].find('[data-test="user-source"]').text()).toBe('网关透传')
    expect(rows[1].find('[data-test="user-source"]').text()).toBe('人工改名')
    expect(wrapper.find('[data-test="user-pager"]').text()).toContain('共 120 条')
    expect(wrapper.find('[data-test="user-pager"]').text()).toContain('第 1 / 3 页')
    expect(wrapper.find('[data-test="user-prev"]').attributes('disabled')).toBeDefined()
  })

  it('改名保存途中翻页：两次取数并发，晚到的旧响应不得覆盖当前页', async () => {
    fetchUsers.mockResolvedValueOnce(pageOf([user(5001, '张三')], 120))
    const stale = deferred<UserPageVO>()
    const fresh = deferred<UserPageVO>()
    fetchUsers.mockReturnValueOnce(stale.promise).mockReturnValueOnce(fresh.promise)
    const renamed = deferred<UserItem>()
    renameUser.mockReturnValue(renamed.promise)

    const wrapper = await mountView()
    await wrapper.find('[data-test="user-edit"]').trigger('click')
    await wrapper.find('[data-test="user-name-input"]').setValue('新名')
    await wrapper.find('[data-test="user-save"]').trigger('click')
    // 保存请求未回时翻到第 2 页（列表仍在，分页按钮可点）
    await wrapper.find('[data-test="user-next"]').trigger('click')
    expect(fetchUsers).toHaveBeenNthCalledWith(2, 2, 50)

    renamed.resolve({ userId: 5001, userName: '新名', source: 'MANUAL' })
    await flushPromises()
    expect(fetchUsers).toHaveBeenNthCalledWith(3, 2, 50)

    fresh.resolve(pageOf([user(3, '丙')], 120))
    await flushPromises()
    stale.resolve(pageOf([user(2, '乙')], 120))
    await flushPromises()

    const rows = wrapper.findAll('[data-test="user-row"]')
    expect(rows).toHaveLength(1)
    expect(rows[0].find('[data-test="user-name"]').text()).toBe('丙')
    expect(wrapper.find('[data-test="user-pager"]').text()).toContain('第 2 / 3 页')
    expect(wrapper.find('[data-test="user-notice"]').text()).toBe('已改名：新名')
  })

  it('翻页失败清空上一页名单并显示错误（不留旧名单冒充真实数据）', async () => {
    fetchUsers.mockResolvedValueOnce(pageOf([user(1, '甲')], 120))
    fetchUsers.mockRejectedValueOnce(new Error('E10003'))

    const wrapper = await mountView()
    expect(wrapper.findAll('[data-test="user-row"]')).toHaveLength(1)

    await wrapper.find('[data-test="user-next"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-test="user-error"]').text()).toBe('E10003')
    expect(wrapper.findAll('[data-test="user-row"]')).toHaveLength(0)
    expect(wrapper.find('[data-test="user-table"]').exists()).toBe(false)
    expect(wrapper.find('[data-test="user-empty"]').exists()).toBe(false)
  })

  it('空表显示「暂无用户姓名记录」而非空表格，分页仍为第 1 / 1 页', async () => {
    fetchUsers.mockResolvedValue(pageOf([], 0))

    const wrapper = await mountView()

    expect(wrapper.find('[data-test="user-empty"]').exists()).toBe(true)
    expect(wrapper.find('[data-test="user-table"]').exists()).toBe(false)
    expect(wrapper.find('[data-test="user-pager"]').text()).toContain('第 1 / 1 页')
    expect(wrapper.find('[data-test="user-next"]').attributes('disabled')).toBeDefined()
  })
})

describe('UserListView 改名', () => {
  it('同名且已是人工改名：不发请求、不写库，提示「姓名未改动」并收起编辑', async () => {
    fetchUsers.mockResolvedValue(pageOf([user(5001, '张三', 'MANUAL')], 1))
    const wrapper = await mountView()

    await wrapper.find('[data-test="user-edit"]').trigger('click')
    await wrapper.find('[data-test="user-name-input"]').setValue('  张三  ')
    await wrapper.find('[data-test="user-save"]').trigger('click')
    await flushPromises()

    expect(renameUser).not.toHaveBeenCalled()
    expect(wrapper.find('[data-test="user-name-input"]').exists()).toBe(false)
    expect(wrapper.find('[data-test="user-notice"]').text()).toBe('姓名未改动')
  })

  it('空白姓名本地拦下不发请求，编辑框与原因都留着', async () => {
    fetchUsers.mockResolvedValue(pageOf([user(5001, '张三')], 1))
    const wrapper = await mountView()

    await wrapper.find('[data-test="user-edit"]').trigger('click')
    await wrapper.find('[data-test="user-name-input"]').setValue('   ')
    await wrapper.find('[data-test="user-save"]').trigger('click')
    await flushPromises()

    expect(renameUser).not.toHaveBeenCalled()
    expect(wrapper.find('[data-test="user-name-input"]').exists()).toBe(true)
    expect(wrapper.find('[data-test="user-row-error"]').text()).toContain('不能为空')
  })

  it('改名失败保留编辑框与草稿并显示原因（收起会丢掉用户刚打的字）', async () => {
    fetchUsers.mockResolvedValue(pageOf([user(5001, '张三')], 1))
    renameUser.mockRejectedValue(new Error('E10002 未识别操作人'))

    const wrapper = await mountView()
    await wrapper.find('[data-test="user-edit"]').trigger('click')
    await wrapper.find('[data-test="user-name-input"]').setValue('张三丰')
    await wrapper.find('[data-test="user-save"]').trigger('click')
    await flushPromises()

    expect(renameUser).toHaveBeenCalledWith(5001, '张三丰')
    expect(wrapper.find('[data-test="user-name-input"]').exists()).toBe(true)
    expect((wrapper.find('[data-test="user-name-input"]').element as HTMLInputElement).value)
      .toBe('张三丰')
    expect(wrapper.find('[data-test="user-row-error"]').text()).toBe('E10002 未识别操作人')
    expect(wrapper.find('[data-test="user-save"]').attributes('disabled')).toBeUndefined()
  })

  it('改名成功：trim 后提交、提示用服务端返回姓名并重取列表', async () => {
    fetchUsers.mockResolvedValueOnce(pageOf([user(5001, '张三')], 1))
    renameUser.mockResolvedValue({ userId: 5001, userName: '张三丰', source: 'MANUAL' })
    fetchUsers.mockResolvedValueOnce(pageOf([user(5001, '张三丰', 'MANUAL')], 1))

    const wrapper = await mountView()
    await wrapper.find('[data-test="user-edit"]').trigger('click')
    await wrapper.find('[data-test="user-name-input"]').setValue('  张三丰  ')
    await wrapper.find('[data-test="user-save"]').trigger('click')
    await flushPromises()

    expect(renameUser).toHaveBeenCalledWith(5001, '张三丰')
    expect(fetchUsers).toHaveBeenCalledTimes(2)
    expect(wrapper.find('[data-test="user-notice"]').text()).toBe('已改名：张三丰')
    expect(wrapper.findAll('[data-test="user-name"]')[0].text()).toBe('张三丰')
    expect(wrapper.find('[data-test="user-name-input"]').exists()).toBe(false)
  })

  it('取消编辑不发请求，草稿清空重开时回到当前姓名', async () => {
    fetchUsers.mockResolvedValue(pageOf([user(5001, '张三')], 1))
    const wrapper = await mountView()

    await wrapper.find('[data-test="user-edit"]').trigger('click')
    await wrapper.find('[data-test="user-name-input"]').setValue('乱改的')
    await wrapper.find('[data-test="user-cancel"]').trigger('click')
    expect(renameUser).not.toHaveBeenCalled()
    expect(wrapper.find('[data-test="user-name-input"]').exists()).toBe(false)

    await wrapper.find('[data-test="user-edit"]').trigger('click')
    expect((wrapper.find('[data-test="user-name-input"]').element as HTMLInputElement).value)
      .toBe('张三')
  })
})
