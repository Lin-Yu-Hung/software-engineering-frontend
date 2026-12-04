// 必須最先載入：宣告 Tailwind 與 Vuetify 的 CSS layer 優先順序
import './styles/layers.css'
import { createApp } from 'vue'
import App from './App.vue'
import vuetify from './plugins/vuetify'
import router from './router'
import './style.css'

const app = createApp(App)
app.use(vuetify)
app.use(router)
app.mount('#app')
