import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import { router } from './router'
import './styles/main.css'

/**
 * 应用入口（T-S3-01）。
 *
 * <p>装配顺序：Pinia → 路由 → 挂载。Pinia 必须在路由之前，
 * 否则路由守卫里用 store 会拿到未初始化的实例。
 */
const app = createApp(App)
app.use(createPinia())
app.use(router)
app.mount('#app')
