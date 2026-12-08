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

    const libraryRow = wrapper.findAll('tr').find((row) => row.find('th').text() === 'Pool library')
    expect(libraryRow.find('td').text()).toBe('Agroal')
    expect(wrapper.find('.list-group-item .small').text()).toBe('Agroal')
    const text = wrapper.text().replace(/\s+/g, ' ')
    expect(text).toContain('validation —')
    expect(text).toContain('max lifetime disabled · keepalive —')
    expect(text).toContain('read-only — · auto-commit yes')
    expect(wrapper.find('.badge.text-bg-info').exists()).toBe(false)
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
    const fetchMock = vi
      .fn()
      .mockImplementation(() => Promise.resolve(jsonResponse({poolLibraryPresent: true, total: 1, pools: [pool]})))
    vi.stubGlobal('fetch', fetchMock)

    const mountWithInsights = (insightsEntry) =>
      mount(DatabaseConnectionPools, {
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
              template: '<a :data-to="JSON.stringify(to)"><slot /></a>'
            }
          }
        }
      })

    wrapper = mountWithInsights({id: 'runtime-insights', enabled: true, available: true})
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(1)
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
      expect(wrapper.find('.pool-sizing-link').exists()).toBe(false)
      wrapper.unmount()
    }
    wrapper = null
  })
})
