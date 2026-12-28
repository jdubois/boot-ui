// @ts-check

export function registerBuildTests(test, expect, {uiPath = '/bootui', apiPath = '/bootui/api'} = {}) {
  test('Gradle Build uses one advisor without fetching Maven history or scanning on navigation', async ({page}) => {
    await page.emulateMedia({reducedMotion: 'reduce'})
    await page.route(`**${apiPath}/panels`, async (route) => {
      const response = await route.fetch()
      const manifest = await response.json()
      Object.assign(
        manifest.panels.find(({id}) => id === 'build-advisor'),
        {
          title: 'Gradle Build',
          available: true,
          enabled: true,
          readOnly: false
        }
      )
      Object.assign(
        manifest.panels.find(({id}) => id === 'build'),
        {
          available: false,
          unavailableReason: 'Maven Dashboard requires a Maven project.'
        }
      )
      await route.fulfill({response, json: manifest})
    })
    const requests = []
    const workspace = {
      tool: 'GRADLE',
      buildFile: 'build.gradle.kts',
      checkoutId: 'e8bd3aa29cc7',
      pom: null,
      historyId: null
    }
    const finding = {
      id: 'BUILD-TOOLCHAIN-001',
      name: 'Java baseline',
      status: 'VIOLATION',
      severity: 'LOW',
      heuristic: true,
      violationCount: 1,
      sampleViolations: ['build.gradle.kts:4'],
      recommendation: 'Declare a Java toolchain.'
    }
    const tip = {
      id: 'BUILD-TOOLCHAIN-002',
      name: 'Toolchain resolver',
      status: 'TIP',
      heuristic: true,
      recommendation: 'Check local JDK availability.',
      learnMoreUrl: 'https://docs.gradle.org/current/userguide/toolchains.html'
    }
    await page.route(`**${apiPath}/{build,build-advisor,build-advisor/scan}`, (route) => {
      const path = new URL(route.request().url()).pathname.slice(apiPath.length)
      requests.push(`${route.request().method()} ${path}`)
      const scanned = path === '/build-advisor/scan'
      return route.fulfill({
        json: {
          workspace,
          scan: {status: scanned ? 'PARTIAL' : 'NOT_SCANNED', analyzer: 'Gradle'},
          evidence: {
            usable: scanned,
            coverageComplete: false,
            limitations: scanned ? ['Computed values are not evaluated.'] : []
          },
          severityCounts: scanned ? [{severity: 'LOW', count: 1}] : [],
          rulesEvaluated: scanned ? 2 : 0,
          violationsFound: scanned ? 1 : 0,
          rules: scanned ? [finding, tip] : [],
          results: scanned ? [finding] : []
        }
      })
    })
    await page.goto(`${uiPath}/#/home`)
    const main = page.getByRole('main')
    await main.getByRole('button', {name: 'Improve its build'}).press('Enter')
    await expect(main.getByRole('link', {name: 'Gradle Build'})).toHaveAttribute('href', /#\/build-advisor$/)
    await expect(main.getByRole('link', {name: /Maven Dashboard/})).toHaveCount(0)
    await page.keyboard.press('Control+k')
    const search = page.getByRole('combobox', {name: 'Search panels'})
    await search.fill('build.gradle.kts')
    await expect(page.getByRole('option', {name: 'Gradle Build'})).toHaveCount(1)
    expect(requests).toEqual([])
    await search.press('Enter')
    await expect(main.getByRole('heading', {name: 'Gradle Build', exact: true})).toBeVisible()
    await expect(page).toHaveTitle(/^Gradle Build · /)
    await expect(
      page.getByRole('navigation', {name: 'BootUI panels'}).getByRole('link', {name: 'Gradle Build'})
    ).toHaveAttribute('aria-current', 'page')
    await expect(main.getByRole('link', {name: /Maven Dashboard/})).toHaveCount(0)
    const project = main.locator('summary').filter({hasText: 'Gradle project:'})
    await expect(project).toContainText(workspace.buildFile)
    await project.press('Enter')
    await expect(main.getByText('bootui gradle doctor')).toBeVisible()
    await project.press('Space')
    await expect(main).toContainText('Select Run build checks')
    expect(requests).toEqual(['GET /build-advisor'])
    await main.getByRole('button', {name: 'Run build checks'}).press('Enter')
    await expect(main).toContainText('Computed values are not evaluated.')
    const tips = main.getByRole('region', {name: 'Build tips'})
    await expect(tips.locator('summary')).toContainText('Heuristic')
    await tips.locator('summary').press('Enter')
    await expect(tips.getByRole('link', {name: 'Gradle documentation: Toolchain resolver'})).toHaveAttribute(
      'href',
      tip.learnMoreUrl
    )
    const row = main.locator(`[data-rule-id="${finding.id}"]`)
    await expect(row.getByText('Heuristic', {exact: true})).toBeVisible()
    await row.getByRole('button', {name: /Java baseline/}).press('Enter')
    await expect(row).toContainText('build.gradle.kts:4')
    await expect(main).not.toContainText('Maven')
    expect(requests).toEqual(['GET /build-advisor', 'POST /build-advisor/scan'])
  })

  test('Maven Dashboard shows parallel work while cache results are pending', async ({page}) => {
    const run = {
      id: 'parallel',
      startedAt: 1750000000000,
      durationMs: 10000,
      status: 'RUNNING',
      goals: ['verify'],
      modules: [
        {name: 'agent', startMs: 1000, durationMs: 0, status: 'RUNNING', dependencies: []},
        {name: 'engine', startMs: 2000, durationMs: 0, status: 'RUNNING', dependencies: []}
      ],
      executions: [
        {module: 'agent', plugin: 'failsafe', goal: 'integration-test', startMs: 3000, durationMs: 0, status: 'RUNNING'}
      ],
      criticalPath: [],
      downloads: [],
      cache: [],
      limitations: []
    }
    await page.route(`**${apiPath}/build`, (route) => route.fulfill({json: {available: true, builds: [run]}}))
    await page.goto(`${uiPath}/#/build`)
    const main = page.getByRole('main')
    await main.getByRole('checkbox', {name: 'Toggle auto-refresh'}).press('Space')
    const panel = main.getByRole('tabpanel')
    await expect(panel).toContainText('elapsed time at the last refresh')
    await expect(panel.locator('.module-row .track span')).toHaveCount(2)
    await panel.getByRole('button', {name: 'agent 1 goal'}).press('Enter')
    await expect(panel.locator('.goal-bar')).toBeVisible()
    await expect(panel.getByRole('rowgroup', {name: 'Goals for agent'})).toContainText('7 s')
    await main.getByRole('tab', {name: 'Build cache'}).click()
    await expect(panel).toContainText('No cache results yet')
    await expect(panel).toContainText('Auto-refresh is off')
    run.cache.push({module: 'engine', status: 'HIT', reason: 'LOCAL'})
    await main.getByRole('button', {name: 'Refresh panel'}).press('Enter')
    await expect(panel).toContainText('More cache results may appear')
    await expect(panel.getByRole('row', {name: 'engine HIT LOCAL'})).toBeVisible()
  })

  test('Maven guides link offline checks to observed builds without starting either on navigation', async ({page}) => {
    await page.emulateMedia({reducedMotion: 'reduce'})
    const requests = []
    const workspace = {pom: '../../pom.xml', checkoutId: 'e8bd3aa29cc7', historyId: '91a31eb47cab', command: './mvnw'}
    const rule = {
      id: 'BUILD-TEST-001',
      name: 'Compiler release',
      category: 'Compiler',
      description: 'Check the compiler release.',
      severity: 'HIGH',
      status: 'VIOLATION',
      violationCount: 1,
      sampleViolations: ['app/pom.xml'],
      recommendation: 'Set the release.',
      dismissed: false,
      snippet: '<release>21</release>'
    }
    const run = {
      id: 'run-2',
      startedAt: 1750000000000,
      durationMs: 12000,
      status: 'SUCCESS',
      mavenVersion: '3.9.9',
      javaVersion: '21',
      goals: ['verify'],
      modules: [
        {name: 'core', startMs: 0, durationMs: 1000, status: 'SUCCESS', dependencies: []},
        {name: 'app', startMs: 1000, durationMs: 11000, status: 'SUCCESS', dependencies: ['core']}
      ],
      executions: [
        {module: 'app', plugin: 'surefire', goal: 'test', startMs: 3000, durationMs: 8000, status: 'SUCCESS'},
        {module: 'core', plugin: 'resources', goal: 'resources', startMs: 200, durationMs: 500, status: 'SUCCESS'},
        {module: 'app', plugin: 'compiler', goal: 'compile', startMs: 1200, durationMs: 1600, status: 'SUCCESS'}
      ],
      criticalPath: ['core', 'app'],
      downloads: [
        {
          artifact: 'example:library',
          durationMs: 150,
          bytes: 0,
          status: 'FAILED',
          mirrorObserved: true,
          failureReason: 'HTTP_429'
        },
        {artifact: 'example:library', durationMs: 230, bytes: 1024, status: 'SUCCESS', mirrorObserved: false}
      ],
      downloadSummary: {attempts: 2, failed: 1, mirrored: 1, rateLimited: 1},
      cache: [{module: 'app', status: 'MISS', reason: 'INPUT_CHANGED'}],
      tests: null,
      limitations: ['No fresh test totals were observed.']
    }
    await page.route(`**${apiPath}/{build,build-advisor,build-advisor/scan}`, (route) => {
      const path = new URL(route.request().url()).pathname.slice(apiPath.length)
      requests.push(`${route.request().method()} ${path}`)
      if (path === '/build') {
        return route.fulfill({
          json: {
            available: true,
            workspace,
            builds: [
              {
                ...run,
                id: 'launch',
                startedAt: run.startedAt + 60000,
                goals: ['spring-boot:run'],
                status: 'INTERRUPTED'
              },
              {
                ...run,
                requestedWorkers: 4,
                parallelism: {
                  workerCapacity: 2,
                  peakModules: 1,
                  averageModules: 1,
                  utilizationPercent: 50,
                  readyWhileFullMs: 0,
                  underfilledMs: 12000,
                  underfilledCount: 1,
                  underfilledPeriods: [{startMs: 0, durationMs: 12000}],
                  guidance: 'The modules form one dependency chain. More workers cannot run them in parallel.'
                }
              },
              {
                ...run,
                requestedWorkers: 1,
                id: 'run-1',
                startedAt: run.startedAt - 60000,
                durationMs: 15000,
                modules: [run.modules[0], {...run.modules[1], durationMs: 14000}],
                executions: [{...run.executions[0], durationMs: 11000}, ...run.executions.slice(1)]
              }
            ]
          }
        })
      }
      const scanned = path === '/build-advisor/scan'
      return route.fulfill({
        json: {
          scan: {status: scanned ? 'PARTIAL' : 'NOT_SCANNED', analyzer: 'Maven'},
          workspace,
          evidence: {usable: scanned, coverageComplete: false, limitations: ['Parent POM unavailable.']},
          severityCounts: scanned ? [{severity: 'HIGH', count: 1}] : [],
          rulesEvaluated: scanned ? 2 : 0,
          violationsFound: scanned ? 1 : 0,
          rules: scanned
            ? [
                rule,
                {
                  id: 'BUILD-CACHE-005',
                  status: 'TIP',
                  name: 'Try the Apache Maven Build Cache Extension',
                  description: 'Reuse outputs of unchanged modules across builds.',
                  recommendation: 'Compare a cold run and a warm run.',
                  snippet: '<cache/>',
                  followUpSnippets: {'.mvn/extensions.xml': '<extensions/>'}
                }
              ]
            : [],
          results: scanned ? [rule] : []
        }
      })
    })
    await page.addInitScript(() => {
      Object.defineProperty(navigator, 'clipboard', {
        value: {writeText: async (text) => document.documentElement.setAttribute('data-copied', text)}
      })
    })
    await page.goto(`${uiPath}/#/home`)
    const main = page.locator('main')
    const guide = main.getByRole('button', {name: 'Improve its build', exact: true})
    await expect(guide).toHaveCount(1)
    await expect(main.locator('li:has([data-home-choice="build"]) + li [data-home-choice="agents"]')).toHaveCount(1)
    await guide.press('Enter')
    await expect(main.locator('.home-guide-stage')).toHaveAttribute('aria-busy', 'false')
    await expect(main.getByRole('link', {name: 'Maven Dashboard', exact: true})).toHaveAttribute('href', /#\/build$/)
    await expect(main.locator('[data-home-choice]')).toHaveCount(0)
    expect(requests).toEqual([])
    await main.getByRole('link', {name: 'Maven Build', exact: true}).press('Enter')
    await expect(main.getByRole('heading', {name: 'Maven Build', exact: true})).toBeVisible()
    const scan = main.getByRole('button', {name: 'Run build checks'})
    const tips = main.getByRole('region', {name: 'Performance tips', exact: true})
    await expect(scan).toBeEnabled()
    const project = main.locator('summary').filter({hasText: 'Maven project:'})
    await expect(project).toContainText('../../pom.xml')
    await project.press('Enter')
    await expect(main.getByText(/compare checkout IDs/)).toBeVisible()
    await project.press('Space')
    await expect(project).toBeFocused()
    await expect(tips).toHaveCount(0)
    expect(requests).toEqual(['GET /build-advisor'])
    await scan.press('Enter')
    await expect(main.getByRole('img', {name: /Known-findings score: 90 out of 100/})).toBeVisible()
    await expect(tips).toHaveCount(1)
    await expect(main.locator('.advisor-score-card')).toContainText('1 finding to review')
    await expect(main.locator('.advisor-score-card')).toContainText('1 optional performance tip')
    const cache = tips.locator('summary').filter({hasText: 'Try the Apache Maven Build Cache Extension'})
    await expect(cache).toBeInViewport()
    await expect(cache).toContainText('Reuse outputs of unchanged modules')
    const advice = tips.getByText('Compare a cold run and a warm run.')
    await expect(advice).toBeHidden()
    await cache.press('Enter')
    await expect(cache).toBeFocused()
    await expect(advice).toBeVisible()
    await tips.getByRole('button', {name: 'Copy command: .mvn/extensions.xml'}).press('Enter')
    await expect(page.locator('html')).toHaveAttribute('data-copied', '<extensions/>')
    await cache.press('Space')
    await expect(advice).toBeHidden()
    await expect(cache).toBeFocused()
    await main.getByRole('button', {name: /BUILD-TEST-001.*Compiler release/}).press('Enter')
    await expect(page).toHaveURL(/#\/build-advisor\?rule=BUILD-TEST-001$/)
    const copy = main.getByRole('button', {name: 'Copy snippet for BUILD-TEST-001'})
    await expect(copy).toHaveCount(1)
    await copy.press('Enter')
    await expect(copy).toBeFocused()
    await expect(page.locator('html')).toHaveAttribute('data-copied', rule.snippet)
    await main.getByRole('link', {name: 'Open Maven Dashboard', exact: true}).press('Enter')
    await expect(main.getByRole('heading', {name: 'Maven Dashboard', exact: true})).toBeVisible()
    await expect(project).toContainText(workspace.historyId)
    await project.press('Enter')
    await expect(main.getByText(/Different history IDs/)).toBeVisible()
    await project.press('Space')
    const reference = main.getByRole('combobox', {name: 'Compare with'})
    await expect(reference).toHaveCount(0)
    await main.getByRole('button', {name: /Compare last two verify/}).press('Enter')
    await expect(reference).toBeFocused()
    await expect(reference).toHaveValue('run-1')
    const comparison = main.getByRole('region', {name: 'Build comparison'})
    await expect(comparison.getByRole('status')).toContainText('3 s faster than')
    await expect(comparison.getByRole('status')).toContainText('Requested workers: 1 → 4')
    const parallelism = main.getByRole('region', {name: 'Reactor parallelism'})
    await expect(parallelism).toContainText('Worker utilization: 50% of 2 available slots')
    await expect(parallelism).toContainText('one dependency chain')
    const spare = main.locator('summary').filter({hasText: 'Unused worker capacity'})
    await spare.press('Enter')
    await expect(main.getByText('0 ms – 12 s')).toBeVisible()
    await spare.press('Space')
    await expect(spare).toBeFocused()
    await expect(main.getByText('0 ms – 12 s')).toBeHidden()
    await comparison.locator('summary').press('Enter')
    await expect(comparison.getByRole('listitem')).toContainText('app / surefire:test')
    await comparison.locator('summary').press('Enter')
    await expect(main).toContainText('No test results recorded.')
    const app = main.getByRole('button', {name: 'app 2 goals', exact: true})
    await expect(app).toHaveAttribute('aria-expanded', 'false')
    await app.press('Enter')
    await expect(app).toBeFocused()
    await expect(app).toHaveAttribute('aria-expanded', 'true')
    const rows = main.getByRole('rowgroup', {name: 'Goals for app'})
    await expect(rows).toHaveCount(1)
    await expect(rows).toHaveAttribute('id', await app.getAttribute('aria-controls'))
    await expect(rows.getByRole('rowheader')).toHaveText(['compiler:compile', 'surefire:test'])
    await expect(rows.getByRole('row').last()).toContainText('3 s faster')
    await reference.selectOption('')
    await expect(comparison).toHaveCount(0)
    await expect(rows.getByRole('row').last()).not.toContainText('faster')
    await app.press('Space')
    await expect(rows).toHaveCount(0)
    await main.getByRole('button', {name: 'Expand all modules'}).press('Enter')
    await expect(main.getByRole('rowgroup', {name: /Goals for/})).toHaveCount(2)
    await main.getByRole('button', {name: 'Collapse all modules'}).press('Enter')
    await expect(main.getByRole('rowgroup', {name: /Goals for/})).toHaveCount(0)
    await main.getByRole('tab', {name: 'Module timeline'}).press('ArrowRight')
    await expect(main.getByRole('tab', {name: 'Slowest goals'})).toBeFocused()
    await expect(main.getByRole('tabpanel')).toHaveCount(1)
    await expect(main.getByRole('tabpanel').getByRole('rowheader').first()).toContainText('surefire:test')
    await page.keyboard.press('ArrowRight')
    await expect(main.getByRole('tabpanel')).toContainText('INPUT_CHANGED')
    await page.keyboard.press('ArrowRight')
    const downloads = main.getByRole('tabpanel', {name: 'Downloads'})
    const failures = downloads.locator('summary')
    await expect(downloads).toContainText('Maven mirror observed on 1 of 2')
    await expect(downloads.getByRole('row').last()).toContainText('Observed')
    await expect(downloads.getByRole('row').last()).toContainText('Rate limited (HTTP 429)')
    await expect(failures).toHaveText('1 of 2 recorded download attempts failed. Rate limited (HTTP 429): 1.')
    const help = downloads.getByText(/Reduce repeated downloads/)
    await expect(help).toBeHidden()
    await failures.press('Enter')
    await expect(help).toBeVisible()
    await failures.press('Space')
    await expect(help).toBeHidden()
    await expect(failures).toBeFocused()
    await main.getByRole('link', {name: 'Open Maven Build', exact: true}).press('Enter')
    await expect(scan).toBeEnabled()
    expect(requests).toEqual(['GET /build-advisor', 'POST /build-advisor/scan', 'GET /build', 'GET /build-advisor'])
  })
}
