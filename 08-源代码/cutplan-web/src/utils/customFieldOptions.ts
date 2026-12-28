import type { CustomFieldVO } from '@/api/customField'

/**
 * 自定义字段筛选项的展示层（需求 4.17.1，切片 S-36c）。
 *
 * <p>筛选下推的是**列键**（`cfKey`），不是字段名——用户记不住列键，
 * 所以工具栏给下拉；但下拉是可选的：列定义取不到时仍退回自由文本输入，
 * 不能因为一个辅助提示把筛选整个弄坏。
 */
export interface CfOption {
  fieldKey: string
  label: string
}

/** 列定义 → 下拉选项：去空键、按列键去重，字段名与列键相同时不重复写两遍。 */
export function buildCfOptions(fields: CustomFieldVO[] | null | undefined): CfOption[] {
  if (!fields || fields.length === 0) {
    return []
  }
  const seen = new Set<string>()
  const out: CfOption[] = []
  for (const f of fields) {
    const key = (f.fieldKey ?? '').trim()
    if (!key || seen.has(key)) {
      continue
    }
    seen.add(key)
    const name = (f.fieldName ?? '').trim()
    out.push({ fieldKey: key, label: name && name !== key ? `${name}（${key}）` : key })
  }
  return out
}

/**
 * 当前条件里的列键不在选项里（字段已被软删、或视图里存的是旧键）时补一项。
 *
 * <p>不补的话 `<select>` 的 value 无处匹配，界面显示成空白，但条件仍在生效——
 * 用户以为没筛却看到行被藏了；补一项「已不存在」让生效条件看得见。
 */
export function withCurrentCfOption(options: CfOption[], current: string): CfOption[] {
  const key = (current ?? '').trim()
  if (!key || options.some((o) => o.fieldKey === key)) {
    return options
  }
  return [{ fieldKey: key, label: `${key}（已不存在）` }, ...options]
}
