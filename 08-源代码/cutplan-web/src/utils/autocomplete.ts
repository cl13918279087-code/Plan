/**
 * 自动完成（需求 4.22 / S-26）：任务名建议 + 依赖方向判断建议。
 *
 * <p>三条口径，都是「猜错了比不猜更糟」的地方：
 * 1. 候选池去重但不忽略来源——本计划已有的名字优先于历史名字，同分才看历史次数；
 * 2. 拼音首字母只做「匹配」不做「排序依据」：命中前缀的永远排在只命中首字母的前面，
 *    否则用户输入「qhsj」时，名字里恰好含这些字母的英文任务会挤掉「切换数据库」；
 * 3. 方向建议只给「可疑」不给「必须改」：可关闭、不阻塞，且**没有把握时必须沉默**
 *    （序号与时间两条都无据时返回 unknown，不猜）。
 */

/** 候选名（含出现次数，用于同分排序）。 */
export interface NameCandidate {
  name: string
  count: number
}

/** 一条建议。 */
export interface NameSuggestion {
  name: string
  /** 分数越高越靠前；只用于排序，不对外展示。 */
  score: number
  /** 命中方式：前缀 / 拼音首字母 / 中间包含。 */
  via: 'prefix' | 'initials' | 'contains'
}

/** 建议条数上限（下拉框一次显示太多反而挡输入）。 */
export const MAX_SUGGESTIONS = 8

/** 拼音首字母的分组边界字（按拼音排序，ICU 拼音排序下比较）。 */
const PINYIN_BOUNDARIES: readonly (readonly [string, string])[] = [
  ['a', '阿'], ['b', '八'], ['c', '擦'], ['d', '搭'], ['e', '蛾'],
  ['f', '发'], ['g', '噶'], ['h', '哈'], ['j', '击'], ['k', '喀'],
  ['l', '垃'], ['m', '妈'], ['n', '拿'], ['o', '哦'], ['p', '啪'],
  ['q', '期'], ['r', '然'], ['s', '撒'], ['t', '塌'], ['w', '挖'],
  ['x', '昔'], ['y', '压'], ['z', '匝'],
]

/**
 * 单字转拼音首字母。
 *
 * <p>用 ICU 的中文拼音排序比较，而不是内置 GB2312 码表：码表只覆盖一级汉字，
 * 而且中文目录/编码差异下容易整表失效，失效时**静默返回空串**（该字不参与首字母匹配），
 * 比猜一个错字母好——猜错了会把不相关的任务排到用户眼前。
 */
export function pinyinInitial(ch: string): string {
  if (ch.length === 0) {
    return ''
  }
  const lower = ch.toLowerCase()
  // 非汉字：字母数字原样参与（英文任务名也能按首字母搜）
  if (/^[a-z0-9]$/.test(lower)) {
    return lower
  }
  if (!/[\u4e00-\u9fa5]/.test(ch)) {
    return ''
  }
  try {
    const compare = (a: string, b: string): number =>
      a.localeCompare(b, 'zh-Hans-CN-u-co-pinyin')
    for (let i = PINYIN_BOUNDARIES.length - 1; i >= 0; i -= 1) {
      const [letter, anchor] = PINYIN_BOUNDARIES[i]
      if (compare(ch, anchor) >= 0) {
        return letter
      }
    }
    return ''
  } catch {
    return ''
  }
}

/** 整串的拼音首字母（汉字取首字母，英文数字原样，空白与标点丢弃）。 */
export function pinyinInitials(text: string): string {
  let out = ''
  for (const ch of text) {
    out += pinyinInitial(ch)
  }
  return out
}

/** 归一化：去首尾空白 + 折叠内部空白 + 小写（仅用于匹配）。 */
function normalize(text: string): string {
  return text.trim().replace(/\s+/g, ' ').toLowerCase()
}

/**
 * 组候选池。
 *
 * <p>`planNames` 与 `history` 分开传入而不是合成一个数组：本计划已有的名字
 * 权重更高（用户多半在补一条同类的任务），历史名字只在分数相同时才靠出现次数胜出。
 */
export function buildCandidates(
  planNames: readonly string[],
  history: readonly string[] = [],
): NameCandidate[] {
  const byName = new Map<string, NameCandidate>()
  const bump = (raw: string, weight: number): void => {
    const name = raw.trim()
    if (name.length === 0) {
      return
    }
    const existing = byName.get(name)
    if (existing) {
      existing.count += weight
      return
    }
    byName.set(name, { name, count: weight })
  }
  // 本计划一条算 10 分：等价于「历史里出现过 9 次以内都压不过本计划已有」
  for (const name of planNames) {
    bump(name, 10)
  }
  for (const name of history) {
    bump(name, 1)
  }
  return [...byName.values()]
}

/**
 * 按输入给建议。
 *
 * <p>空输入不返回任何东西：用户还没想好时弹一堆历史名字，是在替他做决定。
 * 完全相同的候选（用户把整名打全了）也不再提示，避免下拉框挡住下一行。
 */
export function suggestTaskNames(
  query: string,
  candidates: readonly NameCandidate[],
  limit: number = MAX_SUGGESTIONS,
): NameSuggestion[] {
  const q = normalize(query)
  if (q.length === 0 || limit <= 0) {
    return []
  }
  const out: NameSuggestion[] = []
  for (const cand of candidates) {
    const name = cand.name
    const lower = normalize(name)
    if (lower === q) {
      continue
    }
    let via: NameSuggestion['via'] | null = null
    let score = 0
    if (lower.startsWith(q)) {
      via = 'prefix'
      // 越短越贴近（「切换」→「切换数据库」优于「切换数据库并校验」）
      score = 1000 - Math.min(name.length, 400) + cand.count
    } else {
      const initials = pinyinInitials(name)
      if (initials.length > 0 && initials.startsWith(q)) {
        via = 'initials'
        score = 500 - Math.min(name.length, 400) + cand.count
      } else if (lower.includes(q)) {
        via = 'contains'
        score = 200 - Math.min(name.length, 100) + cand.count
      }
    }
    if (via !== null) {
      out.push({ name, score, via })
    }
  }
  out.sort((a, b) => {
    if (b.score !== a.score) {
      return b.score - a.score
    }
    return a.name.localeCompare(b.name, 'zh-Hans-CN')
  })
  return out.slice(0, limit)
}

/** 方向建议的结论。 */
export type DirectionVerdict = 'ok' | 'suspicious' | 'unknown'

/** 方向建议的依据。 */
export type DirectionReason = 'ordinal' | 'time' | 'none'

/** 依赖方向建议。 */
export interface DirectionAdvice {
  verdict: DirectionVerdict
  reason: DirectionReason
  /** 给用户看的一句话；`verdict === 'suspicious'` 时才有内容。 */
  message: string
  /** 是否建议把前置与后继对调。 */
  suggestSwap: boolean
}

/** 方向建议需要的任务视图（只要判据字段，不绑 TaskVO）。 */
export interface DirectionNode {
  name: string
  /** 计划开始（ISO 串或毫秒时间戳，缺省表示未排期）。 */
  planStart?: string | number | null
  /** 计划完成（同上）。 */
  planFinish?: string | number | null
}

/**
 * 阶段序号关键词。
 *
 * <p>投产计划的实际操作顺序高度稳定（准备→执行→验证→回退→收尾），
 * 这套关键词只用于「谁在前」的判断，不参与任何排程或校验；
 * 命中多个时取**最小**序号（「准备并验证」算准备），因为名字里先出现的是主动作。
 */
const STAGE_KEYWORDS: readonly (readonly [number, RegExp])[] = [
  [1, /准备|预备|启动|开始|申请|审批/],
  [2, /执行|实施|操作|切换|迁移|部署/],
  [3, /验证|校验|检查|测试|观察|核对/],
  [4, /回退|回滚|恢复|降级/],
  [5, /收尾|结束|完成|归档|复盘|总结/],
]

/** 从名字里取阶段序号；取不到返回 null。 */
export function stageRank(name: string): number | null {
  const text = name.trim()
  if (text.length === 0) {
    return null
  }
  let best: number | null = null
  for (const [rank, pattern] of STAGE_KEYWORDS) {
    if (pattern.test(text) && (best === null || rank < best)) {
      best = rank
    }
  }
  return best
}

function toMillis(value: string | number | null | undefined): number | null {
  if (value === null || value === undefined || value === '') {
    return null
  }
  const ms = typeof value === 'number' ? value : Date.parse(value)
  return Number.isFinite(ms) ? ms : null
}

/**
 * 判断「前置/后继」是不是填反了。
 *
 * <p>两条判据，都不改数据、不拦提交：
 * - 阶段序号：前置序号**大于**后继序号才提示（相等不提示——「验证 A」后接「验证 B」是正常的）；
 * - 计划时间：前置完成晚于后继开始才提示（FS 下正常应早于）。
 *
 * <p>时间判据排在序号之后：序号是名字里的语义，时间可能因为还没重算而陈旧。
 */
export function suggestDependencyDirection(
  predecessor: DirectionNode,
  successor: DirectionNode,
): DirectionAdvice {
  const none: DirectionAdvice = {
    verdict: 'unknown', reason: 'none', message: '', suggestSwap: false,
  }
  const predRank = stageRank(predecessor.name)
  const succRank = stageRank(successor.name)
  if (predRank !== null && succRank !== null && predRank > succRank) {
    return {
      verdict: 'suspicious',
      reason: 'ordinal',
      message: `「${predecessor.name}」看起来比「${successor.name}」更晚（阶段 ${predRank} > ${succRank}），`
        + '可能把前置与后继填反了。',
      suggestSwap: true,
    }
  }
  const predFinish = toMillis(predecessor.planFinish)
  const succStart = toMillis(successor.planStart)
  if (predFinish !== null && succStart !== null && predFinish > succStart) {
    const lateMinutes = Math.round((predFinish - succStart) / 60000)
    return {
      verdict: 'suspicious',
      reason: 'time',
      message: `前置「${predecessor.name}」计划完成晚于后继「${successor.name}」计划开始 ${lateMinutes} 分钟，`
        + '方向可能反了或还没重算。',
      suggestSwap: true,
    }
  }
  const bothKnown = predRank !== null && succRank !== null;
  if (bothKnown || (predFinish !== null && succStart !== null)) {
    return { verdict: 'ok', reason: predRank !== null ? 'ordinal' : 'time', message: '', suggestSwap: false }
  }
  return none
}

/* ---------------------------------------------------------------- 本地存储 */

/** 历史名字最多留多少条（无限长下去会把 localStorage 撑爆且拖慢建议）。 */
export const HISTORY_LIMIT = 200

const HISTORY_KEY = 'cutplan.autocomplete.names'
const ADVICE_KEY = 'cutplan.autocomplete.depAdvice'

function readRaw(key: string): string | null {
  try {
    return window.localStorage.getItem(key)
  } catch {
    return null
  }
}

function writeRaw(key: string, value: string): void {
  try {
    window.localStorage.setItem(key, value)
  } catch {
    // 隐私模式 / 配额满：建议是锦上添花，不能因为存不下就让编辑失败
  }
}

/** 读历史名字（坏数据一律当空，不抛）。 */
export function loadNameHistory(): string[] {
  const raw = readRaw(HISTORY_KEY)
  if (raw === null) {
    return []
  }
  try {
    const parsed: unknown = JSON.parse(raw)
    if (!Array.isArray(parsed)) {
      return []
    }
    return parsed.filter((v): v is string => typeof v === 'string' && v.trim().length > 0)
  } catch {
    return []
  }
}

/** 记住一个名字：去重后放到最前，超出上限截断。 */
export function rememberName(name: string): string[] {
  const trimmed = name.trim()
  if (trimmed.length === 0) {
    return loadNameHistory()
  }
  const next = [trimmed, ...loadNameHistory().filter(n => n !== trimmed)].slice(0, HISTORY_LIMIT)
  writeRaw(HISTORY_KEY, JSON.stringify(next))
  return next
}

/** 方向建议是否开启（默认开启；用户关掉后不再打扰）。 */
export function loadAdviceEnabled(): boolean {
  return readRaw(ADVICE_KEY) !== 'off'
}

/** 关闭 / 开启方向建议。 */
export function saveAdviceEnabled(enabled: boolean): void {
  writeRaw(ADVICE_KEY, enabled ? 'on' : 'off')
}