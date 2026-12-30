/**
 * 用户姓名展示与维护页的纯逻辑（需求 4.15.1，切片 S-39b）。
 *
 * <p>姓名是「锦上添花」：库里查不到就回落 `#编号`，**不能**显示空白——空白会被
 * 当成「这个人不存在」，而编号才是真正的标识。取名接口一次最多 200 个编号、
 * 脏编号会让整批报 E10001，所以这里先洗、再分片。
 */

/** 与后端 `UserNameService.MAX_IDS` 一致。 */
export const MAX_NAME_IDS = 200
/** 与后端 `AppUser` 姓名列长度及 `UserNameService` 校验一致。 */
export const MAX_NAME_LENGTH = 64

/** 编号 → 姓名（只含查到的）。 */
export type NameMap = Record<number, string>

/** 洗编号：只留正整数、去重、保持先后顺序（脏编号送上服务端会让整批失败）。 */
export function sanitizeIds(ids: Array<number | null | undefined>): number[] {
  const out: number[] = []
  const seen = new Set<number>()
  for (const raw of ids ?? []) {
    if (typeof raw !== 'number' || !Number.isInteger(raw) || raw <= 0) {
      continue
    }
    if (seen.has(raw)) {
      continue
    }
    seen.add(raw)
    out.push(raw)
  }
  return out
}

/** 按上限分片（超过上限服务端整批报 E10001）。 */
export function chunkIds(ids: number[], size: number = MAX_NAME_IDS): number[][] {
  const step = Number.isInteger(size) && size > 0 ? size : MAX_NAME_IDS
  const chunks: number[][] = []
  for (let i = 0; i < ids.length; i += step) {
    chunks.push(ids.slice(i, i + step))
  }
  return chunks
}

/**
 * 把服务端返回的 `{ "5001": "张三" }` 归一成数字键的映射。
 *
 * <p>非数字键、空白姓名一律丢弃（空白比没有更糟：界面会显出一段空气）。
 */
export function toNameMap(raw: Record<string, string> | null | undefined): NameMap {
  const out: NameMap = {}
  for (const [key, value] of Object.entries(raw ?? {})) {
    const id = Number(key)
    if (!Number.isInteger(id) || id <= 0) {
      continue
    }
    const name = typeof value === 'string' ? value.trim() : ''
    if (!name) {
      continue
    }
    out[id] = name
  }
  return out
}

/** 「操作人 张三」；查不到姓名回落「操作人 #5001」；无操作人返回空串（不挂空壳）。 */
export function operatorLabel(
  operatorId: number | null | undefined,
  names?: NameMap | null,
): string {
  if (operatorId === null || operatorId === undefined) {
    return ''
  }
  const name = names ? names[operatorId] : undefined
  return name ? `操作人 ${name}` : `操作人 #${operatorId}`
}

/**
 * 表格里的一格「人名」：查到姓名显姓名，查不到回落 `#编号`（编号才是真标识，不能把这一格留空）。
 *
 * <p>与 `operatorLabel` 的区别是不带「操作人」前缀——列头已经写着发布人了。
 */
export function personLabel(
  userId: number | null | undefined,
  names?: NameMap | null,
): string {
  if (userId === null || userId === undefined) {
    return '—'
  }
  const name = names ? names[userId] : undefined
  return name || `#${userId}`
}

/** 改名提交前的本地校验：返回空串＝可提交，否则是给用户看的原因。 */
export function renameError(raw: string | null | undefined): string {
  const name = (raw ?? '').trim()
  if (!name) {
    return '姓名不能为空'
  }
  if (name.length > MAX_NAME_LENGTH) {
    return `姓名最长 ${MAX_NAME_LENGTH} 个字符`
  }
  return ''
}

/** 总页数（至少 1 页：空表也显示「第 1 / 1 页」而不是「1 / 0」）。 */
export function pageCount(total: number, size: number): number {
  if (!Number.isFinite(total) || total <= 0) {
    return 1
  }
  const step = Number.isInteger(size) && size > 0 ? size : 50
  return Math.max(1, Math.ceil(total / step))
}

/** 来源文案：网关透传 / 人工改名；未知来源原样返回。 */
export function sourceText(source: string | null | undefined): string {
  if (source === 'GATEWAY') {
    return '网关透传'
  }
  if (source === 'MANUAL') {
    return '人工改名'
  }
  return source || '—'
}
