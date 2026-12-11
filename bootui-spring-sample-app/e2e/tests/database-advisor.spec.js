// @ts-check
import {expect, test} from './fixtures.js'
import {expectedAdvisorScore} from '../scenarios/advisor-scoring.js'

// Both PostgreSQL (`docker`) and H2 2.x (`BASE TABLE` catalog introspection) establish every physical-schema
// relation and secondary-index check on the sample app, so the scan completes without coverage gaps.
test.describe('Database view', () => {
  test('runs physical-schema checks and shows a real finding', async ({openView, page}) => {
    await openView('database-advisor', 'Database')

    // The pre-scan empty state is not asserted because the advisor caches the last scan, so a
    // reused or retried server (or an earlier advisor test) may already have scan data on mount.
    const scanResponse = page.waitForResponse(
      (response) =>
        response.request().method() === 'POST' && /\/database-advisor\/scan$/.test(new URL(response.url()).pathname)
    )
    await page.getByRole('button', {name: 'Run Database checks'}).click()
    const report = await (await scanResponse).json()
    // Without an application-managed Hypersistence Optimizer the shared member is null and its section stays hidden.
    expect(report).toHaveProperty('optimizer', null)
    await expect(page.getByRole('heading', {name: 'Hypersistence Optimizer'})).toHaveCount(0)
    expect(report.scan.status).toBe('SCANNED')
    expect(report.evidence.usable).toBe(true)
    expect(report.evidence.coverageComplete).toBe(true)
    await expect(page.locator('.advisor-summary__value')).toHaveText(String(expectedAdvisorScore(report)))
    await expect(page.getByRole('img', {name: /^Known-findings score: \d+ out of 100$/})).toHaveCount(1)

    // After the scan the findings render and the empty state disappears.
    await expect(page.getByText('No Database data yet')).toHaveCount(0, {timeout: 30_000})

    // The sample app's @ManyToMany/@ElementCollection join tables (e.g. sample_advisor_orders_tags,
    // sample_app_preferences_enabled_features) have no primary key, a real, deterministic finding from
    // plain JDBC DatabaseMetaData introspection.
    await expect(page.getByText('Tables without a primary key')).toBeVisible()
    await page
      .locator('.advisor-rule-result', {hasText: 'Tables without a primary key'})
      .locator('.advisor-rule-toggle')
      .click()
    await expect(page.getByText(/has no primary key/).first()).toBeVisible()
    await expect(page.getByRole('link', {name: 'Learn more'}).first()).toBeVisible()
    await page.locator('a[href$="#/scorecard"]').first().click()
    const card = page.locator('.scanner-card').filter({hasText: 'Database'})
    await expect(card.locator('.scanner-score')).toHaveText(String(expectedAdvisorScore(report)))
    await expect(card.locator('.scanner-status')).toHaveText('Scan complete')
    await expect(card.getByRole('img', {name: /^Database known-findings score: \d+ out of 100$/})).toHaveCount(1)
  })

  test('a second scan with nothing changed reports no changes since the previous scan', async ({openView, page}) => {
    await openView('database-advisor', 'Database')
    const scan = async () => {
      const scanResponse = page.waitForResponse(
        (response) =>
          response.request().method() === 'POST' && /\/database-advisor\/scan$/.test(new URL(response.url()).pathname)
      )
      await page.getByRole('button', {name: 'Run Database checks'}).click()
      return (await scanResponse).json()
    }
    const first = await scan()
    const second = await scan()
    const changes = second.violationDetails.changes
    expect(changes.previousScanId).toBe(first.violationDetails.scanId)
    expect(changes.newCount).toBe(0)
    expect(changes.resolvedCount).toBe(0)
    expect(changes.unchangedCount).toBeGreaterThan(0)
    expect(changes.unverifiedCount).toBe(0)
    expect(changes.complete).toBe(true)
    const region = page.getByTestId('advisor-changes')
    await expect(region).toContainText('No changes since the previous scan')
    await expect(page.locator('.advisor-score-card [role="status"]')).toHaveCount(1)
    await expect(page.locator('.advisor-score-card [role="status"]')).toContainText(
      'No changes since the previous scan'
    )
  })
})
