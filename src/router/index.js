import { createRouter, createWebHistory } from 'vue-router'
import AdminDashboard from '../views/admin/AdminDashboard.vue'
import ClientHome from '../views/client/ClientHome.vue'
import BookingCheckout from '../views/client/BookingCheckout.vue'
import MyBookings from '../views/client/MyBookings.vue'
import MemberProfile from '../views/client/MemberProfile.vue'
import {
  hasBackofficeAccess,
  initAuth,
  isAuthenticated,
  userRoles,
} from '../stores/authStore'

// meta.roles：允許進入的角色；'AUTHENTICATED' 表示任何已登入者
const BACKOFFICE_ROLES = ['FRONT_DESK', 'ADMIN']

const routes = [
  {
    path: '/',
    name: 'ClientHome',
    component: ClientHome,
    meta: { title: '場地查詢預約 - 羽球場館線上預約系統' },
  },
  {
    path: '/booking',
    name: 'BookingCheckout',
    component: BookingCheckout,
    meta: { title: '確認預約 - 羽球場館線上預約系統', roles: ['MEMBER'] },
  },
  {
    path: '/my-bookings',
    name: 'MyBookings',
    component: MyBookings,
    meta: { title: '我的預約 - 羽球場館線上預約系統', roles: ['MEMBER'] },
  },
  {
    path: '/profile',
    name: 'MemberProfile',
    component: MemberProfile,
    meta: { title: '個人資料 - 羽球場館線上預約系統', roles: 'AUTHENTICATED' },
  },
  {
    path: '/admin',
    name: 'AdminDashboard',
    component: AdminDashboard,
    meta: { title: '後台管理看板 - 羽球場館線上預約系統', roles: BACKOFFICE_ROLES },
  },
  {
    path: '/backoffice',
    redirect: '/admin',
  },
  {
    path: '/:pathMatch(.*)*',
    redirect: '/',
  },
]

const router = createRouter({
  history: createWebHistory(),
  routes,
})

// 角色守衛（規格 2.2 / S1）：
// - 未登入：放行，由各頁面顯示自己的登入表單（/admin 即 S1 管理端登入）
// - 已登入但角色不符：導回對應端（後台人員 → /admin；會員 → /）
router.beforeEach(async (to) => {
  if (to.meta.title) {
    document.title = to.meta.title
  }

  const required = to.meta.roles
  if (!required) return true

  await initAuth()
  if (!isAuthenticated.value || required === 'AUTHENTICATED') return true

  const allowed = required.some((role) => userRoles.value.includes(role))
  if (allowed) return true

  if (required === BACKOFFICE_ROLES) return { path: '/' }
  return hasBackofficeAccess.value ? { path: '/admin' } : { path: '/' }
})

export default router
