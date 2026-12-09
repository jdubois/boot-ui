import {flushPromises, mount} from '@vue/test-utils'
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest'

import PoolSizingGuidance from './PoolSizingGuidance.vue'

function samplePool(overrides = {}) {
  return {
    beanName: 'dataSource',
    poolName: 'HikariPool-1',
    implementation: 'HikariCP',
    jdbcUrl: 'jdbc:postgresql://secret-host:5432/orders',
    username: '******',
    minimumIdle: 5,
    maximumPoolSize: 10,
    connectionTimeoutMs: 30000,
    available: true,
    ...overrides
  }
}

function sampleRecommendation(overrides = {}) {
  return {
    beanName: 'dataSource',
    poolName: 'HikariPool-1',
    canonicalDataSource: 'default',
    implementation: 'HikariCP',
    currentMaximumPoolSize: 10,
    currentMinimumIdle: 5,
    connectionTimeoutMs: 30000,
    status: 'CANDIDATE_EXPERIMENT',
    candidateMaximumPoolSize: 16,
    candidateRangeMin: 14,
    candidateRangeMax: 18,
    candidateIsLowerBound: false,
    headline: 'Current maximum: 10 · Candidate experiment: 16 (range 14–18).',
    explanation: 'Observed pool timeouts while all 10 connections were active.',
    runtimeInsightsObservationId: 'pool-demand:1a2b3c4d',
    observed: {
      captureActive: true,
      staleOrIncomplete: false,
      completedCheckouts: 120,
      inFlightCheckouts: 0,
      poolTimeoutFailures: 4,
      connectionErrors: 0,
      unclassifiedFailures: 0,
      peakActiveConnections: 10,
      p99ActiveConnections: 10,
      meanActiveConnections: 7.5,
      peakQueuedWaiters: 6,
      p99QueueWaitMs: 85,
      maxTimeoutWaitMs: 30002,
      nonSqlHoldPercent: 12,
      outboundCallHoldPercent: 4,
      maxConcurrentConnectionsPerRequest: 1
    },
    simulated: {
      model: 'FIFO arrival replay',
      targetQueueWaitP99Ms: 50,
      estimatedConnectionsForTarget: 16,
      targetMet: true,
      lowerBound: false
    },
    fitted: {
      model: 'Universal Scalability Law',
      steadyWindows: 8,
      rSquared: 0.912,
      contentionSigma: 0.045,
      coherencyKappa: 0.0012,
      kappaSignificantAt95: false,
      littleLawFloor: 8,
      diminishingReturnsConnections: 14,
      plateau99Connections: 18,
      estimatedPeakThroughputConnections: null,
      retrogradeObserved: false,
      coLocatedHostCpuConfounded: true
    },
    configuration: {
      framework: 'spring-boot',
      mappingVerified: true,
      propertyKey: 'spring.datasource.hikari.maximum-pool-size',
      snippet: '# Spring Boot: default Hikari datasource\nspring.datasource.hikari.maximum-pool-size=16',
      mappingNote: 'Verified @ConfigurationProperties(prefix = "spring.datasource.hikari") binding on Hikari bean.',
      reloadRequirement:
        'Requires an application restart (or Spring DevTools restart) for the updated pool size to take effect.'
    },
    limitations: [
      'Local development traffic may not match production concurrency, query mix, or network latency.',
      'Check total connection budget across all application replicas (`DB-POOL-002`).'
    ],
    validationSteps: [
      'Verify `replicas * 16` stays safely below the database server `max_connections` (`DB-POOL-002`).',
      'Obtain explicit user authorization before editing configuration files.'
    ],
    ...overrides
  }
}

const RouterLinkStub = {
  props: ['to'],
  template: '<a :data-to="JSON.stringify(to)" v-bind="$attrs"><slot /></a>'
}

describe('PoolSizingGuidance', () => {
  let wrapper

  beforeEach(() => {
    vi.useFakeTimers()
  })

  afterEach(() => {
    wrapper?.unmount()
    wrapper = null
    vi.useRealTimers()
    vi.unstubAllGlobals()
  })

  it('renders loading and error retry states honestly when no recommendation is loaded yet', async () => {
    wrapper = mount(PoolSizingGuidance, {
      props: {
        pool: samplePool(),
        loading: true
      },
      global: {stubs: {RouterLink: RouterLinkStub}}
    })

    expect(wrapper.get('[data-testid="pool-sizing-loading"]').text()).toContain('Loading pool sizing guidance')
    expect(wrapper.find('[data-testid="pool-sizing-copy-config"]').exists()).toBe(false)

    await wrapper.setProps({
      loading: false,
      error: {message: 'HTTP 503 loading sizing'}
    })
    const err = wrapper.get('[data-testid="pool-sizing-error"]')
    expect(err.text()).toContain('HTTP 503 loading sizing')
    await err.get('button').trigger('click')
    expect(wrapper.emitted('retry')).toHaveLength(1)
  })

  it('distinguishes all four recommendation states and omits unverified custom Spring snippets', async () => {
    const cases = [
      {
        status: 'INSUFFICIENT_EVIDENCE',
        label: 'Insufficient evidence',
        candidateMaximumPoolSize: null,
        snippet: null
      },
      {
        status: 'NO_RESIZE_NEEDED',
        label: 'No resize needed',
        candidateMaximumPoolSize: null,
        snippet: null
      },
      {
        status: 'SHORTEN_HOLD_TIME_FIRST',
        label: 'Shorten hold time first',
        candidateMaximumPoolSize: null,
        snippet: null
      },
      {
        status: 'CANDIDATE_EXPERIMENT',
        label: 'Candidate experiment',
        candidateMaximumPoolSize: 16,
        snippet: '# Quarkus: default JDBC datasource\nquarkus.datasource.jdbc.max-size=16'
      }
    ]

    for (const item of cases) {
      wrapper = mount(PoolSizingGuidance, {
        props: {
          pool: samplePool(),
          recommendation: sampleRecommendation({
            status: item.status,
            candidateMaximumPoolSize: item.candidateMaximumPoolSize,
            configuration: {
              framework: 'quarkus',
              mappingVerified: Boolean(item.snippet),
              propertyKey: item.snippet ? 'quarkus.datasource.jdbc.max-size' : null,
              snippet: item.snippet,
              mappingNote: item.snippet
                ? 'Verified Quarkus default Agroal JDBC datasource property.'
                : "Bean 'customDs' has no verified @ConfigurationProperties prefix binding HikariConfig directly.",
              reloadRequirement: 'Requires a Quarkus live reload in dev mode or an application restart.'
            }
          }),
          runtimeInsightsAvailable: true
        },
        global: {stubs: {RouterLink: RouterLinkStub}}
      })

      expect(wrapper.get('[data-testid="pool-sizing-status"]').text()).toBe(item.label)
      if (item.candidateMaximumPoolSize !== null) {
        expect(wrapper.get('[data-testid="pool-sizing-candidate"]').text()).toContain('16')
        expect(wrapper.get('[data-testid="pool-sizing-snippet"]').text()).toBe(item.snippet)
        expect(wrapper.find('[data-testid="pool-sizing-copy-config"]').exists()).toBe(true)
      } else {
        expect(wrapper.get('[data-testid="pool-sizing-candidate"]').text()).toContain('No change proposed')
        expect(wrapper.find('[data-testid="pool-sizing-copy-config"]').exists()).toBe(false)
        expect(wrapper.get('[data-testid="pool-sizing-config-note"]').text()).toContain('customDs')
      }
      wrapper.unmount()
    }
    wrapper = null
  })

  it('keeps measured, simulated, and fitted values distinct and copies configuration with feedback and fallback', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: {writeText}
    })

    wrapper = mount(PoolSizingGuidance, {
      attachTo: document.body,
      props: {
        pool: samplePool(),
        recommendation: sampleRecommendation(),
        framework: 'spring-boot',
        runtimeInsightsAvailable: true
      },
      global: {stubs: {RouterLink: RouterLinkStub}}
    })

    expect(wrapper.get('[data-testid="pool-sizing-measured"]').text()).toContain('120 completed')
    expect(wrapper.get('[data-testid="pool-sizing-measured"]').text()).toContain(
      '12% held outside SQL (4% during outbound calls)'
    )
    expect(wrapper.get('[data-testid="pool-sizing-simulated"]').text()).toContain('FIFO arrival replay: 16 connections')
    expect(wrapper.get('[data-testid="pool-sizing-fitted"]').text()).toContain('Little floor 8')
    expect(wrapper.get('[data-testid="pool-sizing-fitted"]').text()).not.toContain('peak N*')
    expect(wrapper.get('[data-testid="pool-sizing-limitations"]').text()).toContain('DB-POOL-002')

    const viewEvidence = wrapper.get('[data-testid="pool-sizing-view-evidence"]')
    expect(JSON.parse(viewEvidence.attributes('data-to'))).toEqual({
      path: '/runtime-insights',
      query: {theme: 'transactions', insight: 'pool-demand:1a2b3c4d', all: '1'}
    })

    const copyBtn = wrapper.get('[data-testid="pool-sizing-copy-config"]')
    await copyBtn.trigger('click')
    await flushPromises()

    expect(writeText).toHaveBeenCalledWith(
      '# Spring Boot: default Hikari datasource\nspring.datasource.hikari.maximum-pool-size=16'
    )
    expect(copyBtn.text()).toBe('Copied')
    expect(wrapper.get('[role="status"]').text()).toContain('Configuration snippet copied')

    await vi.advanceTimersByTimeAsync(2100)
    expect(copyBtn.text()).toBe('Copy configuration')

    // Clipboard denial surfaces an alert and focuses the snippet pane
    writeText.mockRejectedValueOnce(new Error('denied'))
    await copyBtn.trigger('click')
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('blocked clipboard access')
  })

  it('opens Copy for AI preview without JDBC URLs or credentials and restores focus on Back', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: {writeText}
    })

    wrapper = mount(PoolSizingGuidance, {
      attachTo: document.body,
      props: {
        pool: samplePool(),
        recommendation: sampleRecommendation(),
        framework: 'spring-boot',
        runtimeInsightsAvailable: false
      },
      global: {stubs: {RouterLink: RouterLinkStub}}
    })

    expect(wrapper.find('[data-testid="pool-sizing-view-evidence"]').exists()).toBe(false)

    const copyAiBtn = wrapper.get('[data-testid="pool-sizing-copy-ai"]')
    await copyAiBtn.trigger('click')
    await flushPromises()

    const preview = wrapper.get('.ai-export')
    const markdown = preview.get('textarea').element.value
    expect(markdown).toContain('# BootUI pool sizing: `HikariPool-1`')
    expect(markdown).toContain('## Measured checkout evidence')
    expect(markdown).toContain('4% during outbound HTTP/RPC')
    expect(markdown).toContain('## Simulated FIFO replay (distinct from measured)')
    expect(markdown).toContain('**Candidate pool size:** 16')
    expect(markdown).toContain('## Fitted scalability curve (distinct from measured)')
    expect(markdown).toContain('contention σ=0.045, coherency κ=0.0012')
    expect(markdown).toContain('Little floor 8')
    expect(markdown).not.toContain('undefined')
    expect(markdown).toContain('spring.datasource.hikari.maximum-pool-size=16')
    expect(markdown).toContain('explicit user approval')
    expect(markdown).not.toContain('secret-host')

    await preview.get('.ai-export-copy').trigger('click')
    await flushPromises()
    expect(writeText).toHaveBeenCalledWith(markdown)

    await preview.get('.ai-export-back').trigger('click')
    await flushPromises()
    expect(wrapper.find('.ai-export').exists()).toBe(false)
    expect(document.activeElement).toBe(wrapper.get('[data-testid="pool-sizing-copy-ai"]').element)
  })
})
