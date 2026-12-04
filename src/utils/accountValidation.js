// 與後端 RegisterRequest / ProfileRequest 驗證規則一致的前端檢查
const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/
const PHONE_PATTERN = /^[0-9+()\- ]{6,20}$/

export function validateName(name) {
  const v = (name || '').trim()
  if (!v) return '姓名不可空白'
  if (v.length > 100) return '姓名不可超過 100 字元'
  return ''
}

export function validatePhone(phone) {
  const v = (phone || '').trim()
  if (!v) return '手機不可空白'
  if (!PHONE_PATTERN.test(v)) return '手機需為 6–20 字元，只能包含數字、+、括號、連字號與空白'
  return ''
}

export function validateEmail(email) {
  const v = (email || '').trim()
  if (!v) return 'Email 不可空白'
  if (v.length > 254) return 'Email 不可超過 254 字元'
  if (!EMAIL_PATTERN.test(v)) return 'Email 格式不正確'
  return ''
}

export function validatePassword(password) {
  const v = password || ''
  if (v.length < 8 || v.length > 72) return '密碼長度需為 8–72 字元'
  if (new TextEncoder().encode(v).length > 72) return '密碼 UTF-8 編碼不可超過 72 bytes'
  return ''
}

// 回傳第一個錯誤訊息；全部通過回傳空字串
export function validateAccountForm({ email, password, confirmPassword, name, phone }) {
  const err =
    validateEmail(email) ||
    validatePassword(password) ||
    (confirmPassword !== undefined && confirmPassword !== password ? '兩次輸入的密碼不一致' : '') ||
    validateName(name) ||
    validatePhone(phone)
  return err
}

// 409 時顯示規格要求的 Email 已註冊訊息
export function accountErrorMessage(err, fallback) {
  if (err?.status === 409) return '此 Email 已註冊，請改用其他 Email 或直接登入'
  return err?.message || fallback
}
