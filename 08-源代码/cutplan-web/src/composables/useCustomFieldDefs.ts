import { ref } from 'vue'
import { fetchCustomFields } from '@/api/customField'
import type { CustomFieldVO } from '@/api/customField'

/**
 * 自定义字段定义（S-36d）：筛选栏的列键下拉数据源。
 *
 * <p>为什么要单独一个组合式函数：列定义会被**两个入口改**——进页面时取一次，
 * 字段面板新建/删除后要再取一次。留在视图里时只有第一处接了，删掉字段后
 * 下拉里还挂着旧列键（选中就筛出空表，用户以为计划坏了）。
 *
 * <p>三条口径：
 * <ul>
 *   <li><b>失败即空表</b>：取不到就不给下拉，筛选栏退回手填列键，不拦主流程。
 *       刷新时失败也清空而**不保留旧表**——旧表里可能正是刚删掉的列键</li>
 *   <li><b>晚到响应丢弃</b>：面板连点新建/删除会连发多次取数，
 *       先发的回来晚了不能把后发的（更新的）结果盖回去</li>
 *   <li><b>reset 一并作废在飞请求</b>：否则切走页面后回来的响应会写进已清空的状态</li>
 * </ul>
 */
export function useCustomFieldDefs() {
  const fields = ref<CustomFieldVO[]>([])
  /** 请求序号：早发出的响应不得覆盖后发出的结果。 */
  let seq = 0

  async function load(planId: number): Promise<void> {
    const mine = ++seq
    try {
      const list = await fetchCustomFields(planId)
      if (mine !== seq) {
        return
      }
      fields.value = list
    } catch {
      if (mine !== seq) {
        return
      }
      fields.value = []
    }
  }

  function reset(): void {
    seq++
    fields.value = []
  }

  return { fields, load, reset }
}
