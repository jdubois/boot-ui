// @ts-check
import {oracleDataSource, oracleReport} from './oracle-fixture.js'

// Browser-contract verification against each real adapter's shell and manifest.
// Live Oracle SQL execution and privilege degradation are verified separately against Oracle Database Free in Docker.
export function registerOracleTests(test, expect, {uiPath = '/bootui', apiPath = '/bootui/api'} = {}) {
  async function openReport(page, body, panelOverrides = {}) {
    const response = await page.request.get(`${apiPath}/panels`)
    expect(response.ok()).toBe(true)
    const manifest = await response.json()
    const panel = manifest.panels.find((candidate) => candidate.id === 'oracle')
    expect(panel, 'The real adapter must register the Oracle panel').toBeTruthy()
    Object.assign(panel, {available: true, enabled: true, readOnly: false, unavailableReason: null}, panelOverrides)
    await page.route(`**${apiPath}/panels`, (route) => route.fulfill({json: manifest}))
    await page.route(`**${apiPath}/oracle`, (route) => route.fulfill({json: body}))
    await page.goto(`${uiPath}/#/oracle`)
    await expect(page.getByRole('heading', {name: 'Oracle', exact: true})).toBeVisible()
  }

  test.describe('Oracle explicit pack-free operational read', () => {
    test('opens cached data without a POST and reads only after the explicit action', async ({page}) => {
      let reads = 0
      await page.route(`**${apiPath}/oracle/read`, (route) => {
        expect(route.request().method()).toBe('POST')
        expect(route.request().postData()).toBeNull()
        reads++
        return route.fulfill({json: oracleReport()})
      })
      await openReport(page, oracleReport({status: 'NOT_READ', dataSources: [], dataSourcesRead: 0, readAt: null}))
      await expect(page.getByText('No Oracle data yet', {exact: true})).toBeVisible()
      expect(reads).toBe(0)
      await page.getByRole('button', {name: 'Run Oracle read', exact: true}).click()
      await expect(page.getByRole('article', {name: 'orders datasource'})).toBeVisible()
      await expect(page.getByRole('term').filter({hasText: 'DB time'})).toBeVisible()
      expect(reads).toBe(1)
      await expect(page).toHaveURL(new RegExp(`${uiPath}/#/oracle$`))
    })

    test('uses manifest absence and never probes an unavailable endpoint', async ({page}) => {
      let requests = 0
      page.on('request', (request) => {
        if (new URL(request.url()).pathname.startsWith(`${apiPath}/oracle`)) requests++
      })
      const reason = 'No Oracle JDBC datasource is configured.'
      await openReport(page, null, {available: false, unavailableReason: reason})
      await expect(page.locator('.oracle-panel').getByText(reason, {exact: true})).toBeVisible()
      await expect(page.getByRole('button', {name: 'Run Oracle read', exact: true})).toBeDisabled()
      await expect(page.locator('main [role="alert"], main [role="status"]')).toHaveCount(1)
      expect(requests).toBe(0)
    })

    test('blocks the external action under read-only policy while keeping the cached report', async ({page}) => {
      await openReport(page, oracleReport(), {
        readOnly: true,
        readOnlyReason: 'External reads are disabled by panel policy.'
      })
      await expect(page.getByRole('button', {name: 'Run Oracle read', exact: true})).toBeDisabled()
      await expect(page.getByRole('article', {name: 'orders datasource'})).toBeVisible()
      await expect(
        page.locator('.oracle-panel').getByText('External reads are disabled by panel policy.', {exact: false})
      ).toBeVisible()
    })

    for (const status of [409, 500]) {
      test(`retains cached evidence on HTTP ${status} with one status announcement`, async ({page}) => {
        await page.route(`**${apiPath}/oracle/read`, (route) =>
          route.fulfill({
            status,
            json:
              status === 409
                ? {error: 'BootUI action already in progress', message: 'An Oracle read is already running.'}
                : {error: 'Read unavailable'}
          })
        )
        await openReport(page, oracleReport())
        await page.getByRole('button', {name: 'Run Oracle read', exact: true}).click()
        await expect(page.getByText('The last completed report is still shown below.', {exact: false})).toBeVisible()
        await expect(page.getByRole('article', {name: 'orders datasource'})).toBeVisible()
        await expect(page.locator('main [role="alert"], main [role="status"]')).toHaveCount(1)
      })
    }

    test('keeps per-datasource tabs keyboard accessible with unique ARIA ids', async ({page}) => {
      await openReport(
        page,
        oracleReport({dataSourcesRead: 2, dataSources: [oracleDataSource(), oracleDataSource({name: 'ledger'})]})
      )
      const first = page.getByRole('tablist', {name: 'orders sections'})
      const second = page.getByRole('tablist', {name: 'ledger sections'})
      await first.getByRole('tab', {name: /^Sessions/}).focus()
      await page.keyboard.press('ArrowRight')
      await expect(first.getByRole('tab', {name: /^Statements/})).toBeFocused()
      await page.keyboard.press('End')
      await expect(first.getByRole('tab', {name: /^Settings/})).toBeFocused()
      await page.keyboard.press('Home')
      await expect(first.getByRole('tab', {name: /^Sessions/})).toBeFocused()
      await expect(second.getByRole('tab', {selected: true})).toHaveText(/^Sessions/)
      await expect(page.getByRole('tab', {selected: true})).toHaveCount(2)
      await expect(page.getByRole('tabpanel')).toHaveCount(2)
      const ids = await page.locator('[id^="oracle-"]').evaluateAll((elements) => elements.map((element) => element.id))
      expect(new Set(ids).size).toBe(ids.length)
    })

    test('surfaces skipped V$ grant hints alongside usable Tier-1 schema sections', async ({page}) => {
      const source = oracleDataSource({status: 'PARTIAL', sessionUser: 'APP_RUNTIME', schemaName: 'BOOTUI_SHOP'})
      Object.assign(
        source.sections.find((part) => part.id === 'statements'),
        {rowCount: 100, truncated: true}
      )
      Object.assign(
        source.sections.find((part) => part.id === 'sessions'),
        {
          status: 'SKIPPED',
          reason: 'Object SYS.V_$SESSION is missing or inaccessible to the connected account.',
          hint: 'Least-privilege option: ask a DBA for GRANT READ ON SYS.V_$SESSION TO <app_user>.'
        }
      )
      await openReport(
        page,
        oracleReport({
          status: 'PARTIAL',
          truncated: true,
          dataSources: [source],
          limitations: ['orders: Statements retained 100 rows; additional rows were omitted by BootUI caps.']
        })
      )
      const status = page.getByRole('status').filter({hasText: 'Incomplete read.'})
      await expect(status).toHaveCount(1)
      await expect(page.getByText('Login: APP_RUNTIME', {exact: false})).toBeVisible()
      await expect(page.getByRole('button', {name: 'Copy grant guidance', exact: true})).toBeVisible()
    })
  })
}
