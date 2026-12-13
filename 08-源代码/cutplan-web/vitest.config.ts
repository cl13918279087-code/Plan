import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'

/**
 * 前端测试配置（T-S3-02）。
 *
 * <p>用 jsdom：甘特与任务树都要测 DOM 行数（虚拟滚动是否真的把节点数压住），
 * 没有 DOM 就只能测纯函数，测不出「白屏」这类问题。
 */
export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  test: {
    environment: 'jsdom',
    setupFiles: ['src/test-setup.ts'],
    include: ['src/**/*.spec.ts'],
    reporters: ['default'],
  },
})
