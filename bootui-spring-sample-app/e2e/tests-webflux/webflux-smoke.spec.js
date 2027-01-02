// @ts-check
import {acceptConfirm, expect, test} from '../tests/fixtures.js'
import {registerResourceLedgerTests} from '../scenarios/resource-ledger.js'
import {registerThreadAnalysisTests} from '../scenarios/thread-analysis.js'
import {registerActionPolicyTests} from '../scenarios/action-policy.js'
import {registerButtonLinkTests} from '../scenarios/button-links.js'
import {registerJvmSizingInputTests} from '../scenarios/jvm-sizing-inputs.js'
import {registerMemoryHistogramTests} from '../scenarios/memory-histogram.js'
import {registerHeapFileTests} from '../scenarios/heap-file.js'
import {registerVulnerabilityCandidateTests} from '../scenarios/vulnerability-candidates.js'
import {registerVulnerabilityTriageTests} from '../scenarios/vulnerability-triage.js'
import {registerVulnerabilityLicenseTests} from '../scenarios/vulnerability-licenses.js'
import {registerHomeGuideTests} from '../scenarios/home-guide.js'
import {registerFeedbackPopoverTests} from '../scenarios/feedback-popover.js'
import {registerArchivedRouteBreakdownTest} from '../scenarios/archived-route-breakdown.js'
import {registerApiExposureTest} from '../scenarios/api-exposure.js'
import {registerDeveloperPagesTests} from '../scenarios/developer-pages.js'
import {registerTailscaleAccessTests} from '../scenarios/tailscale-access.js'

registerThreadAnalysisTests(test, expect, acceptConfirm)
registerActionPolicyTests(test, expect)
registerButtonLinkTests(test, expect)
registerJvmSizingInputTests(test, expect)
registerMemoryHistogramTests(test, expect)
registerHeapFileTests(test, expect, acceptConfirm)
registerVulnerabilityCandidateTests(test, expect)
registerVulnerabilityTriageTests(test, expect)
registerVulnerabilityLicenseTests(test, expect)
registerHomeGuideTests(test, expect)
registerFeedbackPopoverTests(test, expect)
registerArchivedRouteBreakdownTest(test, expect)
registerApiExposureTest(test, expect)
registerDeveloperPagesTests(test, expect)
registerTailscaleAccessTests(test, expect)

async function expandAllSidebarGroups(page) {
  const toggles = page.locator('aside .bootui-nav-group__toggle')
  for (let index = 0; index < (await toggles.count()); index += 1) {
    const toggle = toggles.nth(index)
    if ((await toggle.getAttribute('aria-expanded')) !== 'true') await toggle.click()
  }
}

/**
 * Small smoke suite for the WebFlux (reactive) BootUI adapter.
 *
 * This deliberately does not re-verify individual panel behavior already covered by the shared
 * bootui-conformance suite (WebFluxApiConformanceTest) and the servlet e2e spec-per-panel coverage - the
 * same Vue bundle is served either way, so once one adapter's UI is proven, the remaining risk specific
 * to WebFlux is (a) the shell actually boots and reports the right platform, (b) a representative sample
 * of panels that ARE ported render correctly, (c) the panel that stays unavailable on this adapter
 * (HTTP Sessions) surfaces its WebFlux-specific explanation through the real
 * sidebar/alert UI rather than just the JSON contract, and (d) client-side actions that read a shared DTO
 * - such as HTTP Exchanges' "Copy as cURL" - produce the same text from reactive-captured evidence.
 */
test.describe('BootUI on Spring WebFlux', () => {
  test('panels manifest reports the reactive platform', async ({request, baseURL}) => {
    const response = await request.get(`${baseURL}/bootui/api/panels`)
    expect(response.ok()).toBeTruthy()
    const body = await response.json()
    expect(body.platform).toBe('spring-boot-reactive')
  })

  test('navbar shows the reactive sample app name and Spring Boot / Java versions', async ({page}) => {
    await page.goto('/bootui/')

    const theme = await page.request.get('/bootui/bootui-theme.css')
    expect(theme.ok()).toBe(true)
    expect(theme.headers()['content-type']).toContain('text/css')
    expect(
      await page.evaluate(() => getComputedStyle(document.documentElement).getPropertyValue('--bootui-green').trim())
    ).toBe('#198754')
    await expect(page.locator('.brand-name')).toHaveText('BootUI')
    await expect(page.locator('.topbar-title')).toContainText('bootui-webflux-sample')
    const subtitle = page.locator('.topbar-subtitle')
    await expect(subtitle).toContainText(/Spring Boot \d+\.\d+/)
    await expect(subtitle).toContainText(/Java /)
  })

  test('expanded sidebar groups scroll without moving the footer actions', async ({page}) => {
    await page.setViewportSize({width: 1280, height: 400})
    await page.goto('/bootui/')
    await expandAllSidebarGroups(page)

    const layout = await page.locator('aside.bootui-sidebar').evaluate((sidebar) => {
      const nav = sidebar.querySelector('.sidebar-nav')
      const navRect = nav.getBoundingClientRect()
      const bottom = sidebar.querySelector('.sidebar-bottom').getBoundingClientRect()
      return {
        navScrollable: nav.scrollHeight > nav.clientHeight,
        navDoesNotWrap: getComputedStyle(nav).flexWrap === 'nowrap',
        noHorizontalOverflow: nav.scrollWidth <= nav.clientWidth + 1,
        itemsStayInsideNav: [...nav.querySelectorAll('.bootui-nav-section, .bootui-nav-link')].every((item) => {
          const itemRect = item.getBoundingClientRect()
          return itemRect.left >= navRect.left - 1 && itemRect.right <= navRect.right + 1
        }),
        sectionsDoNotShrink: [...nav.querySelectorAll('.bootui-nav-section')].every(
          (section) => getComputedStyle(section).flexShrink === '0'
        ),
        bottomVisible: bottom.top >= 0 && bottom.bottom <= innerHeight
      }
    })

    expect(layout).toEqual({
      navScrollable: true,
      navDoesNotWrap: true,
      noHorizontalOverflow: true,
      itemsStayInsideNav: true,
      sectionsDoNotShrink: true,
      bottomVisible: true
    })
  })

  test('redirects the root path to /home', async ({page}) => {
    await page.goto('/bootui/')
    await expect(page).toHaveURL(/\/bootui\/#\/home$/)
  })

  test('turns off low-footprint mode from the AI Framework banner', async ({page}) => {
    let postBody
    await page.route('**/api/live-memory/footprint', async (route) => {
      const isPost = route.request().method() === 'POST'
      if (isPost) postBody = route.request().postDataJSON()
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({active: !isPost, components: [], warnings: []})
      })
    })

    await page.goto('/bootui/#/ai')
    await expect(page.locator('main h2').filter({hasText: 'AI Framework'}).first()).toBeVisible()
    await expect(page.getByTestId('low-footprint-banner')).toBeVisible()
    const button = page.getByTestId('low-footprint-banner-off')
    await button.focus()
    await page.keyboard.press('Enter')

    const success = page.getByTestId('low-footprint-banner-success')
    await expect(success).toBeVisible()
    await expect(success).toBeFocused()
    await expect(page.getByTestId('low-footprint-banner')).toHaveCount(0)
    await expect(page.getByTestId('low-footprint-banner-off')).toHaveCount(0)
    expect(postBody).toEqual({enabled: false})
  })

  test('a representative sample of ported panels render', async ({page}) => {
    const panels = [
      {id: 'health', heading: /^Health/},
      {id: 'config', heading: /^Configuration/},
      {id: 'beans', heading: /^Beans/},
      {id: 'cache', heading: /^Cache$/},
      {id: 'flyway', heading: /Flyway migrations/},
      {id: 'liquibase', heading: /Liquibase change sets/},
      {id: 'scheduled', heading: /Scheduled Tasks/},
      {id: 'pentesting', heading: /^Pentesting/},
      {id: 'security', heading: /^Security/},
      {id: 'activity', heading: /Live Activity/},
      {id: 'mcp-server', heading: /^MCP Server/},
      {id: 'cli', heading: /^Command Line/},
      {id: 'tailscale-access', heading: /^Tailscale Access/},
      {id: 'rest-client-trace', heading: /REST Client/}
    ]

    for (const panel of panels) {
      await page.goto(`/bootui/#/${panel.id}`)
      await expect(page.locator('main h2').filter({hasText: panel.heading}).first()).toBeVisible({timeout: 15_000})
      // None of these panels should fall back to the generic "unavailable" banner.
      await expect(page.locator('.panel-availability-alert')).toHaveCount(0)
    }
  })

  test('MCP Server offers the per-client configuration snippets and the bearer-header switch', async ({page}) => {
    await page.goto('/bootui/#/mcp-server')
    await expect(
      page
        .locator('main h2')
        .filter({hasText: /^MCP Server/})
        .first()
    ).toBeVisible({timeout: 15_000})
    await expect(page.getByRole('switch', {name: 'Enable MCP server'})).toBeChecked()
    const protocols = page.locator('[data-testid="mcp-protocols"]')
    await expect(protocols).toContainText('2026-07-28')
    await expect(protocols).toContainText('2025-06-18')
    await expect(page.locator('[data-testid="mcp-call-stats"]')).toHaveText(/^\d+ · \d+ timed out · \d+ cancelled$/)

    await expect(page.getByRole('tablist', {name: 'MCP client'})).toHaveCount(1)
    await expect(page.locator('#mcp-client-vscode-panel .config-block')).toContainText('"servers"')

    await page.getByRole('tab', {name: 'Claude Code'}).click()
    const claudeSnippet = page.locator('#mcp-client-claude-panel .config-block')
    await expect(claudeSnippet).toContainText('claude mcp add --transport http bootui')
    await expect(claudeSnippet).not.toContainText('--header')

    await page.locator('#mcp-remote-agent').check()
    await expect(claudeSnippet).toContainText('--header "Authorization:')
  })

  test("Live Activity's Live flow map renders the same contract on the reactive stack", async ({
    page,
    request,
    baseURL
  }) => {
    // Give the map something real to derive: a request the reactive stack has actually served.
    const warmup = await request.get(`${baseURL}/api/greetings/Ada`)
    expect(warmup.ok()).toBeTruthy()

    const map = await (await request.get(`${baseURL}/bootui/api/activity/service-map`)).json()
    expect(typeof map.available).toBe('boolean')
    expect(Array.isArray(map.nodes)).toBe(true)
    expect(map.truncation.dependencyLimit).toBeGreaterThan(0)

    await page.goto('/bootui/#/activity')
    await expect(
      page
        .locator('main h2')
        .filter({hasText: /Live Activity/})
        .first()
    ).toBeVisible({timeout: 15_000})

    const flow = page.locator('.flow-map')
    await expect(flow).toBeVisible({timeout: 15_000})
    await expect(flow).toContainText('contacts nothing and probes nothing')
    await expect(page.locator('.activity-table')).toBeVisible()
  })

  test('profiles a traced request with exact tiers only on the reactive stack', async ({
    browserName,
    context,
    page,
    request,
    baseURL
  }) => {
    if (browserName === 'chromium') {
      try {
        await context.grantPermissions(['clipboard-read', 'clipboard-write'])
      } catch {
        /* no-op */
      }
    }
    // The reactive sample runs no tracer, so an inbound W3C traceparent is what gives the exchange the
    // trace id the reactive profiler correlates on. The serving-thread and time-window tiers stay
    // unavailable on an event loop, and the drawer says so instead of guessing.
    const traceId = `4bf92f3577b34da6a3ce929d${Date.now().toString(16).slice(-8).padStart(8, '0')}`
    const traced = await request.get(`${baseURL}/api/greetings/Grace`, {
      headers: {traceparent: `00-${traceId}-00f067aa0ba902b7-01`}
    })

    expect(traced.ok()).toBeTruthy()

    const activity = await request.get(`${baseURL}/bootui/api/activity`)
    const entry = (await activity.json()).entries.find(
      (candidate) => candidate.type === 'REQUEST' && candidate.correlationId === traceId
    )
    expect(entry?.profileable).toBe(true)

    await page.goto('/bootui/#/activity')
    const row = page.locator('.activity-table tbody tr', {hasText: '/api/greetings/Grace'}).first()
    await expect(row).toBeVisible({timeout: 15_000})
    await row.getByRole('button', {name: /Profile/}).click()

    const drawer = page.locator('.activity-drawer')
    await expect(drawer).toBeVisible()
    await expect(drawer).toContainText('This is a reduced profile')
    await expect(drawer.getByRole('heading', {name: /^REST client calls/})).toBeVisible()
    await expect(drawer.getByRole('heading', {name: /^Cache accesses/})).toBeVisible()
    await expect(drawer).toContainText('Serving thread and time window correlation are unavailable on this adapter')
    await expect(drawer.getByRole('button', {name: /Copy profile/})).toBeVisible()
    const journal = drawer.locator('.request-journal')
    await expect(journal.getByRole('heading', {name: 'Recorded by the runtime journal'})).toHaveCount(1)
    await expect(journal).toContainText('GET /api/greetings/{name}')
    await expect(journal.getByRole('heading', {name: 'Authorization decisions'})).toBeVisible()
    await expect(journal.locator('.request-journal__authorizations')).toContainText('Granted')

    // Copy for AI renders the same reactive profile through the shared Markdown helper.
    await drawer.getByRole('button', {name: 'Copy for AI'}).click()
    const preview = drawer.getByRole('textbox', {name: 'Markdown export preview'})
    await expect(preview).toHaveValue(/# BootUI request profile: `GET \/api\/greetings\/Grace`/)
    await expect(preview).toHaveValue(new RegExp(`- \\*\\*Trace id:\\*\\* \`${traceId}\``))
    await expect(preview).toHaveValue(/time window correlation are unavailable on this adapter/)
    await drawer.getByRole('button', {name: 'Copy Markdown'}).click()
    await expect(drawer.getByRole('button', {name: 'Copied'})).toBeVisible()
    expect(await page.evaluate(() => navigator.clipboard.readText())).toBe(await preview.inputValue())

    await page.keyboard.press('Escape')
    await expect(drawer).toHaveCount(0)
  })

  test('compares a slow reactive request with a retained warm baseline on the same route', async ({
    page,
    request,
    baseURL
  }) => {
    for (let i = 0; i < 4; i++) {
      const fast = await request.get(`${baseURL}/api/sample/slow?ms=1`)
      expect(fast.ok()).toBeTruthy()
    }
    const slow = await request.get(`${baseURL}/api/sample/slow?ms=180`)
    expect(slow.ok()).toBeTruthy()

    const activity = await request.get(`${baseURL}/bootui/api/activity?source=journal&type=REQUEST&limit=50`)
    const slowEntry = (await activity.json()).entries.find(
      (entry) => entry.type === 'REQUEST' && entry.path === '/api/sample/slow' && entry.durationMs >= 100
    )
    expect(slowEntry?.id).toBeTruthy()

    await page.goto(`/bootui/#/activity?request=${encodeURIComponent(slowEntry.id)}`)
    const drawer = page.locator('.activity-drawer')
    const baseline = drawer.locator('.request-journal__baseline')
    await expect(baseline).toBeVisible({timeout: 15_000})
    await expect(baseline).toContainText('Compared with baseline request')
    await expect(baseline.locator('.request-journal__baseline-select')).toBeVisible()
  })

  test('opens the reactive journal profile when its HTTP exchange has left the buffer', async ({
    page,
    request,
    baseURL
  }) => {
    const traffic = await request.get(`${baseURL}/api/greetings/Grace`)
    expect(traffic.ok()).toBeTruthy()
    const activity = await request.get(`${baseURL}/bootui/api/activity?source=journal`)
    const exemplar = (await activity.json()).entries.find(
      (entry) => entry.type === 'REQUEST' && entry.path === '/api/greetings/Grace'
    )
    expect(exemplar?.id).toBeTruthy()

    await page.route('**/api/activity/request/*', async (route) => {
      if (route.request().url().endsWith('/journal')) return route.continue()
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          available: false,
          unavailableReason: `Request ${exemplar.id} is no longer in the buffer.`
        })
      })
    })
    await page.goto(`/bootui/#/activity?request=${encodeURIComponent(exemplar.id)}`)
    const drawer = page.locator('.activity-drawer')
    await expect(drawer.locator('.request-journal')).toContainText('GET /api/greetings/{name}')
    await expect(drawer).toContainText('HTTP-exchange details unavailable')
  })

  test('opens the runtime journal status, which records the reactive requests', async ({page, request, baseURL}) => {
    const notes = await request.get(`${baseURL}/api/notes`)
    expect(notes.ok()).toBeTruthy()

    await page.goto('/bootui/#/activity')
    const toggle = page.getByRole('button', {name: 'Recording', exact: true})
    await expect(toggle).toHaveAttribute('aria-expanded', 'false')
    await toggle.click()
    await expect(toggle).toHaveAttribute('aria-expanded', 'true')

    const journal = page.locator('#activity-runtime-journal')
    await expect(page.getByRole('heading', {name: 'Runtime journal'})).toHaveCount(1)
    await expect(journal.locator('code', {hasText: /^http$/})).toBeVisible()
    await expect(journal.locator('code', {hasText: /^sql$/})).toBeVisible()
    await expect(journal).toContainText('Previous runs')
  })

  test("profiles a request's SQL exactly by its BootUI request id", async ({request, baseURL}) => {
    // BootUI's own request id follows the request across Reactor hops to its blocking SQL, and it decides
    // before the trace id, so the SQL is correlated by it whether or not the request is traced.
    const notes = await request.get(`${baseURL}/api/notes`)
    expect(notes.ok()).toBeTruthy()

    const activity = await request.get(`${baseURL}/bootui/api/activity`)
    const entry = (await activity.json()).entries.find(
      (candidate) => candidate.type === 'REQUEST' && candidate.path === '/api/notes'
    )
    expect(entry?.profileable).toBe(true)

    const profile = await (await request.get(`${baseURL}/bootui/api/activity/request/${entry.id}`)).json()
    expect(profile.available).toBe(true)
    expect(profile.approximate).toBe(false)
    expect(profile.sql.length).toBeGreaterThan(0)
    expect(profile.sections.find((section) => section.type === 'SQL').tier).toBe('REQUEST_ID')
  })

  test('Exceptions panel renders binding & validation diagnostics on WebFlux and scrubs rejected values', async ({
    page,
    request,
    baseURL
  }) => {
    await request.get(`${baseURL}/api/sample/boom?scenario=validation`)

    await page.goto('/bootui/#/exceptions')
    const row = page.locator('tbody tr', {hasText: 'WebExchangeBindException'}).first()
    await expect(row).toBeVisible({timeout: 15_000})
    await expect(row).not.toContainText('alice-secret@example.com')
    await expect(row).not.toContainText('secretApiKey')

    await row.getByRole('button', {name: 'Details'}).click()
    const section = page.locator('.binding-diagnostics-section')
    await expect(section).toBeVisible()
    await expect(section).toContainText('SampleOrderRequest')
    await expect(section).toContainText('customer.email')
    await expect(section).toContainText('items[*].quantity')
    await expect(section).toContainText('attributes[*]')
  })

  test('raw Spring Security panel exposes reactive chains and mappings without blocking', async ({
    page,
    request,
    baseURL
  }) => {
    const rounds = await Promise.all(
      Array.from({length: 3}, async () => {
        const [reportResponse, explainResponse, endpointsResponse] = await Promise.all([
          request.get(`${baseURL}/bootui/api/spring-security`),
          request.get(
            `${baseURL}/bootui/api/spring-security/explain?method=GET&path=${encodeURIComponent('/api/greetings/Ada')}`
          ),
          request.get(`${baseURL}/bootui/api/spring-security/endpoints`)
        ])
        expect(reportResponse.ok()).toBeTruthy()
        expect(explainResponse.ok()).toBeTruthy()
        expect(endpointsResponse.ok()).toBeTruthy()
        return {
          report: await reportResponse.json(),
          explain: await explainResponse.json(),
          endpoints: await endpointsResponse.json()
        }
      })
    )

    const {report, explain, endpoints} = rounds[0]
    expect(report.springSecurityPresent).toBe(true)
    expect(report.chains.length).toBeGreaterThan(0)
    expect(report.chains.every((chain) => !chain.requestMatcher.includes('/bootui'))).toBe(true)
    expect(report.chains.some((chain) => chain.filters.includes('AuthorizationWebFilter'))).toBe(true)
    expect(explain).toMatchObject({matched: true, bestEffort: true})
    expect(explain.filters).toContain('AuthorizationWebFilter')
    expect(endpoints.handlerMappingAvailable).toBe(true)
    expect(endpoints.endpoints).toEqual(
      expect.arrayContaining([
        expect.objectContaining({
          method: 'GET',
          pattern: '/api/greetings/{name}',
          secured: true,
          rule: 'permitAll',
          bestEffort: true
        })
      ])
    )
    expect(endpoints.endpoints.every((endpoint) => !endpoint.pattern.startsWith('/bootui'))).toBe(true)

    await page.goto('/bootui/#/spring-security')
    await expect(
      page
        .locator('main h2')
        .filter({hasText: /^Spring Security/})
        .first()
    ).toBeVisible()
    await expect(page.getByTestId('reactive-fidelity-note')).toContainText('SecurityWebFilterChain')
    await expect(page.getByRole('heading', {name: /WebFilter chains/})).toBeVisible()
    await expect(page.getByText('Annotation-based Spring WebFlux mappings')).toBeVisible()
    await expect(page.getByText('/api/greetings/{name}', {exact: true})).toBeVisible()
    await expect(page.getByText(/Spring MVC mapping/)).toHaveCount(0)
  })

  test('Security advisor runs reactive rules and the shared static-analysis check', async ({page}) => {
    await page.goto('/bootui/#/security')
    await expect(page.locator('.panel-availability-alert')).toHaveCount(0)
    const scanResponse = page.waitForResponse(
      (response) => response.request().method() === 'POST' && /\/security\/scan$/.test(new URL(response.url()).pathname)
    )
    await page.getByRole('button', {name: 'Run security checks'}).click()
    const report = await (await scanResponse).json()
    const tls = report.results.find((result) => result.id === 'SEC-TLS-001')
    if (tls) {
      expect(tls).toMatchObject({severity: 'INFO', violationCount: 1})
      expect(report.rulesEvaluated).toBe(105)
      await expect(page.locator('.list-group-item', {hasText: 'SEC-TLS-001'})).toContainText('ML-KEM')
    } else {
      // Both a hybrid default and an unavailable JSSE API produce no finding.
      expect([104, 105]).toContain(report.rulesEvaluated)
    }
    expect(report.results.map((result) => result.id)).not.toContain('SEC-STATIC-001')
    expect(report.results.map((result) => result.id)).not.toContain('SEC-WS-001')
    expect(report.evidence.limitations.join(' ')).toContain('WebSocket origin policy coverage is incomplete')
    await expect(
      page.locator('.advisor-summary__metric--status').getByText('Results available', {exact: true})
    ).toBeVisible({timeout: 15_000})
    await expect(page.getByText('Rules evaluated').locator('..')).toContainText(String(report.rulesEvaluated))
  })

  test('REST Client records WebClient calls, streams updates, and protects actions with CSRF', async ({
    page,
    request
  }) => {
    await request.get('/bootui/api/overview')
    const {cookies} = await request.storageState()
    const xsrf = cookies.find((cookie) => cookie.name === 'XSRF-TOKEN')
    expect(xsrf).toBeTruthy()

    const rejectedClear = await request.post('/bootui/api/rest-client-trace/clear')
    expect(rejectedClear.status()).toBe(403)

    const csrfHeaders = {'X-XSRF-TOKEN': xsrf.value}
    const cleared = await request.post('/bootui/api/rest-client-trace/clear', {headers: csrfHeaders})
    expect(cleared.ok()).toBeTruthy()

    const streamRequested = page.waitForRequest((request) =>
      request.url().endsWith('/bootui/api/rest-client-trace/stream')
    )
    const streamReady = page.waitForResponse(
      (response) => response.url().endsWith('/bootui/api/rest-client-trace/stream') && response.status() === 200
    )
    await page.goto('/bootui/#/rest-client-trace')
    await expect(page.getByText('No REST client calls have been captured yet')).toBeVisible()
    await streamRequested
    for (let attempt = 0; attempt < 10; attempt++) {
      await request.post('/bootui/api/rest-client-trace/clear', {headers: csrfHeaders})
      const connected = await Promise.race([streamReady.then(() => true), page.waitForTimeout(100).then(() => false)])
      if (connected) break
    }
    await streamReady

    const outbound = await request.get('/api/sample/rest-client?name=WebFluxRestClient')
    expect(outbound.ok()).toBeTruthy()
    await expect(page.getByText('127.0.0.1/api/greetings/WebFluxRestClient', {exact: true}).first()).toBeVisible({
      timeout: 15_000
    })

    const report = await request.get('/bootui/api/rest-client-trace')
    const body = await report.json()
    expect(body.available).toBe(true)
    expect(body.entries).toEqual(
      expect.arrayContaining([
        expect.objectContaining({
          method: 'GET',
          path: '/api/greetings/WebFluxRestClient',
          clientType: 'WebClient'
        })
      ])
    )

    await page.getByRole('button', {name: 'Pause'}).click()
    await expect(page.getByRole('button', {name: 'Resume'})).toBeVisible()
    await page.getByRole('button', {name: 'Resume'}).click()
    await expect(page.getByRole('button', {name: 'Pause'})).toBeVisible()
  })

  test('HTTP Exchanges copies the same safe cURL template on the reactive stack', async ({
    browserName,
    context,
    page,
    request
  }) => {
    if (browserName === 'chromium') {
      try {
        await context.grantPermissions(['clipboard-read', 'clipboard-write'])
      } catch {
        /* no-op */
      }
    }

    const probe = await request.get('/api/greetings/Ada?curlProbe=alpha&curlProbe=beta', {
      headers: {accept: 'application/json', 'x-api-key': 'e2e-must-not-be-copied'}
    })
    expect(probe.ok()).toBeTruthy()
    expect(probe.headers()['x-bootui-request-id']).toMatch(/^[0-9a-f]{16}$/)

    await page.goto('/bootui/#/http-exchanges')
    await expect(page.locator('.http-exchanges-request-id-tip')).toContainText('X-BootUI-Request-Id')
    await page.locator('#http-exchanges-filter').fill('curlProbe')

    const probeRow = page.locator('.http-exchanges-table tbody tr', {hasText: 'curlProbe'}).first()
    await expect(probeRow).toBeVisible({timeout: 15_000})
    await probeRow.locator('.http-exchanges-detail-toggle').click()
    // Precondition: the header really was recorded, so the absence assertions below cannot pass vacuously.
    await expect(page.locator('.http-exchanges-detail').first()).toContainText(/x-api-key/i)

    const curlAction = page.locator('.http-exchanges-curl').first()
    const copyButton = curlAction.locator('.http-exchanges-curl-copy')
    await copyButton.click()
    // Wait for the confirmed copy before reading, so the clipboard cannot still hold older content.
    await expect(copyButton).toContainText('Copied')

    const copied = await page.evaluate(() => navigator.clipboard.readText())
    // textContent, not toHaveText: the rendered command must match the clipboard byte for byte.
    expect(await curlAction.locator('.http-exchanges-curl-command').textContent()).toBe(copied)

    const lines = copied.split(' \\\n')
    expect(lines[0]).toMatch(/^curl --globoff 'http:\/\/[^']+\/api\/greetings\/Ada\?curlProbe=VALUE&curlProbe=VALUE'$/)
    for (const line of lines.slice(1)) {
      expect(line).toMatch(/^ {2}-H '(Accept|Accept-Language|Cache-Control|Content-Type|User-Agent): [^']*'$/)
    }
    expect(lines).toContain("  -H 'Accept: application/json'")
    expect(copied).not.toContain('alpha')
    expect(copied).not.toContain('beta')
    expect(copied.toLowerCase()).not.toContain('x-api-key')
    expect(copied).not.toContain('e2e-must-not-be-copied')

    const probeLink = curlAction.locator('.http-exchanges-probe-link')
    await expect(probeLink).toBeVisible()
    await probeLink.click()
    await expect(page).toHaveURL(/#\/http-probe\?/)
    await expect(page.getByLabel('Path', {exact: true})).toHaveValue(
      '/api/greetings/Ada?curlProbe=VALUE&curlProbe=VALUE'
    )
    await expect(page.locator('#http-probe-accept')).toHaveValue('application/json')
    await expect(page.locator('.http-probe-placeholder-hint')).toContainText('VALUE')
  })

  test('HTTP Exchanges ranks routes by their WebFlux template, never by a path value', async ({page, request}) => {
    for (const name of ['Ada', 'Grace', 'Barbara']) {
      expect((await request.get(`/api/greetings/${name}`)).ok()).toBeTruthy()
    }

    await page.goto('/bootui/#/http-exchanges')

    // A word-shaped path value such as a name is indistinguishable from a route word, so only the matched
    // handler pattern can group these three requests into one row.
    const routeRow = page.locator('.http-routes-table tbody tr[data-route-id="GET /api/greetings/{name}"]')
    await expect(routeRow).toBeVisible({timeout: 15_000})
    await expect(routeRow.locator('.http-routes-source')).toHaveText(/template/)
    await expect(page.locator('.http-routes-table')).not.toContainText('Grace')
    await expect(page.locator('.http-routes-table')).not.toContainText('/bootui')

    await routeRow.locator('.http-routes-exchanges-link').click()
    await expect(page).toHaveURL(/route=GET/)
    const drawer = page.getByRole('dialog', {name: 'Route exchanges'})
    await expect(drawer).toBeVisible()
    await expect(page.getByRole('dialog')).toHaveCount(1)
    await expect(drawer.getByRole('button', {name: 'Close route exchanges'})).toBeFocused()
    await expect(page.locator('.http-exchanges-route-filter')).toContainText('GET /api/greetings/{name}')
    await expect(page.locator('.http-exchanges-table tbody tr').first()).toContainText('/api/greetings/')
    await expect(page.locator('.http-exchanges-table')).not.toContainText('/api/notes')
    await drawer.locator('.http-exchanges-detail-toggle').first().click()
    await expect(drawer.locator('.http-exchanges-detail')).toContainText('Request headers')
    await page.keyboard.press('Escape')
    await expect(drawer).toHaveCount(0)
    await expect(routeRow.locator('.http-routes-exchanges-link')).toBeFocused()
  })

  test('panels with no reactive equivalent yet explain why in the sidebar and panel alert', async ({page}) => {
    await page.goto('/bootui/')

    const httpSessionsLink = page.locator('aside .nav-link', {hasText: 'HTTP Sessions'})
    await expect(httpSessionsLink).toHaveClass(/bootui-nav-link--unavailable/)
    await expect(httpSessionsLink).toHaveAttribute('title', /Not applicable on Spring WebFlux/)

    await page.goto('/bootui/#/http-sessions')
    await expect(page.locator('.panel-availability-alert')).toContainText('Not applicable on Spring WebFlux')
  })

  test('JVM Tuning GC & target surfaces top-level collector verdict and evidence confidence on WebFlux', async ({
    page
  }) => {
    await page.goto('/bootui/#/jvm-tuning')
    await expect(page.getByRole('heading', {name: 'JVM Tuning', exact: true})).toBeVisible()
    await page.getByRole('tab', {name: /^GC & target$/}).click()

    await expect(page.getByTestId('advisor-verdict')).toContainText('Recommendation: Keep')
    await expect(page.getByTestId('advisor-evidence-confidence')).toContainText('Set Target Java version')
    await expect(page.locator('.candidate-item').first()).toContainText('Keep current (active)')
  })

  registerResourceLedgerTests(test, expect)
})
