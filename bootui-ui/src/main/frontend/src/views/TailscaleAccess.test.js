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
  applicationProtected: false,
  applicationOnlyUserCount: 0,
  applicationOnlyUserNames: [],
  allowedUserCount: 1,
  allowedUsers: ['local@example.invalid'],
  allowedUserNames: ['Alex Example'],
  configuredHostname: null,
  lastCheck: null,
  temporaryUser: false,
  readiness: [{id: 'host', severity: 'WARN', message: 'Missing MagicDNS name.', fix: 'Set bootui.allowed-hosts.'}],
  accessLog: {allowed: 0, denied: 0, byReason: {}, recent: []},
  port: 9091,
  apiPath: '/host/internal/bootui-api'
}
const on = {...report, enabled: true, overridden: true}
const empty = {...report, allowedUserCount: 0, allowedUsers: [], allowedUserNames: []}
const discovered = {
  checkedAt: 1700000010000,
  displayName: 'Alex Example',
  httpsPort: null,
  connection: 'CONNECTED',
  source: 'LocalAPI',
  login: '******',
  hostname: 'dev.test.ts.net',
  hostAllowed: false,
  temporaryHost: false,
  magicDns: true,
  serve: false,
  funnel: null,
  checkId: 'local-check',
  message: null
}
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
  it('explains the default boundary and shows how to opt in without changing it', async () => {
    const fetch = await open()
    expect(wrapper.get('#guard-policy').text()).toContain('Console only')
    expect(wrapper.get('#guard-policy').text()).toContain('leaves the app reachable')
    expect(wrapper.get('#tailscale-panel-serve').text()).toContain('bootui.tailscale.protect-application=true')
    expect(wrapper.get('#tailscale-panel-serve').text()).toContain('# bootui.tailscale.application-only-users=')
    expect(wrapper.find('#app-only-users').exists()).toBe(false)
    expect(fetch).toHaveBeenCalledTimes(1)
  })

  it('separates app-only names and copies the app root instead of the console path', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', {clipboard: {writeText}})
    const root = document.createElement('meta')
    root.name = 'bootui-application-path'
    root.content = '/host/'
    document.head.appendChild(root)
    try {
      await open({
        ...on,
        applicationProtected: true,
        applicationOnlyUserCount: 1,
        applicationOnlyUserNames: ['Sam'],
        lastCheck: {...discovered, serve: true, funnel: false, httpsPort: 9443, hostAllowed: true, checkId: null}
      })
      expect(wrapper.get('#guard-policy').text()).toContain('App and console')
      expect(wrapper.get('[aria-labelledby="app-only-users"]').text()).toContain('Sam')
      expect(wrapper.get('[aria-labelledby="tailscale-users"]').text()).not.toContain('Sam')
      await wrapper
        .findAll('button')
        .find((button) => button.text() === 'Copy app URL')
        .trigger('click')
      await flushPromises()
      expect(writeText).toHaveBeenCalledWith('https://dev.test.ts.net:9443/host/')
    } finally {
      root.remove()
    }
  })

  it('shows the last check on load and copies just the matching BootUI URL', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', {clipboard: {writeText}})
    const fetch = await open({
      allowedUsers: ['******'],
      lastCheck: {...discovered, checkId: null, serve: true, funnel: false, httpsPort: 443, hostAllowed: true}
    })
    expect(fetch.mock.calls).toEqual([[endpoint, {}]])
    expect(wrapper.text()).toContain('Last checked')
    expect(wrapper.get('[aria-labelledby="tailscale-users"] li').text()).toBe('Alex Example')
    expect(wrapper.text()).not.toContain('******')
    const guard = wrapper.get('[aria-labelledby="guard-state"]')
    expect(guard.text()).toContain('https://dev.test.ts.net/bootui/')
    await guard.get('#copy-bootui-url').trigger('click')
    await flushPromises()
    expect(writeText).toHaveBeenCalledWith('https://dev.test.ts.net/bootui/')
    expect(guard.text()).toContain('Copied')
  })

  it.each([
    [null, 'different port'],
    [{...discovered, funnel: false}, 'The app listens on port 9091, but Tailscale Serve is not forwarding to it.'],
    [{...discovered, connection: 'DISCONNECTED', checkId: null}, 'Connect Tailscale'],
    [{...discovered, serve: true, funnel: false}, 'No matching HTTPS route'],
    [{...discovered, serve: true, funnel: true, httpsPort: 9443}, 'Funnel is configured'],
    [{...discovered, serve: true, httpsPort: 9443}, 'could not verify'],
    [{...discovered, hostname: null, serve: true, funnel: false, httpsPort: 9443}, 'No matching HTTPS route']
  ])('explains why no URL is available without inventing a Serve endpoint (case %#)', async (lastCheck, tip) => {
    await open({configuredHostname: 'dev.test.ts.net', lastCheck})
    expect(wrapper.get('[aria-labelledby="guard-state"]').text()).toContain(tip)
    expect(wrapper.text()).not.toContain('Copy URL')
    expect(wrapper.text()).not.toContain('https://')
  })

  it('checks on demand and authorizes only the observed account without toggling access', async () => {
    const fetch = await open(empty)
    const panel = wrapper.get('[aria-labelledby="guard-state"]')
    const host = panel.get('[aria-labelledby="tailscale-host"]')
    const users = panel.get('[aria-labelledby="tailscale-users"]')
    expect(fetch).toHaveBeenCalledTimes(1)
    fetch.mockResolvedValueOnce(response(discovered))
    await host.get('button').trigger('click')
    await flushPromises()
    expect(users.text()).toContain('Local account: Alex Example')
    expect(host.text()).toContain('Funnel: Unknown')
    expect(panel.text()).not.toContain('bootui.allowed-hosts')
    expect(wrapper.get('#tailscale-panel-serve').text()).toContain('bootui.allowed-hosts=dev.test.ts.net')
    expect(wrapper.get('#tailscale-panel-serve').text()).toContain('bootui.tailscale.allowed-users=<tailnet-login>')
    fetch.mockResolvedValueOnce(response({...report, temporaryUser: true, allowedUsers: ['******']}))
    await users.get('button.btn-outline-primary').trigger('click')
    await flushPromises()
    expect(users.text()).toContain('Local account allowed until restart')
    expect(users.get('li').text()).toBe('Alex Example')
    expect(wrapper.get('[role="switch"]').element.checked).toBe(false)
    fetch.mockResolvedValueOnce(response(empty))
    expect(document.activeElement.textContent).toContain('Remove temporary user')
    await users.get('button').trigger('click')
    await flushPromises()
    expect(users.text()).toContain('Allowed users: 0')
    expect(users.findAll('button')).toHaveLength(0)
    expect(document.activeElement).toBe(host.get('button').element)
    expect(fetch.mock.calls.slice(1).map(([url, init]) => [url, init.method, JSON.parse(init.body)])).toEqual([
      [`${endpoint}/check`, 'POST', {}],
      [`${endpoint}/local-user`, 'POST', {action: 'allow', checkId: 'local-check'}],
      [`${endpoint}/local-user`, 'POST', {action: 'remove'}]
    ])
  })

  it('clears stale candidates after failed discovery and leaves manual setup available', async () => {
    const fetch = await open(empty)
    const panel = wrapper.get('[aria-labelledby="guard-state"]')
    const check = panel.get('[aria-labelledby="tailscale-host"] button')
    fetch.mockResolvedValueOnce(response(discovered)).mockResolvedValueOnce(response({connection: 'UNKNOWN'}))
    await check.trigger('click')
    await flushPromises()
    expect(panel.text()).toContain('Allow this user until restart')
    await check.trigger('click')
    await flushPromises()
    expect(panel.get('[role="alert"]').text()).toContain('Invalid Tailscale check response')
    expect(panel.text()).not.toContain('Allow this user until restart')
    expect(wrapper.text()).not.toContain('dev.test.ts.net')
    expect(wrapper.text()).toContain('bootui.tailscale.allowed-users')
  })

  it('loads only the local status and explains AUTO, configuration and empty history', async () => {
    const fetch = await open()
    expect(fetch.mock.calls).toEqual([[endpoint, {}]])
    expect(wrapper.get('[role="status"]').text()).toContain('Tailscale access is OFF')
    expect(wrapper.text()).toContain('Configured: AUTO')
    expect(wrapper.text()).toContain('Direct (loopback)')
    expect(wrapper.get('[aria-labelledby="tailscale-users"]').text()).toContain('local@example.invalid')
    expect(wrapper.get('#guard-policy').text()).toContain('blocks detected Tailscale requests')
    expect(wrapper.get('#guard-policy').text()).toContain('always blocks detected Funnel')
    const panel = wrapper.get('[aria-labelledby="guard-state"]')
    expect(panel.text()).toContain('Missing MagicDNS name.')
    expect(panel.text()).toContain('Set bootui.allowed-hosts.')
    expect(wrapper.text()).toContain('No access attempts recorded.')
    expect(wrapper.findAll('h3').map((heading) => heading.text())).toEqual(['Tailscale access is OFF', 'Access log'])
    expect(wrapper.get('#tailscale-setup').element.previousElementSibling.getAttribute('aria-labelledby')).toBe(
      'access-log'
    )
    expect(wrapper.get('#tailscale-setup').element.open).toBe(false)
    expect(wrapper.findAll('input')).toHaveLength(1)
  })

  it('keeps actionable warnings with access controls and token help in setup', async () => {
    await open({
      ...empty,
      readiness: [
        {id: 'users', severity: 'WARNING', message: 'No users are allowed through Serve.', fix: null},
        {id: 'host', severity: 'INFO', message: 'No permanent MagicDNS hostname is listed.', fix: null},
        {id: 'remote', severity: 'WARNING', message: 'Non-local access is enabled.', fix: 'Use loopback.'},
        {
          id: 'forwardedHost',
          severity: 'WARNING',
          message: 'The original Host may be rewritten.',
          fix: 'Disable rewriting.'
        },
        {id: 'token', severity: 'INFO', message: 'Serve uses your Tailscale identity.', fix: null}
      ]
    })
    const panel = wrapper.get('[aria-labelledby="guard-state"]')
    expect(panel.findAll('[role="note"]')).toHaveLength(2)
    expect(panel.text()).toContain('Non-local access is enabled.')
    expect(panel.text()).toContain('Disable rewriting.')
    expect(panel.text()).not.toContain('No permanent MagicDNS')
    expect(panel.text()).not.toContain('Serve uses your Tailscale identity.')
    expect(panel.get('[aria-labelledby="tailscale-users"]').text()).toContain('No one can connect')
    expect(wrapper.get('#tailscale-setup').text()).toContain('Serve uses your Tailscale identity.')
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
    fetch.mockResolvedValueOnce(response({...discovered, checkId: null, funnel: false}))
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
      [`${endpoint}/check`, 'POST', {}],
      [`${endpoint}/toggle`, 'POST', {enabled: false}]
    ])
    expect(fetch.mock.calls[1][1].headers.get('X-XSRF-TOKEN')).toBe('fixture')
  })

  it('replaces the host warning with the verified URL only for the current activation', async () => {
    const route = {...discovered, serve: true, funnel: false, httpsPort: 8443, checkId: null}
    const fetch = await open({lastCheck: route})
    const control = wrapper.get('[role="switch"]')
    expect(wrapper.find('#copy-bootui-url').exists()).toBe(false)
    expect(wrapper.text()).toContain('Turn access on locally')
    fetch
      .mockResolvedValueOnce(response(on))
      .mockResolvedValueOnce(response({...route, hostAllowed: true, temporaryHost: true}))
    await control.setValue(true)
    await flushPromises()
    expect(wrapper.text()).toContain('Serve address allowed until you turn access off or restart')
    expect(wrapper.text()).not.toContain('Missing MagicDNS name.')
    expect(wrapper.get('#copy-bootui-url').text()).toBe('Copy URL')
    fetch.mockResolvedValueOnce(response({...report, lastCheck: route}))
    await control.setValue(false)
    await flushPromises()
    expect(wrapper.find('#copy-bootui-url').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('Serve address allowed')
  })

  it('copies the app-specific Serve command, not a guessed URL, after switching on', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', {clipboard: {writeText}})
    const fetch = await open()
    fetch
      .mockResolvedValueOnce(response(on))
      .mockResolvedValueOnce(response({...discovered, checkId: null, funnel: false}))
    await wrapper.get('[role="switch"]').setValue(true)
    await flushPromises()
    const panel = wrapper.get('[aria-labelledby="guard-state"]')
    const button = panel.findAll('button').find((button) => button.text() === 'Copy command')
    expect(panel.text()).toContain('share the whole app')
    expect(panel.text()).not.toContain('Copy URL')
    await button.trigger('click')
    await flushPromises()
    expect(writeText).toHaveBeenCalledWith('tailscale serve --https=8443 http://127.0.0.1:9091')
    expect(button.text()).toBe('Copied')
    expect(fetch).toHaveBeenCalledTimes(3)
  })

  it('can turn access off before discovery finishes and ignores its late result', async () => {
    const fetch = await open()
    let finish
    fetch.mockResolvedValueOnce(response(on)).mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve
        })
    )
    const control = wrapper.get('[role="switch"]')
    await control.setValue(true)
    await flushPromises()
    expect(control.attributes('aria-disabled')).toBe('false')
    fetch.mockResolvedValueOnce(response(report))
    await control.setValue(false)
    await flushPromises()
    expect(fetch.mock.calls[2][1].signal.aborted).toBe(true)
    finish(response({...discovered, funnel: false}))
    await flushPromises()
    expect(control.element.checked).toBe(false)
    expect(wrapper.text()).not.toContain('Copy command')
  })

  it('keeps the confirmed switch state when the automatic check fails', async () => {
    const fetch = await open()
    fetch.mockResolvedValueOnce(response(on)).mockResolvedValueOnce(response({error: 'Check unavailable'}, 503))
    await wrapper.get('[role="switch"]').setValue(true)
    await flushPromises()
    expect(wrapper.get('[role="switch"]').element.checked).toBe(true)
    expect(wrapper.get('[role="alert"]').text()).toContain('Check unavailable')
    expect(fetch).toHaveBeenCalledTimes(3)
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
    expect(wrapper.text()).not.toContain('Alex Example')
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
    expect(wrapper.text()).not.toContain('Check Tailscale configuration')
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

  it('shows names for allowed and denied requests without exposing hidden logins or query strings', async () => {
    const fetch = await open()
    fetch.mockResolvedValueOnce(
      response({
        ...report,
        accessLog: {
          allowed: 1,
          denied: 4,
          byReason: {FUNNEL_REQUEST: 3, NO_TAILNET_IDENTITY: 1},
          recent: [
            {
              time: 1700000010000,
              method: 'GET',
              path: '/api/panels',
              login: '******',
              displayName: 'Alex Example',
              allowed: true,
              reason: null
            },
            {
              time: 1700000005000,
              method: 'GET',
              path: '/bootui/',
              login: '******',
              displayName: 'sam',
              allowed: false,
              reason: 'TAILNET_USER_NOT_ALLOWED'
            },
            {
              time: 1700000000000,
              method: 'POST',
              path: '/internal/path?private=value',
              login: null,
              displayName: null,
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
    expect(rows[0].text()).toContain('Alex ExampleGET /api/panelsAllowed')
    expect(rows[1].text()).toContain('samGET /bootui/DeniedUser not allowed')
    expect(rows[2].text()).toContain('UnknownPOST /internal/pathDeniedMissing or invalid identity')
    expect(section.text()).not.toContain('Masked')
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
    expect(serve.text()).not.toContain('Check the console and API')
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
