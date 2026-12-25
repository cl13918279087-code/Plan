import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { mockPlugin } from './mock'

/**
 * Vite 配置（T-S3-01）。
 *
 * <p>开发期把 /api 代理到后端，同时挂本地 Mock：Mock 只在 dev 生效，
 * 生产构建里不存在任何假数据入口——这一点很重要，否则线上会出现
 * 「某个环境忘了配后端、页面却显示着一份假数据」的事故。
 */
export default defineConfig({
  plugins: [vue(), ...mockPlugin()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    port: 5173,
    // 允许的外部域名（隧道/反代访问，如 plan-project.chenli.uk）。
    // Vite 默认只接受 localhost 与 IP：走隧道时 Host 头是真实域名，不在这里
    // 就会直接被挡成 "Blocked request"——这与后端鉴权无关，是 dev server 的
    // DNS rebinding 防护，所以必须显式声明，而不是关掉整个防护。
    //
    // 用环境变量追加，避免每次换域名都改代码：
    //   DEV_ALLOWED_HOSTS=plan-project.chenli.uk npm run dev
    allowedHosts: [
      'plan-project.chenli.uk',
      ...(process.env.DEV_ALLOWED_HOSTS ?? '')
        .split(',')
        .map((h) => h.trim())
        .filter(Boolean),
    ],
    // 隧道访问时前端由 cf 域名发起，HMR 走 wss；不显式给 clientPort 时
    // 浏览器会去连 5173 的 ws，跨域被挡后热更新静默失效（页面不报错，只是不刷新）。
    // 本地 localhost 访问时不设这个值，保持默认的 ws，否则本地 HMR 反而沉。
    hmr: process.env.DEV_HMR_HOST
      ? { host: process.env.DEV_HMR_HOST, protocol: 'wss', clientPort: 443 }
      : undefined,
    proxy: {
      // 后端未启动时由本地 Mock 兜底；后端起来了就转发过去
      '/api': {
        target: process.env.VITE_API_TARGET ?? 'http://localhost:8080',
        changeOrigin: true,
      },
    },
  },
  build: {
    outDir: 'dist',
    // 构建产物按 chunk 拆分：甘特画布与 Worker 单独成块，改甘特不必让全站重新下载
    rollupOptions: {
      output: {
        manualChunks: {
          vendor: ['vue', 'vue-router', 'pinia', 'axios'],
        },
      },
    },
  },
})
