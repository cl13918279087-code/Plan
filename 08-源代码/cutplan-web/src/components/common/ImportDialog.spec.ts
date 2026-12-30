import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ImportDialog from '@/components/common/ImportDialog.vue'

/**
 * 导入弹窗（A-17 / A-18 验收）。
 *
 * <p>要钉住的是「不让人一步把库改乱」：REPLACE 不勾确认不能上传、
 * 有行错误不能应用、应用必须带用户看过的那一份预览令牌。
 */

const uploadImport = vi.fn()
const applyImport = vi.fn()

vi.mock('@/api/io', () => ({
  uploadImport: (...args: unknown[]) => uploadImport(...args),
  applyImport: (...args: unknown[]) => applyImport(...args),
}))

function mountDialog() {
  return mount(ImportDialog, { props: { planId: 7 } })
}

/** 给 file input 塞一个文件：jsdom 里 files 是只读的，只能重定义。 */
async function pickFile(wrapper: ReturnType<typeof mountDialog>): Promise<void> {
  const input = wrapper.get('[data-test="import-file"]')
  const file = new File(['x'], 'plan.xlsx')
  Object.defineProperty(input.element, 'files', { value: [file], configurable: true })
  await input.trigger('change')
}

const PREVIEW_OK = {
  jobId: 101,
  previewToken: 'tk-1',
  creates: 3,
  updates: 1,
  ignores: 0,
  deletes: 0,
  errorRows: 0,
  errorCount: 0,
  errors: [],
}

describe('ImportDialog', () => {
  it('没选文件不能上传', () => {
    const wrapper = mountDialog()

    expect(wrapper.get('[data-test="import-upload"]').attributes('disabled')).toBeDefined()
  })

  it('REPLACE 未勾确认时不能上传，勾了才可以', async () => {
    const wrapper = mountDialog()
    await pickFile(wrapper)
    await wrapper.get('[data-test="import-strategy"]').setValue('REPLACE')

    expect(wrapper.get('[data-test="import-upload"]').attributes('disabled')).toBeDefined()

    await wrapper.get('[data-test="replace-confirm"]').setValue(true)

    expect(wrapper.get('[data-test="import-upload"]').attributes('disabled')).toBeUndefined()
  })

  it('上传后显示差异统计', async () => {
    uploadImport.mockResolvedValue(PREVIEW_OK)
    const wrapper = mountDialog()
    await pickFile(wrapper)

    await wrapper.get('[data-test="import-upload"]').trigger('click')
    await flushPromises()

    const preview = wrapper.get('[data-test="import-preview"]')
    expect(preview.text()).toContain('新增')
    expect(preview.text()).toContain('3')
    expect(uploadImport).toHaveBeenCalledWith(7, expect.any(File), 'SKIP')
  })

  it('有行错误时禁止应用，并把行/列/原因显示出来', async () => {
    uploadImport.mockResolvedValue({
      ...PREVIEW_OK,
      errorRows: 1,
      errorCount: 1,
      // 服务端 ImportRowError.column 给的是字段键，不是中文列名（旧夹具写「工期」把缺陷遮成正常）
      errors: [{ row: 12, column: 'duration_minutes', message: '工期不能为负数' }],
    })
    const wrapper = mountDialog()
    await pickFile(wrapper)
    await wrapper.get('[data-test="import-upload"]').trigger('click')
    await flushPromises()

    expect(wrapper.get('[data-test="import-apply"]').attributes('disabled')).toBeDefined()
    expect(wrapper.text()).toContain('12')
    expect(wrapper.text()).toContain('工期')
    expect(wrapper.text()).toContain('工期不能为负数')
    // 列名要跟用户在 Excel 里看到的表头一致，不能把内部键名摆给用户
    const cells = wrapper.findAll('[data-test="import-preview"] tbody tr td')
    expect(cells[1].text()).toBe('工期')
    expect(wrapper.text()).not.toContain('duration_minutes')
  })

  it('整行问题与未登记的列键：整行给中文、未知键原样、空列给「—」', async () => {
    uploadImport.mockResolvedValue({
      ...PREVIEW_OK,
      errorRows: 3,
      errorCount: 3,
      errors: [
        { row: 3, column: 'row', message: 'plan_start：无法解析为时间' },
        { row: 4, column: 'new_field_key', message: '未登记字段' },
        { row: 5, column: '', message: '列名为空' },
      ],
    })
    const wrapper = mountDialog()
    await pickFile(wrapper)
    await wrapper.get('[data-test="import-upload"]').trigger('click')
    await flushPromises()

    const rows = wrapper.findAll('[data-test="import-preview"] tbody tr')
    expect(rows[0].findAll('td')[1].text()).toBe('整行')
    expect(rows[1].findAll('td')[1].text()).toBe('new_field_key')
    expect(rows[2].findAll('td')[1].text()).toBe('—')
  })

  it('应用时带预览令牌与 confirmed，并把结果抛给父级', async () => {
    uploadImport.mockResolvedValue(PREVIEW_OK)
    applyImport.mockResolvedValue({ created: 3, updated: 1, ignored: 0, deleted: 0 })
    const wrapper = mountDialog()
    await pickFile(wrapper)
    await wrapper.get('[data-test="import-upload"]').trigger('click')
    await flushPromises()

    await wrapper.get('[data-test="import-apply"]').trigger('click')
    await flushPromises()

    expect(applyImport).toHaveBeenCalledWith(101, 'tk-1', true)
    expect(wrapper.get('[data-test="import-result"]').text()).toContain('新增 3')
    expect(wrapper.emitted('applied')?.[0]?.[0]).toEqual(
      { created: 3, updated: 1, ignored: 0, deleted: 0 })
  })

  it('换文件会作废上一份预览，避免把旧差异当成新文件的结果', async () => {
    uploadImport.mockResolvedValue(PREVIEW_OK)
    const wrapper = mountDialog()
    await pickFile(wrapper)
    await wrapper.get('[data-test="import-upload"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-test="import-preview"]').exists()).toBe(true)

    await pickFile(wrapper)

    expect(wrapper.find('[data-test="import-preview"]').exists()).toBe(false)
  })
})
