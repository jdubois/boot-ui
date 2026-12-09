// @ts-check

/**
 * @param {import('@playwright/test').Page} page
 * @param {typeof import('@playwright/test').expect} expect
 * @param {string} title
 * @param {string} subject
 */
export async function openInsightObservation(page, expect, title, subject) {
  const group = page.locator('.insight-group').filter({has: page.getByText(title, {exact: true})})
  const toggle = group.locator('.insight-group-toggle')
  await expect(toggle).toBeVisible()
  if ((await toggle.getAttribute('aria-expanded')) !== 'true') await toggle.click()
  await expect(group.locator('.insight-detail')).toBeVisible()
  const select = group.getByRole('combobox', {name: 'Observation', exact: true})
  if (await select.count()) {
    const option = select.locator('option').filter({hasText: subject}).first()
    await expect(option).toHaveCount(1)
    const value = await option.getAttribute('value')
    expect(value).not.toBeNull()
    await select.selectOption(String(value))
    await expect(select).toHaveValue(String(value))
  } else {
    await expect(group.locator('.insight-observation-subject')).toContainText(subject)
  }
  return group.locator('.insight-detail')
}

/**
 * @param {import('@playwright/test').Page} page
 * @param {typeof import('@playwright/test').expect} expect
 * @param {(view: string, title: string) => Promise<void>} openView
 */
export async function verifyInsightGroups(page, expect, openView) {
  const base = {
    status: 'OBSERVED',
    eligible: 8,
    affected: 2,
    minimumTier: 'REQUEST_ID',
    whatToCheck: ['Compare with the retained requests before changing code.'],
    exemplarRequestIds: [],
    evidenceRows: 1,
    limitations: [],
    listed: false,
    unlistedReason: 'Agent default selection excludes this observation.'
  }
  const observations = [
    {
      ...base,
      id: 'route-time-breakdown:short',
      kind: 'route-time-breakdown',
      subject: 'GET /api/short',
      sentence: 'Warm median 3 ms.'
    },
    {
      ...base,
      id: 'repeated-selects:limited',
      kind: 'repeated-selects',
      subject: 'GET /api/orders',
      sentence: 'Repeated SELECTs in retained orders requests.',
      status: 'PARTIAL',
      limitations: ['Some SQL events were dropped.']
    },
    {
      ...base,
      id: 'route-time-breakdown:thin',
      kind: 'route-time-breakdown',
      subject: 'GET /api/thin',
      sentence: 'Only two warm requests were retained.',
      status: 'INSUFFICIENT',
      limitations: ['Five warm requests are needed.']
    },
    {
      ...base,
      id: 'heap-growth-after-gc:heap',
      kind: 'heap-growth-after-gc',
      subject: 'Heap',
      sentence: 'Old-generation occupancy rose after garbage collection.',
      eligible: 0,
      affected: 0
    }
  ]
  const evidenceRequests = []
  await page.route('**/bootui/api/runtime-insights', (route) =>
    route.fulfill({
      json: {
        available: true,
        window: {requests: 8, retainedEvents: 24},
        checks: [
          {kind: 'route-time-breakdown', title: 'Route time breakdown', status: 'EVALUATED'},
          {kind: 'repeated-selects', title: 'Repeated SELECTs', status: 'PARTIAL'},
          {kind: 'heap-growth-after-gc', title: 'Heap growth after GC', status: 'EVALUATED'}
        ],
        observations,
        coverage: [],
        limitations: [],
        notExercised: [],
        notExercisedOmitted: 0
      }
    })
  )
  await page.route('**/bootui/api/runtime-insights/insights/*', (route) => {
    const id = decodeURIComponent(new URL(route.request().url()).pathname.split('/').pop() ?? '')
    const observation = observations.find((item) => item.id === id)
    expect(observation).toBeTruthy()
    evidenceRequests.push(id)
    return route.fulfill({
      json: {
        available: true,
        observation,
        columns: ['Request', 'Call site', 'Phase', 'In transaction'],
        rows: [{cells: ['r-1', 'OrderService#load', 'Handler', 'true']}],
        truncated: 0
      }
    })
  })
  await openView('runtime-insights', 'Runtime Insights')
  const main = page.locator('main')
  const search = main.getByRole('searchbox', {name: 'Search observations', exact: true})
  const topic = main.getByRole('combobox', {name: 'Topic', exact: true})
  await expect(main.locator('.insight-group-title')).toHaveText([
    'Repeated SELECTs',
    'Heap growth after GC',
    'Route time breakdown'
  ])
  await expect(main.getByRole('button', {name: 'Repeated SELECTs 1 observation', exact: true})).toHaveCount(1)
  await expect(main.getByRole('button', {name: 'Route time breakdown 2 observations', exact: true})).toHaveCount(1)
  await expect(main.locator('.insight-detail')).toHaveCount(0)
  await expect(main.locator('#insight-verdict-title')).toHaveText('4 observations recorded across 8 requests')
  await expect(main.locator('#insight-result-count')).toHaveText('All 4 observations, in 3 groups. Nothing excluded.')
  expect(evidenceRequests).toEqual([])
  const groups = main.locator('.insight-group-toggle')
  const controls = await groups.evaluateAll((buttons) =>
    buttons.map((button) => {
      const id = button.getAttribute('aria-controls')
      return {id, exists: Boolean(id && document.getElementById(id))}
    })
  )
  expect(new Set(controls.map(({id}) => id)).size).toBe(3)
  expect(controls.every(({exists}) => exists)).toBeTruthy()
  await groups.first().focus()
  await page.keyboard.press('Enter')
  await expect(groups.first()).toHaveAttribute('aria-expanded', 'true')
  await expect(main.locator('#insight-sentence')).toHaveText(observations[1].sentence)
  await expect(main.getByRole('combobox', {name: 'Observation', exact: true})).toHaveCount(0)
  await expect(main.getByRole('button', {name: 'Next observation', exact: true})).toHaveCount(0)
  await expect(main.locator('.insight-row-limit')).toHaveText('Evidence limit: Some source events were dropped')
  await expect(main.locator('.insight-detail')).toContainText('Some SQL events were dropped.')
  await expect.poll(() => evidenceRequests).toEqual([observations[1].id])
  await expect
    .poll(() =>
      main
        .locator('.insight-group.open')
        .evaluate(
          (element) => element.nextElementSibling.getBoundingClientRect().top - element.getBoundingClientRect().bottom
        )
    )
    .toBe(16)
  await expect(main.locator('.insight-group.open')).toHaveCSS('border-bottom-width', '1px')

  await groups.last().focus()
  await page.keyboard.press('Space')
  await expect(groups.first()).toHaveAttribute('aria-expanded', 'false')
  await expect(main.locator('.insight-detail')).toHaveCount(1)
  await expect(main.locator('#insight-sentence')).toHaveCount(1)
  await expect(main.locator('.insight-detail[aria-live="polite"]')).toHaveCount(1)
  const select = main.getByRole('combobox', {name: 'Observation', exact: true})
  const previous = main.getByRole('button', {name: 'Previous observation', exact: true})
  const next = main.getByRole('button', {name: 'Next observation', exact: true})
  await expect(select).toHaveValue(observations[0].id)
  await expect(main.locator('.insight-position')).toHaveText('1 of 2')
  await expect(previous).toBeDisabled()
  await expect(next).toBeEnabled()
  await select.selectOption(observations[2].id)
  await expect(main.locator('#insight-sentence')).toHaveText(observations[2].sentence)
  await expect(main.locator('.insight-position')).toHaveText('2 of 2')
  await expect(main.locator('.insight-row-limit')).toHaveText('Evidence limit: Not enough evidence')
  await expect(next).toBeDisabled()
  await previous.focus()
  await page.keyboard.press('Enter')
  await expect(select).toHaveValue(observations[0].id)
  await expect(select).toBeFocused()
  await expect(main.getByRole('region', {name: 'Recorded evidence', exact: true})).toHaveCount(1)
  await expect.poll(() => evidenceRequests.length).toBe(4)
  await expect(main).not.toContainText(/Show all routes|Not listed by default/)

  await search.fill('orders')
  await topic.selectOption('time')
  await expect(search).toHaveValue('orders')
  await expect(main.locator('#insight-result-count')).toHaveText('0 of 4 observations match your filters, in 0 groups.')
  await expect(main.locator('.insight-no-matches')).toBeVisible()
  await main.getByRole('button', {name: 'Clear filters', exact: true}).click()
  await expect(search).toBeFocused()
  await expect(topic).toHaveValue('')
  await expect(main.locator('.insight-detail')).toHaveCount(0)
  expect(evidenceRequests).toHaveLength(4)
  await groups.first().click()
  await expect(main.locator('.insight-evidence')).toBeVisible()
  await groups.first().focus()
  await page.keyboard.press('Space')
  await expect(groups.first()).toBeFocused()
  await expect(main.locator('.insight-detail')).toHaveCount(0)
  await expect(select).toHaveCount(0)
  await expect(previous).toHaveCount(0)
  await groups.last().click()
  for (const width of [1280, 390, 320]) {
    await page.setViewportSize({width, height: 900})
    await expect(search).toBeVisible()
    await expect(topic).toBeVisible()
    await expect(select).toBeVisible()
    await expect(main.locator('.insight-evidence')).toBeVisible()
    expect(
      await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth)
    ).toBeTruthy()
    await expect(main.locator('.insight-group.open')).toHaveCSS('margin-bottom', '16px')
    expect(
      await main
        .locator('.insight-group.open')
        .evaluate(
          (element) =>
            element.getBoundingClientRect().top - element.previousElementSibling.getBoundingClientRect().bottom
        )
    ).toBe(16)
  }
  await groups.nth(1).click()
  const middle = main.locator('.insight-group.open')
  const boundaries = await middle.evaluate((element) => {
    const rect = element.getBoundingClientRect()
    const previous = element.previousElementSibling
    const next = element.nextElementSibling
    if (!previous || !next) throw new Error('The middle observation group must have both neighbors.')
    const style = getComputedStyle(element)
    return {
      above: rect.top - previous.getBoundingClientRect().bottom,
      below: next.getBoundingClientRect().top - rect.bottom,
      borders: [style.borderTopWidth, style.borderRightWidth, style.borderBottomWidth, style.borderLeftWidth],
      corners: [
        style.borderTopLeftRadius,
        style.borderTopRightRadius,
        style.borderBottomLeftRadius,
        style.borderBottomRightRadius
      ],
      previousCorners: [
        getComputedStyle(previous).borderTopLeftRadius,
        getComputedStyle(previous).borderBottomLeftRadius
      ],
      nextCorners: [getComputedStyle(next).borderTopLeftRadius, getComputedStyle(next).borderBottomLeftRadius]
    }
  })
  expect(boundaries.above).toBe(16)
  expect(boundaries.below).toBe(16)
  expect(boundaries.borders).toEqual(['1px', '1px', '1px', '1px'])
  expect(
    [...boundaries.corners, ...boundaries.previousCorners, ...boundaries.nextCorners].every(
      (radius) => parseFloat(radius) > 0
    )
  ).toBeTruthy()
  await groups.nth(1).click()
  const closed = await main
    .locator('.insight-group')
    .evaluateAll((elements) =>
      elements
        .slice(1)
        .map((element, index) => element.getBoundingClientRect().top - elements[index].getBoundingClientRect().bottom)
    )
  expect(closed).toEqual([0, 0])
  await search.fill('Heap')
  await expect(groups).toHaveCount(1)
  const sole = main.locator('.insight-group')
  for (const property of [
    'border-top-left-radius',
    'border-top-right-radius',
    'border-bottom-left-radius',
    'border-bottom-right-radius'
  ]) {
    expect(
      parseFloat(
        await sole.evaluate((element, property) => getComputedStyle(element).getPropertyValue(property), property)
      )
    ).toBeGreaterThan(0)
  }
  await expect(sole).toHaveCSS('border-top-width', '1px')
  await expect(sole).toHaveCSS('border-bottom-width', '1px')
  await groups.click()
  await expect(sole).toHaveCSS('margin-top', '16px')
  await expect(sole).toHaveCSS('margin-bottom', '16px')
  await groups.click()
  await expect(sole).toHaveCSS('margin-top', '0px')
  await expect(sole).toHaveCSS('margin-bottom', '0px')
}

/**
 * @param {import('@playwright/test').Page} page
 * @param {typeof import('@playwright/test').expect} expect
 * @param {(view: string, title: string) => Promise<void>} openView
 */
export async function verifyPoolSizingInsightsLink(page, expect, openView) {
  await page.context().grantPermissions(['clipboard-read', 'clipboard-write'])

  const insightsRequestsOnPoolPage = []
  const listener = (req) => {
    if (req.url().includes('/api/runtime-insights')) {
      insightsRequestsOnPoolPage.push(req.url())
    }
  }
  page.on('request', listener)
  let liveSizingJson = null
  try {
    const liveSizingRes = await page.request.get('/bootui/api/database-connection-pools/sizing')
    expect(liveSizingRes.ok()).toBeTruthy()
    liveSizingJson = await liveSizingRes.json()
    expect(liveSizingJson.poolLibraryPresent).toBe(true)
    expect(liveSizingJson.pools.length).toBeGreaterThan(0)
    expect('outboundCallHoldPercent' in liveSizingJson.pools[0].observed).toBe(true)
    expect(liveSizingJson.pools[0].configuration.mappingVerified).toBe(true)
    expect(liveSizingJson.pools[0].configuration.propertyKey).toMatch(
      /^(spring\.datasource\.hikari\.maximum-pool-size|quarkus\.datasource(\.[^.]+)?\.jdbc\.max-size)$/
    )

    await openView('database-connection-pools', 'Database Connection Pools')
    const sizingCard = page.locator('.pool-sizing-card')
    await expect(sizingCard).toBeVisible()
    await expect(sizingCard.getByRole('heading', {name: 'Pool sizing', exact: true})).toBeVisible()
    await expect(sizingCard.getByTestId('pool-sizing-headline')).toBeInViewport()

    // Single-pool apps omit the pool-selector strip; live pools render the compact sparkline (< 100px tall).
    if (liveSizingJson.pools.length === 1) {
      await expect(page.getByTestId('pool-selector-strip')).toHaveCount(0)
    }
    const chartSvg = page.getByRole('img', {name: 'Live connection pool graph'})
    if ((await chartSvg.count()) > 0) {
      const chartBox = await chartSvg.boundingBox()
      expect(chartBox && chartBox.height).toBeLessThan(100)
    }

    // Cards must never nest inside another card.
    expect(await sizingCard.evaluate((el) => Boolean(el.parentElement?.closest('.card')))).toBe(false)
    await expect(sizingCard.getByTestId('pool-sizing-status')).toHaveText(/Insufficient evidence|No resize needed/)
    await expect(sizingCard.getByTestId('pool-sizing-config-note')).toContainText(
      liveSizingJson.pools[0].configuration.propertyKey
    )

    // Keyboard ArrowRight / ArrowLeft switches tabs with unique ARIA tab/tabpanel relationships.
    const sizingTab = page.getByRole('tab', {name: /^Pool sizing/})
    const configTab = page.getByRole('tab', {name: /^Configuration/})
    await expect(sizingTab).toHaveAttribute('aria-selected', 'true')
    await expect(configTab).toHaveAttribute('aria-selected', 'false')
    await sizingTab.focus()
    await page.keyboard.press('ArrowRight')
    await expect(configTab).toHaveAttribute('aria-selected', 'true')
    await expect(configTab).toBeFocused()
    const link = page.locator('.pool-sizing-link').first()
    await expect(link).toBeVisible()
    await expect(link).toContainText('Sizing evidence → Runtime Insights')
    await page.keyboard.press('ArrowLeft')
    await expect(sizingTab).toHaveAttribute('aria-selected', 'true')
    await expect(sizingCard).toBeVisible()
    expect(insightsRequestsOnPoolPage).toEqual([])
  } finally {
    page.off('request', listener)
  }

  const primaryPool = liveSizingJson.pools[0]
  const framework = liveSizingJson.framework
  const verifiedSnippet =
    framework === 'quarkus'
      ? '# Quarkus: default JDBC datasource\nquarkus.datasource.jdbc.max-size=16'
      : '# Spring Boot: default Hikari datasource\nspring.datasource.hikari.maximum-pool-size=16'

  await page.route('**/bootui/api/database-connection-pools/pools', (route) =>
    route.fulfill({
      json: {
        poolLibraryPresent: true,
        total: 2,
        pools: [
          {
            beanName: primaryPool.beanName,
            poolName: primaryPool.poolName,
            implementation: primaryPool.implementation,
            jdbcUrl: 'jdbc:postgresql://localhost:5432/app',
            username: '******',
            driverClassName: 'org.postgresql.Driver',
            minimumIdle: 4,
            maximumPoolSize: 10,
            connectionTimeoutMs: 30000,
            idleTimeoutMs: 600000,
            maxLifetimeMs: 1800000,
            validationTimeoutMs: 5000,
            keepaliveTimeMs: 0,
            readOnly: false,
            autoCommit: true,
            available: true,
            unavailableReason: null,
            snapshot: {timestamp: Date.now(), active: 10, idle: 0, total: 10, pending: 3}
          },
          {
            beanName: 'customUnverifiedPool',
            poolName: 'custom-pool',
            implementation: primaryPool.implementation,
            jdbcUrl: 'jdbc:postgresql://localhost:5432/custom',
            username: '******',
            driverClassName: 'org.postgresql.Driver',
            minimumIdle: 2,
            maximumPoolSize: 6,
            connectionTimeoutMs: 15000,
            idleTimeoutMs: 600000,
            maxLifetimeMs: 1800000,
            validationTimeoutMs: 5000,
            keepaliveTimeMs: 0,
            readOnly: false,
            autoCommit: true,
            available: true,
            unavailableReason: null,
            snapshot: {timestamp: Date.now(), active: 6, idle: 0, total: 6, pending: 2}
          }
        ]
      }
    })
  )

  await page.route('**/bootui/api/database-connection-pools/sizing', (route) =>
    route.fulfill({
      json: {
        poolLibraryPresent: true,
        framework,
        runtimeInsightsAvailable: true,
        total: 2,
        pools: [
          {
            beanName: primaryPool.beanName,
            poolName: primaryPool.poolName,
            canonicalDataSource: primaryPool.canonicalDataSource || primaryPool.beanName,
            implementation: primaryPool.implementation,
            currentMaximumPoolSize: 10,
            currentMinimumIdle: 4,
            connectionTimeoutMs: 30000,
            status: 'CANDIDATE_EXPERIMENT',
            candidateMaximumPoolSize: 16,
            candidateRangeMin: 14,
            candidateRangeMax: 18,
            candidateIsLowerBound: false,
            headline: 'Current maximum: 10 · Candidate experiment: 16 (range 14–18).',
            explanation: 'Observed pool acquisition timeouts while all 10 connections were active.',
            runtimeInsightsObservationId: `pool-demand:${primaryPool.beanName}`,
            observed: {
              captureActive: true,
              staleOrIncomplete: false,
              completedCheckouts: 96,
              inFlightCheckouts: 0,
              poolTimeoutFailures: 3,
              connectionErrors: 0,
              unclassifiedFailures: 0,
              peakActiveConnections: 10,
              p99ActiveConnections: 10,
              meanActiveConnections: 7.4,
              peakQueuedWaiters: 4,
              p99QueueWaitMs: 92,
              maxTimeoutWaitMs: 30001,
              nonSqlHoldPercent: 11,
              outboundCallHoldPercent: 3,
              maxConcurrentConnectionsPerRequest: 1
            },
            simulated: {
              model: 'FIFO arrival replay',
              targetQueueWaitP99Ms: 50,
              estimatedConnectionsForTarget: 16,
              targetMet: true,
              lowerBound: false
            },
            fitted: {
              model: 'Universal Scalability Law',
              steadyWindows: 8,
              rSquared: 0.918,
              contentionSigma: 0.041,
              coherencyKappa: 0.001,
              kappaSignificantAt95: false,
              littleLawFloor: 8,
              diminishingReturnsConnections: 14,
              plateau99Connections: 18,
              estimatedPeakThroughputConnections: null,
              retrogradeObserved: false,
              coLocatedHostCpuConfounded: true
            },
            configuration: {
              framework,
              mappingVerified: true,
              propertyKey: primaryPool.configuration.propertyKey,
              snippet: verifiedSnippet,
              mappingNote: primaryPool.configuration.mappingNote,
              reloadRequirement: primaryPool.configuration.reloadRequirement
            },
            limitations: [
              'Local development traffic may not match production concurrency, query mix, or network latency.',
              'Check total connection budget across all application replicas (`DB-POOL-002`).'
            ],
            validationSteps: [
              'Verify `replicas * 16` stays safely below the database server `max_connections` (`DB-POOL-002`).',
              'Obtain explicit user authorization before editing configuration files.'
            ]
          },
          {
            beanName: 'customUnverifiedPool',
            poolName: 'custom-pool',
            canonicalDataSource: 'customunverifiedpool',
            implementation: primaryPool.implementation,
            currentMaximumPoolSize: 6,
            currentMinimumIdle: 2,
            connectionTimeoutMs: 15000,
            status: 'SHORTEN_HOLD_TIME_FIRST',
            candidateMaximumPoolSize: null,
            candidateRangeMin: null,
            candidateRangeMax: null,
            candidateIsLowerBound: false,
            headline: 'Current maximum: 6 · Shorten connection hold time before resizing.',
            explanation: '78% of SQL-qualified lease time was spent outside SQL during outbound HTTP calls.',
            runtimeInsightsObservationId: 'pool-demand:customunverifiedpool',
            observed: {
              captureActive: true,
              staleOrIncomplete: false,
              completedCheckouts: 48,
              inFlightCheckouts: 0,
              poolTimeoutFailures: 2,
              connectionErrors: 0,
              unclassifiedFailures: 0,
              peakActiveConnections: 6,
              p99ActiveConnections: 6,
              meanActiveConnections: 5.1,
              peakQueuedWaiters: 3,
              p99QueueWaitMs: 110,
              maxTimeoutWaitMs: 15002,
              nonSqlHoldPercent: 78,
              outboundCallHoldPercent: 64,
              maxConcurrentConnectionsPerRequest: 1
            },
            simulated: null,
            fitted: null,
            configuration: {
              framework,
              mappingVerified: false,
              propertyKey: null,
              snippet: null,
              mappingNote:
                "Bean 'customUnverifiedPool' has no verified external property prefix, so BootUI omits a snippet.",
              reloadRequirement: primaryPool.configuration.reloadRequirement
            },
            limitations: ['Local development traffic may not match production concurrency.'],
            validationSteps: ['Shorten transaction scope around outbound HTTP calls first.']
          }
        ]
      }
    })
  )

  await page.getByRole('button', {name: 'Refresh panel', exact: true}).click()
  const selectorStrip = page.getByTestId('pool-selector-strip')
  await expect(selectorStrip).toBeVisible()
  await expect(selectorStrip.locator('button').first()).toHaveAttribute('aria-pressed', 'true')
  await expect(selectorStrip.locator('button').first()).toContainText('max → 16')
  await expect(selectorStrip.locator('button', {hasText: 'custom-pool'})).toContainText('hold time')
  const sizingCard = page.locator('.pool-sizing-card')
  await expect(sizingCard.getByTestId('pool-sizing-status')).toHaveText('Candidate experiment')
  await expect(sizingCard.getByTestId('pool-sizing-snippet')).toHaveText(verifiedSnippet)
  await expect(sizingCard.getByTestId('pool-sizing-measured')).toContainText('96 completed')
  await expect(sizingCard.getByTestId('pool-sizing-simulated')).toContainText('FIFO arrival replay: 16 connections')
  await expect(sizingCard.getByTestId('pool-sizing-fitted')).toContainText('Little floor 8')
  await expect(sizingCard.getByTestId('pool-sizing-fitted')).not.toContainText('peak N*')

  // Verify both dark and light themes preserve legibility and horizontal containment.
  for (const theme of ['dark', 'light']) {
    await page.evaluate((t) => document.documentElement.setAttribute('data-bootui-theme', t), theme)
    await expect(sizingCard.getByTestId('pool-sizing-snippet')).toBeVisible()
    expect(
      await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth)
    ).toBe(true)
  }

  // Copy configuration action and feedback
  const copyConfig = sizingCard.getByTestId('pool-sizing-copy-config')
  await copyConfig.focus()
  await page.keyboard.press('Enter')
  await expect(copyConfig).toHaveText('Copied')
  expect(await page.evaluate(() => navigator.clipboard.readText())).toBe(verifiedSnippet)

  // Copy for AI keyboard flow and focus return
  const copyAi = sizingCard.getByTestId('pool-sizing-copy-ai')
  await copyAi.focus()
  await page.keyboard.press('Enter')
  const preview = sizingCard.locator('.ai-export')
  await expect(preview).toBeVisible()
  const markdown = await preview.locator('textarea').inputValue()
  expect(markdown).toContain(verifiedSnippet)
  expect(markdown).toContain('## Measured checkout evidence')
  expect(markdown).toContain('3% during outbound HTTP/RPC')
  expect(markdown).toContain('## Simulated FIFO replay (distinct from measured)')
  expect(markdown).toContain('**Candidate pool size:** 16')
  expect(markdown).toContain('## Fitted scalability curve (distinct from measured)')
  expect(markdown).not.toContain('undefined')
  expect(markdown).not.toContain('jdbc:postgresql://localhost:5432/app')
  await preview.locator('.ai-export-back').focus()
  await page.keyboard.press('Enter')
  await expect(preview).toHaveCount(0)
  await expect(copyAi).toBeFocused()

  // Selecting custom unverified datasource omits snippet with clear explanation and shows Shorten hold time first
  await page.locator('.pool-list button', {hasText: 'custom-pool'}).click()
  await expect(sizingCard.getByTestId('pool-sizing-status')).toHaveText('Shorten hold time first')
  await expect(sizingCard.getByTestId('pool-sizing-copy-config')).toHaveCount(0)
  await expect(sizingCard.getByTestId('pool-sizing-config-note')).toContainText('customUnverifiedPool')

  // Switch back to primary pool and follow View evidence to Runtime Insights
  await page.locator('.pool-list button').first().click()
  await expect(sizingCard.getByTestId('pool-sizing-status')).toHaveText('Candidate experiment')

  const viewEvidence = sizingCard.getByTestId('pool-sizing-view-evidence')
  const href = await viewEvidence.getAttribute('href')
  expect(href).toBeTruthy()
  const destination = new URL(new URL(String(href), 'http://localhost').hash.slice(1), 'http://localhost')
  expect(destination.pathname).toBe('/runtime-insights')
  expect(destination.searchParams.get('theme')).toBe('transactions')
  expect(destination.searchParams.get('all')).toBe('1')
  const expectedInsightId = String(destination.searchParams.get('insight') || '')
  expect(expectedInsightId).toBe(`pool-demand:${primaryPool.beanName}`)

  await page.route('**/bootui/api/runtime-insights/insights/**', (route) =>
    route.fulfill({
      json: {
        observation: {
          id: expectedInsightId,
          kind: 'pool-demand',
          subject: primaryPool.beanName,
          status: 'OBSERVED',
          sentence: `\`${primaryPool.beanName}\`: 3 of 12 checkouts timed out while all connections were in use.`
        },
        columns: ['Route or source', 'Checkouts', 'Timeouts', 'p99 wait (ms)', 'Median hold (ms)'],
        rows: [['GET /api/orders', '12', '3', '92', '48']],
        exemplars: []
      }
    })
  )

  await page.route('**/bootui/api/runtime-insights', (route) =>
    route.fulfill({
      json: {
        available: true,
        window: {requests: 12, retainedEvents: 36},
        checks: [{kind: 'pool-demand', title: 'Connection pool demand', status: 'EVALUATED'}],
        observations: [
          {
            id: expectedInsightId,
            kind: 'pool-demand',
            subject: primaryPool.beanName,
            status: 'OBSERVED',
            sentence: `\`${primaryPool.beanName}\`: 3 of 12 checkouts timed out while all connections were in use.`,
            eligible: 12,
            affected: 3,
            minimumTier: 'REQUEST_ID',
            whatToCheck: ['Check DB-POOL-002 before raising maximumPoolSize.'],
            exemplarRequestIds: [],
            evidenceRows: 1,
            limitations: [],
            listed: false,
            unlistedReason: 'Agent default selection excludes this observation.'
          }
        ],
        coverage: [],
        limitations: [],
        notExercised: [],
        notExercisedOmitted: 0
      }
    })
  )

  await viewEvidence.click()
  const main = page.locator('main')
  await expect(main.getByRole('combobox', {name: 'Topic', exact: true})).toHaveValue('transactions')
  await expect(main.locator('.insight-group-title')).toHaveText(['Connection pool demand'])
  await expect(main.locator('#insight-group-pool-demand')).toHaveAttribute('aria-expanded', 'true')
}
