// @ts-check
import {expect, test} from './fixtures.js'

const PREFIX = 'io.github.jdubois.bootui.sample.inventory.GreetingService#'
const GREET_DESCRIPTOR = 'greet(Ljava/lang/String;)Ljava/lang/String;'
const FAREWELL_DESCRIPTOR = 'farewell(Ljava/lang/String;)Ljava/lang/String;'
const GREET = `${PREFIX}${GREET_DESCRIPTOR}`
const FAREWELL = `${PREFIX}${FAREWELL_DESCRIPTOR}`

/**
 * The Code Inventory view (docs/PLAN-v2.md §5.15). The default suites run the sample without the agent, so the panel is
 * unavailable with the Java Agent panel's reason and links there; the agent suite (playwright.agent.config.js) sets the
 * `agentAttached` fixture option and asserts the seeded never-called method (never executed, or not tracked when its
 * class loaded before the inventory sensor installed), the executed one with its first request, and the declared jar
 * the sample never loads.
 */
test.describe('Code Inventory view', () => {
  test('reports the run’s executed and never-executed seeds, or why it cannot', async ({
    openView,
    page,
    agentAttached
  }) => {
    const panels = await (await page.request.get('/bootui/api/panels')).json()
    const panel = panels.panels.find((candidate) => candidate.id === 'code-inventory')
    expect(panel).toBeTruthy()

    if (!agentAttached) {
      expect(panel.available).toBe(false)
      expect(panel.unavailableReason).toMatch(/^Requires the BootUI agent's inventory sensor/)
      const report = await (await page.request.get('/bootui/api/code-inventory')).json()
      expect(report.available).toBe(false)
      expect(report.unavailableReason).toMatch(/^Requires the BootUI agent's inventory sensor/)

      await openView('code-inventory', 'Code Inventory')
      await expect(page.locator('.panel-availability-alert')).toContainText('inventory sensor')
      await page.getByRole('link', {name: 'Open the Java Agent panel'}).click()
      await expect(page).toHaveURL(/#\/java-agent$/)
      return
    }

    expect(panel.available).toBe(true)
    expect((await page.request.get('/api/hello')).ok()).toBeTruthy()
    await expect
      .poll(async () => (await (await page.request.get('/bootui/api/code-inventory')).json()).scan?.status, {
        timeout: 60_000
      })
      .toBe('COMPLETE')

    const methods = await (await page.request.get('/bootui/api/code-inventory/methods?class=GreetingService')).json()
    const greet = methods.methods.find((method) => method.key === GREET)
    expect(greet).toMatchObject({status: 'EXECUTED', firstRoute: 'GET /api/hello'})
    // Never called. When Spring's refresh loaded GreetingService before the inventory sensor installed (the sensor
    // installs off the claiming thread, and nothing here waits for it), the method is honestly not tracked rather than
    // never executed: it may have run unseen.
    const farewell = methods.methods.find((method) => method.key === FAREWELL)
    expect(['NEVER_EXECUTED', 'NOT_TRACKED']).toContain(farewell.status)
    const neverExecuted = farewell.status === 'NEVER_EXECUTED'

    await openView('code-inventory', 'Code Inventory')
    await expect(page.locator('#code-inventory-headline')).toHaveText(/\d+ of \d+ application methods executed/)
    const tabs = page.getByRole('tab')
    await expect(tabs.first()).toHaveText('Application code')
    await expect(tabs.first()).toHaveAttribute('aria-selected', 'true')

    if (neverExecuted) {
      await page.getByLabel('Never executed only').check()
    }
    await page.getByRole('button', {name: /io\.github\.jdubois\.bootui\.sample\.inventory/}).click()
    const classes = page.locator('.code-inventory-classes')
    await expect(classes).toContainText('GreetingService')
    await classes.locator('summary', {hasText: 'GreetingService'}).click()
    await expect(classes.locator('li', {hasText: FAREWELL_DESCRIPTOR})).toContainText(
      neverExecuted ? 'Not executed' : 'Not tracked'
    )
    if (neverExecuted) {
      await expect(classes).not.toContainText(GREET_DESCRIPTOR)
    } else {
      await expect(classes.locator('li', {hasText: GREET_DESCRIPTOR})).toContainText('Executed')
    }

    await page.getByRole('tab', {name: 'Dependencies'}).click()
    const commonsExec = page.getByRole('tabpanel').getByRole('row').filter({hasText: 'org.apache.commons:commons-exec'})
    await expect(commonsExec).toContainText('Not loaded in this run')
  })

  test('feeds the Vulnerabilities panel’s runtime reach, or says why it cannot', async ({
    openView,
    page,
    agentAttached
  }) => {
    const report = await (await page.request.get('/bootui/api/vulnerabilities')).json()
    expect(typeof report.runtimeReach.available).toBe('boolean')

    await openView('vulnerabilities', 'Vulnerabilities')
    const table = page.locator('table').filter({hasText: 'Dependency'})
    if (!agentAttached) {
      expect(report.runtimeReach.available).toBe(false)
      expect(report.dependencies.every((dependency) => dependency.runtimeReach === null)).toBe(true)
      await expect(page.locator('.runtime-reach-note')).toContainText('Runtime reach is not shown')
      await expect(table.getByRole('columnheader', {name: 'Runtime reach'})).toHaveCount(0)
      return
    }

    expect(report.runtimeReach.available).toBe(true)
    await expect(table.getByRole('columnheader', {name: 'Runtime reach'})).toBeVisible()
    await page.getByLabel('Filter runtime dependencies').fill('commons-exec')
    await expect(table.getByRole('row').filter({hasText: 'org.apache.commons:commons-exec'})).toContainText(
      'Not loaded yet'
    )
    await page.getByLabel('Filter runtime dependencies').fill('spring-webmvc')
    await page.getByLabel('Filter by runtime reach').selectOption('LOADED_ANY')
    await expect(table.getByRole('row').filter({hasText: 'org.springframework:spring-webmvc'})).toContainText('Loaded')
    await page.getByLabel('Filter by runtime reach').selectOption('NOT_LOADED')
    await expect(table.getByRole('row').filter({hasText: 'org.springframework:spring-webmvc'})).toHaveCount(0)
  })
})
