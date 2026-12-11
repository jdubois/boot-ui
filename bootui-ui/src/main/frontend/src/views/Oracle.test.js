import {flushPromises, mount} from '@vue/test-utils'
import {afterEach, describe, expect, it, vi} from 'vitest'
import {ref} from 'vue'
import {
  oracleDataSource,
  oracleReport
} from '../../../../../../bootui-spring-sample-app/e2e/scenarios/oracle-fixture.js'
import Oracle from './Oracle.vue'

function jsonResponse(body, status = 200) {
  return {
    ok: status >= 200 && status < 300,
    status,
    statusText: status === 409 ? 'Conflict' : 'OK',
    headers: {get: (name) => (name?.toLowerCase() === 'content-type' ? 'application/json' : null)},
    json: async () => body,
    text: async () => JSON.stringify(body)
  }
}

const wrappers = []

async function mountOracle(
  initialBody = oracleReport({
    status: 'NOT_READ',
    dataSourcesRead: 0,
    dataSources: [],
    readAt: null,
    readStartedAt: null
  }),
  {panel = {id: 'oracle', title: 'Oracle', available: true, enabled: true, readOnly: false}, onPost = null} = {}
) {
  document.cookie = 'XSRF-TOKEN=test'
  const fetchMock = vi.fn(async (url, options = {}) => {
    if (options.method === 'POST') {
      return onPost ? onPost(url, options) : jsonResponse(oracleReport())
    }
    return jsonResponse(initialBody)
  })
  vi.stubGlobal('fetch', fetchMock)
  const wrapper = mount(Oracle, {
    attachTo: document.body,
    props: {panel}
  })
  wrappers.push(wrapper)
  await flushPromises()
  return {wrapper, fetchMock}
}

afterEach(() => {
  wrappers.splice(0).forEach((wrapper) => wrapper.unmount())
  document.cookie = 'XSRF-TOKEN=; Max-Age=0'
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('Oracle operational panel', () => {
  it('loads only the cached report on mount and never triggers an active read automatically', async () => {
    const {wrapper, fetchMock} = await mountOracle()
    expect(fetchMock).toHaveBeenCalledExactlyOnceWith('api/oracle', {})
    expect(wrapper.text()).toContain('No Oracle data yet')
    expect(wrapper.text()).toContain('DBA_HIST_*')
    expect(wrapper.text()).toContain('V$ACTIVE_SESSION_HISTORY')
  })

  it('respects unavailable, disabled, and read-only panel states without contacting the server on disabled', async () => {
    const {wrapper: unavailable, fetchMock: unavailableFetch} = await mountOracle(null, {
      panel: {
        id: 'oracle',
        available: false,
        enabled: true,
        unavailableReason: 'No Oracle JDBC datasource is configured.'
      }
    })
    expect(unavailableFetch).not.toHaveBeenCalled()
    expect(unavailable.text()).toContain('No Oracle JDBC datasource is configured.')
    expect(unavailable.get('button[aria-label="Run Oracle read"]').attributes('disabled')).toBeDefined()

    const {wrapper: disabled, fetchMock: disabledFetch} = await mountOracle(null, {
      panel: {id: 'oracle', available: true, enabled: false}
    })
    expect(disabledFetch).not.toHaveBeenCalled()
    expect(disabled.text()).toContain('bootui.panels.oracle.enabled=false')
    expect(disabled.get('button[aria-label="Run Oracle read"]').attributes('disabled')).toBeDefined()

    const {wrapper: readOnlyView} = await mountOracle(oracleReport(), {
      panel: {
        id: 'oracle',
        available: true,
        enabled: true,
        readOnly: true,
        readOnlyReason: 'Oracle reads are disabled by read-only mode.'
      }
    })
    expect(readOnlyView.get('button[aria-label="Run Oracle read"]').attributes('disabled')).toBeDefined()
    expect(readOnlyView.text()).toContain('Oracle reads are disabled by read-only mode.')
  })

  it('triggers POST api/oracle/read on explicit click and renders all seven operational tabs and insights', async () => {
    const {wrapper, fetchMock} = await mountOracle()
    await wrapper.get('button[aria-label="Run Oracle read"]').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(fetchMock.mock.calls[1][0]).toBe('api/oracle/read')
    expect(fetchMock.mock.calls[1][1]).toMatchObject({method: 'POST'})

    expect(wrapper.text()).toContain('FREEPDB1')
    expect(wrapper.text()).toContain('BOOTUI_SHOP')
    expect(wrapper.text()).toContain('DB time')
    expect(wrapper.text()).toContain('4,892,104')
    expect(wrapper.text()).toContain('(+18,420 blocks)')

    // Default tab is Sessions, blocking and cursors with cohort strip and contending enqueue locks
    expect(wrapper.text()).toContain('Retained cohort:')
    expect(wrapper.text()).toContain('BootUI probe SID 142')
    expect(wrapper.text()).toContain('Contending enqueue locks (TX / TM)')
    expect(wrapper.text()).toContain('enq: TX - row lock contention')

    // Switch to Statement ranking and verify exact 64-bit Force signature and rows/fetch
    const tabs = wrapper.findAll('[role="tab"]')
    expect(tabs).toHaveLength(7)
    await tabs[1].trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('18,446,744,073,709,551,610')
    expect(wrapper.text()).toContain('10.0')

    // Switch to Tablespaces, undo and temp and verify V$UNDOSTAT ORA-01555 table
    await tabs[5].trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('USERS')
    expect(wrapper.text()).toContain('Recent 10-minute undo intervals (V$UNDOSTAT)')
    expect(wrapper.text()).toContain('ORA-01555 count')
  })

  it('disables the read control for a disabled report', async () => {
    const {wrapper, fetchMock} = await mountOracle(
      oracleReport({status: 'DISABLED', message: 'No Oracle datasource was detected.', dataSources: []})
    )

    expect(wrapper.text()).toContain('No Oracle datasource was detected.')
    const button = wrapper.get('button[aria-label="Run Oracle read"]')
    expect(button.attributes('disabled')).toBeDefined()
    await button.trigger('click')
    expect(fetchMock).toHaveBeenCalledExactlyOnceWith('api/oracle', {})
  })

  it('preserves the previous report when a duplicate read returns HTTP 409 Conflict', async () => {
    const {wrapper} = await mountOracle(oracleReport(), {
      onPost: () =>
        jsonResponse(
          {
            error: 'BootUI action already in progress',
            operation: 'oracle.read',
            activeOperation: 'oracle.read',
            message: "Operation 'oracle.read' cannot start while 'oracle.read' is in progress."
          },
          409
        )
    })

    await wrapper.get('button[aria-label="Run Oracle read"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[role="status"]').text()).toContain('oracle.read')
    expect(wrapper.text()).toContain('The last completed report is still shown below')
    expect(wrapper.text()).toContain('FREEPDB1')
  })

  it('shows row-cap truncation as Limited results and surfaces copyable least-privilege grant hints on skipped tabs', async () => {
    const cappedSource = oracleDataSource({truncated: true})
    cappedSource.sections = cappedSource.sections.map((s) =>
      s.id === 'statements' ? {...s, truncated: true, rowCount: 100} : s
    )
    const {wrapper: limitedWrapper} = await mountOracle(
      oracleReport({
        status: 'PARTIAL',
        truncated: true,
        dataSources: [cappedSource],
        limitations: ['orders: Statements retained 100 rows; additional rows were omitted by BootUI caps.']
      })
    )
    expect(limitedWrapper.text()).toContain('Limited results')

    const tier1Source = oracleDataSource({status: 'PARTIAL', sessionUser: 'APP_RUNTIME', schemaName: 'BOOTUI_SHOP'})
    tier1Source.sections = tier1Source.sections.map((s) =>
      s.id === 'sessions'
        ? {
            ...s,
            status: 'SKIPPED',
            reason: 'Object SYS.V_$SESSION is missing or inaccessible to the connected account.',
            hint: 'Least-privilege option: ask a DBA for GRANT READ ON SYS.V_$SESSION TO <app_user>.'
          }
        : s
    )
    const {wrapper: tier1Wrapper} = await mountOracle(oracleReport({status: 'PARTIAL', dataSources: [tier1Source]}))
    expect(tier1Wrapper.text()).toContain('Login: APP_RUNTIME')
    expect(tier1Wrapper.text()).toContain('Copy grant guidance')
  })
})
