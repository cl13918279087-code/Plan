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
