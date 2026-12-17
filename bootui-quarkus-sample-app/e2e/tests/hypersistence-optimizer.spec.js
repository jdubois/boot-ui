// @ts-check
import {expect, test} from './fixtures.js'

/**
 * Licensed acceptance for the Hypersistence Optimizer integration on Quarkus 3, outside public CI. It needs a licensed
 * Jakarta distribution in the local Maven repository and runs only with BOOTUI_E2E_HYPERSISTENCE_OPTIMIZER=1, which
 * also starts the sample app with -Phypersistence-optimizer. That profile creates an application-managed Optimizer
 * from the sample's EntityManagerFactory and exposes a query that triggers a runtime finding.
 */
const ENABLED = process.env.BOOTUI_E2E_HYPERSISTENCE_OPTIMIZER === '1'

async function optimizerReport(page) {
  const response = await page.request.get('/bootui/api/hibernate')
  expect(response.ok()).toBeTruthy()
  return (await response.json()).optimizer
}

async function databaseOptimizerReport(page) {
  const response = await page.request.get('/bootui/api/database-advisor')
  expect(response.ok()).toBeTruthy()
  return (await response.json()).optimizer
}

async function optimizerRows(page) {
  const response = await page.request.get('/bootui/api/activity?type=HYPERSISTENCE_OPTIMIZER')
  expect(response.ok()).toBeTruthy()
  return (await response.json()).entries
}

test.describe('Hypersistence Optimizer (Quarkus)', () => {
  test.skip(
    !ENABLED,
    'Set BOOTUI_E2E_HYPERSISTENCE_OPTIMIZER=1 with a licensed Optimizer in the local Maven repository'
  )

  test('shows the retained findings in the Hibernate panel, separately from BootUI checks', async ({
    openView,
    page
  }) => {
    // A Singleton produced at startup is discovered by the next read; the first snapshot follows at once.
    await expect
      .poll(async () => (await optimizerReport(page))?.findings?.length ?? 0, {timeout: 30_000})
      .toBeGreaterThan(0)
    const report = await optimizerReport(page)
    for (const finding of report.findings) {
      expect(['BLOCKER', 'CRITICAL', 'MAJOR', 'MINOR']).toContain(finding.priority)
      expect(['CONFIGURATION', 'MAPPING', 'RUNTIME', 'UNKNOWN']).toContain(finding.category)
      expect(finding.occurrences).toBeGreaterThan(0)
      if (finding.infoUrl) {
        expect(finding.infoUrl).toMatch(/^https:\/\//)
      }
    }

    await openView('hibernate', 'Hibernate')
    const section = page.locator('section.optimizer-findings')
    await expect(section.getByRole('heading', {name: 'Hypersistence Optimizer'})).toBeVisible()
    await expect(section.locator('.optimizer-finding')).toHaveCount(report.findings.length)
    const first = section.locator('.optimizer-finding').first()
    const toggle = first.locator('.optimizer-finding-toggle')
    await toggle.click()
    await expect(toggle).toHaveAttribute('aria-expanded', 'true')
    await expect(first).toContainText('What happened:')
  })

  test('shows the database server, Driver, and pool findings on the Database page only', async ({openView, page}) => {
    await expect
      .poll(async () => (await databaseOptimizerReport(page))?.findings?.length ?? 0, {timeout: 30_000})
      .toBeGreaterThan(0)
    const database = await databaseOptimizerReport(page)
    const databaseTypes = database.findings.map((finding) => finding.eventType)
    // Dev Services runs PostgreSQL, whose server settings the Optimizer checks.
    expect(databaseTypes.some((type) => type.startsWith('PostgreSQL'))).toBe(true)
    for (const finding of database.findings) {
      expect(finding.category).toBe('CONFIGURATION')
    }
    const hibernateTypes = (await optimizerReport(page)).findings.map((finding) => finding.eventType)
    expect(hibernateTypes.filter((type) => databaseTypes.includes(type))).toEqual([])

    await openView('database-advisor', 'Database')
    const section = page.locator('section.optimizer-findings')
    await expect(section.getByRole('heading', {name: 'Hypersistence Optimizer'})).toBeVisible()
    await expect(section.locator('.optimizer-finding')).toHaveCount(database.findings.length)
  })

  test('shows a new runtime finding in Live Activity without SQL literals', async ({openView, page}) => {
    // The Optimizer raises runtime events only from a SessionFactory it decorates, and released Quarkus 3 builds its
    // own SessionFactory, so this needs a Quarkus build that accepts the Optimizer's SessionFactoryBuilderFactory.
    test.skip(
      process.env.BOOTUI_E2E_HYPERSISTENCE_OPTIMIZER_RUNTIME !== '1',
      'Set BOOTUI_E2E_HYPERSISTENCE_OPTIMIZER_RUNTIME=1 on a Quarkus build that lets the Optimizer decorate its SessionFactory'
    )
    const response = await page.request.get('/api/sample/optimizer/unordered-page')
    expect(response.ok()).toBeTruthy()

    await expect
      .poll(async () => (await optimizerRows(page)).map((entry) => entry.summary).join('\n'), {timeout: 15_000})
      .toContain('PaginationWithoutOrderByEvent')
    const row = (await optimizerRows(page)).find((entry) => entry.summary.includes('PaginationWithoutOrderByEvent'))
    expect(row.type).toBe('HYPERSISTENCE_OPTIMIZER')
    expect(['ERROR', 'WARN']).toContain(row.severity)
    expect(row.parentId).toBeNull()
    expect(row.detail).not.toContain('unlisted')

    await openView('activity', 'Live Activity')
    await page.locator('#activity-type-filter').selectOption('HYPERSISTENCE_OPTIMIZER')
    const table = page.locator('.activity-table')
    await expect(table).toContainText('PaginationWithoutOrderByEvent', {timeout: 15_000})
    await expect(table.locator('tbody td[title="HYPERSISTENCE_OPTIMIZER"]').first()).toContainText('OPTIMIZER')
  })
})
