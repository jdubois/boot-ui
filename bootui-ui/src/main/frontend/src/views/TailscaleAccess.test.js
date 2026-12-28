import {flushPromises, mount} from '@vue/test-utils'
import {ref} from 'vue'
import {afterEach, describe, expect, it, vi} from 'vitest'
import TailscaleAccess from './TailscaleAccess.vue'

const endpoint = 'api/tailscale-access'
const writable = {id: 'tailscale-access', enabled: true, available: true, readOnly: false}
const report = {
  enabled: false,
  configuredMode: 'AUTO',
  overridden: false,
  locked: false,
  vetoed: false,
  canToggle: true,
  request: {origin: 'DIRECT', login: null},
  allowedUserCount: 1,
  allowedUsers: ['local@example.invalid'],
  readiness: [{id: 'host', severity: 'WARN', message: 'Missing MagicDNS name.', fix: 'Set bootui.allowed-hosts.'}],
  accessLog: {allowed: 0, denied: 0, byReason: {}, recent: []},
  port: 9091,
  apiPath: '/host/internal/bootui-api'
}
const on = {...report, enabled: true, overridden: true}
const response = (body, status = 200) =>
  new Response(JSON.stringify(body), {status, headers: {'Content-Type': 'application/json'}})
let wrapper

async function open(overrides = {}, panel = writable, platform = 'spring-boot') {
  const fetch = vi.fn().mockResolvedValueOnce(response({...report, ...overrides}))
  vi.stubGlobal('fetch', fetch)
  document.cookie = 'XSRF-TOKEN=fixture; path=/'
  wrapper = mount(TailscaleAccess, {
    attachTo: document.body,
    props: {panel},
    global: {provide: {panels: ref({platform})}}
  })
  await flushPromises()
  return fetch
}

afterEach(() => {
  wrapper?.unmount()
  document.cookie = 'XSRF-TOKEN=; max-age=0; path=/'
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('Tailscale Access', () => {
  it('loads only the local status and explains AUTO, configuration and empty history', async () => {
    const fetch = await open()
    expect(fetch.mock.calls).toEqual([[endpoint, {}]])
    expect(wrapper.get('[role="status"]').text()).toContain('Tailscale access is OFF')
    expect(wrapper.text()).toContain('Configured: AUTO')
    expect(wrapper.text()).toContain('Direct (loopback)')
    expect(wrapper.get('[aria-labelledby="tailscale-users"]').text()).toContain('local@example.invalid')
    expect(wrapper.get('#guard-policy').text()).toContain('blocks detected Tailscale requests')
    expect(wrapper.get('#guard-policy').text()).toContain('always blocks detected Funnel')
    expect(wrapper.text()).toContain('Missing MagicDNS name.')
    expect(wrapper.text()).toContain('Set bootui.allowed-hosts.')
    expect(wrapper.text()).toContain('No access attempts recorded.')
    expect(wrapper.findAll('h3').map((heading) => heading.text())).toEqual([
      'Tailscale access is OFF',
      'Access log',
      'Allowed users: 1',
      'Readiness checks'
    ])
    expect(wrapper.get('#tailscale-setup').element.open).toBe(false)
    expect(wrapper.findAll('input')).toHaveLength(1)
  })

  it('acknowledges the access switch and never offers to disable identity checks', async () => {
    const fetch = await open()
    const control = wrapper.get('[role="switch"]')
    expect(control.element.labels[0].textContent).toBe('Enable Tailscale access')
    expect(control.attributes('aria-describedby')).toBe('guard-policy')
    expect(wrapper.findAll('[aria-live]')).toHaveLength(1)
    const live = wrapper.get('[aria-live="polite"]')
    let finish
    fetch.mockReturnValueOnce(
      new Promise((resolve) => {
        finish = resolve
      })
    )
    await control.setValue(true)
    expect(control.element.checked).toBe(false)
    expect(control.attributes('aria-busy')).toBe('true')
    await control.trigger('change')
    expect(fetch).toHaveBeenCalledTimes(2)
    finish(response(on))
    await flushPromises()
    expect(control.element.checked).toBe(true)
    expect(live.text()).toContain('Tailscale access is ON')
    expect(live.text()).toContain('Overrides configured AUTO until restart')
    expect(wrapper.get('#guard-policy').text()).toContain('Only listed users with a valid identity')
    fetch.mockResolvedValueOnce(response(report))
    await control.setValue(false)
    await flushPromises()
    expect(live.text()).toContain('Tailscale access is OFF')
    expect(wrapper.get('#guard-policy').text()).toContain('Local access stays available')
    expect(fetch.mock.calls.slice(1).map(([url, init]) => [url, init.method, JSON.parse(init.body)])).toEqual([
      [`${endpoint}/toggle`, 'POST', {enabled: true}],
      [`${endpoint}/toggle`, 'POST', {enabled: false}]
    ])
    expect(fetch.mock.calls[1][1].headers.get('X-XSRF-TOKEN')).toBe('fixture')
  })

  it.each([
    ['REMOTE', 'Remote (non-loopback)'],
    ['PROXY', 'Through a proxy'],
    ['TAILSCALE_SERVE', 'Tailscale Serve headers'],
    ['TAILSCALE_FUNNEL', 'Tailscale Funnel headers'],
    ['TAILSCALE_NO_IDENTITY', 'Tailscale headers without a usable identity']
  ])('describes %s without claiming proof or listing configured users', async (origin, label) => {
    const login = origin === 'TAILSCALE_SERVE' ? 'reported@example.invalid' : null
    const fetch = await open({request: {origin, login}, canToggle: false})
    expect(wrapper.text()).toContain(label)
    expect(wrapper.text()).toContain('Allowed users: 1')
    expect(wrapper.text()).not.toContain('local@example.invalid')
    expect(wrapper.get('[role="switch"]').element.disabled).toBe(true)
    expect(wrapper.get('#guard-reason').text()).toContain('without a proxy')
    if (login) expect(wrapper.text()).toContain(`Reported login: ${login}`)
    expect(fetch).toHaveBeenCalledTimes(1)
  })

  it.each([
    [{canToggle: false}, writable, 'Connect over loopback'],
    [{...on, locked: true}, writable, 'Managed Serve keeps'],
    [{vetoed: true}, writable, 'launcher disabled'],
    [{}, {...writable, readOnly: true, readOnlyReason: 'Policy is read-only'}, 'Policy is read-only'],
    [{}, null, 'permissions are unavailable']
  ])('locks the switch and associates its reason (case %#)', async (overrides, panel, message) => {
    const fetch = await open(overrides, panel)
    const control = wrapper.get('[role="switch"]')
    expect(control.element.disabled).toBe(true)
    expect(control.attributes('aria-describedby')).toContain('guard-reason')
    expect(wrapper.get('#guard-reason').text()).toContain(message)
    control.element.dispatchEvent(new Event('change'))
    expect(fetch).toHaveBeenCalledTimes(1)
  })

  it('does not request a disabled panel', async () => {
    const fetch = await open({}, {...writable, enabled: false})
    expect(fetch).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('bootui.panels.tailscale-access.enabled=false')
    expect(wrapper.find('[role="switch"]').exists()).toBe(false)
  })

  it('fails closed on an incomplete initial response and supports retry', async () => {
    const fetch = await open({canToggle: undefined})
    expect(wrapper.get('[role="alert"]').text()).toContain('Invalid Tailscale')
    expect(wrapper.find('[role="switch"]').exists()).toBe(false)
    fetch.mockResolvedValueOnce(response(report))
    await wrapper.get('[role="alert"] button').trigger('click')
    await flushPromises()
    expect(wrapper.get('[role="switch"]').element.disabled).toBe(false)
  })

  it.each([
    [200, {enabled: true}, 'outcome is unknown'],
    [403, {error: 'Change this from the machine that runs the application.'}, 'Change this from the machine']
  ])('reconciles a failed or incomplete write (%i) without repeating it', async (code, body, message) => {
    const fetch = await open()
    fetch.mockResolvedValueOnce(response(body, code)).mockResolvedValueOnce(response({...report, canToggle: false}))
    await wrapper.get('[role="switch"]').setValue(true)
    await flushPromises()
    expect(fetch.mock.calls.map(([url]) => url)).toEqual([endpoint, `${endpoint}/toggle`, endpoint])
    expect(wrapper.get('[role="status"]').text()).toContain(message)
    expect(wrapper.get('[role="switch"]').element.checked).toBe(false)
    expect(wrapper.get('[role="switch"]').element.disabled).toBe(true)
  })

  it('refreshes allowed and denied requests, with masked users and no query strings', async () => {
    const fetch = await open()
    fetch.mockResolvedValueOnce(
      response({
        ...report,
        accessLog: {
          allowed: 1,
          denied: 4,
          byReason: {FUNNEL_REQUEST: 3, NO_TAILNET_IDENTITY: 1},
          recent: [
            {time: 1700000010000, method: 'GET', path: '/api/panels', login: '******', allowed: true, reason: null},
            {
              time: 1700000000000,
              method: 'POST',
              path: '/internal/path?private=value',
              login: null,
              allowed: false,
              reason: 'NO_TAILNET_IDENTITY'
            }
          ]
        }
      })
    )
    const section = wrapper.get('[aria-labelledby="access-log"]')
    await section.get('button').trigger('click')
    await flushPromises()
    expect(fetch.mock.calls).toEqual([
      [endpoint, {}],
      [endpoint, {}]
    ])
    expect(section.text()).toContain('1 allowed')
    expect(section.text()).toContain('4 denied')
    expect(section.get('details').text()).toContain('Funnel blocked: 3')
    expect(section.get('details').text()).toContain('Missing or invalid identity: 1')
    const rows = section.findAll('tbody tr')
    expect(rows[0].text()).toContain('MaskedGET /api/panelsAllowed')
    expect(rows[1].text()).toContain('UnknownPOST /internal/pathDeniedMissing or invalid identity')
    expect(wrapper.text()).not.toContain('private=value')
  })

  it.each([
    ['spring-boot-reactive', 'server.address'],
    ['quarkus', 'quarkus.http.host']
  ])('keeps %s setup copy-only and offers keyboard tabs and targeted cleanup', async (platform, bind) => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', {clipboard: {writeText}})
    const fetch = await open({}, writable, platform)
    await wrapper.get('#tailscale-setup summary').trigger('click')
    const serve = wrapper.get('#tailscale-panel-serve')
    expect(serve.text()).toContain('tailscale serve --https=8443 http://127.0.0.1:9091')
    expect(serve.text()).toContain('tailscale serve status')
    expect(serve.text()).toContain('https://<node>.<tailnet>.ts.net:8443/host/internal/bootui-api/panels')
    expect(serve.text()).not.toContain('local@example.invalid')
    await serve.get('button').trigger('click')
    expect(writeText).toHaveBeenCalledWith(serve.get('pre').text())
    const tabs = wrapper.findAll('[role="tab"]')
    await tabs[0].trigger('keydown', {key: 'ArrowRight'})
    expect(document.activeElement).toBe(tabs[1].element)
    expect(wrapper.findAll('[role="tab"][tabindex="0"]')).toHaveLength(1)
    expect(serve.isVisible()).toBe(false)
    const direct = wrapper.get('#tailscale-panel-direct')
    expect(direct.text()).toContain(`${bind}=<tailnet-ip>`)
    expect(direct.text()).toContain('BOOTUI_AUTHENTICATION_TOKEN')
    writeText.mockRejectedValueOnce(new Error('denied'))
    await direct.get('button').trigger('click')
    await flushPromises()
    expect(direct.get('[role="alert"]').text()).toContain('copy it manually')
    await tabs[1].trigger('keydown', {key: 'End'})
    expect(wrapper.get('#tailscale-panel-avoid').text()).toContain('--tls-terminated-tcp')
    expect(wrapper.get('#tailscale-panel-avoid').find('button').exists()).toBe(false)
    expect(fetch).toHaveBeenCalledTimes(1)
  })
})
