import { computed, reactive } from 'vue'
import { apiRequest, configureApiAuth } from '../api/client'

export const authState = reactive({
  accessToken: null,
  user: null,
  initialized: false,
  loading: false,
})

export const isAuthenticated = computed(() => Boolean(authState.accessToken && authState.user))

export const userRoles = computed(() => authState.user?.roles || [])

export const isAdmin = computed(() => userRoles.value.includes('ADMIN'))

export const isMember = computed(() => userRoles.value.includes('MEMBER'))

// 個人資料更新後同步目前登入者資訊（不影響 token）
export function updateCurrentUser(me) {
  if (authState.user && me) {
    authState.user = { ...authState.user, ...me }
  }
}

export const isFrontDesk = computed(
  () => userRoles.value.includes('FRONT_DESK') || userRoles.value.includes('ADMIN'),
)

export const hasBackofficeAccess = computed(() => isAuthenticated.value && isFrontDesk.value)

export function clearSession() {
  authState.accessToken = null
  authState.user = null
}

function applyTokenResponse(data) {
  authState.accessToken = data?.accessToken || null
  authState.user = data?.user || null
}

export async function login(email, password) {
  authState.loading = true
  try {
    const data = await apiRequest('/auth/login', {
      method: 'POST',
      auth: false,
      retryOn401: false,
      body: { email: email.trim(), password },
    })
    applyTokenResponse(data)
    authState.initialized = true
    return data
  } finally {
    authState.loading = false
  }
}

export async function refreshSession() {
  try {
    const data = await apiRequest('/auth/refresh', {
      method: 'POST',
      auth: false,
      retryOn401: false,
      cookieCsrf: true,
    })
    applyTokenResponse(data)
    return true
  } catch {
    clearSession()
    return false
  }
}

// 路由守衛、App 與各頁面可能同時呼叫；共用同一個 Promise，避免平行 refresh 互相輪替使 token 失效
let initAuthPromise = null

export async function initAuth() {
  if (authState.initialized) return isAuthenticated.value
  if (!initAuthPromise) {
    authState.loading = true
    initAuthPromise = refreshSession().finally(() => {
      authState.initialized = true
      authState.loading = false
      initAuthPromise = null
    })
  }
  await initAuthPromise
  return isAuthenticated.value
}

export async function logout() {
  try {
    await apiRequest('/auth/logout', {
      method: 'POST',
      auth: false,
      retryOn401: false,
      cookieCsrf: true,
    })
  } catch {
    // 即使伺服器已失效仍清除本地工作階段
  } finally {
    clearSession()
  }
}

configureApiAuth({
  getAccessToken: () => authState.accessToken,
  onRefresh: refreshSession,
  onUnauthorized: clearSession,
})
