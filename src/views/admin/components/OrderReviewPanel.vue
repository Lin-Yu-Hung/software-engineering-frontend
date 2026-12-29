<script setup>
import { computed, ref, watch } from 'vue'
import {
  executeEcpayRefund,
  getBackofficeOrder,
  reviewRefund,
  reviewSpecialCancellation,
} from '../../../api/backoffice'
import { REFUND_STATUS_META, SPECIAL_CANCEL_STATUS_META } from '../../../utils/backofficeLabels'
import { formatTaipeiDateTime } from '../../../utils/taipeiTime'

// S4 訂單明細內的「一般退款審核」與「當天特殊取消審核」（V9，僅 ADMIN 可送出）
// - 送出前重新 GET 最新 version，避免覆寫他人變更
// - 409（版本衝突／已處理／已報到或已開始）時通知父層重新載入訂單
const props = defineProps({
  order: { type: Object, required: true },
  canReview: { type: Boolean, default: false },
})

const emit = defineEmits(['reviewed', 'reload', 'toast'])

const total = computed(() => Number(props.order.totalAmount) || 0)
const isPaid = computed(() => props.order.paymentStatus === 'PAID')
const suggested = computed(() => Number(props.order.suggestedRefundAmount) || 0)
const specialStatus = computed(() => props.order.specialCancelStatus || 'NONE')

const isRefundReviewable = computed(
  () =>
    props.order.status === 'CANCELLED' &&
    isPaid.value &&
    props.order.refundStatus === 'PENDING_REVIEW',
)
const isSpecialReviewable = computed(
  () => props.order.status === 'CONFIRMED' && specialStatus.value === 'PENDING',
)

// 已審核結果（唯讀）
const reviewResult = computed(() => {
  if (!props.order.reviewedAt) return null
  // 退款狀態已有結論時優先顯示（含特殊申請被拒後又由後台取消並審核退款的情況）
  if (['APPROVED', 'REJECTED', 'REFUNDED'].includes(props.order.refundStatus)) {
    return {
      title: REFUND_STATUS_META[props.order.refundStatus].label,
      approved: props.order.refundStatus !== 'REJECTED',
    }
  }
  if (specialStatus.value === 'APPROVED' || specialStatus.value === 'REJECTED') {
    return {
      title: SPECIAL_CANCEL_STATUS_META[specialStatus.value].label,
      approved: specialStatus.value === 'APPROVED',
    }
  }
  return null
})

// ---------- 表單 ----------
const refundChoice = ref('SUGGESTED') // SUGGESTED | FULL | REJECT
const specialDecision = ref('APPROVE') // APPROVE | REJECT
const specialAmount = ref('0')
const reviewNote = ref('')
const submitting = ref(false)
const formError = ref('')

const resetForm = () => {
  refundChoice.value = 'SUGGESTED'
  specialDecision.value = 'APPROVE'
  specialAmount.value = '0'
  reviewNote.value = ''
  formError.value = ''
}
watch(() => [props.order.id, props.order.version], resetForm, { immediate: true })

const specialQuickAmounts = computed(() => {
  if (!isPaid.value) return [{ label: '不退款 $0', value: 0 }]
  return [
    { label: '不退款 $0', value: 0 },
    { label: `50% $${Math.floor(total.value * 0.5)}`, value: Math.floor(total.value * 0.5) },
    { label: `全額 $${total.value}`, value: total.value },
  ]
})

// 金額檢查：整數、0 ～ 已付總額；未付款只能 0
const parsedSpecialAmount = computed(() => {
  const raw = String(specialAmount.value ?? '').trim()
  if (!/^\d+$/.test(raw)) return { ok: false, msg: '核定退款金額需為 0 以上的整數' }
  const n = Number(raw)
  const max = isPaid.value ? total.value : 0
  if (n > max) {
    return {
      ok: false,
      msg: isPaid.value ? `核定退款金額不可超過訂單總額 $${total.value}` : '未付款訂單核定退款金額只能為 0',
    }
  }
  return { ok: true, value: n }
})

const ERROR_TEXT = {
  VERSION_CONFLICT: '訂單已被其他人更新，已重新載入最新資料，請確認後再送出。',
  REFUND_NOT_REVIEWABLE: '此退款已處理或狀態不符，已重新載入。',
  SPECIAL_CANCELLATION_NOT_PENDING: '此特殊申請已處理，已重新載入。',
  ORDER_CHECKED_IN: '訂單已完成報到，無法核准取消。',
  BOOKING_ALREADY_STARTED: '預約時段已開始，無法核准取消。',
  NOT_ECPAY_PAYMENT: '此訂單不是經綠界付款，請人工退款。',
  REFUND_IN_PROGRESS: '此訂單有結果未確認的刷退，請到綠界廠商後台查證後再結案。',
  REFUND_NOT_EXECUTABLE: '此訂單目前不能刷退，已重新載入。',
  INVALID_REFUND_AMOUNT: '核定退款金額不符規則（一般退款僅可為政策建議金額或全額；特殊申請為 0 至已付總額）。',
  REVIEW_NOTE_REQUIRED: '不核准時必須填寫原因。',
}
const RELOAD_CODES = [
  'VERSION_CONFLICT',
  'REFUND_NOT_REVIEWABLE',
  'SPECIAL_CANCELLATION_NOT_PENDING',
  'ORDER_CHECKED_IN',
  'BOOKING_ALREADY_STARTED',
]

const handleError = (err) => {
  formError.value = ERROR_TEXT[err?.code] || err?.message || '審核送出失敗，請再試一次'
  if (RELOAD_CODES.includes(err?.code)) emit('reload')
}

// 送出前取最新版本；若狀態已不可審核就停止
const fetchLatestVersion = async (stillReviewable) => {
  const fresh = await getBackofficeOrder(props.order.id)
  if (!stillReviewable(fresh)) {
    emit('reload')
    throw Object.assign(new Error('此訂單狀態已變更，已重新載入。'), { code: 'STALE' })
  }
  return fresh.version
}

// ---------- 綠界刷退 ----------
// 只有線上信用卡（綠界）要打刷退；現場刷卡與現金由櫃台人工退款
const needsEcpayRefund = (o) =>
  o.paymentMethod === 'CREDIT_CARD' &&
  o.paymentStatus === 'PAID' &&
  o.refundStatus === 'APPROVED' &&
  Number(o.approvedRefundAmount) > 0

// 刷退確認視窗：開啟後等管理員按下確定或取消
const refundPrompt = ref(null) // { amount, resolve }
const askRefund = (amount) =>
  new Promise((resolve) => {
    refundPrompt.value = { amount, resolve }
  })
const answerRefund = (ok) => {
  refundPrompt.value?.resolve(ok)
  refundPrompt.value = null
}
watch(() => props.order.id, () => answerRefund(false))

// 核准前先確認：線上刷卡核准後會立刻退款
const confirmEcpayRefund = async (amount) =>
  props.order.paymentMethod !== 'CREDIT_CARD' || !isPaid.value || amount <= 0 || askRefund(amount)

const runEcpayRefund = async (order) => {
  let message
  try {
    const result = await executeEcpayRefund(order.id)
    if (result.status === 'SUCCESS') {
      emit('reviewed', result.order)
      emit('toast', { text: `已退款 $${order.approvedRefundAmount} 至顧客信用卡`, color: 'success' })
      return
    }
    message =
      result.status === 'UNKNOWN'
        ? '刷退結果不明，請到綠界廠商後台查證，勿重複退款。'
        : /error_amount_R/.test(result.message)
          ? '綠界測試環境限制：此筆交易目前只能全額退款，無法部分退款。款項尚未退回。'
          : '綠界金流回應刷退失敗，款項尚未退回，請稍後再試'
  } catch (err) {
    message = ERROR_TEXT[err?.code] || err?.message || '刷退失敗，請稍後再試'
    if (err?.code === 'REFUND_NOT_EXECUTABLE') emit('reload')
  }
  if (props.order.id === order.id) formError.value = message
  emit('toast', { text: message, color: 'error' })
}

const retryEcpayRefund = async () => {
  if (!(await askRefund(props.order.approvedRefundAmount))) return
  formError.value = ''
  submitting.value = true
  try {
    await runEcpayRefund(props.order)
  } finally {
    submitting.value = false
  }
}

const submitRefundReview = async () => {
  formError.value = ''
  const note = reviewNote.value.trim()
  const reject = refundChoice.value === 'REJECT'
  if (reject && !note) {
    formError.value = '不核准時請填寫原因（將顯示給會員）'
    return
  }
  if (!reject && !(await confirmEcpayRefund(refundChoice.value === 'FULL' ? total.value : suggested.value))) return
  submitting.value = true
  try {
    const expectedVersion = await fetchLatestVersion(
      (o) => o.status === 'CANCELLED' && o.refundStatus === 'PENDING_REVIEW',
    )
    const payload = reject
      ? { expectedVersion, decision: 'REJECT', approvedRefundAmount: 0, reviewNote: note }
      : {
          expectedVersion,
          decision: 'APPROVE',
          approvedRefundAmount: refundChoice.value === 'FULL' ? total.value : suggested.value,
          reviewNote: note || undefined,
        }
    const updated = await reviewRefund(props.order.id, payload)
    emit('reviewed', updated)
    if (needsEcpayRefund(updated)) await runEcpayRefund(updated)
    else
      emit('toast', {
        text: reject ? '已記錄退款不核准' : `已核准退款 $${payload.approvedRefundAmount}，待人工辦理`,
        color: reject ? 'info' : 'success',
      })
  } catch (err) {
    handleError(err)
  } finally {
    submitting.value = false
  }
}

const submitSpecialReview = async () => {
  formError.value = ''
  const note = reviewNote.value.trim()
  const reject = specialDecision.value === 'REJECT'
  if (reject && !note) {
    formError.value = '不核准時請填寫原因（將顯示給會員，原預約維持有效）'
    return
  }
  if (!reject && !parsedSpecialAmount.value.ok) {
    formError.value = parsedSpecialAmount.value.msg
    return
  }
  if (!reject && !(await confirmEcpayRefund(parsedSpecialAmount.value.value))) return
  submitting.value = true
  try {
    const expectedVersion = await fetchLatestVersion(
      (o) => o.status === 'CONFIRMED' && o.specialCancelStatus === 'PENDING',
    )
    const payload = reject
      ? { expectedVersion, decision: 'REJECT', approvedRefundAmount: 0, reviewNote: note }
      : {
          expectedVersion,
          decision: 'APPROVE',
          approvedRefundAmount: parsedSpecialAmount.value.value,
          reviewNote: note || undefined,
        }
    const updated = await reviewSpecialCancellation(props.order.id, payload)
    emit('reviewed', updated)
    emit('toast', {
      text: reject
        ? '已不核准特殊申請，原預約維持有效'
        : `已核准特殊取消並釋出時段（核定退款 $${payload.approvedRefundAmount}）`,
      color: reject ? 'info' : 'warning',
    })
    if (needsEcpayRefund(updated)) await runEcpayRefund(updated)
  } catch (err) {
    handleError(err)
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <!-- 一般退款審核 -->
  <div
    v-if="isRefundReviewable"
    class="p-4 rounded-xl bg-amber-50 border border-amber-200 space-y-3 text-sm"
  >
    <div class="flex items-center justify-between">
      <span class="text-xs font-bold text-amber-900 flex items-center gap-1.5">
        <v-icon icon="mdi-cash-clock" size="16" />
        一般取消退款審核
      </span>
      <span class="text-2xs text-amber-700">已付總額 ${{ total }}</span>
    </div>
    <div class="grid grid-cols-2 gap-2 text-xs">
      <div class="bg-white rounded-lg border border-amber-100 p-2.5">
        <div class="text-slate-500">政策建議退款</div>
        <div class="font-bold text-lg text-emerald-600">${{ suggested }}</div>
      </div>
      <div class="bg-white rounded-lg border border-amber-100 p-2.5">
        <div class="text-slate-500">取消原因</div>
        <div class="font-medium text-slate-700 break-words">{{ order.cancellationReason || '—' }}</div>
      </div>
    </div>

    <template v-if="canReview">
      <div class="flex flex-col gap-1.5 text-xs">
        <label class="flex items-center gap-2 cursor-pointer">
          <input v-model="refundChoice" type="radio" value="SUGGESTED" />
          依政策核准 <strong>${{ suggested }}</strong>
        </label>
        <label v-if="suggested !== total" class="flex items-center gap-2 cursor-pointer">
          <input v-model="refundChoice" type="radio" value="FULL" />
          特例全額核准 <strong>${{ total }}</strong>（如身體不適、天候因素）
        </label>
        <label class="flex items-center gap-2 cursor-pointer">
          <input v-model="refundChoice" type="radio" value="REJECT" />
          不核准退款
        </label>
      </div>
      <input
        v-model="reviewNote"
        type="text"
        maxlength="200"
        :placeholder="refundChoice === 'REJECT' ? '不核准原因（必填）' : '審核備註（選填）'"
        class="w-full border border-amber-200 rounded-lg px-3 py-2 text-sm bg-white focus:outline-amber-500"
      />
      <p class="text-2xs text-amber-800">
        線上刷卡（綠界）核准後會立即退回原信用卡；現場刷卡與現金僅記錄核定金額，請顧客至櫃台辦理。
      </p>
      <div v-if="formError" class="text-xs text-rose-600 font-medium">{{ formError }}</div>
      <div class="flex justify-end">
        <v-btn
          size="small"
          :color="refundChoice === 'REJECT' ? 'grey-darken-1' : 'success'"
          variant="flat"
          :loading="submitting"
          :prepend-icon="refundChoice === 'REJECT' ? 'mdi-close' : 'mdi-check'"
          @click="submitRefundReview"
        >
          {{ refundChoice === 'REJECT' ? '送出不核准' : '核准退款' }}
        </v-btn>
      </div>
    </template>
    <p v-else class="text-xs text-amber-800">待場館管理員審核退款。</p>
  </div>

  <!-- 當天特殊取消審核 -->
  <div
    v-else-if="isSpecialReviewable"
    class="p-4 rounded-xl bg-orange-50 border border-orange-200 space-y-3 text-sm"
  >
    <div class="flex items-center justify-between">
      <span class="text-xs font-bold text-orange-900 flex items-center gap-1.5">
        <v-icon icon="mdi-file-document-edit-outline" size="16" />
        當天特殊取消申請審核
      </span>
      <span class="text-2xs text-orange-700">
        {{ isPaid ? `已付總額 $${total}` : '尚未付款' }}
      </span>
    </div>
    <div class="bg-white rounded-lg border border-orange-100 p-2.5 text-xs">
      <div class="text-slate-500">會員申請原因</div>
      <div class="font-medium text-slate-700 break-words">{{ order.specialCancelReason || '—' }}</div>
    </div>

    <template v-if="canReview">
      <div class="flex gap-4 text-xs">
        <label class="flex items-center gap-2 cursor-pointer">
          <input v-model="specialDecision" type="radio" value="APPROVE" />
          核准（取消並釋出時段）
        </label>
        <label class="flex items-center gap-2 cursor-pointer">
          <input v-model="specialDecision" type="radio" value="REJECT" />
          不核准（預約維持有效）
        </label>
      </div>

      <div v-if="specialDecision === 'APPROVE'" class="space-y-2">
        <label class="text-xs font-semibold text-orange-900 block">
          核定退款金額（0 ～ {{ isPaid ? `$${total}` : '$0（未付款）' }}，整數）
        </label>
        <div class="flex items-center gap-2 flex-wrap">
          <input
            v-model="specialAmount"
            type="number"
            min="0"
            :max="isPaid ? total : 0"
            step="1"
            :disabled="!isPaid"
            class="w-32 border border-orange-200 rounded-lg px-3 py-1.5 text-sm bg-white focus:outline-orange-500 disabled:bg-slate-100"
          />
          <v-btn
            v-for="q in specialQuickAmounts"
            :key="q.label"
            size="x-small"
            variant="tonal"
            color="orange-darken-2"
            @click="specialAmount = String(q.value)"
          >
            {{ q.label }}
          </v-btn>
        </div>
        <p class="text-2xs text-orange-800">
          核准後訂單立即轉為已取消並釋出時段；已報到或時段已開始則無法核准。
        </p>
      </div>

      <input
        v-model="reviewNote"
        type="text"
        maxlength="200"
        :placeholder="specialDecision === 'REJECT' ? '不核准原因（必填，將通知會員）' : '審核備註（選填）'"
        class="w-full border border-orange-200 rounded-lg px-3 py-2 text-sm bg-white focus:outline-orange-500"
      />
      <div v-if="formError" class="text-xs text-rose-600 font-medium">{{ formError }}</div>
      <div class="flex justify-end">
        <v-btn
          size="small"
          :color="specialDecision === 'REJECT' ? 'grey-darken-1' : 'warning'"
          variant="flat"
          :loading="submitting"
          :prepend-icon="specialDecision === 'REJECT' ? 'mdi-close' : 'mdi-check'"
          @click="submitSpecialReview"
        >
          {{ specialDecision === 'REJECT' ? '送出不核准' : '核准特殊取消' }}
        </v-btn>
      </div>
    </template>
    <p v-else class="text-xs text-orange-800">待場館管理員審核；審核前預約維持有效。</p>
  </div>

  <!-- 已審核結果（唯讀） -->
  <div
    v-else-if="reviewResult"
    :class="[
      'p-3 rounded-lg border text-xs space-y-1',
      reviewResult.approved
        ? 'bg-emerald-50 border-emerald-200 text-emerald-900'
        : 'bg-slate-50 border-slate-200 text-slate-700',
    ]"
  >
    <p class="font-bold">
      {{ reviewResult.title }}
      <span class="font-normal text-slate-500">（{{ formatTaipeiDateTime(order.reviewedAt) }}）</span>
    </p>
    <p v-if="order.specialCancelReason">會員申請原因：{{ order.specialCancelReason }}</p>
    <p v-if="order.suggestedRefundAmount !== null && order.suggestedRefundAmount !== undefined && specialStatus === 'NONE'">
      政策建議金額：${{ order.suggestedRefundAmount }}
    </p>
    <p v-if="reviewResult.approved">核定退款金額：${{ order.approvedRefundAmount ?? 0 }}</p>
    <p v-if="order.reviewNote">審核備註：{{ order.reviewNote }}</p>
    <!-- 已核准但尚未刷退（刷退失敗或先前只核准） -->
    <div v-if="canReview && needsEcpayRefund(order)" class="space-y-2 pt-1">
      <div v-if="formError" class="text-rose-600 font-medium">{{ formError }}</div>
      <div class="flex justify-end">
        <v-btn
          size="small"
          color="success"
          variant="flat"
          :loading="submitting"
          prepend-icon="mdi-credit-card-refund-outline"
          @click="retryEcpayRefund"
        >
          執行刷退 ${{ order.approvedRefundAmount }}
        </v-btn>
      </div>
    </div>
  </div>

  <!-- 刷退確認視窗 -->
  <v-dialog :model-value="!!refundPrompt" max-width="420" @update:model-value="answerRefund(false)">
    <v-card v-if="refundPrompt" rounded="xl" class="overflow-hidden">
      <div class="bg-emerald-700 text-white p-5 flex items-center justify-between">
        <h3 class="text-base font-bold flex items-center gap-2">
          <v-icon icon="mdi-credit-card-refund-outline" size="20" />
          確認信用卡退款
        </h3>
        <v-btn icon="mdi-close" variant="text" size="small" color="white" @click="answerRefund(false)" />
      </div>
      <div class="p-5 space-y-3 text-sm text-slate-700">
        <div class="rounded-xl bg-emerald-50 border border-emerald-200 p-4 text-center">
          <div class="text-xs text-slate-500">退款金額</div>
          <div class="text-2xl font-bold text-emerald-600">${{ refundPrompt.amount }}</div>
        </div>
        <p>款項將立即經由綠界退回顧客原刷卡的信用卡。</p>
        <p class="text-xs text-rose-600 font-medium">此操作無法復原。</p>
        <div class="flex justify-end gap-2 pt-1">
          <v-btn variant="text" color="grey-darken-1" @click="answerRefund(false)">取消</v-btn>
          <v-btn variant="flat" color="success" prepend-icon="mdi-check" @click="answerRefund(true)">確認退款</v-btn>
        </div>
      </div>
    </v-card>
  </v-dialog>
</template>
