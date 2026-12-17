import { defineConfig } from '@playwright/test'

const baseURL = 'http://127.0.0.1:4173'
export default defineConfig({
  testDir: 'e2e',
  use: { baseURL },
  reporter: [['list'], ['json', { outputFile: 'test-results/playwright.json' }]],
  webServer: {
    command: 'npm run dev -- --host 127.0.0.1 --port 4173 --strictPort',
    url: baseURL,
    reuseExistingServer: !process.env.CI,
  },
})
