// Demo 當天的後台假資料：透過後台 API 建立代訂與維修封場。
//   node scripts/seed-demo-day.mjs --dry-run   只檢查空檔，不登入、不寫入
//   node scripts/seed-demo-day.mjs             建立（重跑不會重複建立）
//   node scripts/seed-demo-day.mjs --clean     Demo 後清除此腳本建立的資料
// 管理員帳密於執行時輸入，不會寫入檔案。
import { randomUUID } from 'node:crypto'
import { existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { createInterface } from 'node:readline'
import { fileURLToPath } from 'node:url'

const DATE = '2026-12-30'
const BASE = new URL(process.env.DEMO_API_URL || 'https://ccu-booking-api-1fd823.azurewebsites.net').origin
const STATE = resolve(dirname(fileURLToPath(import.meta.url)), '../tmp/demo-day.json')
const clean = process.argv.includes('--clean')
const dryRun = process.argv.includes('--dry-run')

// 第 1 場地 20:00 留給會員線上預約（特殊取消），第 2 場地 20:00 留給現場示範代訂
const RESERVED = [[1, 20], [2, 20]]
const ORDERS = [
  // [場地, [時段], 姓名, 來源, 收款方式, 備註]
  [1, [18], '黃志明', 'PHONE', 'CASH', '需租借球拍 2 支'],
  [1, [21], '吳佳玲', 'PHONE', 'ONSITE_CARD', ''],
  [2, [18, 19], '中正羽球社', 'WALK_IN', 'CASH', '社團固定練習'],
  [3, [20, 21], '張雅婷', 'PHONE', 'CASH', ''],
  [4, [18, 19, 20], '科技公司球隊', 'PHONE', 'ONSITE_CARD', '共 12 人'],
  [5, [19, 20], '李建宏', 'WALK_IN', 'CASH', ''],
  [1, [10, 11], '王淑芬', 'PHONE', 'CASH', ''],
  [2, [14, 15], '劉家豪', 'WALK_IN', 'ONSITE_CARD', ''],
  [3, [9, 10], '晨間球友會', 'PHONE', 'CASH', ''],
  [4, [13, 14], '蔡宜君', 'WALK_IN', 'CASH', ''],
  [5, [16, 17], '許文傑', 'PHONE', 'CASH', ''],
]
const BLOCKS = [[3, [18, 19], '燈具檢修']]

async function api(method, path, { body, token, key } = {}) {
  const response = await fetch(`${BASE}/api/v1${path}`, {
    method,
    redirect: 'error',
    signal: AbortSignal.timeout(120000), // Azure 冷啟動可能超過一分鐘
    headers: {
      ...(body ? { 'Content-Type': 'application/json' } : {}),
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(key ? { 'Idempotency-Key': key } : {}),
    },
    body: body ? JSON.stringify(body) : undefined,
  })
  const text = await response.text()
  let data = null
  try { data = text ? JSON.parse(text) : null } catch { /* 非 JSON 回應 */ }
  if (!response.ok) {
    throw Object.assign(new Error(data?.message || `HTTP ${response.status}`), { status: response.status, code: data?.code })
  }
  return data
}

function ask(question, hidden = false) {
  const rl = createInterface({ input: process.stdin, output: process.stdout, terminal: process.stdin.isTTY })
  return new Promise((done, fail) => {
    rl.question(question, (answer) => { done(answer); rl.close(); if (hidden) console.log() })
    rl.once('close', () => fail(new Error('輸入中斷，尚未登入，也沒有寫入任何資料')))
    if (hidden) rl._writeToOutput = () => {}
  })
}

async function loginAdmin() {
  const email = (process.env.DEMO_ADMIN_EMAIL || await ask('管理員 Email：')).trim()
  const password = process.env.DEMO_ADMIN_PASSWORD || await ask('密碼（不會顯示）：', true)
  const session = await api('POST', '/auth/login', { body: { email, password } })
  if (!session.user?.roles?.includes('ADMIN')) throw new Error('此帳號不是管理員 (ADMIN)')
  return session.accessToken
}

const saveState = (state) => {
  mkdirSync(dirname(STATE), { recursive: true })
  writeFileSync(STATE, JSON.stringify(state, null, 2))
}
const loadState = () => (existsSync(STATE) ? JSON.parse(readFileSync(STATE, 'utf8')) : null)

async function seed() {
  const state = loadState() || { base: BASE, runId: randomUUID().slice(0, 8), created: {} }
  if (state.base !== BASE) throw new Error(`tmp/demo-day.json 屬於 ${state.base}，請先對該環境執行 --clean`)

  const grid = await api('GET', `/availability?date=${DATE}`)
  const slot = (courtNo, hour) => {
    const court = grid.courts.find((c) => c.name === `第 ${courtNo} 場地`)
    const at = Date.parse(`${DATE}T${String(hour).padStart(2, '0')}:00:00+08:00`)
    const found = court && grid.slots.find((s) => s.courtId === court.id && Date.parse(s.startAt) === at)
    if (!found) throw new Error(`找不到第 ${courtNo} 場地 ${hour}:00`)
    return found
  }
  const jobs = [
    ...ORDERS.map(([court, hours, name, source, paymentMethod, notes], i) => ({
      key: `order-${i}`, court, hours, label: name, path: '/backoffice/orders',
      body: { source, paymentMethod, customer: { name, phone: `09000000${String(i + 1).padStart(2, '0')}` }, notes },
    })),
    ...BLOCKS.map(([court, hours, reason], i) => ({
      key: `block-${i}`, court, hours, label: `封場：${reason}`, path: '/backoffice/blocks', body: { reason },
    })),
  ].filter((job) => !state.created[job.key])

  for (const [court, hour] of RESERVED) {
    if (slot(court, hour).status !== 'AVAILABLE') console.log(`注意：第 ${court} 場地 ${hour}:00 已不是空場（Demo 預留時段）`)
  }
  const token = dryRun ? null : await loginAdmin()
  let failed = 0
  for (const job of jobs) {
    const where = `第 ${job.court} 場地 ${job.hours[0]}:00–${job.hours.at(-1) + 1}:00 ${job.label}`
    const slots = job.hours.map((hour) => slot(job.court, hour))
    if (dryRun) {
      const ok = slots.every((s) => s.status === 'AVAILABLE')
      if (!ok) failed += 1
      console.log(`${ok ? '可建立' : '被占用'}  ${where}`)
      continue
    }
    try {
      const items = slots.map(({ courtId, startAt }) => ({ courtId, startAt }))
      const result = await api('POST', job.path, { token, key: `demo-${state.runId}-${job.key}`, body: { ...job.body, items } })
      state.created[job.key] = result.id
      saveState(state)
      console.log(`已建立  ${where}`)
    } catch (error) {
      failed += 1
      console.log(`略過    ${where}（${error.message}）`)
    }
  }
  console.log(`\n${DATE}：${jobs.length - failed} 筆${dryRun ? '可建立' : '完成'}，${failed} 筆${dryRun ? '被占用' : '略過'}。`)
}

async function cleanup() {
  const state = loadState()
  if (!state) return console.log('沒有可清除的紀錄 (tmp/demo-day.json)。')
  if (state.base !== BASE) throw new Error(`紀錄屬於 ${state.base}，與目前目標不同`)
  const token = await loginAdmin()
  for (const [key, id] of Object.entries(state.created)) {
    try {
      if (key.startsWith('block-')) {
        await api('DELETE', `/backoffice/blocks/${id}`, { token })
      } else {
        const order = await api('GET', `/backoffice/orders/${id}`, { token })
        if (order.checkedInAt) {
          await api('POST', `/backoffice/orders/${id}/check-in-reversals`, { token, body: { expectedVersion: order.version } })
        }
        if (order.status !== 'CANCELLED') {
          await api('POST', `/backoffice/orders/${id}/cancellations`, { token, body: { reason: 'Demo 資料清除' } })
        }
      }
      delete state.created[key]
      saveState(state)
      console.log(`已清除 ${key}`)
    } catch (error) {
      console.log(`無法清除 ${key}（${error.message}）`)
    }
  }
  if (Object.keys(state.created).length === 0) rmSync(STATE)
  else console.log('已開始的時段依規則不可取消，會保留為歷史紀錄。')
}

try {
  console.log(`目標：${BASE}`)
  await (clean ? cleanup() : seed())
} catch (error) {
  console.error(`執行失敗：${error.message}`)
  process.exitCode = 1
}
