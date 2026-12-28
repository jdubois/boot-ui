// @ts-check
import {defineConfig} from '@playwright/test'
import base from './playwright.config.js'

export default defineConfig({
  ...base,
  testDir: './tests-standalone',
  webServer: undefined,
  use: {trace: 'retain-on-failure', screenshot: 'only-on-failure'},
  outputDir: 'test-results-standalone',
  reporter: process.env.CI
    ? [
        ['list'],
        ['html', {open: 'never', outputFolder: 'playwright-report-standalone'}],
        ['junit', {outputFile: 'test-results-standalone/junit/results.xml'}]
      ]
    : 'list'
})
