// @ts-check
import {expect, test} from './fixtures.js'

/**
 * The REST API advisor runs curated, project-agnostic REST design rules against the host application's
 * own JAX-RS resources. The sample app has no rule-specific markers planted (unlike Architecture/
 * Security/Hibernate), so this test proves the Quarkus backend performs a real reflective scan over the
 * sample's own resource classes (SampleResource, AdminResource, SecureResource, ...) by asserting the
 * "Controllers analysed" / handler-method counts are real positive numbers, rather than pinning a
 * specific finding.
 */
test.describe('REST API advisor (Quarkus)', () => {
  test('runs REST API checks and analyses the sample app resources', async ({openView, page}) => {
    const scans = []
    page.on('request', (request) => {
      if (request.method() === 'POST' && request.url().endsWith('/api/rest-api/scan')) scans.push(request)
    })
    await openView('rest-api', 'REST API')
    const inventory = page.getByRole('region', {name: 'API exposure inventory'})
    await expect(inventory).toBeVisible()
    expect(scans).toHaveLength(0)

    const responsePromise = page.waitForResponse(
      (response) => response.request().method() === 'POST' && response.url().endsWith('/api/rest-api/scan')
    )
    await page.getByRole('button', {name: 'Run REST API checks'}).click()
    const response = await responsePromise
    expect(response.ok()).toBe(true)
    const report = await response.json()
    expect(report.exposure.source).toBe('DECLARED')
    expect(report.exposure.endpoints.some((endpoint) => endpoint.path === '/api/sample/hello')).toBe(true)
    expect(report.exposure.endpoints.every((endpoint) => !endpoint.path.startsWith('/bootui/'))).toBe(true)
    await expect(inventory).toContainText('Build-time declarations')
    await expect(inventory).toContainText('not a complete live route table')
    await expect(inventory.locator('tbody tr', {hasText: '/api/sample/hello'})).toContainText('Not available')
    expect(scans).toHaveLength(1)

    await expect(page.locator('.advisor-summary__value')).toBeVisible({timeout: 20_000})

    const controllersMetric = page.locator('.advisor-summary__metric', {hasText: 'Controllers analysed'})
    const controllersAnalyzed = Number((await controllersMetric.locator('dd').textContent())?.trim())
    expect(controllersAnalyzed).toBeGreaterThan(0)
    await expect(controllersMetric.locator('.advisor-summary__hint')).toHaveText(/\d+ handler method\(s\)/)
  })

  /**
   * The declared error contract is captured from the build-time Jandex index on Quarkus, because Quarkus
   * exposes no runtime enumeration of resolved mappers. This test proves that capture reaches the UI for
   * both mapper flavours the sample declares — a global `@Provider ExceptionMapper` and a resource-local
   * `@ServerExceptionMapper` — and that the panel reports a `Response`-built status honestly.
   */
  test('lists the declared exception mappers without invoking any of them', async ({openView, page}) => {
    await openView('rest-api', 'REST API')

    const card = page.locator('.card', {hasText: 'Declared error contract'})
    await expect(card).toBeVisible()
    await expect(card).toContainText('Nothing is executed and no error is triggered.')

    const globalRow = card.locator('tbody tr', {hasText: 'SampleProductNotFoundException'})
    await expect(globalRow).toBeVisible({timeout: 15_000})
    await expect(globalRow).toContainText('SampleProductNotFoundMapper#toResponse')
    await expect(globalRow).toContainText('Application-wide')
    // A jakarta.ws.rs Response builds its status at runtime, so the panel must not claim one.
    await expect(globalRow).toContainText('Runtime')

    const localRow = card.locator('tbody tr', {hasText: 'SampleProductRejectedException'})
    await expect(localRow).toContainText('SampleErrorResource#handleLocally')
    await expect(localRow).toContainText('Controller-local')
  })
})
