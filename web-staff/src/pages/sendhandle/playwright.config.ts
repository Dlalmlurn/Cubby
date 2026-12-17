import { defineConfig } from '@playwright/test'
import { fileURLToPath } from 'node:url'

// 从 web-staff 执行 npm run test:e2e -- --config src/pages/sendhandle/playwright.config.ts
const baseURL = 'http://127.0.0.1:4177'
export default defineConfig({
  testDir: '.',
  outputDir: '../../../test-results/sendhandle',
  use: { baseURL, viewport: { width: 1440, height: 1080 } },
  webServer: {
    cwd: fileURLToPath(new URL('../../../', import.meta.url)),
    command: 'npm run dev -- --host 127.0.0.1 --port 4177 --strictPort',
    url: baseURL,
  },
})
