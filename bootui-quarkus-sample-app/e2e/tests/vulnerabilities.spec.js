// @ts-check
import {expect, test} from './fixtures.js'
import {registerVulnerabilityCandidateTests} from '../../../bootui-spring-sample-app/e2e/scenarios/vulnerability-candidates.js'
import {registerVulnerabilityTriageTests} from '../../../bootui-spring-sample-app/e2e/scenarios/vulnerability-triage.js'
import {registerVulnerabilityLicenseTests} from '../../../bootui-spring-sample-app/e2e/scenarios/vulnerability-licenses.js'

registerVulnerabilityCandidateTests(test, expect)
registerVulnerabilityTriageTests(test, expect)
registerVulnerabilityLicenseTests(test, expect)

/**
 * The Dependencies panel lists the local runtime JAR inventory (captured at Quarkus build time from
 * the application model) network-free, then only calls the deterministic loopback OSV fixture when the
 * user clicks Scan. There is no page.route mocking: the browser calls the real Quarkus endpoint, whose
 * OsvVulnerabilityScanner constructs and parses real OSV HTTP payloads. The fixture rejects malformed
 * Maven queries and deliberately returns advisories out of severity order so aggregation and ordering are
 * asserted without making normal CI depend on the public service.
 */
test.describe('Dependencies (Quarkus)', () => {
  test('lists the local dependency inventory and scans it through the deterministic OSV fixture', async ({
    openView,
    page
  }) => {
    await openView('dependencies', 'Dependencies')

    const dependenciesMetric = page.locator('.advisor-summary__metric', {hasText: 'Dependencies'})
    const totalBefore = Number((await dependenciesMetric.locator('dd').textContent())?.trim())
    expect(totalBefore).toBeGreaterThan(3)

    const filter = page.getByRole('textbox', {name: 'Filter runtime dependencies'})
    await filter.fill('io.opentelemetry:opentelemetry-api')
    const telemetry = page
      .locator('tbody tr')
      .filter({has: page.getByText('io.opentelemetry:opentelemetry-api', {exact: true})})
    await expect(telemetry).toContainText('Apache-2.0')
    await expect(telemetry.locator('summary')).toHaveText(/Adjacent Maven POM/)
    await filter.clear()

    await page.getByRole('button', {name: 'Scan dependencies with OSV.dev'}).click()

    // The fixture-backed server is configured with max-packages=3, below the real inventory size.
    await expect(page.locator('.advisor-summary__metric--status .badge')).toHaveText('Results available')
    // One CRITICAL (-25) and one LOW (-1) remain usable despite the package cap.
    await expect(page.locator('.advisor-summary__value')).toHaveText('74')
    await expect(page.getByRole('img', {name: /Known-findings score: 74.*Scan notes available/})).toHaveCount(1)
    // A truncated scan must say so rather than letting the result read as a complete one.
    const truncationWarning = page.locator('.alert-warning', {hasText: 'not sent to OSV.dev'})
    await expect(truncationWarning).toBeVisible()
    await expect(truncationWarning).toContainText('bootui.vulnerabilities.max-packages')
    // Quarkus resolves every coordinate from its build-time application model, so coverage is complete.
    const coverageMetric = page.locator('.advisor-summary__metric', {hasText: 'Unidentified JARs'})
    await expect(coverageMetric.locator('dd')).toHaveText('0')
    await expect(page.getByText('could not be identified and were not scanned')).toHaveCount(0)

    const scannerMetric = page.locator('.advisor-summary__metric', {hasText: 'Scanner'})
    await expect(scannerMetric.locator('dd')).toHaveText('OSV.dev')
    await expect(page.locator('[aria-label="CRITICAL vulnerabilities: 1"]')).toBeVisible()
    await expect(page.locator('[aria-label="LOW vulnerabilities: 1"]')).toBeVisible()

    const vulnerableMetric = page.locator('.advisor-summary__metric', {hasText: 'Vulnerable'})
    await expect(vulnerableMetric.locator('dd')).toHaveText('1')
    await expect(page.locator('#vulnerableOnly')).toBeChecked()

    const vulnerableRow = page.locator('tbody tr').filter({hasText: CRITICAL_ADVISORY_ID})
    await expect(vulnerableRow).toBeVisible()
    await expect(vulnerableRow.locator('.vulnerability-list a, .vulnerability-list span.fw-semibold')).toHaveText([
      CRITICAL_ADVISORY_ID,
      LOW_ADVISORY_ID
    ])
    await expect(vulnerableRow.getByText('fixed in 9999.0.0')).toHaveCount(2)

    const packageName = (await vulnerableRow.locator('td code').first().textContent()).trim()
    const key = `${CRITICAL_ADVISORY_ID}::${packageName}`
    try {
      await vulnerableRow.getByRole('button', {name: `Triage ${CRITICAL_ADVISORY_ID} in ${packageName}`}).click()
      const form = page.getByRole('form', {name: `Triage ${CRITICAL_ADVISORY_ID} in ${packageName}`})
      await form.getByLabel('Decision').selectOption('ACCEPTED_RISK')
      await form.getByRole('button', {name: 'Save decision'}).click()
      await expect(vulnerableRow.getByText('Accepted risk', {exact: true})).toBeVisible()
      await expect(page.locator('[aria-label="CRITICAL vulnerabilities: 0"]')).toBeVisible()
      await expect(page.locator('[aria-label="LOW vulnerabilities: 1"]')).toBeVisible()
      await expect(page.locator('.advisor-summary__value')).toHaveText('99')

      const response = await page.request.get('/bootui/api/vulnerabilities')
      const dependency = (await response.json()).dependencies.find((item) => item.packageName === packageName)
      const advisory = dependency.vulnerabilities.find((item) => item.id === CRITICAL_ADVISORY_ID)
      expect(advisory.triage).toMatchObject({state: 'ACCEPTED_RISK', vexState: 'exploitable'})
      expect(advisory.dismissed).toBe(true)
    } finally {
      const xsrf = (await page.context().cookies()).find((cookie) => cookie.name === 'XSRF-TOKEN')?.value
      await page.request.delete('/bootui/api/vulnerabilities/triage', {
        headers: {'Content-Type': 'application/json', ...(xsrf ? {'X-XSRF-TOKEN': xsrf} : {})},
        data: {key}
      })
    }
  })
})

const CRITICAL_ADVISORY_ID = 'GHSA-BOOTUI-CRITICAL'
const LOW_ADVISORY_ID = 'GHSA-BOOTUI-LOW'
