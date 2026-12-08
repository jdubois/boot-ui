// @ts-check
import {acceptConfirm, expect, test} from './fixtures.js'

test.describe('Spring DevTools view', () => {
  test('renders Spring Boot 4 restart, classpath watcher, and property-defaults sections without restarting', async ({
    openView,
    page
  }) => {
    await openView('devtools', 'Spring DevTools')

    const restartSection = page.getByRole('region', {name: /Spring Boot DevTools|Application restart/})
    const watcherSection = page.getByRole('region', {name: 'Classpath file watcher'})
    const defaultsSection = page.getByRole('region', {name: 'Development property defaults'})

    await expect(restartSection).toBeVisible()
    await expect(watcherSection).toBeVisible()
    await expect(defaultsSection).toBeVisible()
    await expect(restartSection.locator('.badge')).toContainText(/Available|Unavailable|Pending/)
    await expect(watcherSection.locator('.badge')).toContainText(/Watching|Inactive/)
    await expect(page.getByRole('button', {name: 'Restart app'})).toBeVisible()
  })

  test('displays watcher settings and development property defaults from Spring Boot 4', async ({openView, page}) => {
    await page.route(
      (url) => url.pathname === '/bootui/api/devtools',
      async (route) => {
        await route.fulfill({
          contentType: 'application/json',
          body: JSON.stringify({
            devToolsPresent: true,
            restartAvailable: false,
            restartUnavailableReason:
              'Spring Boot DevTools Restarter is disabled (for example via -Dspring.devtools.restart.enabled=false).',
            restartPending: false,
            automaticRestartEnabled: true,
            automaticRestartReason: null,
            watchedClasspathEntries: 2,
            pollIntervalMillis: 1000,
            quietPeriodMillis: 400,
            triggerFile: '.reloadtrigger',
            triggerFileOmitted: false,
            logConditionEvaluationDelta: true,
            propertyDefaultsActive: true,
            propertyDefaultsReason: null,
            valuesOmitted: false,
            propertyDefaults: [
              {name: 'spring.thymeleaf.cache', value: 'false', masked: false, effective: true},
              {name: 'server.error.include-stacktrace', value: 'always', masked: false, effective: false}
            ]
          })
        })
      }
    )

    await openView('devtools', /^Spring DevTools/)

    await expect(page.getByRole('button', {name: 'Restart app'})).toBeDisabled()
    await expect(page.getByText('1,000 ms')).toBeVisible()
    await expect(page.getByText('400 ms')).toBeVisible()
    await expect(page.getByText('.reloadtrigger')).toBeVisible()
    await expect(page.getByText('spring.thymeleaf.cache')).toBeVisible()
    await expect(page.getByText('Effective', {exact: true})).toBeVisible()
    await expect(page.getByText('Overridden', {exact: true})).toBeVisible()
  })

  test('confirms before scheduling a restart and reconnects once online', async ({openView, page}) => {
    let restarted = false
    await page.route(
      (url) => url.pathname === '/bootui/api/devtools',
      async (route) => {
        await route.fulfill({
          contentType: 'application/json',
          body: JSON.stringify({
            devToolsPresent: true,
            restartAvailable: true,
            restartUnavailableReason: null,
            restartPending: false,
            automaticRestartEnabled: true,
            automaticRestartReason: null,
            watchedClasspathEntries: 2,
            pollIntervalMillis: 1000,
            quietPeriodMillis: 400,
            triggerFile: null,
            triggerFileOmitted: false,
            logConditionEvaluationDelta: true,
            propertyDefaultsActive: true,
            propertyDefaultsReason: null,
            valuesOmitted: false,
            propertyDefaults: [{name: 'spring.thymeleaf.cache', value: 'false', masked: false, effective: true}]
          })
        })
      }
    )
    await page.route(
      (url) => url.pathname === '/bootui/api/devtools/restart',
      async (route) => {
        restarted = true
        await route.fulfill({
          contentType: 'application/json',
          body: JSON.stringify({
            action: 'restart',
            status: 'scheduled',
            message: 'Application restart scheduled.'
          })
        })
      }
    )

    await openView('devtools', /^Spring DevTools/)
    await page.getByRole('button', {name: 'Restart app'}).click()
    await acceptConfirm(page, 'Restart')

    expect(restarted).toBe(true)
    await expect(page.locator('.alert-success')).toContainText(
      /Application restart scheduled|Application is available again/
    )
  })
})
