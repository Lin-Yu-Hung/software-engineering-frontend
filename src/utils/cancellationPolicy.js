import { getTodayTaipei, formatTaipeiDate } from './taipeiTime.js'

// 取消與退款政策（規格書 5.4 (4)）
// - 整筆取消；以訂單「最早時段日期」與「送出當下日期」（皆為台灣時間，23:59 為日分界）計算天數
// - daysBefore ≥ 5：預設退款 100%
// - 1 ≤ daysBefore ≤ 4：預設退款 50%，無條件捨去至整數
// - daysBefore = 0（預約日當天）：不可線上直接取消，改走特殊取消申請
// - 已開始（已達最早時段開始時間）或已報到：不可取消、不可申請
// 注意：此處僅為前端試算顯示，實際退款金額以場館審核為準。

export const FULL_REFUND_MIN_DAYS = 5

const DAY_MS = 24 * 60 * 60 * 1000

function dateStrToUtcMs(dateStr) {
  const [y, m, d] = dateStr.split('-').map(Number)
  return Date.UTC(y, m - 1, d)
}

// 兩個 YYYY-MM-DD 之間相差的日曆天數（to − from）
export function calendarDaysBetween(fromDateStr, toDateStr) {
  return Math.round((dateStrToUtcMs(toDateStr) - dateStrToUtcMs(fromDateStr)) / DAY_MS)
}

// 取得訂單最早時段的開始時間（ISO 字串）
export function getEarliestStartAt(order) {
  const starts = (order?.items || [])
    .map((item) => item.startAt)
    .filter(Boolean)
    .sort((a, b) => new Date(a) - new Date(b))
  return starts[0] || null
}

/**
 * 計算訂單的取消資格與預設退款試算。
 * @param {object} order 後端 OrderResponse
 * @param {Date} [now] 目前時間（測試用可注入）
 * @returns {{
 *   kind: 'NOT_APPLICABLE' | 'BLOCKED' | 'SAME_DAY' | 'GENERAL',
 *   reason: string,
 *   daysBefore: number | null,
 *   bookingDate: string | null,
 *   rate: number,
 *   refundAmount: number,
 *   isPaid: boolean,
 * }}
 */
export function evaluateCancellation(order, now = new Date()) {
  const isPaid = order?.paymentStatus === 'PAID'
  const base = { daysBefore: null, bookingDate: null, rate: 0, refundAmount: 0, isPaid }

  if (!order || !['PENDING_PAYMENT', 'CONFIRMED'].includes(order.status)) {
    return { ...base, kind: 'NOT_APPLICABLE', reason: '此訂單狀態無法取消' }
  }

  const earliestStartAt = getEarliestStartAt(order)
  if (!earliestStartAt) {
    return { ...base, kind: 'NOT_APPLICABLE', reason: '訂單沒有有效時段' }
  }

  const bookingDate = formatTaipeiDate(earliestStartAt)
  const todayStr = getTodayTaipei(now.toISOString())
  const daysBefore = calendarDaysBetween(todayStr, bookingDate)
  const withDays = { ...base, daysBefore, bookingDate }

  if (order.checkedInAt) {
    return { ...withDays, kind: 'BLOCKED', reason: '已完成報到，無法取消或申請' }
  }
  if (new Date(earliestStartAt).getTime() <= now.getTime()) {
    return { ...withDays, kind: 'BLOCKED', reason: '預約已開始，無法取消或申請' }
  }

  if (daysBefore <= 0) {
    return {
      ...withDays,
      kind: 'SAME_DAY',
      reason: '預約日當天不可線上直接取消，需提出特殊取消申請',
    }
  }

  const total = Number(order.totalAmount) || 0
  const rate = daysBefore >= FULL_REFUND_MIN_DAYS ? 100 : 50
  const refundAmount = isPaid ? (rate === 100 ? total : Math.floor(total * 0.5)) : 0

  return {
    ...withDays,
    kind: 'GENERAL',
    reason:
      rate === 100
        ? `預約日 ${FULL_REFUND_MIN_DAYS} 天前（含）以上取消`
        : '預約日 1～4 天前取消',
    rate,
    refundAmount,
  }
}

/**
 * 取得訂單的取消資格（V9）：以後端回傳的 order.cancellationPolicy 為準（後端時鐘計算），
 * 舊版後端沒有此欄位時才退回前端 evaluateCancellation() 試算。
 * @returns {ReturnType<typeof evaluateCancellation> & {
 *   canCancel: boolean, canRequestSpecialCancellation: boolean, source: 'backend' | 'local'
 * }}
 */
export function resolveCancellationPolicy(order, now = new Date()) {
  const backend = order?.cancellationPolicy
  if (backend && backend.kind) {
    return {
      ...backend,
      rate: Number(backend.rate) || 0,
      refundAmount: Number(backend.refundAmount) || 0,
      canCancel: Boolean(backend.canCancel),
      canRequestSpecialCancellation: Boolean(backend.canRequestSpecialCancellation),
      source: 'backend',
    }
  }
  const local = evaluateCancellation(order, now)
  const specialStatus = order?.specialCancelStatus || 'NONE'
  return {
    ...local,
    canCancel: local.kind === 'GENERAL',
    canRequestSpecialCancellation:
      local.kind === 'SAME_DAY' && order?.status === 'CONFIRMED' && specialStatus === 'NONE',
    source: 'local',
  }
}
