<script setup>
import { computed, ref, watch } from 'vue'
import { createAdminAccount } from '../../../api/account'
import { accountErrorMessage, validateAccountForm } from '../../../utils/accountValidation'

// S9 管理員帳號：僅 ADMIN 可見；建立後不會切換目前登入者
const props = defineProps({
  modelValue: { type: Boolean, default: false },
})

const emit = defineEmits(['update:modelValue', 'toast'])

const dialogOpen = computed({
  get: () => props.modelValue,
  set: (v) => emit('update:modelValue', v),
})

const emptyForm = () => ({ email: '', password: '', confirmPassword: '', name: '', phone: '' })
const form = ref(emptyForm())
const error = ref('')
const saving = ref(false)

watch(
  () => props.modelValue,
  (open) => {
    if (open) {
      form.value = emptyForm()
      error.value = ''
    }
  },
)

const submit = async () => {
  const invalid = validateAccountForm(form.value)
  if (invalid) {
    error.value = invalid
    return
  }
  saving.value = true
  error.value = ''
  try {
    const created = await createAdminAccount(form.value)
    emit('toast', { text: `已建立管理員帳號：${created?.email || form.value.email}`, color: 'success' })
    dialogOpen.value = false
  } catch (err) {
    error.value = accountErrorMessage(err, '建立管理員失敗，請再試一次')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <v-dialog v-model="dialogOpen" max-width="460">
    <v-card rounded="xl" class="overflow-hidden">
      <div class="bg-slate-900 text-white p-5 flex items-center justify-between">
        <h3 class="text-base font-bold flex items-center gap-2">
          <v-icon icon="mdi-shield-account" size="20"></v-icon>
          建立管理員帳號
        </h3>
        <v-btn icon="mdi-close" variant="text" size="small" color="grey-lighten-1"
               @click="dialogOpen = false"></v-btn>
      </div>
      <v-card-text class="p-6 space-y-3">
        <p class="text-xs text-slate-500">新帳號將具有場館管理員（ADMIN）權限；建立後不會切換目前登入者。</p>
        <div>
          <label class="text-xs font-semibold text-slate-600 block mb-1.5">電子郵件</label>
          <input v-model="form.email" type="email" maxlength="254" placeholder="staff@example.com"
                 class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-emerald-500 bg-white" />
        </div>
        <div class="grid grid-cols-2 gap-3">
          <div>
            <label class="text-xs font-semibold text-slate-600 block mb-1.5">密碼（8–72 字元）</label>
            <input v-model="form.password" type="password" maxlength="72" autocomplete="new-password"
                   class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-emerald-500 bg-white" />
          </div>
          <div>
            <label class="text-xs font-semibold text-slate-600 block mb-1.5">確認密碼</label>
            <input v-model="form.confirmPassword" type="password" maxlength="72" autocomplete="new-password"
                   class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-emerald-500 bg-white" />
          </div>
        </div>
        <div class="grid grid-cols-2 gap-3">
          <div>
            <label class="text-xs font-semibold text-slate-600 block mb-1.5">姓名</label>
            <input v-model="form.name" type="text" maxlength="100"
                   class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-emerald-500 bg-white" />
          </div>
          <div>
            <label class="text-xs font-semibold text-slate-600 block mb-1.5">手機</label>
            <input v-model="form.phone" type="tel" maxlength="20"
                   class="w-full border border-slate-200 rounded-lg px-3.5 py-2.5 text-sm focus:outline-emerald-500 bg-white"
                   @keyup.enter="submit" />
          </div>
        </div>
        <div v-if="error" class="text-xs text-rose-600 font-medium">{{ error }}</div>
        <div class="flex gap-2 pt-1">
          <v-btn variant="outlined" color="grey" rounded="lg" class="flex-1" @click="dialogOpen = false">
            取消
          </v-btn>
          <v-btn color="primary" variant="flat" rounded="lg" class="flex-1 font-semibold"
                 :loading="saving" prepend-icon="mdi-check" @click="submit">
            建立管理員
          </v-btn>
        </div>
      </v-card-text>
    </v-card>
  </v-dialog>
</template>
