import {flushPromises, mount} from '@vue/test-utils'
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest'

import DatabaseConnectionPools from './DatabaseConnectionPools.vue'
import PanelHeader from './components/PanelHeader.vue'

function jsonResponse(body, ok = true, status = 200) {
  return {ok, status, json: () => Promise.resolve(body)}
}

describe('Database connection pools panel', () => {
  let wrapper

  beforeEach(() => {
    vi.useFakeTimers()
    Object.defineProperty(document, 'visibilityState', {configurable: true, value: 'visible'})
  })

  afterEach(() => {
    wrapper?.unmount()
    wrapper = null
    vi.useRealTimers()
    vi.unstubAllGlobals()
  })

  it('shows an unavailable tip without calling the pool endpoint', async () => {
    const fetchMock = vi.fn()
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mount(DatabaseConnectionPools, {
      props: {
        panel: {
          id: 'database-connection-pools',
          enabled: true,
          available: false,
          unavailableReason: 'No supported JDBC connection pool is available'
        }
      }
    })
    await flushPromises()
    await vi.advanceTimersByTimeAsync(10_000)

    expect(fetchMock).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('Database connection pool metrics are unavailable')
    expect(wrapper.text()).toContain('No supported JDBC connection pool is available')
    expect(wrapper.findComponent(PanelHeader).props('refreshable')).toBe(false)
  })

  it('loads the generic database connection pools endpoint when available', async () => {
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse({total: 0, pools: []}))
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mount(DatabaseConnectionPools, {
      props: {
        panel: {
          id: 'database-connection-pools',
          enabled: true,
          available: true,
          unavailableReason: null
        }
      }
    })
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith('api/database-connection-pools/pools', expect.anything())
    expect(wrapper.text()).toContain('No database connection pool beans were detected')
    expect(wrapper.findComponent(PanelHeader).props('refreshable')).toBe(true)
  })

  it('names the pool library and renders settings it does not expose as a dash', async () => {
    const pool = {
      beanName: 'default',
      poolName: 'default',
      implementation: 'Agroal',
      jdbcUrl: 'jdbc:postgresql://localhost/app',
      username: '******',
      driverClassName: null,
      minimumIdle: 2,
      maximumPoolSize: 8,
      connectionTimeoutMs: 5000,
      idleTimeoutMs: 300000,
      maxLifetimeMs: 0,
      validationTimeoutMs: null,
      keepaliveTimeMs: null,
      readOnly: null,
      autoCommit: true,
      available: false,
      unavailableReason: 'Pool metrics are disabled',
      snapshot: null
    }
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse({poolLibraryPresent: true, total: 1, pools: [pool]}))
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mount(DatabaseConnectionPools, {
      props: {panel: {id: 'database-connection-pools', enabled: true, available: true, unavailableReason: null}}
    })
    await flushPromises()

    expect(wrapper.find('[data-testid="pool-selector-strip"]').exists()).toBe(false)
    expect(wrapper.find('.pool-subtitle').text()).toContain('Agroal')
    expect(wrapper.find('.badge.text-bg-info').exists()).toBe(false)

    const configTab = wrapper.findAll('[role="tab"]').find((tab) => tab.text().includes('Configuration'))
    await configTab.trigger('click')
    await flushPromises()

    const libraryRow = wrapper.findAll('tr').find((row) => row.find('th').text() === 'Pool library')
    expect(libraryRow.find('td').text()).toBe('Agroal')
    const text = wrapper.text().replace(/\s+/g, ' ')
    expect(text).toContain('validation —')
    expect(text).toContain('max lifetime disabled · keepalive —')
    expect(text).toContain('read-only — · auto-commit yes')
  })

  it('links each pool sizing row passively to Runtime Insights only when Runtime Insights is usable', async () => {
    const pool = {
      beanName: 'ordersDataSource',
      poolName: 'HikariPool-1',
      implementation: 'HikariCP',
      jdbcUrl: 'jdbc:postgresql://localhost/orders',
      username: '******',
      driverClassName: 'org.postgresql.Driver',
      minimumIdle: 5,
      maximumPoolSize: 20,
      connectionTimeoutMs: 30000,
      idleTimeoutMs: 600000,
      maxLifetimeMs: 1800000,
      validationTimeoutMs: 5000,
      keepaliveTimeMs: 0,
      readOnly: false,
      autoCommit: true,
      available: false,
      unavailableReason: 'Idle',
      snapshot: null
    }
    const fetchMock = vi.fn((url) => {
      if (String(url).includes('/sizing')) {
        return Promise.resolve(
          jsonResponse({
            poolLibraryPresent: true,
            framework: 'spring-boot',
            runtimeInsightsAvailable: Boolean(insightsAvailableFlag),
            total: 1,
            pools: [
              {
                beanName: 'ordersDataSource',
                poolName: 'HikariPool-1',
                canonicalDataSource: 'ordersdatasource',
                implementation: 'HikariCP',
                currentMaximumPoolSize: 20,
                currentMinimumIdle: 5,
                connectionTimeoutMs: 30000,
                status: 'INSUFFICIENT_EVIDENCE',
                candidateMaximumPoolSize: null,
                candidateRangeMin: null,
                candidateRangeMax: null,
                candidateIsLowerBound: false,
                headline: 'Current maximum: 20 · Insufficient checkout evidence.',
                explanation: 'No JDBC checkouts were recorded for this datasource in the retained window.',
                runtimeInsightsObservationId: null,
                observed: {
                  captureActive: true,
                  staleOrIncomplete: false,
                  completedCheckouts: 0,
                  inFlightCheckouts: 0,
                  poolTimeoutFailures: 0,
                  connectionErrors: 0,
                  unclassifiedFailures: 0,
                  peakActiveConnections: 0,
                  p99ActiveConnections: 0,
                  meanActiveConnections: 0,
                  peakQueuedWaiters: 0,
                  p99QueueWaitMs: 0,
                  maxTimeoutWaitMs: null,
                  nonSqlHoldPercent: null,
                  outboundCallHoldPercent: null,
                  maxConcurrentConnectionsPerRequest: 0
                },
                simulated: null,
                fitted: null,
                configuration: {
                  framework: 'spring-boot',
                  mappingVerified: true,
                  propertyKey: 'app.orders.hikari.maximum-pool-size',
                  snippet: null,
                  mappingNote: 'Verified @ConfigurationProperties(prefix = "app.orders.hikari") binding.',
                  reloadRequirement: 'Requires an application restart.'
                },
                limitations: ['Local development traffic may not match production concurrency.'],
                validationSteps: ['Drive representative concurrent traffic before evaluating pool size.']
              }
            ]
          })
        )
      }
      return Promise.resolve(jsonResponse({poolLibraryPresent: true, total: 1, pools: [pool]}))
    })
    let insightsAvailableFlag = true
    vi.stubGlobal('fetch', fetchMock)

    const mountWithInsights = (insightsEntry) => {
      insightsAvailableFlag = Boolean(insightsEntry && insightsEntry.enabled && insightsEntry.available)
      return mount(DatabaseConnectionPools, {
        props: {panel: {id: 'database-connection-pools', enabled: true, available: true, unavailableReason: null}},
        global: {
          provide: {
            panels: {
              value: {panels: insightsEntry ? [insightsEntry] : []}
            }
          },
          stubs: {
            RouterLink: {
              props: ['to'],
              template: '<a :data-to="JSON.stringify(to)" v-bind="$attrs"><slot /></a>'
            }
          }
        }
      })
    }

    wrapper = mountWithInsights({id: 'runtime-insights', enabled: true, available: true})
    await flushPromises()

    const calledUrls = fetchMock.mock.calls.map(([u]) => String(u))
    expect(calledUrls).toContain('api/database-connection-pools/pools')
    expect(calledUrls).toContain('api/database-connection-pools/sizing')
    expect(calledUrls.some((u) => u.includes('runtime-insights'))).toBe(false)
    expect(wrapper.find('[data-testid="pool-selector-strip"]').exists()).toBe(false)
    expect(wrapper.get('[data-testid="pool-sizing-status"]').text()).toBe('Insufficient evidence')
    expect(wrapper.find('[data-testid="pool-sizing-view-evidence"]').exists()).toBe(true)

    await wrapper
      .findAll('[role="tab"]')
      .find((tab) => tab.text().includes('Configuration'))
      .trigger('click')
    await flushPromises()

    const link = wrapper.find('.pool-sizing-link')
    expect(link.exists()).toBe(true)
    expect(link.text()).toContain('Sizing evidence → Runtime Insights')
    expect(JSON.parse(link.attributes('data-to'))).toEqual({
      path: '/runtime-insights',
      query: {theme: 'transactions', q: 'ordersDataSource', all: '1'}
    })
    wrapper.unmount()

    for (const unusable of [
      {id: 'runtime-insights', enabled: false, available: true},
      {id: 'runtime-insights', enabled: true, available: false},
      null
    ]) {
      wrapper = mountWithInsights(unusable)
      await flushPromises()
      expect(wrapper.find('[data-testid="pool-sizing-view-evidence"]').exists()).toBe(false)
      await wrapper
        .findAll('[role="tab"]')
        .find((tab) => tab.text().includes('Configuration'))
        .trigger('click')
      await flushPromises()
      expect(wrapper.find('.pool-sizing-link').exists()).toBe(false)
      wrapper.unmount()
    }
    wrapper = null
  })

  it('renders a horizontal pool pill strip with actionable signals only when multiple pools exist', async () => {
    const pools = [
      {
        beanName: 'ordersDataSource',
        poolName: 'HikariPool-Orders',
        implementation: 'HikariCP',
        jdbcUrl: 'jdbc:postgresql://localhost/orders',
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
        snapshot: {timestamp: 1, active: 10, idle: 0, total: 10, pending: 2}
      },
      {
        beanName: 'catalogDataSource',
        poolName: 'HikariPool-Catalog',
        implementation: 'HikariCP',
        jdbcUrl: 'jdbc:postgresql://localhost/catalog',
        username: '******',
        driverClassName: 'org.postgresql.Driver',
        minimumIdle: 4,
        maximumPoolSize: 12,
        connectionTimeoutMs: 30000,
        idleTimeoutMs: 600000,
        maxLifetimeMs: 1800000,
        validationTimeoutMs: 5000,
        keepaliveTimeMs: 0,
        readOnly: true,
        autoCommit: true,
        available: true,
        unavailableReason: null,
        snapshot: {timestamp: 1, active: 1, idle: 11, total: 12, pending: 0}
      },
      {
        beanName: 'billingDataSource',
        poolName: 'HikariPool-Billing',
        implementation: 'HikariCP',
        jdbcUrl: 'jdbc:postgresql://localhost/billing',
        username: '******',
        driverClassName: 'org.postgresql.Driver',
        minimumIdle: 2,
        maximumPoolSize: 8,
        connectionTimeoutMs: 15000,
        idleTimeoutMs: 600000,
        maxLifetimeMs: 1800000,
        validationTimeoutMs: 5000,
        keepaliveTimeMs: 0,
        readOnly: false,
        autoCommit: true,
        available: true,
        unavailableReason: null,
        snapshot: {timestamp: 1, active: 8, idle: 0, total: 8, pending: 3}
      }
    ]
    const fetchMock = vi.fn((url) => {
      const target = String(url)
      if (target.includes('/sizing')) {
        return Promise.resolve(
          jsonResponse({
            poolLibraryPresent: true,
            framework: 'spring-boot',
            runtimeInsightsAvailable: false,
            total: 3,
            pools: [
              {
                beanName: 'ordersDataSource',
                poolName: 'HikariPool-Orders',
                status: 'CANDIDATE_EXPERIMENT',
                currentMaximumPoolSize: 10,
                currentMinimumIdle: 4,
                connectionTimeoutMs: 30000,
                candidateMaximumPoolSize: 16,
                candidateRangeMin: 14,
                candidateRangeMax: 18,
                candidateIsLowerBound: false,
                headline: 'Candidate experiment: 16',
                explanation: 'Timeouts at 10.',
                observed: {
                  captureActive: true,
                  staleOrIncomplete: false,
                  completedCheckouts: 80,
                  inFlightCheckouts: 10,
                  poolTimeoutFailures: 3,
                  connectionErrors: 0,
                  unclassifiedFailures: 0,
                  peakActiveConnections: 10,
                  p99ActiveConnections: 10,
                  meanActiveConnections: 7.2,
                  peakQueuedWaiters: 4,
                  p99QueueWaitMs: 90,
                  maxTimeoutWaitMs: 30001,
                  nonSqlHoldPercent: 10,
                  outboundCallHoldPercent: 0,
                  maxConcurrentConnectionsPerRequest: 1
                },
                simulated: null,
                fitted: null,
                configuration: {
                  framework: 'spring-boot',
                  mappingVerified: true,
                  propertyKey: 'app.orders.hikari.maximum-pool-size',
                  snippet:
                    "# Spring Boot: Hikari datasource bean 'ordersDataSource'\napp.orders.hikari.maximum-pool-size=16",
                  mappingNote: 'Verified.',
                  reloadRequirement: 'Restart required.'
                },
                limitations: [],
                validationSteps: []
              },
              {
                beanName: 'catalogDataSource',
                poolName: 'HikariPool-Catalog',
                status: 'NO_CHANGE_SUPPORTED',
                currentMaximumPoolSize: 12,
                currentMinimumIdle: 4,
                connectionTimeoutMs: 30000,
                candidateMaximumPoolSize: null,
                candidateRangeMin: null,
                candidateRangeMax: null,
                candidateIsLowerBound: false,
                headline: 'No change supported',
                explanation: 'Healthy.',
                observed: null,
                simulated: null,
                fitted: null,
                configuration: null,
                limitations: [],
                validationSteps: []
              },
              {
                beanName: 'billingDataSource',
                poolName: 'HikariPool-Billing',
                status: 'SHORTEN_HOLD_TIME_FIRST',
                currentMaximumPoolSize: 8,
                currentMinimumIdle: 2,
                connectionTimeoutMs: 15000,
                candidateMaximumPoolSize: null,
                candidateRangeMin: null,
                candidateRangeMax: null,
                candidateIsLowerBound: false,
                headline: 'Shorten hold time',
                explanation: 'Outbound HTTP.',
                observed: null,
                simulated: null,
                fitted: null,
                configuration: null,
                limitations: [],
                validationSteps: []
              }
            ]
          })
        )
      }
      if (target.includes('/snapshot')) {
        return Promise.resolve(jsonResponse({timestamp: 2, active: 2, idle: 8, total: 10, pending: 0}))
      }
      return Promise.resolve(jsonResponse({poolLibraryPresent: true, total: 3, pools}))
    })
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mount(DatabaseConnectionPools, {
      attachTo: document.body,
      props: {panel: {id: 'database-connection-pools', enabled: true, available: true, unavailableReason: null}}
    })
    await flushPromises()

    const strip = wrapper.get('[data-testid="pool-selector-strip"]')
    expect(strip.attributes('role')).toBe('group')
    expect(strip.attributes('aria-label')).toBe('Connection pools')
    const pills = strip.findAll('button')
    expect(pills).toHaveLength(3)
    expect(pills[0].attributes('aria-pressed')).toBe('true')
    expect(pills[0].text()).toContain('max → 16')
    expect(pills[1].attributes('aria-pressed')).toBe('false')
    expect(pills[1].find('.pool-pill-signal').exists()).toBe(false)
    expect(pills[2].text()).toContain('hold time')

    // Both tabs resolve valid aria-controls / aria-labelledby targets and support ArrowRight keyboard switching.
    const tabs = wrapper.findAll('[role="tab"]')
    expect(tabs).toHaveLength(2)
    for (const tab of tabs) {
      const panelId = tab.attributes('aria-controls')
      const panelEl = document.getElementById(panelId)
      expect(panelEl).not.toBeNull()
      expect(panelEl.getAttribute('aria-labelledby')).toBe(tab.attributes('id'))
    }
    const sizingTab = tabs[0]
    const configTab = tabs[1]
    expect(sizingTab.text()).toContain('10 → 16')

    sizingTab.element.focus()
    await sizingTab.trigger('keydown', {key: 'ArrowRight'})
    await flushPromises()
    expect(configTab.attributes('aria-selected')).toBe('true')
    expect(document.activeElement).toBe(configTab.element)

    await configTab.trigger('keydown', {key: 'ArrowLeft'})
    await flushPromises()
    expect(sizingTab.attributes('aria-selected')).toBe('true')

    await pills[2].trigger('click')
    await flushPromises()
    expect(pills[2].attributes('aria-pressed')).toBe('true')
    expect(wrapper.get('[data-testid="pool-sizing-status"]').text()).toBe('Shorten hold time first')
    expect(sizingTab.text()).toContain('Hold time')

    // Refreshing from 3 pools down to 1 pool while a pill is focused hides the strip, falls back to the surviving
    // pool, and moves focus cleanly to the active tab rather than dropping focus to <body>.
    pills[2].element.focus()
    expect(document.activeElement).toBe(pills[2].element)
    pools.splice(1, 2)
    wrapper.findComponent(PanelHeader).vm.$emit('refresh')
    await flushPromises()
    expect(wrapper.find('[data-testid="pool-selector-strip"]').exists()).toBe(false)
    expect(document.activeElement).toBe(sizingTab.element)
  })

  it('announces unavailable pills once and ignores stale in-flight snapshots when switching pools', async () => {
    let primarySnapshotCalls = 0
    let resolveDelayedSnapshot
    const delayedSnapshotPromise = new Promise((resolve) => {
      resolveDelayedSnapshot = resolve
    })
    const pools = [
      {
        beanName: 'primaryDs',
        poolName: 'PrimaryPool',
        implementation: 'HikariCP',
        jdbcUrl: 'jdbc:postgresql://localhost/a',
        username: '******',
        driverClassName: 'org.postgresql.Driver',
        minimumIdle: 2,
        maximumPoolSize: 10,
        connectionTimeoutMs: 5000,
        idleTimeoutMs: 600000,
        maxLifetimeMs: 1800000,
        validationTimeoutMs: 5000,
        keepaliveTimeMs: 0,
        readOnly: false,
        autoCommit: true,
        available: true,
        unavailableReason: null,
        snapshot: null
      },
      {
        beanName: 'offlineDs',
        poolName: 'OfflinePool',
        implementation: 'HikariCP',
        jdbcUrl: 'jdbc:postgresql://localhost/b',
        username: '******',
        driverClassName: 'org.postgresql.Driver',
        minimumIdle: 2,
        maximumPoolSize: 8,
        connectionTimeoutMs: 5000,
        idleTimeoutMs: 600000,
        maxLifetimeMs: 1800000,
        validationTimeoutMs: 5000,
        keepaliveTimeMs: 0,
        readOnly: false,
        autoCommit: true,
        available: false,
        unavailableReason: 'Pool closed',
        snapshot: null
      }
    ]
    const fetchMock = vi.fn((url) => {
      const target = String(url)
      if (target.includes('/PrimaryPool/snapshot')) {
        primarySnapshotCalls += 1
        if (primarySnapshotCalls === 1) {
          return Promise.resolve(jsonResponse({timestamp: 1, active: 2, idle: 8, total: 10, pending: 0}))
        }
        return delayedSnapshotPromise
      }
      if (target.includes('/sizing')) {
        return Promise.resolve(
          jsonResponse({
            poolLibraryPresent: true,
            framework: 'spring-boot',
            runtimeInsightsAvailable: false,
            total: 0,
            pools: []
          })
        )
      }
      return Promise.resolve(jsonResponse({poolLibraryPresent: true, total: 2, pools}))
    })
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mount(DatabaseConnectionPools, {
      props: {panel: {id: 'database-connection-pools', enabled: true, available: true, unavailableReason: null}}
    })
    await flushPromises()

    const pills = wrapper.get('[data-testid="pool-selector-strip"]').findAll('button')
    // Unavailable pill renders "unavailable" once (no duplicate visually-hidden "unavailable").
    expect(pills[1].text().match(/unavailable/g)).toHaveLength(1)

    await pills[1].trigger('click')
    await flushPromises()
    await pills[0].trigger('click')
    await pills[1].trigger('click')
    await flushPromises()

    // Resolve stale PrimaryPool snapshot after switching back to OfflinePool -> must be ignored.
    resolveDelayedSnapshot(jsonResponse({timestamp: 99, active: 9, idle: 1, total: 10, pending: 5}))
    await flushPromises()
    expect(wrapper.text()).toContain('This pool is not reporting live metrics: Pool closed')
    expect(wrapper.text()).not.toContain('Active: 9')
  })

  it('refreshes sizing guidance on each 10s auto-refresh tick and manual Refresh', async () => {
    const pool = {
      beanName: 'dataSource',
      poolName: 'HikariPool-1',
      implementation: 'HikariCP',
      jdbcUrl: 'jdbc:postgresql://localhost/app',
      username: '******',
      driverClassName: 'org.postgresql.Driver',
      minimumIdle: 5,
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
      snapshot: {timestamp: 1, active: 1, idle: 4, total: 5, pending: 0}
    }
    let sizingCalls = 0
    const fetchMock = vi.fn((url) => {
      const target = String(url)
      if (target.includes('/sizing')) {
        sizingCalls += 1
        return Promise.resolve(
          jsonResponse({
            poolLibraryPresent: true,
            framework: 'spring-boot',
            runtimeInsightsAvailable: false,
            total: 1,
            pools: [
              {
                beanName: 'dataSource',
                poolName: 'HikariPool-1',
                status: 'NO_CHANGE_SUPPORTED',
                currentMaximumPoolSize: 10,
                currentMinimumIdle: 5,
                connectionTimeoutMs: 30000,
                candidateMaximumPoolSize: null,
                candidateRangeMin: null,
                candidateRangeMax: null,
                candidateIsLowerBound: false,
                headline: 'Current maximum: 10 · No pool-size change is supported.',
                explanation: 'No timeouts observed.',
                observed: {
                  captureActive: true,
                  staleOrIncomplete: false,
                  completedCheckouts: 40,
                  inFlightCheckouts: 0,
                  poolTimeoutFailures: 0,
                  connectionErrors: 0,
                  unclassifiedFailures: 0,
                  peakActiveConnections: 3,
                  p99ActiveConnections: 2,
                  meanActiveConnections: 1.2,
                  peakQueuedWaiters: 0,
                  p99QueueWaitMs: 0,
                  maxTimeoutWaitMs: null,
                  nonSqlHoldPercent: 5,
                  outboundCallHoldPercent: 0,
                  maxConcurrentConnectionsPerRequest: 1
                },
                simulated: null,
                fitted: null,
                configuration: {
                  framework: 'spring-boot',
                  mappingVerified: true,
                  propertyKey: 'spring.datasource.hikari.maximum-pool-size',
                  snippet: null,
                  mappingNote: 'Verified.',
                  reloadRequirement: 'Restart required.'
                },
                limitations: [],
                validationSteps: []
              }
            ]
          })
        )
      }
      if (target.includes('/snapshot')) {
        return Promise.resolve(jsonResponse({timestamp: 2, active: 1, idle: 4, total: 5, pending: 0}))
      }
      return Promise.resolve(jsonResponse({poolLibraryPresent: true, total: 1, pools: [pool]}))
    })
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mount(DatabaseConnectionPools, {
      props: {panel: {id: 'database-connection-pools', enabled: true, available: true, unavailableReason: null}}
    })
    await flushPromises()
    expect(sizingCalls).toBe(1)

    await vi.advanceTimersByTimeAsync(10_000)
    await flushPromises()
    expect(sizingCalls).toBe(2)

    wrapper.findComponent(PanelHeader).vm.$emit('refresh')
    await flushPromises()
    expect(sizingCalls).toBe(3)
  })
})
