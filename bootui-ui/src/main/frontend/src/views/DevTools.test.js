import {flushPromises, mount} from '@vue/test-utils'
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest'

import DevTools from './DevTools.vue'

const {confirm} = vi.hoisted(() => ({confirm: vi.fn()}))
vi.mock('../utils/useConfirm.js', () => ({useConfirm: () => ({confirm})}))

function jsonResponse(body, ok = true, status = 200) {
  return {ok, status, json: () => Promise.resolve(body)}
}

function devToolsStatus(overrides = {}) {
  return {
    devToolsPresent: false,
    restartAvailable: false,
    restartUnavailableReason: 'Spring Boot DevTools is not on the classpath.',
    restartPending: false,
    automaticRestartEnabled: false,
    automaticRestartReason: 'Spring Boot DevTools is not on the classpath.',
    watchedClasspathEntries: 0,
    pollIntervalMillis: null,
    quietPeriodMillis: null,
    triggerFile: null,
    triggerFileOmitted: false,
    logConditionEvaluationDelta: null,
    propertyDefaultsActive: false,
    propertyDefaultsReason: 'Spring Boot DevTools is not on the classpath.',
    valuesOmitted: false,
    propertyDefaults: [],
    ...overrides
  }
}

describe('DevTools', () => {
  let wrapper

  beforeEach(() => {
    vi.useFakeTimers()
    confirm.mockReset()
    confirm.mockResolvedValue(true)
    document.cookie = 'XSRF-TOKEN=devtools-test; path=/'
    Object.defineProperty(document, 'visibilityState', {configurable: true, value: 'visible'})
  })

  afterEach(() => {
    wrapper?.unmount()
    wrapper = null
    document.cookie = 'XSRF-TOKEN=; Max-Age=0'
    vi.useRealTimers()
    vi.unstubAllGlobals()
  })

  it('shows a shared unavailable state when the status cannot be loaded', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('Failed to fetch')))

    wrapper = mount(DevTools)
    await flushPromises()

    const alert = wrapper.get('.alert-secondary[role="alert"]')
    expect(alert.text()).toContain('DevTools status is unavailable')
  })

  it('respects manifest unavailability without issuing a status fetch', async () => {
    const fetchMock = vi.fn()
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mount(DevTools, {
      props: {
        panel: {
          id: 'devtools',
          enabled: true,
          available: false,
          unavailableReason: "Spring Boot DevTools is Spring-specific; Quarkus uses 'quarkus dev' live coding instead."
        }
      }
    })
    await flushPromises()

    expect(fetchMock).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain("Quarkus uses 'quarkus dev' live coding instead.")
  })

  it('explains how to add DevTools when not on the classpath and disables restart', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(devToolsStatus())))

    wrapper = mount(DevTools)
    await flushPromises()

    expect(fetch).toHaveBeenCalledWith('api/devtools', expect.anything())
    expect(wrapper.text()).toContain('Spring Boot DevTools is not detected')
    expect(wrapper.text()).toContain('org.springframework.boot:spring-boot-devtools')
    expect(wrapper.get('button.btn-warning').element.disabled).toBe(true)
  })

  it('renders active Spring Boot 4 restart watcher telemetry and property defaults', async () => {
    const status = devToolsStatus({
      devToolsPresent: true,
      restartAvailable: true,
      restartUnavailableReason: null,
      automaticRestartEnabled: true,
      automaticRestartReason: null,
      watchedClasspathEntries: 3,
      pollIntervalMillis: 1000,
      quietPeriodMillis: 400,
      triggerFile: '.reloadtrigger',
      logConditionEvaluationDelta: true,
      propertyDefaultsActive: true,
      propertyDefaultsReason: null,
      propertyDefaults: [
        {name: 'spring.thymeleaf.cache', value: 'false', masked: false, effective: true},
        {name: 'server.error.include-stacktrace', value: 'always', masked: false, effective: false},
        {name: 'spring.devtools.remote.secret', value: '********', masked: true, effective: true}
      ]
    })
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(status)))

    wrapper = mount(DevTools)
    await flushPromises()

    expect(wrapper.text()).toContain('Spring Boot DevTools is active')
    expect(wrapper.text()).toContain('Watching')
    expect(wrapper.text()).toContain('1,000 ms')
    expect(wrapper.text()).toContain('400 ms')
    expect(wrapper.text()).toContain('.reloadtrigger')
    expect(wrapper.text()).toContain('Logged on restart')
    expect(wrapper.text()).toContain('3 active')
    expect(wrapper.text()).toContain('spring.thymeleaf.cache')
    expect(wrapper.text()).toContain('Effective')
    expect(wrapper.text()).toContain('Overridden')
    expect(wrapper.text()).toContain('Masked')
    expect(wrapper.get('button.btn-warning').element.disabled).toBe(false)
  })

  it('shows the METADATA_ONLY omission notice and omitted trigger file without rendering values', async () => {
    const status = devToolsStatus({
      devToolsPresent: true,
      triggerFile: null,
      triggerFileOmitted: true,
      propertyDefaultsActive: true,
      propertyDefaultsReason: null,
      valuesOmitted: true,
      propertyDefaults: [{name: 'spring.thymeleaf.cache', value: null, masked: false, effective: true}]
    })
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(status)))

    wrapper = mount(DevTools)
    await flushPromises()

    expect(wrapper.text()).toContain('bootui.expose-values=METADATA_ONLY')
    expect(wrapper.text()).not.toContain('Any classpath change')
    expect(wrapper.findAll('.badge').filter((badge) => badge.text() === 'Omitted')).toHaveLength(2)
    expect(wrapper.text()).toContain('spring.thymeleaf.cache')
  })

  it('confirms before scheduling a restart and polls until the server responds again', async () => {
    const activeStatus = devToolsStatus({
      devToolsPresent: true,
      restartAvailable: true,
      restartUnavailableReason: null
    })
    let calls = 0
    vi.stubGlobal(
      'fetch',
      vi.fn((url, init = {}) => {
        if (url === 'api/devtools/restart' && init.method === 'POST') {
          return Promise.resolve(
            jsonResponse({
              action: 'restart',
              status: 'scheduled',
              message: 'Application restart scheduled.'
            })
          )
        }
        calls++
        if (calls === 2) return Promise.reject(new Error('Connection refused'))
        return Promise.resolve(jsonResponse(activeStatus))
      })
    )

    wrapper = mount(DevTools)
    await flushPromises()

    await wrapper.get('button.btn-warning').trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalledOnce()
    expect(wrapper.text()).toContain('Restarting application…')

    await vi.advanceTimersByTimeAsync(1500)
    await flushPromises()
    expect(wrapper.text()).toContain('Restarting application…')

    await vi.advanceTimersByTimeAsync(1500)
    await flushPromises()
    expect(wrapper.text()).toContain('Application is available again.')
  })
})
