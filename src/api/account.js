import { apiRequest } from './client'

// 會員註冊（M1）：回傳 MeResponse，不會自動登入
export function registerMember({ email, password, name, phone }) {
  return apiRequest('/auth/register', {
    method: 'POST',
    auth: false,
    retryOn401: false,
    body: { email: email.trim(), password, name: name.trim(), phone: phone.trim() },
  })
}

// 個人資料（M8）
export function getMe() {
  return apiRequest('/me')
}

export function updateMe({ name, phone }) {
  return apiRequest('/me', {
    method: 'PATCH',
    body: { name: name.trim(), phone: phone.trim() },
  })
}

// 建立管理員帳號（S9，僅 ADMIN）：不會切換目前登入者
export function createAdminAccount({ email, password, name, phone }) {
  return apiRequest('/backoffice/admins', {
    method: 'POST',
    body: { email: email.trim(), password, name: name.trim(), phone: phone.trim() },
  })
}
