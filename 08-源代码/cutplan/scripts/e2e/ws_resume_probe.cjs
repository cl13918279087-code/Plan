'use strict';
/**
 * E-04：WebSocket 断线补发 / RESUME 真实链路验证。
 *
 * 只验「真实链路」：真 WebSocket 连 18080、真 REST 触发事件、真断开重连。
 * 不进浏览器（协议层才是这一片的风险点，浏览器只是它的消费者）。
 *
 * 断言：
 *  1. 连接后能收到实时事件（TASK_STRUCTURE_CHANGED）
 *  2. 断线期间产生的事件，重连带 lastSeq 后逐条补发，且 seq 连续无空洞
 *  3. 补发的就是漏掉的那几条，不重复推已确认的
 *  4. 连接态发 RESUME{lastSeq} 也能补（浏览器构造器不能带查询串，只能走帧）
 *  5. 未知帧被忽略且连接不断（协议只有一条上行帧）
 *  6. 事件 seq 严格递增
 *
 * 退出码 = 失败条数。
 */
const { execFileSync } = require('node:child_process');
const path = require('node:path');

const BASE = process.env.E2E_BASE || 'http://127.0.0.1:18080';
const WS_BASE = BASE.replace(/^http/, 'ws');
const USER = '5001';
const ROOT = path.resolve(__dirname, '../..');

let ok = 0;
const fails = [];
function check(desc, cond, detail) {
  if (cond) { ok += 1; console.log(`PASS | ${desc} | ${detail || ''}`); }
  else { fails.push(desc); console.log(`FAIL | ${desc} | ${detail || ''}`); }
}

async function api(method, p, body) {
  const res = await fetch(BASE + p, {
    method,
    headers: { 'X-User-Id': USER, 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  let json;
  try { json = JSON.parse(text); } catch { json = { raw: text.slice(0, 200) }; }
  return { status: res.status, json };
}

function seedPlan(code) {
  execFileSync('bash', ['scripts/deploy/seed_first_plan.sh', code, 'WS补发演练（一次性）', USER], {
    cwd: ROOT,
    env: { ...process.env, DB_HOST: '127.0.0.1', DB_NAME: 'cutplan_perf',
           DB_USER: 'clzxr', DB_PASSWORD: 'cutplan_dev' },
    stdio: 'pipe',
  });
  const out = execFileSync('psql', ['-h', '127.0.0.1', '-U', 'clzxr', '-d', 'cutplan_perf', '-qtAX', '-c',
    `SELECT id FROM plan WHERE plan_code='${code}' AND deleted_at IS NULL`],
    { env: { ...process.env, PGPASSWORD: 'cutplan_dev', LC_ALL: 'en_US.UTF-8' }, encoding: 'utf8' });
  return Number(out.trim());
}

/** 一个连接 + 收帧队列，方便按条件等待。 */
class Client {
  constructor(planId, lastSeq = 0, userId = USER) {
    this.events = [];
    this.raw = [];
    this.closed = false;
    const url = `${WS_BASE}/ws/plan/${planId}?userId=${userId}&lastSeq=${lastSeq}`;
    this.ws = new WebSocket(url);
    this.opened = new Promise((resolve, reject) => {
      this.ws.addEventListener('open', () => resolve());
      this.ws.addEventListener('error', (e) => reject(new Error('ws error: ' + (e.message || 'unknown'))));
    });
    this.ws.addEventListener('message', (ev) => {
      const data = JSON.parse(ev.data);
      this.raw.push(data);
      if (data.type !== 'RESYNC') this.events.push(data);
    });
    this.ws.addEventListener('close', () => { this.closed = true; });
  }
  async waitFor(pred, timeoutMs = 5000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const hit = this.events.find(pred);
      if (hit) return hit;
      await new Promise((r) => setTimeout(r, 50));
    }
    return null;
  }
  send(obj) { this.ws.send(JSON.stringify(obj)); }
  close() { try { this.ws.close(); } catch { /* 已关 */ } }
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

(async () => {
  const code = `E2E-WS-${new Date().toTimeString().slice(0, 8).replace(/:/g, '')}`;
  const planId = seedPlan(code);
  console.log(`演练计划 code=${code} id=${planId}`);

  // 1) 连上后收实时事件
  const c1 = new Client(planId, 0);
  await c1.opened;
  const r1 = await api('POST', `/api/v1/plans/${planId}/tasks`, {
    name: 'WS演练A', durationValue: 60, durationUnit: 'MINUTE',
    planStart: '2027-03-01T09:00:00+08:00', planFinish: '2027-03-01T10:00:00+08:00',
  });
  const pkA = typeof r1.json.data === 'object' ? r1.json.data.taskPk : r1.json.data;
  const ev1 = await c1.waitFor((e) => e.type === 'TASK_STRUCTURE_CHANGED');
  check('1 连接后收到实时事件', !!ev1, `http=${r1.status} seq=${ev1 && ev1.seq}`);
  const seqAtBreak = ev1 ? ev1.seq : 0;

  // 2) 断线
  c1.close();
  await sleep(300);
  check('2 连接已断开', c1.closed === true, `closed=${c1.closed}`);

  // 3) 断线期间产生两条事件：建 B、改 A
  await api('POST', `/api/v1/plans/${planId}/tasks`, { name: 'WS演练B', durationValue: 30, durationUnit: 'MINUTE' });
  const r2 = await api('PATCH', `/api/v1/tasks/${pkA}`, { name: 'WS演练A改', version: 0 });
  check('3 断线期间 REST 写成功', r2.json.code === '0', `patch=http=${r2.status} code=${r2.json.code}`);

  // 4) 带 lastSeq 重连 → 补发
  const c2 = new Client(planId, seqAtBreak);
  await c2.opened;
  await sleep(600);
  const replayed = c2.raw.filter((e) => e.type !== 'RESYNC');
  const seqs = replayed.map((e) => e.seq);
  check('4 重连补发漏掉的事件', replayed.length >= 2,
    `replayed=${replayed.length} seqs=${seqs.join(',')} types=${replayed.map((e) => e.type).join(',')}`);
  const contiguous = seqs.every((s, i) => i === 0 ? s === seqAtBreak + 1 : s === seqs[i - 1] + 1);
  check('5 补发 seq 连续无空洞', contiguous, `seqs=${seqs.join(',')}`);
  check('6 不重推已确认事件', !seqs.some((s) => s <= seqAtBreak), `break=${seqAtBreak}`);

  // 7) 连接态发 RESUME 帧（浏览器无法带查询串时的入口）
  c2.events.length = 0;
  c2.raw.length = 0;
  c2.send({ type: 'RESUME', lastSeq: seqAtBreak });
  await sleep(600);
  const viaFrame = c2.raw.filter((e) => e.type !== 'RESYNC');
  check('7 RESUME 帧同样能补发', viaFrame.length >= 2 && viaFrame[0].seq === seqAtBreak + 1,
    `count=${viaFrame.length} first=${viaFrame[0] && viaFrame[0].seq}`);

  // 8) 未知帧被忽略，连接不断
  c2.send({ type: 'PING' });
  await sleep(200);
  const r3 = await api('POST', `/api/v1/plans/${planId}/tasks`, { name: 'WS演练C', durationValue: 15, durationUnit: 'MINUTE' });
  const evC = await c2.waitFor((e) => e.type === 'TASK_STRUCTURE_CHANGED' && e.seq > 0);
  check('8 未知帧不导致断连', !c2.closed && !!evC, `http=${r3.status} seq=${evC && evC.seq}`);

  // 9) seq 严格递增（整条流）
  const all = c2.raw.filter((e) => e.type !== 'RESYNC').map((e) => e.seq);
  const mono = all.every((s, i) => i === 0 || s > all[i - 1]);
  check('9 事件 seq 严格递增', mono, `seqs=${all.join(',')}`);

  c2.close();
  await sleep(200);

  console.log(`\nSUMMARY: ${ok}/${ok + fails.length} 通过，失败: ${fails.join('; ') || '无'}`);
  console.log(`PLAN_ID=${planId} CODE=${code}`);
  process.exit(fails.length);
})().catch((e) => {
  console.error('探针异常:', e && e.stack || e);
  process.exit(99);
});
