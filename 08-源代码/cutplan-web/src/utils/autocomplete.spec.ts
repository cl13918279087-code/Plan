import { beforeEach, describe, expect, it } from 'vitest'
import {
  buildCandidates,
  loadAdviceEnabled,
  loadNameHistory,
  pinyinInitials,
  rememberName,
  saveAdviceEnabled,
  stageRank,
  suggestDependencyDirection,
  suggestTaskNames,
  HISTORY_LIMIT,
} from '@/utils/autocomplete'

/**
 * 自动完成（S-26 / 4.22）。
 *
 * <p>钉的是会静默出错的分支：拼音首字母把前缀命中挤到后面、同名候选重复出现、
 * 把整名打全了还弹自己、方向判据在「无据」时瞎猜、历史名字把 localStorage 撑爆、
 * 坏 JSON 让编辑抽屉整页白屏。
 */

function cands(plan: string[], history: string[] = []) {
  return buildCandidates(plan, history)
}

describe('pinyinInitials', () => {
  it('汉字取首字母，英文数字原样，标点空白丢弃', () => {
    expect(pinyinInitials('投产分时计划')).toBe('tcfsjh')
    expect(pinyinInitials('DB 迁移-2')).toBe('dbqy2')
    expect(pinyinInitials('  ')).toBe('')
  })
})

describe('suggestTaskNames', () => {
  it('前缀命中排在拼音首字母命中之前，即使英文名更短', () => {
    const list = suggestTaskNames('qhsj', cands(['qhsj 演练', '切换数据库']))
    expect(list.map(s => s.name)).toEqual(['qhsj 演练', '切换数据库'])
    expect(list[1].via).toBe('initials')
  })

  it('空输入、纯空白不给建议（用户还没想好时不要替他决定）', () => {
    expect(suggestTaskNames('', cands(['切换数据库']))).toEqual([])
    expect(suggestTaskNames('   ', cands(['切换数据库']))).toEqual([])
  })

  it('整名打全后不再提示自己，但仍提示同前缀的更长名字', () => {
    const list = suggestTaskNames('切换数据库', cands(['切换数据库', '切换数据库并校验']))
    expect(list.map(s => s.name)).toEqual(['切换数据库并校验'])
  })

  it('本计划的候选压过历史候选（哪怕历史名更短）', () => {
    const list = suggestTaskNames('切换', cands(['切换数据库'], ['切换数据库']))
    expect(list).toHaveLength(1)
    const both = suggestTaskNames('切换', cands(['切换数据库'], ['切换应用']))
    expect(both.map(s => s.name)).toEqual(['切换数据库', '切换应用'])
  })

  it('中间包含也能命中，但排在前缀与首字母之后', () => {
    const list = suggestTaskNames('数据库', cands(['切换数据库', '数据库备份']))
    expect(list.map(s => s.via)).toEqual(['prefix', 'contains'])
  })

  it('条数受 limit 限制，limit<=0 直接空', () => {
    const pool = cands(['切换 1', '切换 2', '切换 3'])
    expect(suggestTaskNames('切换', pool, 2)).toHaveLength(2)
    expect(suggestTaskNames('切换', pool, 0)).toEqual([])
  })

  it('同名任务在候选池里只出现一次', () => {
    const pool = cands(['切换数据库', '切换数据库'])
    expect(pool).toHaveLength(1)
    expect(suggestTaskNames('切换', pool)).toHaveLength(1)
  })
})

describe('stageRank', () => {
  it('多个关键词取最靠前的一个（主动作在名字开头）', () => {
    expect(stageRank('准备并验证')).toBe(1)
    expect(stageRank('验证后回退')).toBe(3)
    expect(stageRank('切换主机')).toBe(2)
  })

  it('没有关键词或空名返回 null（不猜）', () => {
    expect(stageRank('')).toBeNull()
    expect(stageRank('主机下线')).toBeNull()
  })
})

describe('suggestDependencyDirection', () => {
  const node = (name: string, planStart?: string | null, planFinish?: string | null) =>
    ({ name, planStart: planStart ?? null, planFinish: planFinish ?? null })

  it('前置阶段序号大于后继 → 判为可疑并建议对调', () => {
    const advice = suggestDependencyDirection(node('回退数据库'), node('准备切换脚本'))
    expect(advice.verdict).toBe('suspicious')
    expect(advice.reason).toBe('ordinal')
    expect(advice.suggestSwap).toBe(true)
    expect(advice.message).toContain('准备切换脚本')
  })

  it('同阶段（序号相等）不是可疑：验证 A 后接验证 B 正常', () => {
    const advice = suggestDependencyDirection(node('验证 A'), node('验证 B'))
    expect(advice.verdict).toBe('ok')
    expect(advice.suggestSwap).toBe(false)
  })

  it('序号无据时看时间：前置完成晚于后继开始 → 可疑并报出分钟差', () => {
    const advice = suggestDependencyDirection(
      node('主机下线', '2026-12-20T00:00:00Z', '2026-12-20T03:00:00Z'),
      node('应用演练', '2026-12-20T02:00:00Z', '2026-12-20T04:00:00Z'))
    expect(advice.verdict).toBe('suspicious')
    expect(advice.reason).toBe('time')
    expect(advice.message).toContain('60 分钟')
  })

  it('序号与时间都无据 → unknown，不瞎猜', () => {
    const advice = suggestDependencyDirection(node('主机下线'), node('网络割接'))
    expect(advice.verdict).toBe('unknown')
    expect(advice.message).toBe('')
  })

  it('只有一侧有阶段序号时不判可疑（半懂比不懂更危险）', () => {
    const advice = suggestDependencyDirection(node('回退数据库'), node('网络割接'))
    expect(advice.verdict).toBe('unknown')
  })

  it('时间字段是坏串时当缺省处理，不抛', () => {
    const advice = suggestDependencyDirection(
      node('主机下线', 'not-a-date', 'bad'), node('网络割接', '2026-12-20T00:00:00Z', null))
    expect(advice.verdict).toBe('unknown')
  })
})

/**
 * jsdom 在 vitest 里给的 `localStorage` 是个没有方法的空对象（不透明源），
 * 这里装一个最小可用的内存实现——测的是本模块的读写口径，不是浏览器存储本身。
 */
function installFakeStorage(): void {
  const store = new Map<string, string>()
  const fake = {
    getItem: (k: string) => store.get(k) ?? null,
    setItem: (k: string, v: string) => { store.set(k, v) },
    removeItem: (k: string) => { store.delete(k) },
  }
  Object.defineProperty(window, 'localStorage', { value: fake, configurable: true })
}

describe('本地存储', () => {
  beforeEach(() => {
    installFakeStorage()
  })

  it('记住的名字去重并放到最前，坏 JSON 当空', () => {
    rememberName('切换数据库')
    rememberName('验证')
    const list = rememberName('切换数据库')
    expect(list).toEqual(['切换数据库', '验证'])
    window.localStorage.setItem('cutplan.autocomplete.names', '{oops')
    expect(loadNameHistory()).toEqual([])
    window.localStorage.setItem('cutplan.autocomplete.names', JSON.stringify({ a: 1 }))
    expect(loadNameHistory()).toEqual([])
  })

  it('历史长度有上限（不能把 localStorage 撑爆）', () => {
    for (let i = 0; i < HISTORY_LIMIT + 20; i += 1) {
      rememberName(`任务 ${i}`)
    }
    expect(loadNameHistory()).toHaveLength(HISTORY_LIMIT)
    expect(loadNameHistory()[0]).toBe(`任务 ${HISTORY_LIMIT + 19}`)
  })

  it('空白名字不进历史', () => {
    expect(rememberName('   ')).toEqual([])
  })

  it('方向建议默认开启，关掉后记住', () => {
    expect(loadAdviceEnabled()).toBe(true)
    saveAdviceEnabled(false)
    expect(loadAdviceEnabled()).toBe(false)
    saveAdviceEnabled(true)
    expect(loadAdviceEnabled()).toBe(true)
  })
})