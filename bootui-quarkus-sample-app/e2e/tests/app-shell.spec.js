// @ts-check
import {expect, test} from './fixtures.js'
import {registerButtonLinkTests} from '../../../bootui-spring-sample-app/e2e/scenarios/button-links.js'
import {registerFeedbackPopoverTests} from '../../../bootui-spring-sample-app/e2e/scenarios/feedback-popover.js'

registerButtonLinkTests(test, expect)
registerFeedbackPopoverTests(test, expect)

/**
 * The shared Vue UI renders the same panel headings on Quarkus as on Spring Boot, with one
 * platform-aware exception: the Spring/Quarkus advisor (route/id `spring`) renders "Quarkus" here.
 *
 * The navigation test below only consults an entry when the Quarkus adapter actually reports that
 * panel available, so Spring-only panels that are unavailable on Quarkus (Spring Data, Spring
 * Security, GraalVM, CRaC, Conditions, Startup Timeline, HTTP Sessions, Spring DevTools) are simply
 * skipped — they are covered by not-applicable.spec.js instead.
 */
const PANEL_HEADINGS = {
  overview: /^Scorecard/,
  activity: /Live Activity/,
  'runtime-insights': /Runtime Insights/,
  'jvm-tuning': /^JVM Tuning/,
  health: /^Health/,
  'http-sessions': /^HTTP Sessions/,
  metrics: /^Metrics/,
  'live-memory': /^Live Memory/,
  'heap-dump': /^Heap Dump/,
  threads: /^Threads/,
  memory: /^Memory/,
  'build-advisor': /^Maven Build$/,
  build: /^Maven Dashboard$/,
  startup: /Startup timeline/,
  graalvm: /^GraalVM/,
  crac: /^CRaC/,
  config: /^Configuration/,
  'profile-diff': /Profile Diff/,
  loggers: /^Loggers/,
  beans: /^Beans/,
  conditions: /Auto-configuration conditions/,
  mappings: /HTTP mappings/,
  'database-connection-pools': /^Connection Pools/,
  postgresql: /^PostgreSQL/,
  mysql: /^MySQL/,
  oracle: /^Oracle/,
  'database-advisor': /^Database$/,
  'sql-trace': /SQL Trace/,
  data: /Spring Data repositories/,
  hibernate: /^Hibernate/,
  'hibernate-statistics': /^Hibernate Statistics/,
  flyway: /Flyway migrations/,
  liquibase: /Liquibase change sets/,
  'spring-security': /Spring Security/,
  'security-logs': /Security Logs/,
  security: /^Security/,
  pentesting: /^Pentesting/,
  vulnerabilities: /^Dependencies/,
  scheduled: /Scheduled Tasks/,
  'fault-tolerance': /^Fault Tolerance/,
  cache: /^Cache$/,
  ai: /AI Framework/,
  traces: /^Traces/,
  'log-tail': /Log Tail/,
  exceptions: /^Exceptions/,
  'http-exchanges': /HTTP Exchanges/,
  'http-probe': /HTTP Probe/,
  'java-agent': /Java Agent/,
  'code-paths': /^Code Paths/,
  'code-inventory': /^Code Inventory/,
  'side-effects': /^Side Effects/,
  'rest-client-trace': /^REST Client/,
  websockets: /^WebSockets/,
  email: /^Email/,
  kafka: /^Kafka/,
  rabbitmq: /^RabbitMQ/,
  architecture: /^Architecture/,
  'rest-api': /^REST API/,
  spring: /^Quarkus/,
  'mcp-server': /^MCP Server/,
  cli: /^Command Line/,
  'tailscale-access': /^Tailscale Access/,
  devtools: /^Spring DevTools/,
  'dev-services': /^Dev Services/
}

async function expandAllSidebarGroups(page) {
  const toggles = page.locator('aside .bootui-nav-group__toggle')
  for (let index = 0; index < (await toggles.count()); index += 1) {
    const toggle = toggles.nth(index)
    if ((await toggle.getAttribute('aria-expanded')) !== 'true') await toggle.click()
  }
}

test.describe('BootUI app shell (Quarkus)', () => {
  test('navbar shows the application name and Quarkus / Java versions', async ({page, quarkusGeneration}) => {
    await page.goto('/bootui/')

    const theme = await page.request.get('/bootui/bootui-theme.css')
    expect(theme.ok()).toBe(true)
    expect(theme.headers()['content-type']).toContain('text/css')
    expect(
      await page.evaluate(() => getComputedStyle(document.documentElement).getPropertyValue('--bootui-green').trim())
    ).toBe('#198754')
    await expect(page.locator('.brand-name')).toHaveText('BootUI')
    await expect(page.locator('.topbar-title')).toContainText(
      quarkusGeneration === '4' ? 'bootui-quarkus-4-sample' : 'bootui-quarkus-sample'
    )
    const subtitle = page.locator('.topbar-subtitle')
    await expect(subtitle).toContainText(new RegExp(`Quarkus ${quarkusGeneration}\\.\\d+`))
    await expect(subtitle).toContainText(/Java /)
  })

  test('footer reflects the Quarkus platform', async ({page}) => {
    await page.goto('/bootui/')
    await expect(page.locator('.bootui-footer')).toContainText('Local-only developer console')
    await expect(page.locator('.bootui-footer')).toContainText('Quarkus')
  })

  test('sidebar feedback popover links to the BootUI GitHub project', async ({page}) => {
    await page.goto('/bootui/')

    const feedback = page.getByRole('region', {name: 'Feedback & contributions', exact: true})
    await expect(feedback).toBeHidden()
    await page.getByRole('button', {name: 'Help improve BootUI', exact: true}).click()
    await expect(feedback).toBeVisible()
    const contributeLink = feedback.getByRole('link', {name: /Contribute on GitHub.*opens in a new tab/})
    await expect(contributeLink).toHaveAttribute('href', 'https://github.com/jdubois/boot-ui')
    await expect(contributeLink).toHaveAttribute('target', '_blank')
    await expect(contributeLink).toHaveAttribute('rel', 'noopener noreferrer')
    await expect(contributeLink.locator('.bi-github')).toBeVisible()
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

  test('the Advisors sidebar group uses the framework-aware Quarkus label', async ({page}) => {
    await page.goto('/bootui/')

    // The advisor panels are all available on the sample app, so the Advisors group lists them in
    // registry order. The Spring/Quarkus advisor renders "Quarkus" (driven by the panels platform),
    // which is the whole point of keeping one shared, platform-aware view instead of forking it.
    await expect(page.getByRole('group', {name: 'Advisors panels'}).locator('.bootui-nav-link__label')).toHaveText([
      'Architecture',
      'REST API',
      'Quarkus',
      'Database',
      'Hibernate',
      'Memory',
      'Security',
      'Dependencies',
      'Maven Build'
    ])
  })

  test('every panel the Quarkus adapter reports available renders in the browser', async ({page}) => {
    const response = await page.request.get('/bootui/api/panels')
    expect(response.ok()).toBeTruthy()
    const report = await response.json()
    expect(report.platform).toBe('quarkus')

    const available = report.panels.filter((panel) => panel.available)
    // Sanity check: the Quarkus surface should light up a substantial set of panels, not a handful.
    expect(available.length).toBeGreaterThan(25)

    for (const panel of available) {
      const heading = PANEL_HEADINGS[panel.id]
      expect(heading, `no heading mapping for available Quarkus panel "${panel.id}"`).toBeTruthy()
      await page.goto(`/bootui/#/${panel.id}`)
      await expect(page.locator('main h2').filter({hasText: heading}).first()).toBeVisible({timeout: 15_000})
      // An available panel renders its own view, never the generic "panel unavailable" placeholder.
      await expect(page.locator('.panel-availability-alert')).toHaveCount(0)
    }
  })

  test('redirects the root path to /home', async ({page}) => {
    await page.goto('/bootui/')
    await expect(page).toHaveURL(/\/bootui\/#\/home$/)
  })

  test('redirects the former /overview route to /scorecard', async ({page}) => {
    await page.goto('/bootui/#/overview')
    await expect(page).toHaveURL(/\/bootui\/#\/scorecard$/)
    await expect(page.locator('main h2').filter({hasText: /^Scorecard/})).toBeVisible()
  })

  test('the Instrumentation group lists the agent panels whether or not the agent is attached', async ({page}) => {
    await page.goto('/bootui/')

    // Code Paths, Code Inventory, and Side Effects need the BootUI agent. Without it they are unavailable, but they
    // stay in the Instrumentation group, dimmed with their reason, instead of moving into "Disabled / unavailable".
    await page.getByRole('button', {name: /Instrumentation\s+4/}).click()
    await expect(
      page.getByRole('group', {name: 'Instrumentation panels'}).locator('.bootui-nav-link__label')
    ).toHaveText(['Java Agent', 'Code Paths', 'Code Inventory', 'Side Effects'])
    await expect(
      page
        .getByRole('group', {name: 'Disabled / unavailable panels'})
        .locator('.nav-link', {hasText: /^(Code |Side Effects)/})
    ).toHaveCount(0)
  })

  test('pins Home at the top of the sidebar and lists Runtime and Developer tools panels', async ({page}) => {
    await page.goto('/bootui/')

    await expect(page.getByRole('group', {name: 'Home panels'}).locator('.bootui-nav-link__label')).toHaveText([
      'Home',
      'Scorecard',
      'Live Activity',
      'Runtime Insights'
    ])
    await page.getByRole('button', {name: /Runtime\s+\d+/}).click()
    await expect(
      page.getByRole('group', {name: 'Runtime panels'}).locator('.bootui-nav-link__label').first()
    ).toHaveText('JVM Tuning')
    await page.getByRole('button', {name: /Developer tools\s+\d+/}).click()
    await expect(
      page.getByRole('group', {name: 'Developer tools panels'}).locator('.bootui-nav-link__label')
    ).toHaveText(['MCP Server', 'Command Line', 'Tailscale Access', 'Maven Dashboard', 'Dev Services'])
  })
})
