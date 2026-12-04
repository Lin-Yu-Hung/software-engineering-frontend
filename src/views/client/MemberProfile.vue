<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { getMe, updateMe } from '../../api/account.js'
import { authState, isAuthenticated, updateCurrentUser } from '../../stores/authStore.js'
import { validateName, validatePhone } from '../../utils/accountValidation.js'

// M8 個人資料：顯示 Email（不可改），可編輯姓名與手機（PATCH /me）
const me = ref(null)
const form = ref({ name: '', phone: '' })
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const success = ref('')

const ROLE_LABELS = { MEMBER: '會員', FRONT_DESK: '櫃台人員', ADMIN: '場館管理員' }
const roleText = computed(() =>
  (me.value?.roles || []).map((r) => ROLE_LABELS[r] || r).join('、'),
)

const dirty = computed(
  () =>
    me.value &&
    (form.value.name.trim() !== me.value.name || form.value.phone.trim() !== me.value.phone),
)

const load = async () => {
  if (!isAuthenticated.value) return
  loading.value = true
  error.value = ''
  try {
    me.value = await getMe()
    form.value = { name: me.value.name || '', phone: me.value.phone || '' }
  } catch (err) {
    error.value = err?.message || '個人資料載入失敗'
  } finally {
    loading.value = false
  }
}

const save = async () => {
  success.value = ''
  const invalid = validateName(form.value.name) || validatePhone(form.value.phone)
  if (invalid) {
    error.value = invalid
    return
  }
  saving.value = true
  error.value = ''
  try {
    me.value = await updateMe(form.value)
    form.value = { name: me.value.name, phone: me.value.phone }
    updateCurrentUser(me.value)
    success.value = '個人資料已更新'
  } catch (err) {
    error.value = err?.message || '更新失敗，請再試一次'
  } finally {
    saving.value = false
  }
}

onMounted(load)
watch(isAuthenticated, (v) => {
  if (v) load()
  else me.value = null
})
</script>

<template>
  <div class="max-w-xl mx-auto px-6 py-8 space-y-6 w-full">
    <div>
      <h1 class="text-xl font-bold text-slate-800 flex items-center gap-2">
        <v-icon icon="mdi-account-circle" color="primary" size="22"></v-icon>
        個人資料
      </h1>
      <p class="text-xs text-slate-400 mt-0.5">維護您的姓名與聯絡手機</p>
    </div>

    <div v-if="!isAuthenticated"
         class="bg-white rounded-xl border border-amber-200 p-6 text-sm text-slate-600">
      請先由右上角「會員登入」後再查看個人資料。
    </div>

    <div v-else-if="loading && !me" class="py-12 text-center text-sm text-slate-400">
      正在載入個人資料...
    </div>

    <div v-else class="bg-white rounded-xl border border-slate-200 shadow-xs p-6 space-y-4">
      <div>
        <label class="text-xs font-semibold text-slate-600 block mb-1.5">電子郵件（不可修改）</label>
        <input :value="me?.email || authState.user?.email" type="email" disabled
               class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm bg-slate-50 text-slate-500" />
      </div>
      <div v-if="roleText" class="text-xs text-slate-500">帳號角色：{{ roleText }}</div>
      <div>
        <label class="text-xs font-semibold text-slate-600 block mb-1.5">姓名</label>
        <input v-model="form.name" type="text" maxlength="100"
               class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-emerald-500 bg-white" />
      </div>
      <div>
        <label class="text-xs font-semibold text-slate-600 block mb-1.5">手機（6–20 碼，可含 + ( ) - 與空白）</label>
        <input v-model="form.phone" type="tel" maxlength="20"
               class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-emerald-500 bg-white"
               @keyup.enter="save" />
      </div>
      <div v-if="error" class="text-xs text-rose-600 font-medium">{{ error }}</div>
      <div v-if="success" class="text-xs text-emerald-600 font-medium">{{ success }}</div>
      <v-btn color="primary" variant="flat" rounded="lg" :loading="saving" :disabled="!dirty"
             prepend-icon="mdi-content-save" class="font-semibold" @click="save">
        儲存變更
      </v-btn>
    </div>
  </div>
</template>
