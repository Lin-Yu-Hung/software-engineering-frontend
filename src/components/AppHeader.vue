<script setup>
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { registerMember } from '../api/account'
import {
  authState,
  hasBackofficeAccess,
  isAuthenticated,
  isMember,
  login,
  logout,
} from '../stores/authStore'
import { accountErrorMessage, validateAccountForm } from '../utils/accountValidation'

const route = useRoute()
const router = useRouter()

const navigateTo = (path) => {
  router.push(path)
}

// 登入 / 註冊 dialog（M1）
const loginDialog = ref(false)
const authMode = ref('login') // 'login' | 'register'
const loginForm = ref({ email: '', password: '' })
const registerForm = ref({ email: '', password: '', confirmPassword: '', name: '', phone: '' })
const loginError = ref('')
const loginLoading = ref(false)

const openLoginDialog = (mode = 'login') => {
  authMode.value = mode
  loginForm.value = { email: '', password: '' }
  registerForm.value = { email: '', password: '', confirmPassword: '', name: '', phone: '' }
  loginError.value = ''
  loginDialog.value = true
}

const switchMode = (mode) => {
  authMode.value = mode
  loginError.value = ''
}

// 登入成功依角色導向：僅有後台角色者導向管理端
const redirectByRole = () => {
  if (hasBackofficeAccess.value && !isMember.value) {
    router.push('/admin')
  }
}

const handleLogin = async () => {
  if (!loginForm.value.email || !loginForm.value.password) {
    loginError.value = '請輸入帳號與密碼'
    return
  }
  loginLoading.value = true
  loginError.value = ''
  try {
    await login(loginForm.value.email, loginForm.value.password)
    loginDialog.value = false
    redirectByRole()
  } catch (err) {
    loginError.value = err?.message || '帳號或密碼錯誤'
  } finally {
    loginLoading.value = false
  }
}

const handleRegister = async () => {
  const invalid = validateAccountForm(registerForm.value)
  if (invalid) {
    loginError.value = invalid
    return
  }
  loginLoading.value = true
  loginError.value = ''
  try {
    await registerMember(registerForm.value)
    // 註冊成功後以相同帳密自動登入
    await login(registerForm.value.email, registerForm.value.password)
    loginDialog.value = false
  } catch (err) {
    loginError.value = accountErrorMessage(err, '註冊失敗，請再試一次')
  } finally {
    loginLoading.value = false
  }
}

const handleLogout = async () => {
  await logout()
  if (route.meta.roles) router.push('/')
}
</script>

<template>
  <header class="bg-white border-b border-slate-200 px-6 py-3.5 shadow-xs sticky top-0 z-30">
    <div class="max-w-7xl mx-auto flex items-center justify-between flex-wrap gap-4">
      <!-- 品牌 Logo -->
      <div
        class="flex items-center gap-3 cursor-pointer group select-none"
        @click="navigateTo('/')"
      >
        <div class="w-10 h-10 rounded-xl bg-emerald-600 flex items-center justify-center text-white shadow-sm transition-transform group-hover:scale-105">
          <v-icon icon="mdi-badminton" size="24"></v-icon>
        </div>
        <div>
          <h1 class="text-lg font-bold text-slate-800 tracking-tight leading-tight group-hover:text-emerald-700 transition-colors">
            羽球場館線上預約系統
          </h1>
          <p class="text-xs text-slate-400 font-medium">Court Reservation & Management</p>
        </div>
      </div>

      <!-- 導覽切換 -->
      <nav class="flex items-center gap-2 flex-wrap">
        <v-btn
          :variant="route.path === '/' ? 'flat' : 'text'"
          :color="route.path === '/' ? 'primary' : 'grey-darken-2'"
          rounded="lg"
          prepend-icon="mdi-calendar-check-outline"
          class="font-medium !px-4"
          @click="navigateTo('/')"
        >
          場地預約
        </v-btn>

        <v-btn
          v-if="!route.path.startsWith('/admin')"
          :variant="route.path === '/my-bookings' ? 'flat' : 'text'"
          :color="route.path === '/my-bookings' ? 'primary' : 'grey-darken-2'"
          rounded="lg"
          prepend-icon="mdi-bookmark-multiple-outline"
          class="font-medium !px-4"
          @click="navigateTo('/my-bookings')"
        >
          我的預約
        </v-btn>

        <v-btn
          :variant="route.path.startsWith('/admin') ? 'flat' : 'text'"
          :color="route.path.startsWith('/admin') ? 'primary' : 'grey-darken-2'"
          rounded="lg"
          prepend-icon="mdi-view-dashboard-outline"
          class="font-medium !px-4"
          @click="navigateTo('/admin')"
        >
          後台管理看板
        </v-btn>

        <div class="h-5 w-px bg-slate-200 mx-1"></div>

        <!-- 登入狀態 -->
        <template v-if="!route.path.startsWith('/admin')">
          <template v-if="isAuthenticated">
            <v-chip
              color="success"
              :variant="route.path === '/profile' ? 'flat' : 'tonal'"
              size="small"
              prepend-icon="mdi-account-check"
              class="font-medium !px-3 cursor-pointer"
              title="個人資料"
              @click="navigateTo('/profile')"
            >
              {{ authState.user?.name || authState.user?.email }}
            </v-chip>
            <v-btn
              size="small"
              variant="text"
              color="grey-darken-1"
              prepend-icon="mdi-logout"
              class="font-medium"
              @click="handleLogout"
            >
              登出
            </v-btn>
          </template>
          <template v-else>
            <v-btn
              size="small"
              variant="tonal"
              color="primary"
              prepend-icon="mdi-login"
              class="font-medium !px-3"
              @click="openLoginDialog('login')"
            >
              會員登入
            </v-btn>
            <v-btn
              size="small"
              variant="text"
              color="primary"
              prepend-icon="mdi-account-plus"
              class="font-medium"
              @click="openLoginDialog('register')"
            >
              註冊
            </v-btn>
          </template>
        </template>

        <v-chip
          v-if="route.path.startsWith('/admin')"
          color="secondary"
          variant="tonal"
          size="small"
          prepend-icon="mdi-shield-account"
          class="font-medium !px-3"
        >
          後台運營模式
        </v-chip>
      </nav>
    </div>
  </header>

  <!-- 會員登入 Dialog -->
  <v-dialog v-model="loginDialog" max-width="400">
    <v-card rounded="xl" class="overflow-hidden">
      <div class="bg-emerald-600 text-white p-5 flex items-center justify-between">
        <h3 class="text-base font-bold flex items-center gap-2">
          <v-icon :icon="authMode === 'login' ? 'mdi-login' : 'mdi-account-plus'" size="20"></v-icon>
          {{ authMode === 'login' ? '會員登入' : '註冊會員' }}
        </h3>
        <v-btn icon="mdi-close" variant="text" size="small" color="white" @click="loginDialog = false"></v-btn>
      </div>

      <!-- 登入 / 註冊切換 -->
      <div class="flex border-b border-slate-200">
        <button
          v-for="m in [{ v: 'login', l: '登入' }, { v: 'register', l: '註冊' }]"
          :key="m.v"
          type="button"
          :class="['flex-1 py-2.5 text-xs font-bold border-b-2 transition-colors',
                   authMode === m.v ? 'border-emerald-500 text-emerald-600' : 'border-transparent text-slate-500 hover:text-slate-800']"
          @click="switchMode(m.v)"
        >
          {{ m.l }}
        </button>
      </div>

      <!-- 登入 -->
      <v-card-text v-if="authMode === 'login'" class="p-6 space-y-4">
        <div>
          <label class="text-xs font-semibold text-slate-600 block mb-1.5">電子郵件</label>
          <input
            v-model="loginForm.email"
            type="email"
            placeholder="example@mail.com"
            class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-emerald-500 bg-white"
            @keyup.enter="handleLogin"
          />
        </div>
        <div>
          <label class="text-xs font-semibold text-slate-600 block mb-1.5">密碼</label>
          <input
            v-model="loginForm.password"
            type="password"
            placeholder="••••••••"
            class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-emerald-500 bg-white"
            @keyup.enter="handleLogin"
          />
        </div>
        <div v-if="loginError" class="text-xs text-rose-600 font-medium">{{ loginError }}</div>
        <v-btn
          color="primary"
          variant="flat"
          block
          rounded="lg"
          :loading="loginLoading"
          class="font-semibold"
          @click="handleLogin"
        >
          登入
        </v-btn>
      </v-card-text>

      <!-- 註冊 -->
      <v-card-text v-else class="p-6 space-y-3">
        <div>
          <label class="text-xs font-semibold text-slate-600 block mb-1.5">電子郵件</label>
          <input v-model="registerForm.email" type="email" maxlength="254" placeholder="example@mail.com"
                 class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-emerald-500 bg-white" />
        </div>
        <div class="grid grid-cols-2 gap-3">
          <div>
            <label class="text-xs font-semibold text-slate-600 block mb-1.5">密碼（8–72 字元）</label>
            <input v-model="registerForm.password" type="password" maxlength="72" placeholder="••••••••"
                   class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-emerald-500 bg-white" />
          </div>
          <div>
            <label class="text-xs font-semibold text-slate-600 block mb-1.5">確認密碼</label>
            <input v-model="registerForm.confirmPassword" type="password" maxlength="72" placeholder="••••••••"
                   class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-emerald-500 bg-white" />
          </div>
        </div>
        <div class="grid grid-cols-2 gap-3">
          <div>
            <label class="text-xs font-semibold text-slate-600 block mb-1.5">姓名</label>
            <input v-model="registerForm.name" type="text" maxlength="100" placeholder="王小明"
                   class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-emerald-500 bg-white" />
          </div>
          <div>
            <label class="text-xs font-semibold text-slate-600 block mb-1.5">手機</label>
            <input v-model="registerForm.phone" type="tel" maxlength="20" placeholder="0912-345-678"
                   class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-emerald-500 bg-white"
                   @keyup.enter="handleRegister" />
          </div>
        </div>
        <div v-if="loginError" class="text-xs text-rose-600 font-medium">{{ loginError }}</div>
        <v-btn
          color="primary"
          variant="flat"
          block
          rounded="lg"
          :loading="loginLoading"
          class="font-semibold"
          @click="handleRegister"
        >
          註冊並登入
        </v-btn>
      </v-card-text>
    </v-card>
  </v-dialog>
</template>
