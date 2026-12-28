import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { nextTick } from 'vue'
import NameSuggestInput from '@/components/common/NameSuggestInput.vue'

/**
 * 名称建议输入框（S-26）。
 *
 * <p>钉的是「建议把输入挡住」这类静默故障：没输入就弹列表、选中后列表还开着、
 * 键盘回车把表单提前提交、候选为空时列表留个空壳。
 */

function mountInput(over: Record<string, unknown> = {}) {
  return mount(NameSuggestInput, {
    props: { modelValue: '', planNames: ['切换数据库', '验证'], ...over },
  })
}

/** 模拟 v-model 父级：输入后把新值回灌成 prop（不灌就读的是旧值，测的是假象）。 */
async function typeInto(w: ReturnType<typeof mountInput>, value: string): Promise<void> {
  await w.find('[data-test="name"]').setValue(value)
  await w.setProps({ modelValue: value })
}

describe('NameSuggestInput', () => {
  it('没输入时不显示建议（不替用户做决定）', async () => {
    const w = mountInput()
    expect(w.find('[data-test="name-suggestions"]').exists()).toBe(false)
    await typeInto(w, '')
    expect(w.find('[data-test="name-suggestions"]').exists()).toBe(false)
  })

  it('输入后按前缀给建议，并回传 modelValue', async () => {
    const w = mountInput()
    await typeInto(w, '切换')
    expect(w.emitted('update:modelValue')?.at(-1)).toEqual(['切换'])
    const items = w.findAll('[data-test="name-suggestion"]')
    expect(items).toHaveLength(1)
    expect(items[0].text()).toContain('切换数据库')
  })

  it('点选建议：填值、发 pick、关列表', async () => {
    const w = mountInput()
    await typeInto(w, '切换')
    await w.find('[data-test="name-suggestion"]').trigger('mousedown')
    expect(w.emitted('update:modelValue')?.at(-1)).toEqual(['切换数据库'])
    expect(w.emitted('pick')?.at(-1)).toEqual(['切换数据库'])
    expect(w.find('[data-test="name-suggestions"]').exists()).toBe(false)
  })

  it('方向键选中后回车才填值，光标态按下标循环', async () => {
    const w = mountInput({ planNames: ['切换 A', '切换 B'] })
    const input = w.find('[data-test="name"]')
    await typeInto(w, '切换')
    await input.trigger('keydown', { key: 'ArrowDown' })
    await input.trigger('keydown', { key: 'ArrowDown' })
    await input.trigger('keydown', { key: 'ArrowDown' })
    await input.trigger('keydown', { key: 'Enter' })
    expect(w.emitted('pick')?.at(-1)).toEqual(['切换 A'])
  })

  it('未选中任何项时回车不拦截（表单该怎么提交还怎么提交）', async () => {
    const w = mountInput()
    const input = w.find('[data-test="name"]')
    await typeInto(w, '切换')
    const event = new KeyboardEvent('keydown', { key: 'Enter', cancelable: true })
    input.element.dispatchEvent(event)
    expect(event.defaultPrevented).toBe(false)
    expect(w.emitted('pick')).toBeUndefined()
  })

  it('Esc 关掉列表，blur 也关掉（不残留浮层）', async () => {
    const w = mountInput()
    const input = w.find('[data-test="name"]')
    await typeInto(w, '切换')
    await input.trigger('keydown', { key: 'Escape' })
    expect(w.find('[data-test="name-suggestions"]').exists()).toBe(false)
    await input.setValue('切换')
    await input.trigger('blur')
    expect(w.find('[data-test="name-suggestions"]').exists()).toBe(false)
  })

  it('键盘上下移动时把当前项滚进视口（S-35）', async () => {
    const names = Array.from({ length: 8 }, (_, i) => `任务建议 ${i}`)
    const scrolled: Element[] = []
    const original = HTMLElement.prototype.scrollIntoView
    HTMLElement.prototype.scrollIntoView = function (this: HTMLElement) {
      scrolled.push(this)
    }
    try {
      const w = mountInput({ planNames: names })
      const input = w.find('[data-test="name"]')
      await typeInto(w, '任务建议')
      await input.trigger('keydown', { key: 'ArrowDown' })
      await nextTick()
      await nextTick()
      const items = w.findAll('[data-test="name-suggestion"]')
      expect(items).toHaveLength(8)
      expect(scrolled.at(-1)?.textContent).toContain('任务建议 0')
      // 上翻循环到最后一条，也必须滚到最后一项而不是停在原地
      await input.trigger('keydown', { key: 'ArrowUp' })
      await nextTick()
      await nextTick()
      expect(scrolled.at(-1)?.textContent).toContain('任务建议 7')
    } finally {
      HTMLElement.prototype.scrollIntoView = original
    }
  })

  it('disabled 时不弹建议', async () => {
    const w = mountInput({ disabled: true })
    const input = w.find('[data-test="name"]')
    await typeInto(w, '切换')
    expect(w.find('[data-test="name-suggestions"]').exists()).toBe(false)
    expect((input.element as HTMLInputElement).disabled).toBe(true)
  })
})