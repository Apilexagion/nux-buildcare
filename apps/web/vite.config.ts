import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'
import { createSafeLogger } from './tooling/safe-logger.ts'

export default defineConfig({
  plugins: [vue()],
  customLogger: createSafeLogger(),
  server: {
    host: '127.0.0.1',
    port: 15173,
    strictPort: true,
    proxy: { '/api': { target: 'http://127.0.0.1:18180', changeOrigin: false } },
  },
  test: { environment: 'node', include: ['tests/**/*.test.ts'], restoreMocks: true },
})
