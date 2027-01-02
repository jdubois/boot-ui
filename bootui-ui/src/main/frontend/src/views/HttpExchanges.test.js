import {flushPromises, mount} from '@vue/test-utils'
import {afterEach, describe, expect, it, vi} from 'vitest'

import HttpExchanges from './HttpExchanges.vue'
import AutoRefreshToggle from './components/AutoRefreshToggle.vue'

import {reactive, ref} from 'vue'

const routeState = reactive({query: {}})
const router = {replace: vi.fn(({query}) => Promise.resolve((routeState.query = query)))}
vi.mock('vue-router', () => ({useRoute: () => routeState, useRouter: () => router}))

const RouterLinkStub = {
  props: ['to'],
  template: '<a class="router-link-stub" :data-to="JSON.stringify(to)"><slot /></a>'
}

const mounted = []

function mountExchanges(options = {}) {
  const wrapper = mount(HttpExchanges, {
    ...options,
    global: {
      ...options.global,
      stubs: {
        RouterLink: RouterLinkStub,
        ...(options.global?.stubs || {})
      }
    }
  })
  mounted.push(wrapper)
  return wrapper
}

function jsonResponse(body, ok = true, status = 200) {
  return {ok, status, json: () => Promise.resolve(body)}
}

function report(overrides = {}) {
  return {
    total: 1,
    recorded: 2,
    hiddenSelf: 1,
    unavailableReason: null,
    retention: {
      applicationManaged: false,
      capacity: 200,
      reservedCapacity: 50,
      retained: 2,
      reserved: 1,
      evicted: 0,
      slowThresholdMillis: 1000
    },
    page: {total: 1, matched: 1, offset: 0, limit: 200, returned: 1, hasMore: false},
    exchanges: [
      {
        id: 'exchange-1',
        timestamp: '2026-06-03T09:15:00Z',
        method: 'POST',
        path: '/api/orders',
        query: 'token=******&page=1',
        uri: 'http://localhost/api/orders?token=******&page=1',
        status: 201,
        statusFamily: '2xx',
        durationMs: 37,
        responseSizeBytes: 42,
        remoteAddress: '127.0.0.1',
        principal: null,
        sessionId: null,
        requestId: '505bf7c17a1c95cf',
        traceId: '4bf92f3577b34da6a3ce929d0e0e4736',
        requestHeaders: [
          {name: 'Accept', values: ['application/json'], masked: false},
          {name: 'Authorization', values: ['******'], masked: true}
        ],
        responseHeaders: [{name: 'Content-Length', values: ['42'], masked: false}]
      }
    ],
    ...overrides
  }
}

describe('HTTP Exchanges', () => {
  afterEach(() => {
    vi.unstubAllGlobals()
    vi.useRealTimers()
    // The route is shared and reactive, so a component left mounted would react to the next test's links.
    mounted.splice(0).forEach((wrapper) => wrapper.unmount())
    routeState.query = {}
    router.replace.mockClear()
  })

  it('shows servlet mappings without offering replay or a request profile on plain Java', async () => {
    const data = report()
    Object.assign(data.exchanges[0], {path: '/orders/*', uri: '/orders/*', query: null})
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(data)))
    const wrapper = mountExchanges({global: {provide: {panels: ref({platform: 'standalone'})}}})
    await flushPromises()
    expect(wrapper.text()).toContain('Servlet mapping')
    expect(wrapper.text()).toContain('/orders/*')
    expect(wrapper.text()).not.toContain('X-BootUI-Request-Id')
    expect(wrapper.find('.http-exchanges-profile-link').exists()).toBe(false)
    expect(wrapper.find('.http-exchanges-detail-toggle').exists()).toBe(false)
  })

  it('renders recorded exchanges with masked details and auto-refresh controls', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(report())))

    const wrapper = mountExchanges()
    await flushPromises()

    expect(fetch).toHaveBeenCalledWith(
      'api/http-exchanges?offset=0&limit=200',
      expect.objectContaining({signal: expect.any(AbortSignal)})
    )
    expect(wrapper.text()).toContain('HTTP Exchanges')
    expect(wrapper.text()).toContain('/api/orders?token=******&page=1')
    expect(wrapper.text()).toContain('201')
    expect(wrapper.text()).toContain('37 ms')
    expect(wrapper.text()).toContain('42 B')
    expect(wrapper.get('.capture-retention').text()).toContain('keeping 2 of 200 exchanges')
    expect(wrapper.text()).toContain('4bf92f3577b34da6a3ce929d0e0e4736')
    expect(wrapper.text()).not.toContain('Authorization')
    expect(wrapper.text()).not.toContain('BootUI self-request')
    expect(wrapper.findComponent(AutoRefreshToggle).exists()).toBe(true)
    expect(wrapper.find('button[title="Refresh"]').exists()).toBe(true)

    const detailsButton = wrapper.find('.http-exchanges-detail-toggle')
    expect(detailsButton.text()).toContain('View details')
    expect(detailsButton.attributes('aria-expanded')).toBe('false')
    expect(wrapper.find('.http-exchanges-detail').exists()).toBe(false)

    await detailsButton.trigger('click')

    expect(wrapper.find('.http-exchanges-detail-toggle').text()).toContain('Hide details')
    expect(wrapper.find('.http-exchanges-detail-toggle').attributes('aria-expanded')).toBe('true')
    expect(wrapper.find('.http-exchanges-detail').exists()).toBe(true)
    expect(wrapper.find('.http-exchanges-request-id-tip').text()).toContain('X-BootUI-Request-Id')
    expect(wrapper.text()).toContain('505bf7c17a1c95cf')
    expect(wrapper.text()).toContain('Authorization')
    expect(wrapper.text()).toContain('******')
  })

  it('sends method and status filters to the server', async () => {
    vi.useFakeTimers()
    const fetchMock = vi
      .fn()
      .mockResolvedValue(jsonResponse(report({exchanges: [], total: 0, recorded: 0, hiddenSelf: 0})))
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = mountExchanges()
    await flushPromises()

    await wrapper.find('select').setValue('POST')
    await wrapper.findAll('select')[1].setValue('4xx')
    await vi.advanceTimersByTimeAsync(300)
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      'api/http-exchanges?method=POST&statusClass=4xx&offset=0&limit=200',
      expect.objectContaining({signal: expect.any(AbortSignal)})
    )
  })

  async function openDetails(overrides) {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(report(overrides))))
    const wrapper = mountExchanges()
    await flushPromises()
    await wrapper.find('.http-exchanges-detail-toggle').trigger('click')
    return wrapper
  }

  it('copies a safe cURL template without secrets, values, or a request', async () => {
    const writeText = vi.fn().mockResolvedValue()
    Object.assign(navigator, {clipboard: {writeText}})

    const wrapper = await openDetails()
    const copyButton = wrapper.find('.http-exchanges-curl-copy')
    expect(copyButton.attributes('aria-disabled')).toBeUndefined()
    expect(copyButton.text()).toContain('Copy as cURL')

    const probeLink = wrapper.find('.http-exchanges-probe-link')
    expect(probeLink.exists()).toBe(true)
    expect(probeLink.text()).toContain('Open in HTTP Probe')
    expect(JSON.parse(probeLink.attributes('data-to'))).toEqual({
      path: '/http-probe',
      query: {
        method: 'POST',
        path: '/api/orders?token=VALUE&page=VALUE',
        accept: 'application/json',
        source: 'http-exchanges'
      }
    })

    await copyButton.trigger('click')
    await flushPromises()

    expect(writeText).toHaveBeenCalledTimes(1)
    const command = writeText.mock.calls[0][0]
    expect(command).toBe(
      [
        "curl --globoff -X 'POST' 'http://localhost/api/orders?token=VALUE&page=VALUE' \\",
        "  -H 'Accept: application/json'"
      ].join('\n')
    )
    expect(command).not.toContain('Authorization')
    expect(command).not.toContain('******')
    // Only the initial list and route loads happened: copying never calls the backend.
    expect(fetch).toHaveBeenCalledTimes(2)

    expect(wrapper.find('.http-exchanges-curl-copy').text()).toContain('Copied')
    expect(wrapper.find('.http-exchanges-curl-command').text()).toBe(command)
    const status = wrapper.find('.http-exchanges-copy-status')
    expect(status.text()).toContain('cURL template copied')
    // The announcement never repeats a recorded query value.
    expect(status.text()).not.toContain('token')
    expect(status.attributes('role')).toBe('status')
  })

  it('explains the omitted body, query values, and headers', async () => {
    const wrapper = await openDetails()
    const notes = wrapper.find('.http-exchanges-curl-notes').text()

    expect(notes).toContain('BootUI never captures request bodies')
    expect(notes).toContain('2 query parameter names are kept')
    expect(notes).toContain('1 request header was omitted')
    expect(notes).toContain('add your own --data')
    expect(wrapper.find('.http-exchanges-curl-unavailable').exists()).toBe(false)
  })

  it('hides Open in HTTP Probe when the http-probe panel is read-only', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(report())))
    const wrapper = mountExchanges({
      global: {
        provide: {
          panels: {
            value: {
              panels: [{id: 'http-probe', enabled: true, available: true, readOnly: true}]
            }
          }
        }
      }
    })
    await flushPromises()
    await wrapper.find('.http-exchanges-detail-toggle').trigger('click')
    expect(wrapper.find('.http-exchanges-probe-link').exists()).toBe(false)
  })

  it('surfaces a clipboard denial instead of pretending the copy worked', async () => {
    Object.assign(navigator, {clipboard: {writeText: vi.fn().mockRejectedValue(new Error('denied'))}})

    const wrapper = await openDetails()
    await wrapper.find('.http-exchanges-curl-copy').trigger('click')
    await flushPromises()

    const alert = wrapper.find('.http-exchanges-curl [role="alert"]')
    expect(alert.exists()).toBe(true)
    expect(alert.text()).toContain('blocked clipboard access')
    // The fallback tells the user to copy the command manually, so it must be on screen.
    expect(wrapper.find('.http-exchanges-curl-command').text()).toContain('curl --globoff')
    expect(wrapper.find('.http-exchanges-curl-copy').text()).toContain('Copy as cURL')
    expect(wrapper.find('.http-exchanges-copy-status').text()).toBe('')

    // Collapsing the row clears the stale failure so reopening it does not show an old alert.
    await wrapper.find('.http-exchanges-detail-toggle').trigger('click')
    await wrapper.find('.http-exchanges-detail-toggle').trigger('click')
    expect(wrapper.find('.http-exchanges-curl [role="alert"]').exists()).toBe(false)
  })

  it('deactivates the action with a clear, announced reason when the request URL was not recorded', async () => {
    const writeText = vi.fn().mockResolvedValue()
    Object.assign(navigator, {clipboard: {writeText}})

    const wrapper = await openDetails({
      exchanges: [{...report().exchanges[0], uri: null, query: null}]
    })

    const copyButton = wrapper.find('.http-exchanges-curl-copy')
    // aria-disabled keeps the control focusable so assistive technology can reach its reason.
    expect(copyButton.attributes('aria-disabled')).toBe('true')
    expect(copyButton.attributes('disabled')).toBeUndefined()
    const reason = wrapper.find('.http-exchanges-curl-unavailable')
    expect(copyButton.attributes('aria-describedby')).toBe(reason.attributes('id'))
    expect(reason.text()).toContain('no recorded absolute http(s) request URL')
    expect(wrapper.find('.http-exchanges-curl-notes').exists()).toBe(false)
    expect(wrapper.find('.http-exchanges-curl-command').exists()).toBe(false)

    // Clicking it copies nothing and announces why rather than failing silently.
    await copyButton.trigger('click')
    await flushPromises()
    expect(writeText).not.toHaveBeenCalled()
    expect(wrapper.find('.http-exchanges-curl [role="alert"]').exists()).toBe(false)
    expect(wrapper.find('.http-exchanges-copy-status').text()).toContain('no recorded absolute http(s) request URL')
  })

  describe('route rankings', () => {
    function route(overrides = {}) {
      return {
        id: 'GET /api/orders/{id}',
        method: 'GET',
        route: '/api/orders/{id}',
        routeSource: 'FRAMEWORK_TEMPLATE',
        requests: 12,
        status2xx: 10,
        status3xx: 0,
        status4xx: 1,
        status5xx: 1,
        statusOther: 0,
        errorCount: 2,
        timedRequests: 11,
        totalDurationMs: 440,
        avgDurationMs: 40,
        p50DurationMs: 30,
        p95DurationMs: 120,
        p99DurationMs: 150,
        maxDurationMs: 150,
        shareOfRetainedTimePercent: 88,
        topFor: ['REQUESTS', 'TOTAL_DURATION', 'P95_DURATION', 'MAX_DURATION', 'ERROR_COUNT'],
        ...overrides
      }
    }

    function routesReport(overrides = {}) {
      return {
        available: true,
        unavailableReason: null,
        window: {
          retainedExchanges: 16,
          bufferSize: 200,
          evicted: null,
          hiddenSelfExchanges: 2,
          summarizedExchanges: 14,
          timedExchanges: 13,
          oldestTimestamp: 1780000000000,
          newestTimestamp: 1780000060000,
          totalDurationMs: 500
        },
        routes: [
          route(),
          route({
            id: 'GET /api/items/{value}',
            route: '/api/items/{value}',
            routeSource: 'MASKED_PATH',
            requests: 2,
            status2xx: 2,
            status4xx: 0,
            status5xx: 0,
            errorCount: 0,
            timedRequests: 2,
            totalDurationMs: 60,
            p95DurationMs: 900,
            maxDurationMs: 900,
            shareOfRetainedTimePercent: 12,
            topFor: ['REQUESTS', 'TOTAL_DURATION', 'P95_DURATION', 'MAX_DURATION']
          })
        ],
        topPerCriterion: 25,
        routesTruncated: false,
        distinctRoutes: 2,
        notes: ['Every figure covers only the 14 retained, visible exchanges.'],
        ...overrides
      }
    }

    it('explains the mapping in a plain Java route drawer without promising headers', async () => {
      stubFetch(routesReport({routes: [route()]}))
      const wrapper = mountExchanges({global: {provide: {panels: ref({platform: 'standalone'})}}})
      await flushPromises()
      expect(wrapper.get('.http-routes-source').text()).toBe('servlet mapping')
      await wrapper.get('.http-routes-exchanges-link').trigger('click')
      await flushPromises()
      expect(wrapper.get('.http-route-drawer-title').text()).not.toContain('headers')
    })

    function stubFetch(routes = routesReport(), exchanges = report()) {
      const fetchMock = vi.fn((url) =>
        Promise.resolve(jsonResponse(String(url).startsWith('api/http-exchanges/routes') ? routes : exchanges))
      )
      vi.stubGlobal('fetch', fetchMock)
      return fetchMock
    }

    it('ranks routes over the stated window and labels how each route was resolved', async () => {
      stubFetch()
      const wrapper = mountExchanges()
      await flushPromises()

      expect(fetch).toHaveBeenCalledWith('api/http-exchanges/routes', expect.anything())
      const windowText = wrapper.find('.http-routes-window').text()
      expect(windowText).toContain('14 retained exchanges')
      expect(windowText).toContain('ranked ')
      expect(windowText).toContain('buffer 200')
      expect(windowText).toContain('evictions not reported')
      expect(windowText).toContain('2 BootUI exchanges hidden')

      const rows = wrapper.findAll('.http-routes-table tbody tr')
      expect(rows.map((row) => row.attributes('data-route-id'))).toEqual([
        'GET /api/orders/{id}',
        'GET /api/items/{value}'
      ])
      expect(rows[0].text()).toContain('template')
      expect(rows[0].text()).toContain('11 timed')
      expect(rows[0].text()).toContain('40.0 ms')
      expect(rows[0].text()).toContain('88.0%')
      expect(rows[1].text()).toContain('masked path')
      expect(wrapper.find('.http-routes-notes').text()).toContain('14 retained, visible exchanges')

      await wrapper.find('#http-routes-metric').setValue('p95DurationMs')
      expect(wrapper.findAll('.http-routes-table tbody tr').map((row) => row.attributes('data-route-id'))).toEqual([
        'GET /api/items/{value}',
        'GET /api/orders/{id}'
      ])

      await wrapper.find('#http-routes-metric').setValue('errorCount')
      expect(wrapper.findAll('.http-routes-table tbody tr').map((row) => row.attributes('data-route-id'))).toEqual([
        'GET /api/orders/{id}'
      ])
    })

    it('states how many routes a bounded ranking leaves out', async () => {
      stubFetch(
        routesReport({
          routes: [route(), route({id: 'GET /b', route: '/b', topFor: ['P95_DURATION']})],
          topPerCriterion: 1,
          routesTruncated: true,
          distinctRoutes: 40
        })
      )
      const wrapper = mountExchanges()
      await flushPromises()

      expect(wrapper.findAll('.http-routes-table tbody tr')).toHaveLength(1)
      expect(wrapper.find('.http-routes-truncation').text()).toContain('Showing the top 1 of 40 retained routes')
      expect(wrapper.find('.http-routes-truncation').text()).toContain('39 more routes are not shown')
    })

    it('says a criterion list is capped even when every route is in the union through another criterion', async () => {
      stubFetch(
        routesReport({
          routes: [
            route({id: 'GET /a', route: '/a', topFor: ['REQUESTS', 'P95_DURATION']}),
            route({id: 'GET /b', route: '/b', topFor: ['P95_DURATION']})
          ],
          topPerCriterion: 1,
          routesTruncated: false,
          distinctRoutes: 2
        })
      )
      const wrapper = mountExchanges()
      await flushPromises()

      expect(wrapper.find('.http-routes-truncation').text()).toContain('Showing the top 1 of 2 retained routes')
      expect(wrapper.find('.http-routes-truncation').text()).not.toContain('record no')
    })

    it('never lets an older ranking response replace a newer pinned one', async () => {
      const pending = []
      vi.stubGlobal(
        'fetch',
        vi.fn((url) => {
          if (!String(url).startsWith('api/http-exchanges/routes')) return Promise.resolve(jsonResponse(report()))
          return new Promise((resolve) => pending.push({url: String(url), resolve}))
        })
      )
      const wrapper = mountExchanges()
      await flushPromises()
      expect(pending).toHaveLength(1)

      routeState.query = {route: 'GET /rare'}
      await flushPromises()
      expect(pending).toHaveLength(2)
      expect(pending[1].url).toContain('route=GET%20%2Frare')

      pending[1].resolve(
        jsonResponse(routesReport({routes: [route(), route({id: 'GET /rare', route: '/rare', topFor: []})]}))
      )
      await flushPromises()
      pending[0].resolve(jsonResponse(routesReport()))
      await flushPromises()

      expect(wrapper.find('.http-routes-table tbody tr[data-route-id="GET /rare"]').exists()).toBe(true)
      expect(wrapper.find('.http-routes-linked-hidden').exists()).toBe(false)
    })

    it('counts the pinned row as shown and states omissions when nothing scores', async () => {
      routeState.query = {route: 'GET /rare'}
      stubFetch(
        routesReport({
          routes: [route(), route({id: 'GET /rare', route: '/rare', topFor: []})],
          topPerCriterion: 1,
          routesTruncated: true,
          distinctRoutes: 30
        })
      )
      const wrapper = mountExchanges()
      await flushPromises()

      expect(wrapper.find('.http-routes-truncation').text()).toContain('28 more routes are not shown')

      await wrapper.find('#http-routes-metric').setValue('errorCount')
      stubFetch(
        routesReport({
          routes: [route({errorCount: 0, status4xx: 0, status5xx: 0, topFor: ['REQUESTS']})],
          topPerCriterion: 1,
          routesTruncated: true,
          distinctRoutes: 40
        })
      )
      await wrapper.find('button[title="Refresh"]').trigger('click')
      await flushPromises()

      expect(wrapper.find('.http-routes-truncation').text()).toContain('Showing 1 of 40 retained routes')
      expect(wrapper.find('.http-routes-truncation').text()).toContain('39 more routes are not shown')
    })

    it('keeps the chosen ranking in the URL so a drill-down never snaps it back', async () => {
      routeState.query = {route: 'GET /api/orders/{id}', rank: 'maxDurationMs'}
      stubFetch()
      const wrapper = mountExchanges()
      await flushPromises()
      expect(wrapper.find('#http-routes-metric').element.value).toBe('maxDurationMs')

      await wrapper.find('#http-routes-metric').setValue('errorCount')
      await flushPromises()

      expect(router.replace).toHaveBeenLastCalledWith({query: {route: 'GET /api/orders/{id}', rank: 'errorCount'}})
      expect(wrapper.find('#http-routes-metric').element.value).toBe('errorCount')
    })

    it('says a route that scores zero is not ranked rather than cut off', async () => {
      stubFetch()
      const wrapper = mountExchanges()
      await flushPromises()

      await wrapper.find('#http-routes-metric').setValue('errorCount')
      expect(wrapper.findAll('.http-routes-table tbody tr')).toHaveLength(1)
      expect(wrapper.find('.http-routes-truncation').text()).toContain(
        '1 more retained route records no errors in this window, so it is not shown'
      )
    })

    it('does not count a pinned zero-scoring route among the routes it says are not shown', async () => {
      routeState.query = {route: 'GET /quiet', rank: 'errorCount'}
      stubFetch(
        routesReport({
          routes: [
            route(),
            route({id: 'GET /quiet', route: '/quiet', errorCount: 0, status4xx: 0, status5xx: 0, topFor: []})
          ],
          topPerCriterion: 25,
          distinctRoutes: 3
        })
      )
      const wrapper = mountExchanges()
      await flushPromises()

      expect(wrapper.findAll('.http-routes-table tbody tr')).toHaveLength(2)
      expect(wrapper.find('.http-routes-truncation').text()).toContain(
        '1 more retained route records no errors in this window, so it is not shown'
      )
    })

    it('lists exactly the server top list for a criterion and breaks ties like Java does', async () => {
      stubFetch(
        routesReport({
          routes: [
            route({id: 'GET /a', route: '/a', requests: 3, topFor: ['REQUESTS']}),
            route({id: 'GET /Z', route: '/Z', requests: 3, topFor: ['REQUESTS']}),
            route({id: 'GET /{value}', route: '/{value}', requests: 3, topFor: ['REQUESTS']}),
            // In the union for another criterion only, with a request count that ties the top list.
            route({id: 'GET /B', route: '/B', requests: 3, topFor: ['P95_DURATION']})
          ],
          topPerCriterion: 3,
          routesTruncated: true,
          distinctRoutes: 4
        })
      )
      const wrapper = mountExchanges()
      await flushPromises()

      // Java's String.compareTo puts uppercase before lowercase, and '{' after both.
      expect(wrapper.findAll('.http-routes-table tbody tr').map((row) => row.attributes('data-route-id'))).toEqual([
        'GET /Z',
        'GET /a',
        'GET /{value}'
      ])
    })

    it('drills down from a route to exactly its exchanges and back', async () => {
      vi.useFakeTimers()
      const fetchMock = stubFetch()
      const wrapper = mountExchanges()
      await flushPromises()

      const button = wrapper.find('.http-routes-exchanges-link')
      expect(button.attributes('aria-pressed')).toBe('false')
      await button.trigger('click')
      await vi.advanceTimersByTimeAsync(300)
      await flushPromises()

      expect(router.replace).toHaveBeenLastCalledWith({query: {route: 'GET /api/orders/{id}', rank: 'requests'}})
      expect(fetchMock).toHaveBeenCalledWith(
        'api/http-exchanges?route=GET+%2Fapi%2Forders%2F%7Bid%7D&offset=0&limit=200',
        expect.objectContaining({signal: expect.any(AbortSignal)})
      )
      // The drill-down refreshes the pinned rankings so the row and the list describe the same moment.
      expect(fetchMock).toHaveBeenCalledWith(
        'api/http-exchanges/routes?route=GET%20%2Fapi%2Forders%2F%7Bid%7D',
        expect.anything()
      )
      expect(wrapper.find('.http-exchanges-route-filter').text()).toContain('GET /api/orders/{id}')
      expect(wrapper.find('.http-routes-exchanges-link').attributes('aria-pressed')).toBe('true')
      expect(wrapper.find('.http-routes-row-active').attributes('data-route-id')).toBe('GET /api/orders/{id}')
      expect(wrapper.findAll('dialog[open]')).toHaveLength(1)
      expect(wrapper.get('dialog').attributes('aria-labelledby')).toBe('http-route-drawer-title')
      expect(wrapper.get('dialog').attributes('aria-describedby')).toBe('http-route-drawer-route')
      expect(wrapper.get('#http-route-drawer-route').text()).toBe('GET /api/orders/{id}')
      expect(wrapper.findAll('#http-exchanges-filter')).toHaveLength(1)

      await wrapper.find('.http-exchanges-route-filter button').trigger('click')
      await vi.advanceTimersByTimeAsync(300)
      await flushPromises()

      expect(router.replace).toHaveBeenLastCalledWith({query: {}})
      expect(fetchMock).toHaveBeenCalledWith(
        'api/http-exchanges?offset=0&limit=200',
        expect.objectContaining({signal: expect.any(AbortSignal)})
      )
      expect(wrapper.find('.http-exchanges-route-filter').exists()).toBe(false)
      expect(wrapper.find('.http-routes-row-active').exists()).toBe(false)
      expect(wrapper.find('dialog').exists()).toBe(false)
    })

    it('contains request details in the route drawer and restores focus on every close path', async () => {
      vi.useFakeTimers()
      stubFetch()
      const wrapper = mountExchanges({attachTo: document.body})
      await flushPromises()
      const opener = wrapper.get('.http-routes-exchanges-link')

      for (const close of ['button', 'escape', 'cancel', 'backdrop']) {
        opener.element.focus()
        await opener.trigger('click')
        await vi.advanceTimersByTimeAsync(300)
        await flushPromises()
        const drawer = wrapper.get('dialog')
        expect(document.activeElement).toBe(drawer.get('[aria-label="Close route exchanges"]').element)
        expect(wrapper.findAll('.http-exchanges-table')).toHaveLength(1)
        await drawer.get('.http-exchanges-detail-toggle').trigger('click')
        expect(drawer.get('.http-exchanges-detail').text()).toContain('Request headers')
        expect(drawer.get('.http-exchanges-detail').text()).toContain('Request id')
        expect(drawer.get('.http-exchanges-profile-link').text()).toContain('Open request profile')
        expect(drawer.findAll('.http-exchanges-copy-status[role="status"]')).toHaveLength(1)

        if (close === 'button') await drawer.get('[aria-label="Close route exchanges"]').trigger('click')
        if (close === 'escape') await drawer.trigger('keydown', {key: 'Escape'})
        if (close === 'cancel') await drawer.trigger('cancel')
        if (close === 'backdrop') {
          await drawer.trigger('pointerdown')
          await drawer.trigger('click')
        }
        await flushPromises()

        expect(wrapper.find('dialog').exists()).toBe(false)
        expect(document.activeElement).toBe(opener.element)
        expect(wrapper.find('.http-exchanges-detail').exists()).toBe(false)
      }
    })

    it('does not close when selecting text ends on the backdrop', async () => {
      routeState.query = {route: 'GET /api/orders/{id}'}
      stubFetch()
      const wrapper = mountExchanges()
      await flushPromises()
      await wrapper.get('#http-route-drawer-route').trigger('pointerdown')
      await wrapper.get('dialog').trigger('click')
      expect(wrapper.find('dialog[open]').exists()).toBe(true)
      expect(router.replace).not.toHaveBeenCalled()
    })

    it('updates a linked request filter without remounting the panel', async () => {
      vi.useFakeTimers()
      stubFetch()
      const wrapper = mountExchanges()
      await flushPromises()
      routeState.query = {q: 'request-from-another-panel'}
      await flushPromises()
      expect(wrapper.get('#http-exchanges-filter').element.value).toBe('request-from-another-panel')
      routeState.query = {}
      await flushPromises()
      expect(wrapper.get('#http-exchanges-filter').element.value).toBe('')
    })

    it('keeps request details and keyboard focus mounted during a background refresh', async () => {
      routeState.query = {route: 'GET /api/orders/{id}'}
      const fetchMock = stubFetch()
      const wrapper = mountExchanges({attachTo: document.body})
      await flushPromises()
      await wrapper.get('.http-exchanges-detail-toggle').trigger('click')
      const copyButton = wrapper.get('.http-exchanges-curl-copy').element
      copyButton.focus()
      let finish
      const pending = new Promise((resolve) => {
        finish = resolve
      })
      fetchMock.mockImplementation((url) =>
        String(url).includes('/routes') ? Promise.resolve(jsonResponse(routesReport())) : pending
      )

      await wrapper.get('button[title="Refresh"]').trigger('click')
      await flushPromises()
      expect(wrapper.get('.http-exchanges-curl-copy').element).toBe(copyButton)
      expect(document.activeElement).toBe(copyButton)
      expect(wrapper.get('dialog').text()).toContain('Filters run on the server.')

      finish(jsonResponse(report()))
      await flushPromises()
      expect(wrapper.get('.http-exchanges-curl-copy').element).toBe(copyButton)
      expect(document.activeElement).toBe(copyButton)
    })

    it('uses the route method without overwriting the inline method filter', async () => {
      vi.useFakeTimers()
      const fetchMock = stubFetch()
      const wrapper = mountExchanges()
      await flushPromises()
      await wrapper.get('#http-exchanges-method').setValue('POST')
      await vi.advanceTimersByTimeAsync(300)
      await flushPromises()
      await wrapper.get('.http-routes-exchanges-link').trigger('click')
      await vi.advanceTimersByTimeAsync(300)
      await flushPromises()

      expect(wrapper.find('dialog #http-exchanges-method').exists()).toBe(false)
      expect(fetchMock).toHaveBeenCalledWith(
        'api/http-exchanges?route=GET+%2Fapi%2Forders%2F%7Bid%7D&offset=0&limit=200',
        expect.anything()
      )
      await wrapper.get('[aria-label="Close route exchanges"]').trigger('click')
      await flushPromises()
      expect(wrapper.get('#http-exchanges-method').element.value).toBe('POST')
    })

    it('does not show exchanges from a previous query when the route read fails', async () => {
      vi.useFakeTimers()
      const fetchMock = stubFetch()
      const wrapper = mountExchanges()
      await flushPromises()
      fetchMock.mockImplementation((url) =>
        String(url).includes('/routes')
          ? Promise.resolve(jsonResponse(routesReport()))
          : Promise.reject(new Error('Route read failed'))
      )
      await wrapper.get('.http-routes-exchanges-link').trigger('click')
      await vi.advanceTimersByTimeAsync(300)
      await flushPromises()

      expect(wrapper.get('dialog [role="alert"]').text()).toContain('Route read failed')
      expect(wrapper.find('dialog .http-exchanges-table').exists()).toBe(false)
      expect(wrapper.get('dialog').text()).not.toContain('Filters run on the server.')

      stubFetch()
      await wrapper.get('dialog [role="alert"] button').trigger('click')
      await flushPromises()
      expect(wrapper.find('dialog [role="alert"]').exists()).toBe(false)
      expect(wrapper.find('dialog .http-exchanges-table').exists()).toBe(true)
    })

    it('explains unavailable recording inside a directly linked route drawer', async () => {
      routeState.query = {route: 'GET /api/orders/{id}'}
      stubFetch(routesReport(), report({exchanges: [], unavailableReason: 'Recording is disabled.'}))
      const wrapper = mountExchanges()
      await flushPromises()
      expect(wrapper.get('dialog [role="alert"]').text()).toContain('Recording is disabled.')
      expect(wrapper.findAll('[role="alert"]')).toHaveLength(1)
    })

    it('opens on the route and ranking a Live Activity link names, pinning its row', async () => {
      routeState.query = {route: 'GET /api/items/{value}', rank: 'maxDurationMs'}
      const fetchMock = stubFetch()
      const wrapper = mountExchanges()
      await flushPromises()

      expect(fetchMock).toHaveBeenCalledWith(
        'api/http-exchanges/routes?route=GET%20%2Fapi%2Fitems%2F%7Bvalue%7D',
        expect.anything()
      )

      expect(wrapper.find('#http-routes-metric').element.value).toBe('maxDurationMs')
      expect(wrapper.get('dialog').attributes('open')).toBeDefined()
      expect(wrapper.find('.http-routes-row-active').attributes('data-route-id')).toBe('GET /api/items/{value}')
      expect(wrapper.find('.http-routes-row-active').attributes('aria-current')).toBe('true')
      expect(fetchMock).toHaveBeenCalledWith(
        'api/http-exchanges?route=GET+%2Fapi%2Fitems%2F%7Bvalue%7D&offset=0&limit=200',
        expect.anything()
      )
    })

    it('links every exchange to its request profile and shows its route', async () => {
      stubFetch(
        routesReport(),
        report({
          exchanges: [
            {
              ...report().exchanges[0],
              path: '/api/orders/42',
              route: '/api/orders/{id}',
              routeSource: 'FRAMEWORK_TEMPLATE'
            }
          ]
        })
      )
      const wrapper = mountExchanges()
      await flushPromises()

      const link = wrapper.find('.http-exchanges-profile-link')
      expect(JSON.parse(link.attributes('data-to'))).toEqual({path: '/activity', query: {request: 'exchange-1'}})
      expect(link.attributes('aria-label')).toBe('Open the request profile of POST /api/orders/42')
      expect(wrapper.find('.http-exchanges-route').text()).toContain('/api/orders/{id}')
    })

    it('shows a linked route outside every top list after the ranking', async () => {
      routeState.query = {route: 'GET /rare'}
      stubFetch(
        routesReport({
          routes: [route(), route({id: 'GET /rare', route: '/rare', requests: 1, topFor: []})],
          topPerCriterion: 1,
          routesTruncated: true,
          distinctRoutes: 30
        })
      )
      const wrapper = mountExchanges()
      await flushPromises()

      const rows = wrapper.findAll('.http-routes-table tbody tr')
      expect(rows.map((row) => row.attributes('data-route-id'))).toEqual(['GET /api/orders/{id}', 'GET /rare'])
      expect(rows[1].attributes('aria-current')).toBe('true')
      expect(rows[1].find('.http-routes-linked-note').text()).toContain('outside the top 1 by requests')
    })

    it('clears the drill-down when the panel is opened again without a route', async () => {
      routeState.query = {route: 'GET /api/orders/{id}'}
      stubFetch()
      const wrapper = mountExchanges()
      await flushPromises()
      expect(wrapper.find('.http-exchanges-route-filter').exists()).toBe(true)

      routeState.query = {}
      await flushPromises()

      expect(wrapper.find('.http-exchanges-route-filter').exists()).toBe(false)
      expect(wrapper.find('.http-routes-row-active').exists()).toBe(false)
    })

    it('refreshes rankings at a slower cadence than the list unless asked', async () => {
      vi.useFakeTimers()
      const fetchMock = stubFetch()
      const wrapper = mountExchanges()
      await flushPromises()
      const routeCalls = () => fetchMock.mock.calls.filter(([url]) => String(url).includes('/routes')).length
      expect(routeCalls()).toBe(1)

      await vi.advanceTimersByTimeAsync(10_000)
      await flushPromises()
      expect(routeCalls()).toBe(1)

      await wrapper.find('button[title="Refresh"]').trigger('click')
      await flushPromises()
      expect(routeCalls()).toBe(2)
    })

    it('keeps the exchange list usable when route rankings cannot load', async () => {
      vi.stubGlobal(
        'fetch',
        vi.fn((url) =>
          Promise.resolve(
            String(url).startsWith('api/http-exchanges/routes') ? jsonResponse({}, false, 500) : jsonResponse(report())
          )
        )
      )
      const wrapper = mountExchanges()
      await flushPromises()

      expect(wrapper.text()).toContain('Could not load route rankings')
      expect(wrapper.find('.http-routes').exists()).toBe(false)
      expect(wrapper.find('.http-exchanges-table').text()).toContain('/api/orders')
    })

    it('says so when no application request is retained yet', async () => {
      stubFetch(routesReport({routes: [], distinctRoutes: 0}))
      const wrapper = mountExchanges()
      await flushPromises()

      expect(wrapper.find('.http-routes').text()).toContain('no route to rank')
      expect(wrapper.find('.http-routes-table').exists()).toBe(false)
    })
  })
})
