/**
 * `datetime-local` 与 ISO 8601 互转（S-31b 从 TaskDrawer 抽出，面板与抽屉共用）。
 *
 * <p>`datetime-local` 给的是「本地墙钟时间」、无时区后缀：裸传给后端会被当 UTC 解析，
 * 用户填的 23:00 会变成次日 07:00（与展示差 8 小时）。必须按浏览器本地时区解释后再转 ISO。
 */

/** ISO → `datetime-local` 需要的本地无时区格式；空值或非法时间给空串（不渲染非法值）。 */
export function toLocalInput(iso: string | null | undefined): string {
  if (!iso) {
    return ''
  }
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) {
    return ''
  }
  const pad = (n: number): string => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
    + `T${pad(d.getHours())}:${pad(d.getMinutes())}`
}

/** `datetime-local` → ISO（按浏览器本地时区解释，与展示一致）；空串/非法时间返回 null。 */
export function fromLocalInput(value: string): string | null {
  if (!value) {
    return null
  }
  const d = new Date(value)
  return Number.isNaN(d.getTime()) ? null : d.toISOString()
}
