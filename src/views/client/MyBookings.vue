<script setup>
import { ref, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { getMyOrders, cancelMyOrder, getCourts, getOrder, requestSpecialCancellation } from '../../api/booking.js'
import { isAuthenticated, userRoles, login } from '../../stores/authStore.js'
import { getTodayTaipei, formatTaipeiDate, formatTaipeiHour, formatTaipeiDateTime } from '../../utils/taipeiTime.js'
import { resolveCancellationPolicy, FULL_REFUND_MIN_DAYS } from '../../utils/cancellationPolicy.js'

const router = useRouter()
const route = useRoute()

const today = getTodayTaipei()

// ==============================
// ECPay 付款回傳處理
// ==============================
const paymentResult = ref(null) // 'success' | 'failed' | 'unknown' | null
const paymentOrderId = ref(null)
const paymentOrderStatus = ref(null) // 從 API 查到的真實狀態

const handleEcpayReturn = async () => {
  const { orderId, payment } = route.query
  if (!orderId || !payment) return

  paymentOrderId.value = orderId
  paymentResult.value = payment

  // 清除網址中的查詢參數，避免重新整理時重複觸發
  router.replace({ path: '/my-bookings' })

  // 查詢訂單真實狀態，若還是 PENDING_PAYMENT 則最多重試 3 次（每次間隔 2 秒）
  let attempts = 0
  const maxAttempts = 3
  const poll = async () => {
    try {
      const order = await getOrder(orderId)
      paymentOrderStatus.value = order.status
      if (order.status === 'PENDING_PAYMENT' && attempts < maxAttempts) {
        attempts++
        setTimeout(poll, 2000)
      }
    } catch {
      // 查不到就沿用 URL 傳來的 payment 結果顯示
    }
  }
  await poll()
}

// ==============================
// 未登入狀態
// ==============================
const isMember = computed(() =>
  isAuthenticated.value && userRoles.value.includes('MEMBER'),
)

const loginForm = ref({ email: '', password: '' })
const loginError = ref('')
const loginLoading = ref(false)

const handleLogin = async () => {
  if (!loginForm.value.email || !loginForm.value.password) {
    loginError.value = '請輸入帳號與密碼'
    return
  }
  loginLoading.value = true
  loginError.value = ''
  try {
    await login(loginForm.value.email, loginForm.value.password)
    await loadData()
  } catch (err) {
    loginError.value = err?.message || '帳號或密碼錯誤'
  } finally {
    loginLoading.value = false
  }
}

// ==============================
// 資料載入
// ==============================
const ordersData = ref([])
let loadedDate = null // 上次載入時的台灣日期；跨日後重新向後端取得 cancellationPolicy
const courtMap = ref({})
const loading = ref(false)
const error = ref(null)

const loadData = async ({ silent = false } = {}) => {
  if (!isMember.value) return
  if (!silent) loading.value = true
  error.value = null
  try {
    const [ordersRes, courtsRes] = await Promise.all([
      getMyOrders({ size: 50 }),
      getCourts(),
    ])
    ordersData.value = ordersRes.content || []
    courtMap.value = courtsRes.reduce((m, c) => { m[c.id] = c; return m }, {})
    loadedDate = getTodayTaipei()
  } catch (err) {
    if (!silent) error.value = err?.message || '訂單載入失敗，請重新整理'
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  await handleEcpayReturn()
  await loadData()
})

// ==============================
// 資料轉換（order + items → 顯示用 flat 清單）
// ==============================
const STATUS_MAP = {
  CONFIRMED: 'confirmed',
  PENDING_PAYMENT: 'pending',
  CANCELLED: 'cancelled',
  EXPIRED: 'cancelled',
}

const getPaymentLabel = (order) => {
  if (order.paymentStatus === 'PAID') {
    if (order.paymentMethod === 'CREDIT_CARD') return '線上刷卡 (已付)'
    if (order.paymentMethod === 'ONSITE_CARD') return '現場刷卡 (已付)'
    return '現金 (已付)'
  }
  if (order.paymentMethod === 'CASH') return '現場現金'
  if (order.paymentMethod === 'ONSITE_CARD') return '現場刷卡'
  if (order.status === 'CANCELLED' || order.status === 'EXPIRED') return '未付款 / 無需退款'
  return '尚未付款'
}

const isSlotPeak = (startAtStr) => {
  const hour = parseInt(formatTaipeiHour(startAtStr).split(':')[0], 10)
  const dt = new Date(startAtStr)
  const dow = dt.toLocaleString('en-US', { weekday: 'short', timeZone: 'Asia/Taipei' })
  return hour >= 18 || dow === 'Sat' || dow === 'Sun'
}

// 取消資格以後端 cancellationPolicy 為準（後端時鐘）；停留頁面時每 5 分鐘或跨日即重新查詢，
// 避免使用過期的按鈕狀態。後端仍會在送出時重新檢查，不符時回 409。
const nowTick = ref(new Date())
let nowTimer = null
let tickCount = 0
onMounted(() => {
  nowTimer = setInterval(() => {
    nowTick.value = new Date()
    tickCount += 1
    const dateChanged = loadedDate && getTodayTaipei() !== loadedDate
    if (dateChanged || tickCount % 5 === 0) loadData({ silent: true })
  }, 60 * 1000)
})
onBeforeUnmount(() => {
  if (nowTimer) clearInterval(nowTimer)
})

// 以「訂單」為單位顯示：一筆訂單含多個時段時只能整筆取消（規格 4.2 / 5.4）
const bookings = computed(() => {
  const result = []
  for (const order of ordersData.value) {
    const sortedItems = [...(order.items || [])].sort(
      (a, b) => new Date(a.startAt) - new Date(b.startAt),
    )
    const slots = sortedItems.map((item) => {
      const court = courtMap.value[item.courtId] || {}
      return {
        itemId: item.id,
        date: formatTaipeiDate(item.startAt),
        courtName: court.name || `場地 (${item.courtId.slice(0, 6)})`,
        courtType: court.type || '',
        slot: formatTaipeiHour(item.startAt),
        endSlotStr: formatTaipeiHour(item.endAt),
        price: item.unitPrice,
        isPeak: isSlotPeak(item.startAt),
      }
    })
    result.push({
      orderId: order.id,
      id: order.orderNumber,
      status: STATUS_MAP[order.status] || 'cancelled',
      payment: getPaymentLabel(order),
      checkedIn: Boolean(order.checkedInAt),
      createdAt: formatTaipeiDateTime(order.createdAt),
      totalAmount: order.totalAmount,
      paid: order.paymentStatus === 'PAID',
      refundStatus: order.refundStatus,
      cancellationReason: order.cancellationReason,
      suggestedRefundAmount: order.suggestedRefundAmount,
      approvedRefundAmount: order.approvedRefundAmount,
      specialCancelStatus: order.specialCancelStatus || 'NONE',
      specialCancelReason: order.specialCancelReason,
      reviewNote: order.reviewNote,
      rawStatus: order.status,
      firstDate: slots[0]?.date || '',
      lastDate: slots[slots.length - 1]?.date || '',
      slots,
      policy: resolveCancellationPolicy(order, nowTick.value),
    })
  }
  return result.sort((a, b) => a.firstDate.localeCompare(b.firstDate))
})

const isUpcoming = (b) => b.lastDate >= today && b.status !== 'cancelled'

// ==============================
// Tab 過濾
// ==============================
const activeTab = ref('upcoming')

const tabs = [
  { value: 'upcoming', label: '即將到來', icon: 'mdi-calendar-arrow-right' },
  { value: 'past',     label: '歷史紀錄', icon: 'mdi-history' },
  { value: 'all',      label: '全部',     icon: 'mdi-format-list-bulleted' },
]

const filteredBookings = computed(() => {
  return bookings.value.filter((b) => {
    if (activeTab.value === 'upcoming') return isUpcoming(b)
    if (activeTab.value === 'past') return !isUpcoming(b)
    return true
  })
})

// ==============================
// 取消預約
// ==============================
const cancelDialog = ref(false)
const cancelTarget = ref(null)
const cancelReason = ref('')
const cancelling = ref(false)
const cancelError = ref('')

const statusConfig = {
  confirmed: { color: 'success', label: '預約確認',  icon: 'mdi-check-circle' },
  pending:   { color: 'warning', label: '待付款',    icon: 'mdi-clock-outline' },
  cancelled: { color: 'error',   label: '已取消/逾期', icon: 'mdi-close-circle' },
}

// 彈窗內的取消資格：開啟時計算，視窗開著時隨訂單重新載入／時間更新；
// 關閉後不再更新，避免取消成功後淡出動畫期間閃出「此訂單狀態無法取消」
const cancelPolicy = ref(null)
const refreshCancelPolicy = () => {
  if (!cancelTarget.value) {
    cancelPolicy.value = null
    return
  }
  const order = ordersData.value.find((o) => o.id === cancelTarget.value.orderId)
  cancelPolicy.value = order ? resolveCancellationPolicy(order, nowTick.value) : null
}
watch([ordersData, nowTick], () => {
  if (cancelDialog.value) refreshCancelPolicy()
})

const openCancelDialog = (booking) => {
  cancelTarget.value = booking
  cancelReason.value = ''
  cancelError.value = ''
  refreshCancelPolicy()
  cancelDialog.value = true
}

// 後端狀態已改變的錯誤：重新載入並顯示對應說明
const RELOAD_CODES = [
  'SAME_DAY_CANCELLATION_REQUIRED',
  'SPECIAL_CANCELLATION_SAME_DAY_ONLY',
  'SPECIAL_CANCELLATION_EXISTS',
  'ORDER_CHECKED_IN',
  'BOOKING_ALREADY_STARTED',
  'VERSION_CONFLICT',
]
const CANCEL_ERROR_TEXT = {
  SAME_DAY_CANCELLATION_REQUIRED: '已進入預約日當天，無法直接取消；請改提出特殊取消申請。',
  SPECIAL_CANCELLATION_SAME_DAY_ONLY: '特殊取消申請僅限預約日當天提出，請改用一般取消。',
  SPECIAL_CANCELLATION_EXISTS: '此訂單已提出過特殊取消申請，請查看審核結果。',
  ORDER_CHECKED_IN: '此訂單已完成報到，無法取消或申請。',
  BOOKING_ALREADY_STARTED: '預約時段已開始，無法取消或申請。',
}
const handleActionError = async (err, fallback) => {
  const text = CANCEL_ERROR_TEXT[err?.code] || err?.message || fallback
  if (RELOAD_CODES.includes(err?.code)) await loadData({ silent: true })
  return text
}

const confirmCancel = async () => {
  if (!cancelTarget.value) return
  const reason = cancelReason.value.trim()
  if (!reason) {
    cancelError.value = '請填寫取消原因'
    return
  }
  const latest = ordersData.value.find((o) => o.id === cancelTarget.value.orderId)
  const policy = latest ? resolveCancellationPolicy(latest, new Date()) : null
  if (!policy || !policy.canCancel) {
    cancelError.value = policy?.reason || '此訂單目前無法線上取消'
    return
  }
  cancelling.value = true
  cancelError.value = ''
  try {
    await cancelMyOrder(cancelTarget.value.orderId, reason)
    cancelDialog.value = false
    await loadData()
  } catch (err) {
    cancelError.value = await handleActionError(err, '取消失敗，請再試一次')
  } finally {
    cancelling.value = false
  }
}

// ==============================
// 預約日當天特殊取消申請（V9）
// ==============================
const specialDialog = ref(false)
const specialTarget = ref(null)
const specialReason = ref('')
const specialSubmitting = ref(false)
const specialError = ref('')

const openSpecialDialog = (booking) => {
  specialTarget.value = booking
  specialReason.value = ''
  specialError.value = ''
  specialDialog.value = true
}

const submitSpecial = async () => {
  if (!specialTarget.value) return
  const reason = specialReason.value.trim()
  if (!reason) {
    specialError.value = '請填寫申請原因'
    return
  }
  specialSubmitting.value = true
  specialError.value = ''
  try {
    await requestSpecialCancellation(specialTarget.value.orderId, reason)
    specialDialog.value = false
    await loadData()
  } catch (err) {
    specialError.value = await handleActionError(err, '申請送出失敗，請再試一次')
  } finally {
    specialSubmitting.value = false
  }
}

// 取消／退款／特殊申請結果（顯示後端保存的金額，不用會隨日期變動的即時 refundAmount）
const formatAmount = (v) => (v === null || v === undefined ? '—' : `$${v}`)
const getResultNotice = (b) => {
  if (b.specialCancelStatus === 'PENDING') {
    return { tone: 'amber', icon: 'mdi-timer-sand', title: '特殊取消審核中（預約仍有效）',
      lines: [`申請原因：${b.specialCancelReason || '—'}`, '場館審核完成前時段不會釋出，請留意審核結果。'] }
  }
  if (b.specialCancelStatus === 'APPROVED') {
    const amt = Number(b.approvedRefundAmount) || 0
    return { tone: 'emerald', icon: 'mdi-check-decagram', title: '特殊取消已核准，預約已取消',
      lines: [
        amt > 0 ? `核定退款金額：${formatAmount(amt)}（待場館辦理退款）` : '核定退款金額：$0（不退款）',
        b.reviewNote ? `審核說明：${b.reviewNote}` : '',
      ].filter(Boolean) }
  }
  if (b.specialCancelStatus === 'REJECTED') {
    return { tone: 'rose', icon: 'mdi-close-octagon', title: '特殊取消不核准，原預約仍有效',
      lines: [`不核准原因：${b.reviewNote || '—'}`, `申請原因：${b.specialCancelReason || '—'}`] }
  }
  if (b.rawStatus !== 'CANCELLED' || !b.paid) return null
  if (b.refundStatus === 'PENDING_REVIEW') {
    return { tone: 'amber', icon: 'mdi-cash-clock', title: '退款待審核',
      lines: [`依政策建議退款：${formatAmount(b.suggestedRefundAmount)}，實際金額以場館審核為準。`] }
  }
  if (b.refundStatus === 'APPROVED') {
    return { tone: 'emerald', icon: 'mdi-cash-check', title: '退款已核准（待場館辦理）',
      lines: [
        `核定退款金額：${formatAmount(b.approvedRefundAmount)}`,
        '線上刷卡將退回原信用卡（入帳時間依發卡銀行）；現場付款請至櫃台辦理。',
        b.reviewNote ? `審核說明：${b.reviewNote}` : '',
      ].filter(Boolean) }
  }
  if (b.refundStatus === 'REFUNDED') {
    return { tone: 'emerald', icon: 'mdi-cash-check', title: '已完成退款',
      lines: [`退款金額：${formatAmount(b.approvedRefundAmount)}`] }
  }
  if (b.refundStatus === 'REJECTED') {
    return { tone: 'rose', icon: 'mdi-cash-remove', title: '退款不核准',
      lines: [`原因：${b.reviewNote || '—'}`] }
  }
  return null
}
const NOTICE_CLASS = {
  amber: 'bg-amber-50 border-amber-200 text-amber-800',
  emerald: 'bg-emerald-50 border-emerald-200 text-emerald-800',
  rose: 'bg-rose-50 border-rose-200 text-rose-800',
}
</script>

<template>
  <div class="max-w-3xl mx-auto px-6 py-8 space-y-6">

    <!-- 頂部標題列 -->
    <div class="flex items-center justify-between gap-3 flex-wrap">
      <div class="flex items-center gap-3">
        <v-btn variant="text" color="grey-darken-1" icon="mdi-arrow-left" size="small"
               @click="router.push('/')"></v-btn>
        <div>
          <h1 class="text-xl font-bold text-slate-800 flex items-center gap-2">
            <v-icon icon="mdi-bookmark-multiple" color="primary" size="22"></v-icon>
            我的預約紀錄
          </h1>
          <p class="text-xs text-slate-400 mt-0.5">查看與管理您的所有羽球場地預約</p>
        </div>
      </div>
      <v-btn color="primary" variant="flat" rounded="lg" size="small"
             prepend-icon="mdi-plus" @click="router.push('/')">
        新增預約
      </v-btn>
    </div>

    <!-- ECPay 付款結果橫幅 -->
    <div v-if="paymentResult">
      <!-- 付款成功 -->
      <div v-if="paymentResult === 'success' && paymentOrderStatus !== 'PENDING_PAYMENT'"
           class="bg-emerald-50 border border-emerald-200 rounded-xl p-4 flex items-start gap-3">
        <v-icon icon="mdi-check-circle" color="success" size="22" class="mt-0.5 shrink-0"></v-icon>
        <div>
          <p class="text-sm font-bold text-emerald-700">付款成功！</p>
          <p class="text-xs text-emerald-600 mt-0.5">
            訂單已確認，訂單編號：<span class="font-mono font-semibold">{{ paymentOrderId }}</span>
          </p>
        </div>
        <v-btn icon="mdi-close" variant="text" size="x-small" color="grey" class="ml-auto shrink-0"
               @click="paymentResult = null"></v-btn>
      </div>

      <!-- 付款成功但訂單還在 PENDING_PAYMENT（通知未到） -->
      <div v-else-if="paymentResult === 'success' && paymentOrderStatus === 'PENDING_PAYMENT'"
           class="bg-amber-50 border border-amber-200 rounded-xl p-4 flex items-start gap-3">
        <v-icon icon="mdi-clock-outline" color="warning" size="22" class="mt-0.5 shrink-0"></v-icon>
        <div>
          <p class="text-sm font-bold text-amber-700">付款已收到，訂單確認中...</p>
          <p class="text-xs text-amber-600 mt-0.5">系統正在確認付款結果，請稍候並重新整理頁面。</p>
        </div>
        <v-btn icon="mdi-close" variant="text" size="x-small" color="grey" class="ml-auto shrink-0"
               @click="paymentResult = null"></v-btn>
      </div>

      <!-- 付款失敗 -->
      <div v-else-if="paymentResult === 'failed'"
           class="bg-rose-50 border border-rose-200 rounded-xl p-4 flex items-start gap-3">
        <v-icon icon="mdi-close-circle" color="error" size="22" class="mt-0.5 shrink-0"></v-icon>
        <div>
          <p class="text-sm font-bold text-rose-700">付款未成功</p>
          <p class="text-xs text-rose-600 mt-0.5">
            訂單 <span class="font-mono font-semibold">{{ paymentOrderId }}</span> 付款失敗，請重新嘗試或選擇其他付款方式。
          </p>
        </div>
        <v-btn icon="mdi-close" variant="text" size="x-small" color="grey" class="ml-auto shrink-0"
               @click="paymentResult = null"></v-btn>
      </div>

      <!-- 付款結果不明 -->
      <div v-else-if="paymentResult === 'unknown'"
           class="bg-slate-50 border border-slate-200 rounded-xl p-4 flex items-start gap-3">
        <v-icon icon="mdi-help-circle" color="grey" size="22" class="mt-0.5 shrink-0"></v-icon>
        <div>
          <p class="text-sm font-bold text-slate-700">付款結果待確認</p>
          <p class="text-xs text-slate-500 mt-0.5">
            系統尚未收到付款通知，請稍候後重新整理，或聯絡客服確認訂單狀態。
          </p>
        </div>
        <v-btn icon="mdi-close" variant="text" size="x-small" color="grey" class="ml-auto shrink-0"
               @click="paymentResult = null"></v-btn>
      </div>
    </div>

    <!-- 未登入 -->
    <div v-if="!isMember" class="bg-white rounded-xl border border-amber-200 shadow-xs p-6 space-y-4">
      <h3 class="text-sm font-bold text-slate-700 flex items-center gap-2">
        <v-icon icon="mdi-login" size="18" color="primary"></v-icon>
        請先登入會員才能查看預約記錄
      </h3>
      <div class="grid grid-cols-1 sm:grid-cols-2 gap-4">
        <div>
          <label class="text-xs font-semibold text-slate-600 block mb-1.5">電子郵件</label>
          <input v-model="loginForm.email" type="email" placeholder="example@mail.com"
                 class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-emerald-500 bg-white"
                 @keyup.enter="handleLogin" />
        </div>
        <div>
          <label class="text-xs font-semibold text-slate-600 block mb-1.5">密碼</label>
          <input v-model="loginForm.password" type="password" placeholder="••••••••"
                 class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-emerald-500 bg-white"
                 @keyup.enter="handleLogin" />
        </div>
      </div>
      <div v-if="loginError" class="text-xs text-rose-600 font-medium">{{ loginError }}</div>
      <v-btn color="primary" variant="flat" rounded="lg" :loading="loginLoading"
             class="font-semibold" @click="handleLogin">
        登入查看我的預約
      </v-btn>
    </div>

    <!-- 已登入：訂單列表 -->
    <template v-else>
      <!-- Tab 切換 -->
      <div class="flex border-b border-slate-200">
        <button v-for="tab in tabs" :key="tab.value" type="button"
                :class="['py-2.5 px-4 text-xs font-bold border-b-2 transition-colors flex items-center gap-1.5 whitespace-nowrap',
                         activeTab === tab.value
                           ? 'border-emerald-500 text-emerald-600'
                           : 'border-transparent text-slate-500 hover:text-slate-800']"
                @click="activeTab = tab.value">
          <v-icon :icon="tab.icon" size="15"></v-icon>
          {{ tab.label }}
          <span v-if="tab.value === 'upcoming'"
                class="ml-0.5 bg-emerald-100 text-emerald-700 text-2xs font-bold px-1.5 py-0.5 rounded-full">
            {{ bookings.filter(isUpcoming).length }}
          </span>
        </button>
      </div>

      <!-- 載入中 -->
      <div v-if="loading" class="py-12 text-center text-sm text-slate-400">
        正在載入訂單資料...
      </div>

      <!-- 錯誤 -->
      <div v-else-if="error"
           class="bg-rose-50 border border-rose-200 rounded-xl p-4 text-sm text-rose-700 flex items-center gap-2">
        <v-icon icon="mdi-alert-circle" size="18"></v-icon>
        {{ error }}
        <v-btn size="x-small" variant="text" color="error" class="ml-auto" @click="loadData">重試</v-btn>
      </div>

      <!-- 空狀態 -->
      <div v-else-if="filteredBookings.length === 0"
           class="bg-white rounded-2xl border border-dashed border-slate-300 p-12 text-center">
        <v-icon icon="mdi-calendar-blank-outline" size="44" color="grey-lighten-1"></v-icon>
        <p class="text-slate-400 text-sm mt-3 mb-4">目前沒有預約紀錄</p>
        <v-btn color="primary" variant="tonal" rounded="lg" size="small"
               prepend-icon="mdi-plus" @click="router.push('/')">
          立即預約場地
        </v-btn>
      </div>

      <!-- 預約卡片列表 -->
      <div v-else class="space-y-3">
        <div v-for="booking in filteredBookings" :key="booking.orderId"
             class="bg-white rounded-xl border border-slate-200 shadow-xs overflow-hidden">

          <!-- 卡片頂部狀態列 -->
          <div :class="['px-5 py-2.5 flex items-center justify-between border-b',
                        booking.status === 'cancelled' ? 'bg-slate-50 border-slate-100' :
                        booking.status === 'pending'   ? 'bg-amber-50 border-amber-100' :
                                                         'bg-emerald-50 border-emerald-100']">
            <div class="flex items-center gap-2 text-xs text-slate-400">
              <v-icon icon="mdi-receipt-text" size="13"></v-icon>
              <span class="font-mono font-medium">{{ booking.id }}</span>
              <span class="text-slate-300">·</span>
              <span>{{ booking.createdAt }} 建立</span>
            </div>
            <v-chip :color="statusConfig[booking.status].color" variant="flat" size="x-small"
                    :prepend-icon="statusConfig[booking.status].icon" class="!px-2.5 font-bold">
              {{ statusConfig[booking.status].label }}
            </v-chip>
          </div>

          <!-- 卡片主體：訂單內所有時段 -->
          <div class="p-5 space-y-3">
            <div v-for="s in booking.slots" :key="s.itemId" class="flex items-center gap-4 min-w-0">
              <div :class="['w-10 h-10 rounded-xl flex items-center justify-center shrink-0',
                            booking.status === 'cancelled' ? 'bg-slate-100 text-slate-400' : 'bg-emerald-100 text-emerald-600']">
                <v-icon icon="mdi-badminton" size="22"></v-icon>
              </div>
              <div class="min-w-0 flex-1">
                <p :class="['font-bold text-sm truncate',
                            booking.status === 'cancelled' ? 'text-slate-400' : 'text-slate-800']">
                  {{ s.courtName }}
                  <span class="text-xs font-normal text-slate-400 ml-1">{{ s.courtType }}</span>
                </p>
                <div class="flex items-center gap-2 mt-0.5 flex-wrap text-xs text-slate-500">
                  <span class="flex items-center gap-1 whitespace-nowrap">
                    <v-icon icon="mdi-calendar" size="12"></v-icon>
                    {{ s.date }}
                  </span>
                  <span class="flex items-center gap-1 whitespace-nowrap">
                    <v-icon icon="mdi-clock-outline" size="12"></v-icon>
                    {{ s.slot }} ~ {{ s.endSlotStr }}
                  </span>
                  <v-chip :color="s.isPeak ? 'amber' : 'slate'" size="x-small"
                          variant="tonal" class="!px-1.5 font-semibold">
                    {{ s.isPeak ? '尖峰' : '離峰' }}
                  </v-chip>
                </div>
              </div>
              <span class="text-sm font-semibold text-slate-600 shrink-0">${{ s.price }}</span>
            </div>
          </div>

          <!-- 卡片底部：總額、付款、報到、取消 -->
          <div class="px-5 py-3 border-t border-slate-100 flex items-center justify-between gap-3 flex-wrap">
            <div class="flex items-center gap-2 flex-wrap">
              <span class="text-sm font-bold text-emerald-600">總額 ${{ booking.totalAmount }}</span>
              <v-chip size="x-small" color="grey" variant="tonal" class="!px-1.5 font-medium">
                {{ booking.payment }}
              </v-chip>
              <v-chip v-if="booking.checkedIn" color="success" size="x-small"
                      variant="tonal" class="!px-1.5 font-medium">
                <v-icon icon="mdi-check" size="11" class="mr-0.5"></v-icon>已報到
              </v-chip>
              <v-chip v-if="booking.specialCancelStatus === 'PENDING'" color="warning" size="x-small"
                      variant="tonal" class="!px-1.5 font-medium">
                <v-icon icon="mdi-timer-sand" size="11" class="mr-0.5"></v-icon>特殊取消審核中
              </v-chip>
              <v-chip v-else-if="booking.refundStatus === 'PENDING_REVIEW'" color="warning" size="x-small"
                      variant="tonal" class="!px-1.5 font-medium">
                <v-icon icon="mdi-cash-clock" size="11" class="mr-0.5"></v-icon>退款待審核
              </v-chip>
            </div>

            <!-- 一般取消（預約日前 1 天以前，整筆取消；以後端 canCancel 為準） -->
            <v-btn v-if="booking.policy.canCancel"
                   color="error" variant="outlined" size="small" rounded="lg"
                   prepend-icon="mdi-cancel" class="!px-3 font-semibold"
                   @click="openCancelDialog(booking)">
              取消整筆預約
            </v-btn>

            <!-- 預約日當天：不可直接取消，改提出特殊申請（每筆限一次） -->
            <v-btn v-else-if="booking.policy.canRequestSpecialCancellation"
                   color="warning" variant="outlined" size="small" rounded="lg"
                   prepend-icon="mdi-file-document-edit-outline" class="!px-3 font-semibold"
                   @click="openSpecialDialog(booking)">
              提出特殊申請
            </v-btn>

            <!-- 當天待付款：不可申請，放棄付款待保留到期自動釋出 -->
            <span v-else-if="booking.policy.kind === 'SAME_DAY' && booking.rawStatus === 'PENDING_PAYMENT'"
                  class="text-xs text-amber-700 bg-amber-50 border border-amber-200 rounded-lg px-2.5 py-1.5 flex items-center gap-1">
              <v-icon icon="mdi-information-outline" size="14"></v-icon>
              預約日當天不可取消；未付款訂單逾時將自動釋出
            </span>
          </div>

          <div v-if="booking.status === 'cancelled' && booking.cancellationReason"
               class="px-5 pb-3 text-xs text-slate-400">
            取消原因：{{ booking.cancellationReason }}
          </div>

          <!-- 特殊申請進度／退款審核結果 -->
          <div v-if="getResultNotice(booking)" class="px-5 pb-4">
            <div :class="['rounded-lg border px-3.5 py-2.5 text-xs space-y-1', NOTICE_CLASS[getResultNotice(booking).tone]]">
              <p class="font-bold flex items-center gap-1.5">
                <v-icon :icon="getResultNotice(booking).icon" size="14"></v-icon>
                {{ getResultNotice(booking).title }}
              </p>
              <p v-for="(line, i) in getResultNotice(booking).lines" :key="i" class="leading-relaxed">{{ line }}</p>
            </div>
          </div>
        </div>
      </div>
    </template>

    <!-- 取消確認彈窗 -->
    <v-dialog v-model="cancelDialog" max-width="440" scrollable>
      <v-card v-if="cancelTarget" rounded="xl" class="overflow-hidden flex flex-col max-h-[90vh]">
        <div class="bg-rose-600 text-white p-5 flex items-center justify-between shrink-0">
          <h3 class="text-base font-bold flex items-center gap-2">
            <v-icon icon="mdi-alert-circle" size="20"></v-icon>
            確認取消預約
          </h3>
          <v-btn icon="mdi-close" variant="text" size="small" color="white"
                 @click="cancelDialog = false"></v-btn>
        </div>

        <v-card-text class="p-6 space-y-4 overflow-y-auto">
          <!-- 預約資訊摘要（整筆訂單） -->
          <div class="bg-slate-50 rounded-xl p-4 border border-slate-200 text-sm space-y-2">
            <div class="flex justify-between">
              <span class="text-slate-500">訂單編號</span>
              <span class="font-mono font-semibold text-slate-700">{{ cancelTarget.id }}</span>
            </div>
            <div v-for="s in cancelTarget.slots" :key="s.itemId" class="flex justify-between">
              <span class="text-slate-500">{{ s.courtName }}</span>
              <span class="font-medium text-slate-700">{{ s.date }} {{ s.slot }}~{{ s.endSlotStr }}</span>
            </div>
            <div class="flex justify-between pt-2 border-t border-slate-200">
              <span class="text-slate-500">訂單總額</span>
              <span class="font-bold text-emerald-600">${{ cancelTarget.totalAmount }}</span>
            </div>
          </div>

          <!-- 退款試算（依取消與退款政策） -->
          <div v-if="cancelPolicy && cancelPolicy.canCancel"
               :class="['rounded-xl p-4 border text-sm',
                        cancelPolicy.rate === 100 ? 'bg-emerald-50 border-emerald-200' : 'bg-amber-50 border-amber-200']">
            <p class="font-bold text-slate-700 mb-2 flex items-center gap-1.5">
              <v-icon icon="mdi-calculator-variant" size="16"></v-icon>
              退款試算（{{ cancelPolicy.reason }}，距預約日 {{ cancelPolicy.daysBefore }} 天）
            </p>
            <template v-if="cancelPolicy.isPaid">
              <div class="flex justify-between items-center">
                <span class="text-slate-500 text-sm">預設退款比例：{{ cancelPolicy.rate }}%</span>
                <span class="font-bold text-xl text-emerald-600">預估退款 ${{ cancelPolicy.refundAmount }}</span>
              </div>
              <p class="text-xs text-slate-500 mt-2 leading-relaxed">
                退款將標記為「退款待審核」，實際金額以場館審核為準。50% 退款如有小數一律無條件捨去。
                線上刷卡將退回原信用卡；現場付款請至櫃台辦理。
              </p>
            </template>
            <p v-else class="text-xs text-slate-500">此訂單尚未付款，取消後無須退款。</p>
          </div>
          <div v-else-if="cancelPolicy"
               class="rounded-xl p-4 border text-sm bg-rose-50 border-rose-200 text-rose-700">
            {{ cancelPolicy.reason }}
          </div>

          <p class="text-xs text-slate-500 leading-relaxed">
            退款政策：預約日 {{ FULL_REFUND_MIN_DAYS }} 天前（含）以上全額退款；1～4 天前退 50%；預約日當天不可線上取消（以台灣時間 23:59 為日分界，多時段訂單以最早時段日期計算）。
          </p>

          <!-- 不可恢復警告 -->
          <div class="rounded-lg p-3 bg-rose-50 border border-rose-200 text-xs text-rose-700 font-semibold flex items-start gap-1.5">
            <v-icon icon="mdi-alert" size="14" class="mt-0.5"></v-icon>
            送出後將整筆取消並立即釋出所有時段，且無法恢復。
          </div>

          <!-- 取消原因（必填） -->
          <div>
            <label class="text-xs font-semibold text-slate-600 block mb-1.5">取消原因（必填）</label>
            <input v-model="cancelReason" type="text" maxlength="200" placeholder="例如：臨時有事無法出席"
                   class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-rose-500 bg-white" />
          </div>
        </v-card-text>

        <!-- 操作按鈕（固定在底部，小螢幕不需捲動即可看到） -->
        <div class="px-6 py-4 border-t border-slate-100 bg-white shrink-0 space-y-2">
          <div v-if="cancelError" class="text-xs text-rose-600 font-medium">{{ cancelError }}</div>
          <div class="flex gap-2">
            <v-btn variant="outlined" color="grey" rounded="lg" class="flex-1 font-medium"
                   @click="cancelDialog = false">
              保留預約
            </v-btn>
            <v-btn color="error" variant="flat" rounded="lg" class="flex-1 font-semibold"
                   prepend-icon="mdi-check" :loading="cancelling"
                   :disabled="!cancelPolicy || !cancelPolicy.canCancel || !cancelReason.trim()"
                   @click="confirmCancel">
              確認整筆取消
            </v-btn>
          </div>
        </div>
      </v-card>
    </v-dialog>

    <!-- 當天特殊取消申請彈窗 -->
    <v-dialog v-model="specialDialog" max-width="440" scrollable>
      <v-card v-if="specialTarget" rounded="xl" class="overflow-hidden flex flex-col max-h-[90vh]">
        <div class="bg-amber-500 text-white p-5 flex items-center justify-between shrink-0">
          <h3 class="text-base font-bold flex items-center gap-2">
            <v-icon icon="mdi-file-document-edit-outline" size="20"></v-icon>
            當天特殊取消申請
          </h3>
          <v-btn icon="mdi-close" variant="text" size="small" color="white"
                 @click="specialDialog = false"></v-btn>
        </div>

        <v-card-text class="p-6 space-y-4 overflow-y-auto">
          <div class="bg-slate-50 rounded-xl p-4 border border-slate-200 text-sm space-y-2">
            <div class="flex justify-between">
              <span class="text-slate-500">訂單編號</span>
              <span class="font-mono font-semibold text-slate-700">{{ specialTarget.id }}</span>
            </div>
            <div v-for="s in specialTarget.slots" :key="s.itemId" class="flex justify-between">
              <span class="text-slate-500">{{ s.courtName }}</span>
              <span class="font-medium text-slate-700">{{ s.date }} {{ s.slot }}~{{ s.endSlotStr }}</span>
            </div>
            <div class="flex justify-between pt-2 border-t border-slate-200">
              <span class="text-slate-500">訂單總額</span>
              <span class="font-bold text-emerald-600">${{ specialTarget.totalAmount }}</span>
            </div>
          </div>

          <div class="rounded-xl p-4 border text-xs bg-amber-50 border-amber-200 text-amber-800 leading-relaxed space-y-1">
            <p class="font-bold text-sm">預約日當天不提供直接取消</p>
            <p>如有身體不適、天候等特殊情況，可提出申請並說明原因。審核完成前預約仍有效、時段不會釋出；</p>
            <p>場館核准後才會取消並釋出時段，退款金額由場館依情況決定；不核准則原預約照常有效。每筆訂單僅能申請一次。</p>
          </div>

          <div>
            <label class="text-xs font-semibold text-slate-600 block mb-1.5">申請原因（必填）</label>
            <textarea v-model="specialReason" rows="3" maxlength="200" placeholder="例如：當天身體不適，無法到場"
                      class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-amber-500 bg-white resize-none"></textarea>
            <p class="text-2xs text-slate-400 text-right">{{ specialReason.length }}/200</p>
          </div>
        </v-card-text>

        <!-- 操作按鈕（固定在底部，小螢幕不需捲動即可看到） -->
        <div class="px-6 py-4 border-t border-slate-100 bg-white shrink-0 space-y-2">
          <div v-if="specialError" class="text-xs text-rose-600 font-medium">{{ specialError }}</div>
          <div class="flex gap-2">
            <v-btn variant="outlined" color="grey" rounded="lg" class="flex-1 font-medium"
                   @click="specialDialog = false">
              返回
            </v-btn>
            <v-btn color="warning" variant="flat" rounded="lg" class="flex-1 font-semibold"
                   prepend-icon="mdi-send" :loading="specialSubmitting"
                   :disabled="!specialReason.trim()"
                   @click="submitSpecial">
              送出申請
            </v-btn>
          </div>
        </div>
      </v-card>
    </v-dialog>

  </div>
</template>
