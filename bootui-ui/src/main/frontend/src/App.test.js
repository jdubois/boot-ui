import {enableAutoUnmount, flushPromises, mount} from '@vue/test-utils'
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest'
import {createMemoryHistory, createRouter} from 'vue-router'

import {routes} from './routes.js'

// Removing DOM nodes alone leaves App's window listeners alive between tests.
enableAutoUnmount(afterEach)

const TestPanel = {
  template: '<section />',
  data: () => ({report: null, filter: ''})
}
const namedRoutes = routes.filter((route) => route.name && route.meta?.title)
const NARROW_QUERY = '(max-width: 991.98px)'

function shellRoutes(actualHome = false) {
  return routes.map((route) =>
    route.redirect || !route.name || (actualHome && route.name === 'home') ? route : {...route, component: TestPanel}
  )
}

function jsonResponse(body) {
  return {
    ok: true,
    json: () => Promise.resolve(body)
  }
}

function mockShellFetch(platform = 'spring-boot', panelOverrides = {}) {
  vi.stubGlobal(
    'fetch',
    vi.fn((url) => {
      const requestUrl = String(url)
      if (requestUrl === 'api/overview') {
        return Promise.resolve(
          jsonResponse({
            applicationName: 'bootui-sample',
            frameworkName: 'Spring Boot',
            frameworkVersion: '4.0.6',
            javaVersion: '17',
            activeProfiles: ['dev'],
            activation: {enabled: true}
          })
        )
      }

      if (requestUrl === 'api/panels') {
        return Promise.resolve(
          jsonResponse({
            platform,
            panels: namedRoutes
              .filter((route) => !route.meta.uiOnly)
              .map((route) => ({
                id: route.name,
                title: route.meta.title,
                available: true,
                enabled: true,
                ...panelOverrides[route.name]
              }))
          })
        )
      }

      return Promise.reject(new Error(`Unexpected fetch URL: ${requestUrl}`))
    })
  )
}

function stubLocalStorage(initialValues = {}) {
  const storage = new Map(Object.entries(initialValues))
  const localStorageStub = {
    clear: () => storage.clear(),
    getItem: (key) => storage.get(key) ?? null,
    removeItem: (key) => storage.delete(key),
    setItem: (key, value) => storage.set(key, String(value))
  }

  Object.defineProperty(window, 'localStorage', {
    configurable: true,
    value: localStorageStub
  })
  if (globalThis !== window) {
    Object.defineProperty(globalThis, 'localStorage', {
      configurable: true,
      value: localStorageStub
    })
  }
  return {localStorageStub, storage}
}

function stubLocalStorageGetter(getter) {
  Object.defineProperty(window, 'localStorage', {
    configurable: true,
    get: getter
  })
  if (globalThis !== window) {
    Object.defineProperty(globalThis, 'localStorage', {
      configurable: true,
      get: getter
    })
  }
}

function restoreLocalStorage() {
  Reflect.deleteProperty(window, 'localStorage')
  if (globalThis !== window) {
    Reflect.deleteProperty(globalThis, 'localStorage')
  }
}

function stubMatchMedia(narrow = false) {
  vi.stubGlobal(
    'matchMedia',
    vi.fn((query) => ({
      matches: query === NARROW_QUERY ? narrow : false,
      media: query,
      onchange: null,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
      addListener: vi.fn(),
      removeListener: vi.fn(),
      dispatchEvent: vi.fn()
    }))
  )
}

async function mountApp(initialPath = '/overview', options = {}) {
  if (typeof window.matchMedia !== 'function') stubMatchMedia()
  vi.resetModules()
  const {default: App} = await import('./App.vue')
  const {createRouteAssetRecovery, routeAssetRecoveryKey} = await import('./utils/routeAssetRecovery.js')
  const router = createRouter({
    history: createMemoryHistory(),
    routes: shellRoutes(options.actualHome)
  })
  const browser = {
    location: {href: 'http://localhost/bootui/#/overview', reload: vi.fn()},
    history: {state: null, replaceState: vi.fn()}
  }
  const recovery = createRouteAssetRecovery(router, browser)

  await router.push(initialPath)
  await router.isReady()

  const wrapper = mount(App, {
    attachTo: document.body,
    global: {
      plugins: [router],
      provide: {[routeAssetRecoveryKey]: recovery},
      stubs: {
        CommandPalette: options.stubCommandPalette === false ? false : true,
        RouterView: options.stubRouterView === false ? false : {template: '<div />'}
      }
    }
  })
  await flushPromises()

  return {router, wrapper, browser}
}

function groupToggle(wrapper, title) {
  const toggle = wrapper.findAll('.bootui-nav-group__toggle').find((button) => button.text().includes(title))
  if (!toggle) {
    throw new Error(`Could not find ${title} navigation group toggle`)
  }
  return toggle
}

describe('App sidebar navigation', () => {
  beforeEach(() => {
    stubLocalStorage()
    mockShellFetch()
  })

  afterEach(() => {
    vi.useRealTimers()
    vi.unstubAllGlobals()
    restoreLocalStorage()
    document.body.innerHTML = ''
  })

  it('loads Home metadata only through the shell without adding refresh controls or polling', async () => {
    vi.useFakeTimers()
    const {wrapper, router} = await mountApp('/', {actualHome: true, stubRouterView: false})
    expect(router.currentRoute.value.name).toBe('home')
    expect(fetch.mock.calls.map(([url]) => url).sort()).toEqual(['api/overview', 'api/panels'])
    expect(wrapper.get('.brand-card').attributes('href')).toBe('/home')
    expect(wrapper.findAll('.home-guide-choice')).toHaveLength(7)
    expect(wrapper.find('[aria-label="Toggle auto-refresh"]').exists()).toBe(false)
    await vi.advanceTimersByTimeAsync(60_000)
    expect(fetch.mock.calls.map(([url]) => url)).toEqual(['api/overview', 'api/panels'])
    wrapper.unmount()
  })

  it('keeps Home and its agent guides usable when initial metadata fails, with the shell error visible', async () => {
    const fetchShell = fetch.getMockImplementation()
    fetch.mockImplementation((url) =>
      url === 'api/panels' ? Promise.resolve({ok: false, status: 503}) : fetchShell(url)
    )
    const {wrapper} = await mountApp('/home', {actualHome: true, stubRouterView: false})
    expect(wrapper.text()).toContain('HTTP 503')
    expect(wrapper.findAll('.home-guide-choice')).toHaveLength(7)
    await wrapper.get('[data-home-choice="agents"]').trigger('click')
    expect(wrapper.findAll('.home-guide a[target="_blank"]')).toHaveLength(0)
    expect(wrapper.find('.home-guide [data-home-panel] a').exists()).toBe(false)
    await wrapper.get('[data-home-choice="agent-skill"]').trigger('click')
    expect(wrapper.get('.home-guide-resource').text()).toContain('plain HTTP')
    expect(wrapper.findAll('.home-guide a[target="_blank"]')).toHaveLength(1)
    expect(wrapper.text()).toContain('HTTP 503')
    expect(fetch.mock.calls.map(([url]) => url)).toEqual(['api/overview', 'api/panels'])
    wrapper.unmount()
  })

  it('does not mount unsupported standalone panels before or after a deep link resolves', async () => {
    mockShellFetch('standalone', {
      threads: {available: false, unavailableReason: 'No thread provider'},
      beans: {enabled: false}
    })
    const fetchShell = fetch.getMockImplementation()
    let resolveManifest
    const pending = new Promise((resolve) => (resolveManifest = resolve))
    fetch.mockImplementation((url) => (url === 'api/panels' ? pending : fetchShell(url)))
    const {wrapper, router} = await mountApp('/threads', {stubRouterView: false})
    expect(wrapper.findComponent(TestPanel).exists()).toBe(false)
    resolveManifest(await fetchShell('api/panels'))
    await flushPromises()
    expect(wrapper.get('.panel-availability-alert').text()).toContain('No thread provider')
    expect(wrapper.findComponent(TestPanel).exists()).toBe(false)
    await router.push('/beans')
    await flushPromises()
    expect(wrapper.get('.panel-availability-alert').text()).toContain('Panel disabled')
    expect(wrapper.findComponent(TestPanel).exists()).toBe(false)
    await router.push('/scorecard')
    await flushPromises()
    expect(wrapper.findComponent(TestPanel).exists()).toBe(true)
  })

  it('preserves the HTTP Exchanges panel while opening and closing a route query', async () => {
    const {router, wrapper} = await mountApp('/http-exchanges', {stubRouterView: false})
    const panel = wrapper.getComponent(TestPanel).vm

    await router.replace({query: {route: 'GET /api/orders', rank: 'requests'}})
    await flushPromises()
    expect(wrapper.getComponent(TestPanel).vm).toBe(panel)

    await router.replace({query: {}})
    await flushPromises()
    expect(wrapper.getComponent(TestPanel).vm).toBe(panel)
    wrapper.unmount()
  })

  const advisorsWithStableRuleNavigation = [
    '/architecture',
    '/rest-api',
    '/spring',
    '/hibernate',
    '/database-advisor',
    '/memory',
    '/security',
    '/build-advisor'
  ]
  it.each(advisorsWithStableRuleNavigation)(
    'preserves loaded reports and filters on %s rule-query navigation without acquiring evidence',
    async (path) => {
      const {router, wrapper} = await mountApp(`${path}?keep=yes`, {stubRouterView: false})
      const panel = wrapper.getComponent(TestPanel).vm
      panel.report = {scanId: 'cached-scan', results: [{id: 'RULE-1'}]}
      panel.filter = 'retained filter'
      const requests = [...fetch.mock.calls]

      for (const rule of ['RULE-1', 'RULE-2', undefined]) {
        await router.push({path, query: {keep: 'yes', ...(rule ? {rule} : {})}})
        await flushPromises()
        expect(wrapper.getComponent(TestPanel).vm).toBe(panel)
        expect(panel.report).toEqual({scanId: 'cached-scan', results: [{id: 'RULE-1'}]})
        expect(panel.filter).toBe('retained filter')
        expect(router.currentRoute.value.query.keep).toBe('yes')
        expect(fetch.mock.calls).toEqual(requests)
      }

      router.back()
      await flushPromises()
      expect(router.currentRoute.value.query.rule).toBe('RULE-2')
      expect(wrapper.getComponent(TestPanel).vm).toBe(panel)
      router.forward()
      await flushPromises()
      expect(router.currentRoute.value.query.rule).toBeUndefined()
      expect(wrapper.getComponent(TestPanel).vm).toBe(panel)
      expect(fetch.mock.calls).toEqual(requests)
      wrapper.unmount()
    }
  )

  it('still replaces unrelated panels on query changes and when leaving an advisor', async () => {
    const {router, wrapper} = await mountApp('/health', {stubRouterView: false})
    const health = wrapper.getComponent(TestPanel).vm
    await router.push('/health?view=details')
    await flushPromises()
    expect(wrapper.getComponent(TestPanel).vm === health).toBe(false)

    await router.push('/architecture?rule=RULE-1')
    await flushPromises()
    const architecture = wrapper.getComponent(TestPanel).vm
    await router.push('/memory?rule=RULE-1')
    await flushPromises()
    expect(wrapper.getComponent(TestPanel).vm === architecture).toBe(false)
    expect(fetch.mock.calls.map(([url]) => url)).toEqual(['api/overview', 'api/panels'])
    wrapper.unmount()
  })

  it.each(advisorsWithStableRuleNavigation)(
    'uses canonical advisor identity for case and trailing-slash variants of %s',
    async (path) => {
      const {router, wrapper} = await mountApp(`${path.toUpperCase()}/?keep=yes`, {stubRouterView: false})
      const panel = wrapper.getComponent(TestPanel).vm
      panel.report = {scanId: 'retained-scan'}
      panel.filter = 'retained filter'
      const requests = [...fetch.mock.calls]
      for (const variant of [`${path.toUpperCase()}/`, path, `${path}/`]) {
        await router.push({path: variant, query: {keep: 'yes', rule: 'RULE-1'}})
        await flushPromises()
        expect(wrapper.getComponent(TestPanel).vm).toBe(panel)
        expect(panel.report).toEqual({scanId: 'retained-scan'})
        expect(panel.filter).toBe('retained filter')
        expect(router.currentRoute.value.path).toBe(variant)
        await router.push({path: variant, query: {keep: 'yes'}})
        await flushPromises()
        expect(wrapper.getComponent(TestPanel).vm).toBe(panel)
      }
      router.back()
      await flushPromises()
      expect(router.currentRoute.value.query.rule).toBe('RULE-1')
      expect(wrapper.getComponent(TestPanel).vm).toBe(panel)
      expect(fetch.mock.calls).toEqual(requests)
      wrapper.unmount()
    }
  )

  it('keeps full-path identity for non-advisor case and trailing-slash variants', async () => {
    const {router, wrapper} = await mountApp('/HEALTH/', {stubRouterView: false})
    for (const path of ['/HEALTH/?view=details', '/health?view=summary', '/health/']) {
      const previous = wrapper.getComponent(TestPanel).vm
      await router.push(path)
      await flushPromises()
      expect(wrapper.getComponent(TestPanel).vm === previous).toBe(false)
    }
    expect(fetch.mock.calls.map(([url]) => url)).toEqual(['api/overview', 'api/panels'])
    wrapper.unmount()
  })

  it('shows one actionable asset failure without replacing the current panel', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {})
    const {router, wrapper, browser} = await mountApp('/overview', {stubRouterView: false})
    router.addRoute({
      path: '/hibernate',
      name: 'hibernate',
      meta: {title: 'Hibernate', group: 'advisors'},
      component: () => Promise.reject(new TypeError('Failed to fetch dynamically imported module: old.js'))
    })
    await expect(router.push('/hibernate')).rejects.toThrow()
    await flushPromises()

    const alerts = wrapper.findAll('[role="alert"]')
    expect(alerts).toHaveLength(1)
    expect(alerts[0].text()).toContain('Could not open Hibernate')
    expect(alerts[0].text()).toContain('Reloading discards unsaved input')
    expect(wrapper.find('main section').exists()).toBe(true)
    expect(browser.location.reload).not.toHaveBeenCalled()
    const reload = alerts[0].find('button')
    expect(reload.text()).toBe('Reload BootUI')
    expect(reload.attributes('type')).toBe('button')
    await reload.trigger('click')
    expect(browser.location.reload).toHaveBeenCalledTimes(1)

    await router.push('/health')
    await flushPromises()
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('moves the active group away from Security after navigating to another group', async () => {
    const {router, wrapper} = await mountApp('/spring-security')

    expect(groupToggle(wrapper, 'Security').classes()).toContain('active')

    await router.push('/scheduled')
    await flushPromises()

    expect(groupToggle(wrapper, 'Security').classes()).not.toContain('active')
    expect(groupToggle(wrapper, 'Services').classes()).toContain('active')
  })

  it('keeps agent panels in the Instrumentation group without the agent, but moves a config-disabled one', async () => {
    mockShellFetch('spring-boot', {
      'code-paths': {available: false, unavailableReason: 'The BootUI agent is not attached'},
      'code-inventory': {available: false, enabled: false}
    })
    const {wrapper} = await mountApp('/code-paths')

    const agentToggle = groupToggle(wrapper, 'Instrumentation')
    expect(agentToggle.classes()).toContain('active')
    expect(agentToggle.attributes('aria-expanded')).toBe('true')
    const agentGroup = wrapper.find('#bootui-nav-group-agent')
    expect(agentGroup.findAll('.bootui-nav-link__label').map((label) => label.text())).toEqual([
      'Java Agent',
      'Code Paths',
      'Side Effects'
    ])
    const codePathsLink = agentGroup.findAll('a').find((link) => link.text().includes('Code Paths'))
    expect(codePathsLink.classes()).toContain('bootui-nav-link--unavailable')
    expect(codePathsLink.attributes('title')).toBe('Code Paths - unavailable: The BootUI agent is not attached')

    const unavailableGroup = wrapper.find('#bootui-nav-group-unavailable')
    const unavailableLabels = unavailableGroup.findAll('.bootui-nav-link__label').map((label) => label.text())
    expect(unavailableLabels).toContain('Code Inventory')
    expect(unavailableLabels).not.toContain('Code Paths')
    expect(groupToggle(wrapper, 'Disabled / unavailable').classes()).not.toContain('active')
  })

  it('releases pointer focus from group toggles after mouse or touch activation', async () => {
    const {wrapper} = await mountApp()
    const securityToggle = groupToggle(wrapper, 'Security')
    securityToggle.element.focus()

    securityToggle.element.dispatchEvent(new MouseEvent('click', {bubbles: true, cancelable: true, detail: 1}))
    await flushPromises()

    expect(securityToggle.attributes('aria-expanded')).toBe('true')
    expect(document.activeElement).not.toBe(securityToggle.element)
  })

  it('keeps keyboard focus on group toggles after keyboard activation', async () => {
    const {wrapper} = await mountApp()
    const securityToggle = groupToggle(wrapper, 'Security')
    securityToggle.element.focus()

    securityToggle.element.dispatchEvent(new MouseEvent('click', {bubbles: true, cancelable: true, detail: 0}))
    await flushPromises()

    expect(securityToggle.attributes('aria-expanded')).toBe('true')
    expect(document.activeElement).toBe(securityToggle.element)
  })

  it('hides and disables only the closed mobile drawer', async () => {
    stubMatchMedia(true)
    const {wrapper} = await mountApp()
    const drawer = wrapper.find('#bootui-mobile-navigation')
    const toggle = wrapper.find('.nav-hamburger')

    expect(drawer.attributes('aria-hidden')).toBe('true')
    expect(drawer.attributes()).toHaveProperty('inert')
    expect(drawer.attributes('role')).toBe('dialog')
    expect(toggle.attributes('aria-controls')).toBe('bootui-mobile-navigation')
    expect(toggle.attributes('aria-expanded')).toBe('false')
    expect(toggle.attributes('aria-label')).toBe('Open navigation menu')
    expect(wrapper.find('.bootui-workspace').attributes()).not.toHaveProperty('inert')
  })

  it('leaves the desktop sidebar exposed without mobile modal restrictions', async () => {
    const {wrapper} = await mountApp()
    const sidebar = wrapper.find('#bootui-mobile-navigation')

    expect(sidebar.attributes('aria-hidden')).toBeUndefined()
    expect(sidebar.attributes('aria-modal')).toBeUndefined()
    expect(sidebar.attributes('role')).toBeUndefined()
    expect(sidebar.attributes()).not.toHaveProperty('inert')
    expect(wrapper.find('.bootui-workspace').attributes()).not.toHaveProperty('inert')
  })

  it('contains mobile drawer focus and restores it to the toggle on Escape', async () => {
    stubMatchMedia(true)
    const {wrapper} = await mountApp()
    const drawer = wrapper.find('#bootui-mobile-navigation')
    const toggle = wrapper.find('.nav-hamburger')

    toggle.element.focus()
    await toggle.trigger('click')
    await flushPromises()

    expect(toggle.attributes('aria-expanded')).toBe('true')
    expect(toggle.attributes('aria-label')).toBe('Close navigation menu')
    expect(drawer.attributes('aria-hidden')).toBeUndefined()
    expect(drawer.attributes('aria-modal')).toBe('true')
    expect(drawer.attributes()).not.toHaveProperty('inert')
    expect(wrapper.find('.bootui-workspace').attributes()).toHaveProperty('inert')
    expect(document.activeElement).toBe(wrapper.find('.sidebar-toggle').element)

    const first = wrapper.find('.brand-card')
    const last = wrapper.find('.feedback-trigger')
    // jsdom has no layout; the closed popover's links still have to be excluded by inert.
    const rects = vi.spyOn(HTMLElement.prototype, 'getClientRects').mockReturnValue([new DOMRect(0, 0, 48, 48)])
    first.element.focus()
    await drawer.trigger('keydown', {key: 'Tab', shiftKey: true})
    expect(document.activeElement).toBe(last.element)

    last.element.focus()
    await drawer.trigger('keydown', {key: 'Tab'})
    expect(document.activeElement).toBe(first.element)
    rects.mockRestore()

    await drawer.trigger('keydown', {key: 'Escape'})
    await flushPromises()

    expect(toggle.attributes('aria-expanded')).toBe('false')
    expect(drawer.attributes('aria-hidden')).toBe('true')
    expect(document.activeElement).toBe(toggle.element)
  })

  it('moves focus out of the drawer after route and backdrop closure', async () => {
    stubMatchMedia(true)
    const {router, wrapper} = await mountApp()
    const toggle = wrapper.find('.nav-hamburger')

    toggle.element.focus()
    await toggle.trigger('click')
    await flushPromises()
    await wrapper.find('.bootui-nav-backdrop').trigger('click')
    await flushPromises()
    expect(document.activeElement).toBe(toggle.element)

    await toggle.trigger('click')
    await flushPromises()
    const architectureLink = wrapper.find('a[href="/architecture"]')
    architectureLink.element.focus()
    await architectureLink.trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.name).toBe('architecture')
    expect(wrapper.find('#bootui-mobile-navigation').attributes('aria-hidden')).toBe('true')
    expect(document.activeElement).toBe(wrapper.find('main').element)
    expect(wrapper.find('#bootui-mobile-navigation').element.contains(document.activeElement)).toBe(false)
  })

  it('keeps the command palette closed while the mobile navigation modal is open', async () => {
    stubMatchMedia(true)
    const {wrapper} = await mountApp('/overview', {stubCommandPalette: false})
    const toggle = wrapper.find('.nav-hamburger')

    await toggle.trigger('click')
    await flushPromises()
    window.dispatchEvent(new KeyboardEvent('keydown', {key: 'k', ctrlKey: true}))
    await flushPromises()

    expect(wrapper.find('[aria-label="Command palette"]').exists()).toBe(false)
    expect(toggle.attributes('aria-expanded')).toBe('true')
    expect(wrapper.find('#bootui-mobile-navigation').attributes('aria-modal')).toBe('true')
  })
})

describe('App shell chrome', () => {
  beforeEach(() => {
    stubLocalStorage()
    mockShellFetch()
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    restoreLocalStorage()
    document.body.innerHTML = ''
  })

  it('keeps the header concise and identifies the local runtime in the footer', async () => {
    const {wrapper} = await mountApp()

    expect(wrapper.find('.topbar-heading .eyebrow').exists()).toBe(false)
    expect(wrapper.find('.topbar-title').text()).toBe('bootui-sample')
    expect(wrapper.find('.bootui-footer__context').text()).toContain('Local-only developer console')
    expect(wrapper.find('.bootui-footer__context').text()).toContain('Spring Boot')
    expect(wrapper.find('.bootui-footer a').text()).toContain('View BootUI on GitHub')
  })
})

describe('App command palette', () => {
  beforeEach(() => {
    stubLocalStorage()
    mockShellFetch()
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    restoreLocalStorage()
    document.body.innerHTML = ''
  })

  it('does not open a background command palette over a native modal dialog', async () => {
    const {wrapper} = await mountApp('/http-exchanges', {stubCommandPalette: false})
    const dialog = document.createElement('dialog')
    dialog.setAttribute('open', '')
    document.body.append(dialog)
    window.dispatchEvent(new KeyboardEvent('keydown', {key: 'k', metaKey: true}))
    await flushPromises()
    expect(wrapper.find('[aria-label="Command palette"]').exists()).toBe(false)
    expect(wrapper.get('.bootui-workspace').attributes()).not.toHaveProperty('inert')
    dialog.remove()
    window.dispatchEvent(new KeyboardEvent('keydown', {key: 'k', metaKey: true}))
    await flushPromises()
    expect(wrapper.find('[aria-label="Command palette"]').exists()).toBe(true)
    wrapper.unmount()
  })

  it('awaits rendering, focuses the search input, makes the background inert, and restores the trigger', async () => {
    const {wrapper} = await mountApp('/overview', {stubCommandPalette: false})
    const trigger = wrapper.find('.cp-trigger')
    trigger.element.focus()

    await trigger.trigger('click')
    await flushPromises()

    const input = wrapper.find('.cp-input')
    expect(document.activeElement).toBe(input.element)
    expect(wrapper.find('.bootui-workspace').attributes()).toHaveProperty('inert')
    expect(wrapper.find('#bootui-mobile-navigation').attributes()).toHaveProperty('inert')

    await input.trigger('keydown', {key: 'Escape'})
    await flushPromises()

    expect(wrapper.find('[aria-label="Command palette"]').exists()).toBe(false)
    expect(document.activeElement).toBe(trigger.element)

    await trigger.trigger('click')
    await flushPromises()
    await wrapper.find('.cp-backdrop').trigger('click')
    await flushPromises()

    expect(wrapper.find('[aria-label="Command palette"]').exists()).toBe(false)
    expect(document.activeElement).toBe(trigger.element)
  })

  /* Themes are addressed by their picker label rather than their index: the registry
   order is a design decision that changes, and an index-based lookup silently
   retargets a different theme when it does instead of failing. */
  function findThemeOption(wrapper, label) {
    const option = wrapper
      .findAll('.theme-option')
      .find((candidate) => candidate.find('.theme-option__label').text() === label)
    if (!option) {
      throw new Error(`No theme option labelled "${label}" in the picker`)
    }
    return option
  }

  it('picks any registered theme from the topbar menu', async () => {
    const {wrapper} = await mountApp('/overview', {stubCommandPalette: false})
    const toggle = wrapper.find('.theme-toggle')

    expect(toggle.attributes('aria-label')).toContain('Theme: Light')
    expect(toggle.attributes('aria-expanded')).toBe('false')
    expect(wrapper.find('.theme-menu').exists()).toBe(false)

    await toggle.trigger('click')
    expect(toggle.attributes('aria-expanded')).toBe('true')
    const options = wrapper.findAll('.theme-option')
    expect(options.map((option) => option.find('.theme-option__label').text())).toEqual([
      'Light',
      'Dark',
      'Graphite',
      'Minimal',
      'Cyberpunk',
      'France',
      'Windows 95'
    ])
    expect(options[0].attributes('aria-checked')).toBe('true')

    // Every skin is reachable directly, without stepping through the others.
    await findThemeOption(wrapper, 'Windows 95').trigger('click')
    expect(document.documentElement.dataset.bootuiTheme).toBe('win95')
    // The retro shell is a light-luminance skin, so Bootstrap stays on `light`.
    expect(document.documentElement.dataset.bsTheme).toBe('light')
    expect(wrapper.find('.theme-menu').exists()).toBe(false)
    expect(toggle.attributes('aria-label')).toContain('Theme: Windows 95')

    await toggle.trigger('click')
    await findThemeOption(wrapper, 'Cyberpunk').trigger('click')
    expect(document.documentElement.dataset.bootuiTheme).toBe('cyberpunk')
    expect(document.documentElement.dataset.bsTheme).toBe('dark')
  })

  /* Safari does not focus a `<button>` on mousedown, so the click that picks a theme
     first blurs the menu. A `focusout`-based dismissal closes the menu before the
     option's own click can land, and the picker silently does nothing. */
  it('keeps the theme menu open when picking an option blurs it', async () => {
    const {wrapper} = await mountApp('/overview', {stubCommandPalette: false})
    await wrapper.find('.theme-toggle').trigger('click')
    await flushPromises()

    const option = findThemeOption(wrapper, 'Cyberpunk')
    // Safari's sequence: mousedown is defaulted away, focus drops to the body, then click.
    const mousedown = new MouseEvent('mousedown', {bubbles: true, cancelable: true})
    option.element.dispatchEvent(mousedown)
    expect(mousedown.defaultPrevented).toBe(true)
    option.element.dispatchEvent(new FocusEvent('focusout', {bubbles: true, relatedTarget: null}))
    await flushPromises()
    expect(wrapper.find('.theme-menu').exists()).toBe(true)

    await option.trigger('click')
    expect(document.documentElement.dataset.bootuiTheme).toBe('cyberpunk')
  })

  it('closes the theme menu when a pointer lands outside it', async () => {
    const {wrapper} = await mountApp('/overview', {stubCommandPalette: false})
    await wrapper.find('.theme-toggle').trigger('click')
    await flushPromises()
    expect(wrapper.find('.theme-menu').exists()).toBe(true)

    document.dispatchEvent(new MouseEvent('pointerdown', {bubbles: true}))
    await flushPromises()
    expect(wrapper.find('.theme-menu').exists()).toBe(false)
  })

  it('closes the theme menu on Escape and hands focus back to its trigger', async () => {
    const {wrapper} = await mountApp('/overview', {stubCommandPalette: false})
    const toggle = wrapper.find('.theme-toggle')
    toggle.element.focus()

    await toggle.trigger('click')
    await flushPromises()
    expect(document.activeElement).toBe(wrapper.find('.theme-option[aria-checked="true"]').element)

    await wrapper.find('.theme-menu').trigger('keydown', {key: 'Escape'})
    expect(wrapper.find('.theme-menu').exists()).toBe(false)
    expect(document.activeElement).toBe(toggle.element)
  })

  it('restores the invoking control after opening with the keyboard shortcut', async () => {
    const {wrapper} = await mountApp('/overview', {stubCommandPalette: false})
    const themeToggle = wrapper.find('.theme-toggle')
    themeToggle.element.focus()

    window.dispatchEvent(new KeyboardEvent('keydown', {key: 'k', ctrlKey: true}))
    await flushPromises()
    expect(document.activeElement).toBe(wrapper.find('.cp-input').element)

    await wrapper.find('.cp-input').trigger('keydown', {key: 'Escape'})
    await flushPromises()
    expect(document.activeElement).toBe(themeToggle.element)
  })

  it('moves focus to main content after command-palette navigation', async () => {
    const {router, wrapper} = await mountApp('/overview', {stubCommandPalette: false})
    await wrapper.find('.cp-trigger').trigger('click')
    await flushPromises()
    const input = wrapper.find('.cp-input')
    await input.setValue('Architecture')
    await input.trigger('keydown', {key: 'Enter'})
    await flushPromises()

    expect(router.currentRoute.value.name).toBe('architecture')
    expect(wrapper.find('[aria-label="Command palette"]').exists()).toBe(false)
    expect(document.activeElement).toBe(wrapper.find('main').element)
  })
})

describe('App route recovery and document title', () => {
  beforeEach(() => {
    stubLocalStorage()
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    restoreLocalStorage()
    document.body.innerHTML = ''
    document.title = ''
  })

  it('updates the title from the active platform route and existing overview application name', async () => {
    mockShellFetch('quarkus')
    const {router} = await mountApp('/spring')

    expect(document.title).toBe('Quarkus · bootui-sample · BootUI')

    await router.push('/beans')
    await flushPromises()
    expect(document.title).toBe('Beans · bootui-sample · BootUI')
  })

  it('renders the catch-all route and recovers through Home or command search', async () => {
    mockShellFetch()
    const {router, wrapper} = await mountApp('/missing-panel', {
      stubCommandPalette: false,
      stubRouterView: false
    })

    expect(wrapper.get('#not-found-title').text()).toBe('Page not found')
    expect(document.title).toBe('Not Found · bootui-sample · BootUI')

    await wrapper.get('.not-found-actions a').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.name).toBe('home')

    await router.push('/still-missing')
    await flushPromises()
    await wrapper.get('.not-found-actions button').trigger('click')
    await flushPromises()
    expect(wrapper.get('[aria-label="Command palette"]').exists()).toBe(true)
    expect(document.activeElement).toBe(wrapper.get('.cp-input').element)
  })
})

describe('App optional browser storage', () => {
  beforeEach(() => {
    mockShellFetch()
    stubMatchMedia()
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    restoreLocalStorage()
    document.body.innerHTML = ''
    delete document.documentElement.dataset.bootuiTheme
    delete document.documentElement.dataset.bsTheme
    document.documentElement.style.removeProperty('color-scheme')
  })

  it('mounts and keeps theme, sidebar, and recent panels usable when the storage getter is denied', async () => {
    stubLocalStorageGetter(() => {
      throw new DOMException('Storage denied', 'SecurityError')
    })

    const {wrapper} = await mountApp('/overview', {stubCommandPalette: false})
    expect(wrapper.find('.bootui-shell').exists()).toBe(true)

    await wrapper.find('.theme-toggle').trigger('click')
    await wrapper.findAll('.theme-option')[1].trigger('click')
    expect(document.documentElement.dataset.bsTheme).toBe('dark')

    await wrapper.find('.sidebar-toggle').trigger('click')
    expect(wrapper.find('aside.bootui-sidebar').classes()).toContain('bootui-sidebar--collapsed')

    await wrapper.find('.cp-trigger').trigger('click')
    await flushPromises()
    expect(wrapper.find('.cp-section-label').text()).toBe('Recent')
    expect(wrapper.find('.cp-item-title').text()).toBe('Scorecard')
  })

  it('keeps current-page controls working when storage methods start throwing', async () => {
    const target = {
      getItem() {
        throw new DOMException('Read denied', 'SecurityError')
      },
      setItem() {
        throw new DOMException('Quota denied', 'QuotaExceededError')
      },
      removeItem() {
        throw new DOMException('Remove denied', 'SecurityError')
      }
    }
    stubLocalStorageGetter(() => target)

    const {wrapper} = await mountApp()
    await wrapper.find('.theme-toggle').trigger('click')
    await wrapper.findAll('.theme-option')[1].trigger('click')
    await wrapper.find('.sidebar-toggle').trigger('click')

    expect(document.documentElement.dataset.bsTheme).toBe('dark')
    expect(wrapper.find('aside.bootui-sidebar').classes()).toContain('bootui-sidebar--collapsed')
  })

  it('ignores malformed persisted values and synchronizes theme storage events without reading storage', async () => {
    const values = new Map([
      ['bootui.sidebar.collapsed', 'sometimes'],
      ['bootui.theme', 'purple'],
      ['bootui.expandedGroups', '{bad']
    ])
    stubLocalStorageGetter(() => ({
      getItem: (key) => values.get(key) ?? null,
      setItem: (key, value) => values.set(key, value),
      removeItem() {
        throw new DOMException('Cleanup denied', 'SecurityError')
      }
    }))

    const {wrapper} = await mountApp()
    expect(wrapper.find('aside.bootui-sidebar').classes()).not.toContain('bootui-sidebar--collapsed')
    expect(document.documentElement.dataset.bsTheme).toBe('light')
    expect(groupToggle(wrapper, 'Advisors').attributes('aria-expanded')).toBe('true')

    stubLocalStorageGetter(() => {
      throw new DOMException('Storage denied', 'SecurityError')
    })
    window.dispatchEvent(new StorageEvent('storage', {key: 'bootui.theme', newValue: 'dark'}))
    await flushPromises()
    expect(document.documentElement.dataset.bsTheme).toBe('dark')

    window.dispatchEvent(new StorageEvent('storage', {key: 'bootui.theme', newValue: 'invalid'}))
    await flushPromises()
    expect(document.documentElement.dataset.bsTheme).toBe('light')
  })

  it('persists again after a write-denied period without losing current-page state', async () => {
    const values = new Map()
    let denyWrites = true
    stubLocalStorageGetter(() => ({
      getItem: (key) => values.get(key) ?? null,
      setItem(key, value) {
        if (denyWrites) throw new DOMException('Quota denied', 'QuotaExceededError')
        values.set(key, value)
      },
      removeItem: (key) => values.delete(key)
    }))

    const {wrapper} = await mountApp()
    await wrapper.find('.sidebar-toggle').trigger('click')
    expect(wrapper.find('aside.bootui-sidebar').classes()).toContain('bootui-sidebar--collapsed')
    expect(values.has('bootui.sidebar.collapsed')).toBe(false)

    denyWrites = false
    await wrapper.find('.sidebar-toggle').trigger('click')
    expect(wrapper.find('aside.bootui-sidebar').classes()).not.toContain('bootui-sidebar--collapsed')
    expect(values.get('bootui.sidebar.collapsed')).toBe('false')
  })
})

describe('App remote authentication', () => {
  beforeEach(() => {
    stubLocalStorage()
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    restoreLocalStorage()
    document.body.innerHTML = ''
  })

  it('unlocks the API with the token from the startup log', async () => {
    let authenticated = false
    vi.stubGlobal(
      'fetch',
      vi.fn((url, options = {}) => {
        const requestUrl = String(url)
        if (requestUrl === 'api/auth/session') {
          expect(options.method).toBe('POST')
          expect(new Headers(options.headers).get('Authorization')?.split(' ')).toEqual(['Bearer', 'startup-token'])
          authenticated = true
          return Promise.resolve({ok: true, status: 204})
        }
        if (!authenticated) {
          return Promise.resolve({ok: false, status: 401})
        }
        if (requestUrl === 'api/overview') {
          return Promise.resolve(
            jsonResponse({
              applicationName: 'bootui-sample',
              javaVersion: '17',
              activeProfiles: ['dev'],
              activation: {enabled: true}
            })
          )
        }
        if (requestUrl === 'api/panels') {
          return Promise.resolve(jsonResponse({platform: 'spring-boot', panels: []}))
        }
        return Promise.reject(new Error(`Unexpected fetch URL: ${requestUrl}`))
      })
    )

    const {wrapper} = await mountApp()
    expect(wrapper.find('#authentication-title').text()).toBe('Unlock BootUI')

    await wrapper.find('#bootui-authentication-token').setValue('startup-token')
    await wrapper.find('form').trigger('submit')
    await flushPromises()

    expect(wrapper.find('#authentication-title').exists()).toBe(false)
    expect(wrapper.text()).toContain('bootui-sample')
  })
})

describe('App shell footer', () => {
  beforeEach(() => {
    stubLocalStorage()
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    restoreLocalStorage()
    document.body.innerHTML = ''
  })

  it('labels the footer for Spring Boot when the manifest platform is spring-boot', async () => {
    mockShellFetch('spring-boot')
    const {wrapper} = await mountApp()

    expect(wrapper.find('.bootui-footer__context').text()).toContain('Spring Boot')
    expect(wrapper.find('.bootui-footer a').text()).toContain('View BootUI on GitHub')
  })

  it('labels the footer for Quarkus when the manifest platform is quarkus', async () => {
    mockShellFetch('quarkus')
    const {wrapper} = await mountApp()

    expect(wrapper.find('.bootui-footer__context').text()).toContain('Quarkus')
    expect(wrapper.find('.bootui-footer a').text()).toContain('View BootUI on GitHub')
  })

  it('shows the live sidebar dot and accessible description on Pentesting while checks run in background', async () => {
    mockShellFetch('spring-boot')
    const {wrapper} = await mountApp()
    const {resetPentestSessionForTests, usePentestSession} = await import('./utils/usePentestSession.js')
    try {
      expect(wrapper.find('.bootui-nav-live-dot').exists()).toBe(false)

      const session = usePentestSession()
      session.fullRunLoading.value = true
      await flushPromises()

      const pentestLink = wrapper.get('a[href="/pentesting"]')
      expect(pentestLink.find('.bootui-nav-live-dot').exists()).toBe(true)
      expect(pentestLink.attributes('aria-describedby')).toBe('bootui-pentest-running-desc')
      expect(wrapper.get('#bootui-pentest-running-desc').text()).toContain('Pentesting checks running in background')
    } finally {
      resetPentestSessionForTests()
    }
  })
})
