import {flushPromises, mount} from '@vue/test-utils'
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest'
import {ref} from 'vue'

import JvmTuning from './JvmTuning.vue'
import MemoryOffloadButton from './components/MemoryOffloadButton.vue'
import PanelHeader from './components/PanelHeader.vue'

const MB = 1024 * 1024

function memoryReport({
  virtualThreadsEnabled = false,
  virtualThreadsProperty = 'spring.threads.virtual.enabled',
  kubernetesBurstableEnabled = false,
  kubernetesActuatorEnabled = true
} = {}) {
  const requestMemory = kubernetesBurstableEnabled ? '768Mi' : '1024Mi'
  const qosClass = kubernetesBurstableEnabled ? 'Burstable' : 'Depends on CPU'
  const javaToolOptions = '-XX:MaxRAMPercentage=50 -XX:MinRAMPercentage=50 -XX:InitialRAMPercentage=50'
  const probeYaml = kubernetesActuatorEnabled
    ? '\n' +
      '  - name: MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED\n' +
      '    value: "true"\n' +
      'startupProbe:\n' +
      '  httpGet:\n' +
      '    path: /actuator/health/liveness\n' +
      '    port: http'
    : ''

  return {
    heap: {name: 'Heap', usedBytes: 128 * MB, committedBytes: 256 * MB, maxBytes: 512 * MB, usedPercent: 25},
    nonHeap: {name: 'Non-Heap', usedBytes: 64 * MB, committedBytes: 128 * MB, maxBytes: -1, usedPercent: 50},
    pools: [{name: 'G1 Eden Space', usedBytes: 32 * MB, committedBytes: 64 * MB, maxBytes: 128 * MB, usedPercent: 25}],
    jvmInputArguments: [],
    suggestedJvmOptions: '-Xms512m -Xmx512m -XX:MaxMetaspaceSize=64m',
    calculation: {
      totalMemoryBytes: 1024 * MB,
      heapBytes: 512 * MB,
      metaspaceBytes: 64 * MB,
      codeCacheBytes: 240 * MB,
      directMemoryBytes: 10 * MB,
      stackBytesPerThread: MB,
      stackBytesTotal: 250 * MB,
      headRoomBytes: 102 * MB,
      fixedRegionsBytes: 564 * MB,
      threadCount: 250,
      loadedClasses: 5000,
      liveThreadCount: 40,
      liveLoadedClassCount: 5000,
      headRoomPercent: 10,
      virtualThreadsEnabled,
      virtualThreadsProperty,
      jvmOptions: '-Xms512m -Xmx512m -XX:MaxMetaspaceSize=64m',
      valid: true,
      error: null
    },
    kubernetes: {
      requestMemoryBytes: kubernetesBurstableEnabled ? 768 * MB : 1024 * MB,
      limitMemoryBytes: 1024 * MB,
      burstableRequestMemoryBytes: 768 * MB,
      currentSnapshotBytes: 432 * MB,
      detectedContainerLimitBytes: 1024 * MB,
      requestMemory,
      limitMemory: '1024Mi',
      burstableRequestMemory: '768Mi',
      currentSnapshotMemory: '432Mi',
      detectedContainerLimitMemory: '1024Mi',
      qosClass,
      confidence: 'Medium',
      warnings: [
        'Memory request equals memory limit. Kubernetes Guaranteed QoS additionally requires equal, non-zero CPU request and limit for every container in the Pod.',
        'Direct memory is modeled from the current direct-buffer usage and is intentionally not hard-capped.',
        'Exceeding the generated MaxMetaspaceSize hard cap can cause OutOfMemoryError: Metaspace.'
      ],
      yaml:
        'resources:\n' +
        '  requests:\n' +
        `    memory: "${requestMemory}"\n` +
        '  limits:\n' +
        '    memory: "1024Mi"\n' +
        'env:\n' +
        '  - name: JAVA_TOOL_OPTIONS\n' +
        '    value: >-\n' +
        `      ${javaToolOptions}` +
        probeYaml,
      maxRamPercentage: 50,
      initialRamPercentage: 50,
      javaToolOptions,
      burstableEnabled: kubernetesBurstableEnabled,
      healthProbesEnabled: kubernetesActuatorEnabled
    }
  }
}

function jsonResponse(body, ok = true, status = 200) {
  return {ok, status, json: () => Promise.resolve(body)}
}

async function selectTab(wrapper, id) {
  await wrapper.get(`#jvm-tuning-tab-${id}`).trigger('click')
  await flushPromises()
}

function mountJvmTuning(options = {}) {
  return mount(JvmTuning, {
    ...options,
    global: {
      ...options.global,
      stubs: {
        RouterLink: {template: '<a><slot /></a>'},
        ...options.global?.stubs
      }
    }
  })
}

describe('JvmTuning', () => {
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

  it('organizes JVM tuning into 7 concise tabs starting with Observe, followed by Startup, Budget, GC & target, Bare metal, Kubernetes, and Compare', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(memoryReport())))

    wrapper = mountJvmTuning()
    await flushPromises()

    expect(fetch).toHaveBeenCalledWith('api/jvm-tuning')
    const tablist = wrapper.get('[role="tablist"]')
    expect(tablist.attributes('aria-label')).toBe('JVM tuning sections')
    const tabs = tablist.findAll('[role="tab"]')
    expect(tabs.map((tab) => tab.text())).toEqual([
      'Observe',
      'Startup',
      'Budget',
      'GC & target',
      'Bare metal',
      'Kubernetes',
      'Compare'
    ])
    expect(tabs.map((tab) => tab.attributes('aria-selected'))).toEqual([
      'true',
      'false',
      'false',
      'false',
      'false',
      'false',
      'false'
    ])
    expect(tabs.map((tab) => tab.attributes('tabindex'))).toEqual(['0', '-1', '-1', '-1', '-1', '-1', '-1'])
    expect(wrapper.findAll('[role="tabpanel"]')).toHaveLength(1)
    expect(wrapper.get('[role="tabpanel"]').attributes('aria-labelledby')).toBe('jvm-tuning-tab-observe')
    expect(wrapper.find('#jvm-target-memory').exists()).toBe(false)

    await tabs[0].trigger('keydown', {key: 'ArrowRight'})
    await flushPromises()

    expect(wrapper.get('#jvm-tuning-tab-startup').attributes('aria-selected')).toBe('true')
    expect(wrapper.get('[role="tabpanel"]').attributes('aria-labelledby')).toBe('jvm-tuning-tab-startup')
    expect(wrapper.text()).toContain('Current JVM Arguments')

    await tabs[1].trigger('keydown', {key: 'ArrowRight'})
    await flushPromises()

    expect(wrapper.get('#jvm-tuning-tab-budget').attributes('aria-selected')).toBe('true')
    expect(wrapper.get('[role="tabpanel"]').attributes('aria-labelledby')).toBe('jvm-tuning-tab-budget')

    const budgetText = wrapper.text()
    expect(budgetText).toContain('JVM memory budget')
    expect(budgetText).toContain('observed committed metadata plus 25%, when available')
    expect(budgetText).not.toContain('metaspace sized for')
    expect(budgetText).not.toContain('Bare metal JVM options')
    expect(wrapper.find('#kubernetesBurstableEnabled').exists()).toBe(false)

    const virtualThreadsStatus = wrapper.find('.virtual-threads-status')
    expect(virtualThreadsStatus.classes()).toContain('alert-warning')
    expect(virtualThreadsStatus.text()).toContain('Virtual threads not enabled')
    expect(virtualThreadsStatus.text()).toContain('representative load')
    expect(wrapper.find('#virtualThreadsEnabled').exists()).toBe(false)

    const memorySegments = wrapper.findAll('.breakdown-bar .progress-bar')
    expect(
      memorySegments.find((segment) => segment.attributes('title').startsWith('Direct')).attributes('style')
    ).toContain('color: rgb(33, 37, 41)')
    expect(
      memorySegments.find((segment) => segment.attributes('title').startsWith('Thread stacks')).attributes('style')
    ).toContain('color: rgb(33, 37, 41)')

    await selectTab(wrapper, 'bare-metal')
    expect(wrapper.get('[role="tabpanel"]').attributes('aria-labelledby')).toBe('jvm-tuning-tab-bare-metal')
    expect(wrapper.find('#jvm-target-memory').exists()).toBe(false)
    const bareMetalOptions = wrapper.get('#bare-metal-options-card .options-box code').text()
    expect(bareMetalOptions).toContain('-Xms512m -Xmx512m')
    expect(bareMetalOptions).not.toContain('spring.threads.virtual.enabled=true')

    await selectTab(wrapper, 'kubernetes')
    expect(wrapper.get('[role="tabpanel"]').attributes('aria-labelledby')).toBe('jvm-tuning-tab-kubernetes')
    expect(wrapper.find('#jvm-target-memory').exists()).toBe(false)
    expect(wrapper.find('#bare-metal-options-card').exists()).toBe(false)

    const kubernetesCard = wrapper.get('#kubernetes-calculator-card')
    const kubernetesText = kubernetesCard.text()
    expect(kubernetesText).toContain('1024Mi')
    expect(kubernetesText).toContain('Depends on CPU')
    expect(kubernetesText).not.toContain('Burstable alternative')
    expect(kubernetesText).toContain('Medium model confidence')
    expect(kubernetesText).toContain('CPU request and limit')
    expect(kubernetesText).toContain('OutOfMemoryError: Metaspace')
    expect(kubernetesCard.get('.jvm-sizing-notes').text()).toContain('Sizing notes')
    expect(kubernetesText.indexOf('Deployment snippet')).toBeLessThan(kubernetesText.indexOf('Sizing notes'))
    expect(kubernetesText).toContain('Burstable resources')
    expect(kubernetesText).toContain('Kubernetes health probes')
    expect(wrapper.find('#kubernetesBurstableEnabled').element.checked).toBe(false)
    expect(wrapper.find('#kubernetesActuatorEnabled').element.checked).toBe(true)

    const yamlText = kubernetesCard.get('.options-box code').text()
    expect(yamlText).toContain('JAVA_TOOL_OPTIONS')
    expect(yamlText).toContain('MaxRAMPercentage=50')
    expect(yamlText).toContain('MinRAMPercentage=50')
    expect(yamlText).toContain('MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED')
    expect(yamlText).not.toContain('spring.threads.virtual.enabled=true')
    expect(wrapper.html()).not.toContain('value: &quot;-Xms512m')
    expect(kubernetesText).toContain('50%')
    expect(kubernetesCard.get('.kubernetes-heap-model').text()).toContain('MODEL: 512 MiB heap')
    expect(kubernetesCard.get('.kubernetes-heap-model').text()).toContain('Assumes 1024 MiB memory limit')
    expect(kubernetesText).toContain('Initial RAM percentage: 50%')
    const heapGuidance = kubernetesCard.get('.kubernetes-heap-guidance').text()
    expect(heapGuidance).toContain('Recalculate and replace the snippet whenever the memory limit changes')
    expect(heapGuidance).toContain('not actual JVM -Xmx or a peak-workload guarantee')
    expect(heapGuidance).toContain('JVM alignment/rounding and merged launcher flags')
  })

  it('shows an information bubble when virtual threads are detected', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(memoryReport({virtualThreadsEnabled: true}))))

    wrapper = mountJvmTuning()
    await flushPromises()
    await selectTab(wrapper, 'budget')

    expect(fetch).toHaveBeenCalledWith('api/jvm-tuning')
    const virtualThreadsStatus = wrapper.find('.virtual-threads-status')
    expect(virtualThreadsStatus.classes()).toContain('jvm-sunken-tile')
    expect(virtualThreadsStatus.classes()).not.toContain('alert-warning')
    expect(virtualThreadsStatus.text()).toContain('Virtual threads enabled')
    expect(virtualThreadsStatus.text()).toContain('conservative platform-thread reserve')
    expect(wrapper.find('#virtualThreadsEnabled').exists()).toBe(false)
    expect(wrapper.text()).toContain('1024 KiB per platform thread')
    await selectTab(wrapper, 'bare-metal')
    const optionsText = wrapper
      .findAll('.options-box code')
      .map((node) => node.text())
      .join('\n')
    expect(optionsText).not.toContain('spring.threads.virtual.enabled=true')
  })

  it('preserves sub-percent heap precision', async () => {
    const report = memoryReport()
    report.calculation.heapBytes = 8 * MB
    report.kubernetes.maxRamPercentage = 0.781
    report.kubernetes.initialRamPercentage = 0.5
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(report)))

    wrapper = mountJvmTuning()
    await flushPromises()
    await selectTab(wrapper, 'kubernetes')

    expect(wrapper.text()).toContain('0.781%')
    expect(wrapper.text()).toContain('Initial RAM percentage: 0.5%')
    expect(wrapper.get('.kubernetes-heap-model').text()).toContain('MODEL: 8 MiB heap')
  })

  it.each(['spring.threads.virtual.enabled', null])(
    'updates MODEL context from the returned calculation and limit, not the detected limit or pending edit (%s)',
    async (virtualThreadsProperty) => {
      const report = memoryReport({virtualThreadsProperty})
      report.jvmInputArguments = ['-Xms256m', '-Xmx256m']
      const changed = memoryReport({virtualThreadsProperty})
      changed.jvmInputArguments = report.jvmInputArguments
      changed.calculation = {...changed.calculation, totalMemoryBytes: 2048 * MB, heapBytes: 1536.5 * MB}
      const javaToolOptions = '-XX:MaxRAMPercentage=75.024 -XX:MinRAMPercentage=75.024 -XX:InitialRAMPercentage=75.024'
      changed.kubernetes = {
        ...changed.kubernetes,
        requestMemoryBytes: 2048 * MB,
        requestMemory: '2048Mi',
        limitMemoryBytes: 2048 * MB,
        limitMemory: '2048Mi',
        maxRamPercentage: 75.024,
        initialRamPercentage: 75.024,
        javaToolOptions,
        yaml: `resources:\n  requests:\n    memory: "2048Mi"\n  limits:\n    memory: "2048Mi"\nenv:\n  - name: JAVA_TOOL_OPTIONS\n    value: >-\n      ${javaToolOptions}`
      }
      const fetchMock = vi.fn().mockImplementation((url) => {
        if (url === 'api/jvm-tuning') {
          return Promise.resolve(jsonResponse(report))
        }
        return Promise.resolve(jsonResponse(changed))
      })
      vi.stubGlobal('fetch', fetchMock)

      wrapper = mountJvmTuning()
      await flushPromises()
      await selectTab(wrapper, 'budget')
      await wrapper.get('#jvm-target-memory').setValue('2048')
      await selectTab(wrapper, 'kubernetes')
      expect(wrapper.get('.kubernetes-heap-model').text()).toContain('Assumes 1024 MiB memory limit')

      vi.advanceTimersByTime(300)
      await flushPromises()

      expect(fetchMock).toHaveBeenCalledWith(
        'api/jvm-tuning?kubernetesBurstableEnabled=false&kubernetesActuatorEnabled=true&totalMemoryMb=2048'
      )
      expect(wrapper.get('.kubernetes-heap-model').text()).toContain('MODEL: 1536.5 MiB heap')
      expect(wrapper.get('.kubernetes-heap-model').text()).toContain('Assumes 2048 MiB memory limit')
      expect(wrapper.get('.kubernetes-heap-model').text()).not.toContain('1024')
      expect(wrapper.text()).toContain('75.024%')
      expect(wrapper.text()).toContain('Initial RAM percentage: 75.024%')
      expect(wrapper.text()).toContain('Detected cgroup memory limit: 1024Mi')
      expect(wrapper.get('.kubernetes-heap-guidance').text()).toContain('merged launcher flags')
      const kubernetesCard = wrapper.get('#kubernetes-calculator-card')
      expect(kubernetesCard.get('.options-box code').text()).toBe(changed.kubernetes.yaml)

      await selectTab(wrapper, 'startup')
      expect(wrapper.text()).toContain('Current JVM Arguments')
      expect(wrapper.text()).toContain('2')
      expect(wrapper.text()).toContain('-Xmx256m')
    }
  )

  it('shows the modeled minimum heap without promoting it to an effective JVM guarantee', async () => {
    const report = memoryReport()
    report.calculation = {...report.calculation, totalMemoryBytes: 400 * MB, heapBytes: 2 * MB}
    report.kubernetes = {
      ...report.kubernetes,
      limitMemoryBytes: 400 * MB,
      limitMemory: '400Mi',
      maxRamPercentage: 0.5,
      initialRamPercentage: 0.5
    }
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(report)))

    wrapper = mountJvmTuning()
    await flushPromises()
    await selectTab(wrapper, 'kubernetes')

    expect(wrapper.get('.kubernetes-heap-model').text()).toContain('MODEL: 2 MiB heap')
    expect(wrapper.get('.kubernetes-heap-model').text()).toContain('Assumes 400 MiB memory limit')
    expect(wrapper.text()).toContain('0.5%')
    expect(wrapper.get('.kubernetes-heap-guidance').text()).toContain('not actual JVM -Xmx')
  })

  it('hides the virtual-threads advisory when no app-wide switch exists (Quarkus)', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(memoryReport({virtualThreadsProperty: null}))))

    wrapper = mountJvmTuning()
    await flushPromises()
    await selectTab(wrapper, 'budget')

    expect(fetch).toHaveBeenCalledWith('api/jvm-tuning')
    expect(wrapper.find('.virtual-threads-status').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('Virtual threads not enabled')
    await selectTab(wrapper, 'kubernetes')
    expect(wrapper.text()).toContain('Kubernetes health probes')
    expect(wrapper.find('#kubernetesActuatorEnabled').exists()).toBe(true)
  })

  it('does not offer framework health endpoints in a standalone application', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(memoryReport({kubernetesActuatorEnabled: false}))))
    wrapper = mountJvmTuning({global: {provide: {panels: ref({platform: 'standalone'})}}})
    await flushPromises()
    await selectTab(wrapper, 'kubernetes')
    expect(wrapper.find('#kubernetesActuatorEnabled').exists()).toBe(false)
    expect(wrapper.find('#kubernetesBurstableEnabled').exists()).toBe(true)
  })

  it('initializes Kubernetes toggles from the memory report', async () => {
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockResolvedValue(
          jsonResponse(memoryReport({kubernetesBurstableEnabled: true, kubernetesActuatorEnabled: false}))
        )
    )

    wrapper = mountJvmTuning()
    await flushPromises()
    await selectTab(wrapper, 'kubernetes')

    expect(wrapper.find('#kubernetesBurstableEnabled').element.checked).toBe(true)
    expect(wrapper.find('#kubernetesActuatorEnabled').element.checked).toBe(false)
    expect(wrapper.text()).toContain('Burstable')
  })

  it('keeps equal-request wording when burstable sizing reaches the limit', async () => {
    const report = memoryReport({kubernetesBurstableEnabled: true})
    report.kubernetes.requestMemoryBytes = report.kubernetes.limitMemoryBytes
    report.kubernetes.requestMemory = report.kubernetes.limitMemory
    report.kubernetes.qosClass = 'Depends on CPU'
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(report)))

    wrapper = mountJvmTuning()
    await flushPromises()
    await selectTab(wrapper, 'kubernetes')

    expect(wrapper.text()).toContain('Memory request equals limit')
    expect(wrapper.text()).toContain('CPU settings also required')
  })

  it('keeps a Kubernetes-only refusal separate from valid bare-metal options', async () => {
    const report = memoryReport({kubernetesBurstableEnabled: true})
    const reason =
      'Insufficient Kubernetes memory budget: the modeled heap plus observed non-heap commitment exceeds the selected memory limit. Review modeled headroom and reservations, or disable Burstable to keep equal memory request and limit.'
    report.nonHeap = {...report.nonHeap, committedBytes: 1024 * MB, usedPercent: 6}
    report.kubernetes = {
      ...report.kubernetes,
      requestMemoryBytes: 0,
      burstableRequestMemoryBytes: 0,
      requestMemory: '',
      burstableRequestMemory: '',
      qosClass: 'Unavailable',
      confidence: 'Low',
      warnings: [reason],
      yaml: '',
      maxRamPercentage: 0,
      initialRamPercentage: 0,
      javaToolOptions: ''
    }
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(report)))

    wrapper = mountJvmTuning()
    await flushPromises()
    await selectTab(wrapper, 'bare-metal')

    const bareMetalCard = wrapper.get('#bare-metal-options-card')
    expect(bareMetalCard.get('.options-box code').text()).toBe(report.suggestedJvmOptions)
    expect(bareMetalCard.get('#bare-metal-copy-btn').attributes('disabled')).toBeUndefined()

    await selectTab(wrapper, 'kubernetes')
    const kubernetesCard = wrapper.get('#kubernetes-calculator-card')
    const copyYamlBtn = kubernetesCard.get('#kubernetes-copy-yaml-btn')
    expect(kubernetesCard.text()).toContain(reason)
    expect(kubernetesCard.text()).toContain('Low model confidence')
    expect(kubernetesCard.findAll('.fs-5').map((value) => value.text())).toEqual([
      '—',
      '1024Mi',
      '—',
      'Unavailable',
      '432Mi'
    ])
    expect(kubernetesCard.text()).toContain('No memory request generated')
    expect(kubernetesCard.text()).toContain('No heap percentage generated')
    expect(kubernetesCard.text()).toContain('No QoS recommendation')
    expect(kubernetesCard.find('.kubernetes-heap-model').exists()).toBe(false)
    expect(kubernetesCard.find('.kubernetes-heap-guidance').exists()).toBe(false)
    for (const claim of [
      'Burstable scheduling request',
      'Memory request equals limit',
      'Max/Min RAM percentage',
      'Determined by memory settings',
      'CPU settings also required',
      'Adjust calculator inputs until a valid heap is available.'
    ]) {
      expect(kubernetesCard.text()).not.toContain(claim)
    }
    expect(kubernetesCard.get('.options-box code').text()).toBe(
      'Kubernetes recommendation is unavailable. Review the sizing notes below.'
    )
    expect(copyYamlBtn.attributes('disabled')).toBeDefined()
  })

  it('reloads recommendations when Kubernetes toggles are changed', async () => {
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse(memoryReport()))
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mountJvmTuning()
    await flushPromises()
    await selectTab(wrapper, 'kubernetes')

    await wrapper.find('#kubernetesBurstableEnabled').setValue(true)
    await wrapper.find('#kubernetesActuatorEnabled').setValue(false)
    vi.advanceTimersByTime(300)
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      'api/jvm-tuning?kubernetesBurstableEnabled=true&kubernetesActuatorEnabled=false'
    )
  })

  it('keeps an invalid untouched default invalid across two refreshes until a real sizing edit', async () => {
    const invalid = memoryReport()
    invalid.calculation = {
      ...invalid.calculation,
      totalMemoryBytes: 2048 * MB,
      threadCount: 1500,
      heapBytes: 0,
      jvmOptions: '',
      valid: false,
      error: 'Insufficient heap budget: the 2048 MiB default cannot request at least 128 MiB.'
    }
    invalid.suggestedJvmOptions = ''
    invalid.kubernetes = {
      ...invalid.kubernetes,
      requestMemoryBytes: 0,
      limitMemoryBytes: 2048 * MB,
      burstableRequestMemoryBytes: 0,
      requestMemory: '',
      limitMemory: '2048Mi',
      burstableRequestMemory: '',
      detectedContainerLimitBytes: null,
      detectedContainerLimitMemory: null,
      qosClass: 'Unavailable',
      confidence: 'Low',
      warnings: [invalid.calculation.error],
      yaml: '',
      maxRamPercentage: 0,
      initialRamPercentage: 0,
      javaToolOptions: ''
    }
    const fetchMock = vi.fn().mockImplementation((url) => {
      const manual = new URL(url, 'http://localhost/').searchParams.has('totalMemoryMb')
      return Promise.resolve(jsonResponse(manual ? memoryReport() : invalid))
    })
    vi.stubGlobal('fetch', fetchMock)
    const expectInvalidDefaultState = async () => {
      await selectTab(wrapper, 'bare-metal')
      const bareMetalCard = wrapper.get('#bare-metal-options-card')
      expect(bareMetalCard.text()).toContain(invalid.calculation.error)
      expect(bareMetalCard.get('#bare-metal-copy-btn').attributes('disabled')).toBeDefined()

      await selectTab(wrapper, 'kubernetes')
      const kubernetesCard = wrapper.get('#kubernetes-calculator-card')
      const copyYamlBtn = kubernetesCard.get('#kubernetes-copy-yaml-btn')
      expect(kubernetesCard.text()).toContain(invalid.calculation.error)
      expect(kubernetesCard.get('.options-box code').text()).toBe(
        'Adjust calculator inputs until a valid heap is available.'
      )
      expect(kubernetesCard.text()).toContain('No memory request generated')
      expect(kubernetesCard.text()).toContain('No heap percentage generated')
      expect(kubernetesCard.text()).toContain('No QoS recommendation')
      expect(kubernetesCard.find('.kubernetes-heap-model').exists()).toBe(false)
      expect(kubernetesCard.find('.kubernetes-heap-guidance').exists()).toBe(false)
      for (const claim of [
        'Burstable scheduling request',
        'Memory request equals limit',
        'Max/Min RAM percentage',
        'Determined by memory settings',
        'CPU settings also required',
        'Kubernetes recommendation is unavailable. Review the sizing notes below.'
      ]) {
        expect(kubernetesCard.text()).not.toContain(claim)
      }
      expect(copyYamlBtn.attributes('disabled')).toBeDefined()
    }

    wrapper = mountJvmTuning()
    await flushPromises()
    await selectTab(wrapper, 'budget')
    expect(wrapper.get('#jvm-target-memory').element.value).toBe('2048')
    await expectInvalidDefaultState()

    for (let refresh = 0; refresh < 2; refresh++) {
      vi.advanceTimersByTime(10_000)
      await flushPromises()
      await expectInvalidDefaultState()
      expect(wrapper.text()).not.toContain('-Xms512m')
    }
    const sizingCalls = fetchMock.mock.calls.filter(
      ([url]) => url === 'api/jvm-tuning' || url.startsWith('api/jvm-tuning?')
    )
    expect(sizingCalls).toHaveLength(3)
    expect(fetchMock).toHaveBeenCalledWith('api/jvm-tuning/startup-check')
    for (const [url] of sizingCalls) {
      const params = new URL(url, 'http://localhost/').searchParams
      expect(params.has('totalMemoryMb')).toBe(false)
      expect(params.has('threadCount')).toBe(false)
      expect(params.has('headRoomPercent')).toBe(false)
    }

    await selectTab(wrapper, 'budget')
    await wrapper.get('#jvm-target-memory').setValue('2048')
    vi.advanceTimersByTime(300)
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      'api/jvm-tuning?kubernetesBurstableEnabled=false&kubernetesActuatorEnabled=true&totalMemoryMb=2048'
    )
    expect(wrapper.text()).not.toContain(invalid.calculation.error)
    await selectTab(wrapper, 'kubernetes')
    expect(wrapper.text()).not.toContain('Adjust calculator inputs until a valid heap is available.')
    expect(wrapper.text()).not.toContain('No memory request generated')
    const kubernetesCard = wrapper.get('#kubernetes-calculator-card')
    const copyYamlBtn = kubernetesCard.get('#kubernetes-copy-yaml-btn')
    expect(kubernetesCard.text()).toContain('Memory request equals limit')
    expect(kubernetesCard.get('.options-box code').text()).toContain('JAVA_TOOL_OPTIONS')
    expect(copyYamlBtn.attributes('disabled')).toBeUndefined()

    await selectTab(wrapper, 'bare-metal')
    const bareMetalCard = wrapper.get('#bare-metal-options-card')
    expect(bareMetalCard.text()).toContain('-Xms512m')
    expect(bareMetalCard.get('#bare-metal-copy-btn').attributes('disabled')).toBeUndefined()
  })

  it('refreshes untouched displayed defaults while preserving only actual sizing overrides', async () => {
    const updated = memoryReport()
    updated.calculation = {...updated.calculation, totalMemoryBytes: 1280 * MB, threadCount: 300, headRoomPercent: 15}
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse(memoryReport()))
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mountJvmTuning()
    await flushPromises()
    await selectTab(wrapper, 'budget')
    await wrapper.get('#jvm-target-memory').setValue('704')
    fetchMock.mockResolvedValue(jsonResponse(updated))
    vi.advanceTimersByTime(300)
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      'api/jvm-tuning?kubernetesBurstableEnabled=false&kubernetesActuatorEnabled=true&totalMemoryMb=704'
    )
    expect(wrapper.get('#jvm-target-memory').element.value).toBe('704')
    expect(wrapper.get('#jvm-thread-budget').element.value).toBe('300')
    expect(wrapper.get('#jvm-headroom').element.value).toBe('15')

    await wrapper.get('#jvm-thread-budget').setValue('100')
    await wrapper.get('#jvm-headroom').setValue('0')
    vi.advanceTimersByTime(300)
    await flushPromises()
    vi.advanceTimersByTime(10_000)
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      'api/jvm-tuning?kubernetesBurstableEnabled=false&kubernetesActuatorEnabled=true&totalMemoryMb=704&threadCount=100&headRoomPercent=0'
    )
    expect(wrapper.get('#jvm-target-memory').element.value).toBe('704')
    expect(wrapper.get('#jvm-thread-budget').element.value).toBe('100')
    expect(wrapper.get('#jvm-headroom').element.value).toBe('0')
  })

  it('renders Startup with start-up finding count once after the memory report, above Current JVM Arguments', async () => {
    const startupCheck = {
      applicable: true,
      notApplicableReason: null,
      signals: {
        jdkFeatureVersion: 25,
        javaVendor: 'Example Vendor',
        launchKind: 'JAR',
        nestedJarClassLoader: true,
        aotCacheRequested: false,
        sharedArchiveMapped: true,
        bootUiAgentAttached: false,
        garbageCollectors: ['G1 Young Generation'],
        availableProcessors: 4,
        maxHeapMb: 512,
        jvmStartTime: 1,
        uptimeMs: 2,
        lazyInitialization: false,
        jspEngine: false,
        tldSkipPatternsConfigured: false,
        startupDurationMs: 4200
      },
      findings: [
        {
          id: 'STARTUP-NESTED-JAR',
          severity: 'MEDIUM',
          title: 'Classes load from nested JARs',
          evidence: 'Application classes load through the Spring Boot nested-JAR class loader (launch form: JAR).',
          suggestion: 'Run from an unpacked layout.',
          verification: 'BootUI no longer reports the nested-JAR class loader.'
        }
      ]
    }
    const fetchMock = vi
      .fn()
      .mockImplementation((url) =>
        Promise.resolve(jsonResponse(url.includes('startup-check') ? startupCheck : memoryReport()))
      )
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mountJvmTuning()
    await flushPromises()

    const startupTab = wrapper.get('#jvm-tuning-tab-startup')
    expect(startupTab.text()).toContain('Startup')
    expect(startupTab.get('.bootui-tabs__count').text()).toBe('1')
    expect(wrapper.find('.startup-check').exists()).toBe(false)

    await selectTab(wrapper, 'startup')

    const card = wrapper.get('.startup-check')
    expect(card.text()).toContain('Start-up check')
    expect(card.text()).toContain('1 finding')
    expect(card.text()).toContain('Executable archive')
    expect(card.text()).toContain('25')
    expect(card.text()).toContain('(Example Vendor)')
    expect(card.text()).toContain(`${(4200).toLocaleString()} ms`)
    expect(card.text()).toContain('STARTUP-NESTED-JAR')
    expect(card.get('.badge').classes()).toContain('text-bg-warning')
    expect(card.text()).toContain('Verify: BootUI no longer reports the nested-JAR class loader.')
    expect(wrapper.text().indexOf('Start-up check')).toBeLessThan(wrapper.text().indexOf('Current JVM Arguments'))

    vi.advanceTimersByTime(10_000)
    await flushPromises()
    expect(fetchMock.mock.calls.filter(([url]) => url.includes('startup-check'))).toHaveLength(1)
  })

  it('shows why the start-up check does not apply and keeps Startup available when startup-check returns an unexpected payload', async () => {
    let startupCheck = {applicable: false, notApplicableReason: 'Runs as a native image.', signals: null, findings: []}
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockImplementation((url) =>
          Promise.resolve(jsonResponse(url.includes('startup-check') ? startupCheck : memoryReport()))
        )
    )

    wrapper = mountJvmTuning()
    await flushPromises()
    expect(wrapper.get('#jvm-tuning-tab-startup').find('.bootui-tabs__count').exists()).toBe(false)
    await selectTab(wrapper, 'startup')
    expect(wrapper.get('.startup-check').text()).toContain('Runs as a native image.')
    wrapper.unmount()

    startupCheck = {error: 'Not found'}
    wrapper = mountJvmTuning()
    await flushPromises()
    expect(wrapper.get('#jvm-tuning-tab-startup').find('.bootui-tabs__count').exists()).toBe(false)
    await selectTab(wrapper, 'startup')
    expect(wrapper.find('.startup-check').exists()).toBe(false)
    expect(wrapper.text()).toContain('Current JVM Arguments')
  })

  it('offers the shared BootUI memory offload in the header and recalculates after it ran', async () => {
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse(memoryReport()))
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mountJvmTuning()
    await flushPromises()
    const calls = fetchMock.mock.calls.length

    wrapper.getComponent(PanelHeader).getComponent(MemoryOffloadButton).vm.$emit('offloaded', {reclaimedBytes: 0})
    await flushPromises()

    expect(fetchMock.mock.calls.length).toBe(calls + 2)
  })

  it('loads Observe on mount, gates GC & target candidates explicitly, and scores Compare inline without committing unrelated drafts', async () => {
    const advisorFixture = {
      status: 'AVAILABLE',
      unavailableReason: null,
      observedJavaFeatureVersion: 21,
      observedJvmVendor: 'Eclipse Adoptium',
      observedVmName: 'OpenJDK 64-Bit Server VM',
      observedAvailableProcessors: 4,
      targetJavaVersion: null,
      targetJvmVendor: null,
      targetCpuCores: null,
      targetMemoryBudgetMb: null,
      objective: null,
      latencySloMs: null,
      maskedJvmInputArguments: ['-Xmx512m'],
      memoryPlanning: {
        budgetFeasible: true,
        infeasibilityReason: null,
        targetBudgetBytes: 1024 * MB,
        modeledReservedBytes: 560 * MB,
        observedHeapUsedBytes: 120 * MB,
        observedHeapCommittedBytes: 256 * MB,
        observedHeapMaxBytes: 512 * MB,
        observedMetaspaceUsedBytes: 40 * MB,
        observedMetaspaceCommittedBytes: 48 * MB,
        observedCodeCacheCommittedBytes: 32 * MB,
        observedDirectBufferUsedBytes: null,
        cgroupLimitBytes: null,
        cgroupCurrentBytes: null,
        recommendedMinHeapBytes: 240 * MB,
        recommendedMaxHeapBytes: 460 * MB,
        heapRangeBasis:
          'Lower starting bound (240 MiB) applies 2.0x headroom to observed post-reclaiming-GC occupancy.',
        initialMaxHeapNote: 'Setting -Xms equal to -Xmx prevents ZGC heap uncommit.',
        metaspaceCapNote: 'A snapshot-derived MaxMetaspaceSize hard cap can trigger OutOfMemoryError: Metaspace.',
        kubernetesRequestsVsLimitsNote: 'requests.memory governs scheduling; limits.memory enforces OOM boundaries.',
        accountingNotes: ['Direct NIO buffer pool metrics are unavailable on this runtime and remain null.'],
        warnings: ['ZGC is running with -Xms equal to -Xmx.']
      },
      workloadEvidence: {
        journalEnabled: true,
        runId: 'run-2',
        windowStartEpochMillis: 15000,
        windowEndEpochMillis: 45000,
        warmupMillis: 15000,
        steadyStateReached: true,
        windowQualificationNote: 'Steady-state window excludes the first 15 s after application readiness.',
        collectorFamily: 'G1',
        collectorBeanNames: ['G1 Young Generation', 'G1 Old Generation'],
        generationalCollector: true,
        organicStwGcCount: 6,
        organicStwGcTotalMillis: 180,
        organicStwGcMaxMillis: 65,
        organicStwGcP95Millis: 55,
        concurrentCycleCount: 0,
        concurrentCycleTotalMillis: 0,
        diagnosticGcExcludedCount: 1,
        unknownOriginGcCount: 0,
        allocationStallCount: 0,
        pauseQuantizationApplies: false,
        liveSetEstimateBytes: 120 * MB,
        liveSetBasis: 'Peak heap occupancy immediately after steady-state old-generation GC.',
        allocationRateBytesPerSec: 32 * MB,
        steadyStateRequestCount: 45,
        steadyStateErrorCount: 0,
        requestThroughputPerSec: 1.5,
        requestLatencyP50Micros: 3200,
        requestLatencyP95Micros: 28000,
        requestLatencyP99Micros: 72000,
        gcOverlappingRequestCount: 3,
        livePlatformThreads: 32,
        peakPlatformThreads: 40,
        cgroupCpuQuotaCores: 2,
        cgroupCpuPeriods: 100,
        cgroupCpuThrottledPeriods: 4,
        cgroupCpuThrottledMillis: 25,
        cgroupMemoryOomEvents: null,
        jfrSessionAvailable: false,
        jfrCpuSamples: null,
        jfrAllocatedBytes: null,
        jfrPinnedEvents: null,
        unavailableSignals: ['opt-in JFR resource profile session (not yet run)'],
        limitations: ['Observations reflect the workload exercised against this JVM so far.']
      },
      candidates: [
        {
          id: 'zgc',
          name: 'Generational ZGC',
          status: 'RECOMMENDED',
          currentCollector: false,
          requiresRestart: true,
          confidence: 'Medium',
          jvmFlags: ['-XX:+UseZGC'],
          summary: 'Candidate to evaluate via controlled run comparison.',
          tradeoffs: ['Consumes concurrent GC CPU threads.'],
          evidence: ['Max organic STW GC pause: 65 ms.'],
          compatibilityNotes: ['Java 25 runs Generational ZGC exclusively (JEP 490).']
        },
        {
          id: 'shenandoah',
          name: 'Generational Shenandoah GC',
          status: 'UNSUPPORTED',
          currentCollector: false,
          requiresRestart: true,
          confidence: 'Low',
          jvmFlags: [],
          summary: 'Oracle JDK builds omit Shenandoah GC.',
          tradeoffs: [],
          evidence: [],
          compatibilityNotes: []
        }
      ],
      runComparison: {
        status: 'CURRENT_BETTER',
        comparable: true,
        recommendedWinner: 'current',
        summary: 'Current run reduced tail latency by at least 15% without regressions.',
        baselineSource: 'baseline-file',
        baselineNote: 'The previous run was read from the baseline file.',
        previousRunId: 'run-1',
        currentRunId: 'run-2',
        previousCollector: 'G1 GC',
        currentCollector: 'Generational ZGC',
        previousMaxHeapBytes: 1024 * MB,
        currentMaxHeapBytes: 1024 * MB,
        previousUnits: 45,
        currentUnits: 45,
        routeMixDistance: 0.02,
        metrics: [
          {
            metric: 'warm_p99_latency',
            label: 'Warm route latency p99',
            previousValue: '80.00 ms',
            currentValue: '20.00 ms',
            delta: '-75.0%',
            assessment: 'IMPROVED'
          }
        ],
        incomparabilityReasons: [],
        limitations: ['Use an open-loop load generator (fixed arrival rate).']
      },
      guidance: ['Treat budget-calculator options and GC candidates as hypotheses.']
    }

    const fetchMock = vi.fn().mockImplementation((url) => {
      if (url.includes('api/jvm-tuning/advisor')) {
        return Promise.resolve(jsonResponse(advisorFixture))
      }
      return Promise.resolve(jsonResponse(memoryReport()))
    })
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mountJvmTuning()
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      'api/jvm-tuning/advisor',
      expect.objectContaining({signal: expect.any(AbortSignal)})
    )

    // Observe tab renders passive workload observations above memory accounting bounds, with unknown direct buffers as 'Unavailable'.
    const observeText = wrapper.text()
    expect(observeText.indexOf('Passive workload & GC observations')).toBeLessThan(
      observeText.indexOf('Memory accounting & heap bounds')
    )
    expect(observeText).toContain('240.0 MB – 460.0 MB')
    expect(observeText).toContain('Unavailable')

    // Primary CTA on Observe navigates to Budget, and Budget's CTA navigates to GC & target.
    await wrapper.get('[data-testid="observe-to-budget-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('#jvm-tuning-tab-budget').attributes('aria-selected')).toBe('true')

    await wrapper.get('[data-testid="budget-to-gc-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('#jvm-tuning-tab-gc').attributes('aria-selected')).toBe('true')

    const gcText = wrapper.text()
    expect(gcText).toContain('Generational ZGC')
    expect(gcText).toContain('-XX:+UseZGC')
    expect(gcText).toContain('Oracle JDK builds omit Shenandoah GC.')
    expect(gcText).toContain('Treat budget-calculator options and GC candidates as hypotheses.')
    expect(wrapper.get('[data-testid="advisor-verdict"]').text()).toContain(
      'Recommended to benchmark: Generational ZGC.'
    )
    expect(wrapper.get('[data-testid="candidate-evaluation-basis"]').text()).toContain(
      'Candidate evaluation basis: Running Java 21 (Eclipse Adoptium) · 2 cgroup quota core(s) · 512.0 MB observed max heap (no advisor target budget set) · objective unspecified'
    )
    expect(wrapper.get('[data-testid="advisor-workload-summary"]').text()).toBe(
      'Observed workload: 45 steady-state requests · 6 organic STW pause(s) · max STW 65 ms (p95 55 ms)'
    )
    expect(wrapper.get('[data-testid="advisor-evidence-confidence"]').text()).toContain('Medium evidence')
    const zgcItem = wrapper.findAll('.candidate-item').find((item) => item.text().includes('Generational ZGC'))
    const shenandoahItem = wrapper
      .findAll('.candidate-item')
      .find((item) => item.text().includes('Generational Shenandoah GC'))
    expect(zgcItem.text()).toContain('Recommended to test')
    expect(
      zgcItem
        .findAll('button')
        .find((b) => b.text().includes('Apply to Bare metal & Kubernetes'))
        .classes()
    ).toContain('btn-primary')
    expect(shenandoahItem.text()).toContain('Unsupported')
    expect(shenandoahItem.text()).not.toContain('evidence')
    expect(shenandoahItem.text()).not.toContain('confidence')

    const resetBtn = wrapper.get('#advisor-reset-btn')
    const evaluateBtn = wrapper.get('#advisor-evaluate-btn')
    expect(resetBtn.attributes('disabled')).toBeDefined()
    expect(evaluateBtn.attributes('disabled')).toBeDefined()
    expect(wrapper.find('[data-testid="unapplied-edits-badge"]').exists()).toBe(false)

    // One-click "Use 1024 MiB from Budget" copies the shared budget into the scenario draft without auto-submitting.
    await wrapper.get('#advisor-use-shared-budget-btn').trigger('click')
    expect(wrapper.get('#advisor-memory-budget').element.value).toBe('1024')
    expect(wrapper.get('[data-testid="unapplied-edits-badge"]').text()).toBe('Unapplied edits')

    // Typing draft target edits marks the form dirty without firing premature requests (even across debounce or auto-refresh).
    await wrapper.get('#advisor-target-jdk').setValue('2')
    vi.advanceTimersByTime(500)
    await flushPromises()
    expect(fetchMock).not.toHaveBeenCalledWith(expect.stringContaining('targetJavaVersion=2'), expect.anything())

    await wrapper.get('#advisor-target-jdk').setValue('25')
    await wrapper.get('#advisor-objective').setValue('LATENCY')
    expect(resetBtn.attributes('disabled')).toBeUndefined()
    expect(evaluateBtn.attributes('disabled')).toBeUndefined()

    // While draft edits are unsubmitted, auto-refresh and manual Refresh panel poll the committed baseline rather than
    // half-edited drafts, and Apply / Copy flags are disabled until Evaluate target is clicked.
    const applyBeforeSubmit = wrapper
      .findAll('button')
      .find((b) => b.text().includes('Apply to Bare metal & Kubernetes'))
    const copyFlagsBeforeSubmit = wrapper.findAll('button').find((b) => b.text().includes('Copy flags'))
    expect(applyBeforeSubmit.attributes('disabled')).toBeDefined()
    expect(copyFlagsBeforeSubmit.attributes('disabled')).toBeDefined()

    const callsBeforeDraftTick = fetchMock.mock.calls.filter(([url]) => url.includes('api/jvm-tuning/advisor')).length
    vi.advanceTimersByTime(10_000)
    await flushPromises()
    wrapper.getComponent(PanelHeader).vm.$emit('refresh')
    await flushPromises()
    const advisorUrlsAfterDraftTick = fetchMock.mock.calls
      .map(([url]) => url)
      .filter((url) => url.includes('api/jvm-tuning/advisor'))
    expect(advisorUrlsAfterDraftTick).toHaveLength(callsBeforeDraftTick + 2)
    expect(advisorUrlsAfterDraftTick.at(-1)).toBe('api/jvm-tuning/advisor')
    expect(advisorUrlsAfterDraftTick.at(-2)).toBe('api/jvm-tuning/advisor')

    // Switching to Compare and clicking Score commits ONLY objective + latencySloMs, keeping draft JDK=25 & budget=1024 uncommitted!
    await selectTab(wrapper, 'comparison')
    expect(wrapper.get('[data-testid="comparison-unapplied-badge"]').text()).toBe('Unapplied edits')
    await wrapper.get('#comparison-latency-slo').setValue('50')
    await wrapper.get('.jvm-comparison-criteria-card form').trigger('submit')
    await flushPromises()
    expect(fetchMock).toHaveBeenLastCalledWith(
      'api/jvm-tuning/advisor?objective=LATENCY&latencySloMs=50',
      expect.objectContaining({signal: expect.any(AbortSignal)})
    )
    expect(wrapper.text()).toContain('Current run outperformed baseline')
    expect(wrapper.text()).toContain('Warm route latency p99')
    expect(wrapper.text()).toContain('-75.0%')
    expect(wrapper.text()).toContain('Improved')

    // Returning to GC & target still shows the unsubmitted targetJavaVersion=25 & memoryBudgetMb=1024 drafts; submitting commits all.
    await selectTab(wrapper, 'gc')
    expect(wrapper.get('[data-testid="unapplied-edits-badge"]').text()).toBe('Unapplied edits')
    await wrapper.get('.jvm-candidates-card form').trigger('submit')
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      'api/jvm-tuning/advisor?targetJavaVersion=25&memoryBudgetMb=1024&objective=LATENCY&latencySloMs=50',
      expect.objectContaining({signal: expect.any(AbortSignal)})
    )
    expect(wrapper.find('[data-testid="unapplied-edits-badge"]').exists()).toBe(false)
    expect(wrapper.get('[data-testid="active-target-badge"]').text()).toBe('Custom target active')
    expect(wrapper.get('#advisor-evaluate-btn').attributes('disabled')).toBeDefined()
    expect(
      wrapper
        .findAll('button')
        .find((b) => b.text().includes('Apply to Bare metal & Kubernetes'))
        .attributes('disabled')
    ).toBeUndefined()
    expect(
      wrapper
        .findAll('button')
        .find((b) => b.text().includes('Copy flags'))
        .attributes('disabled')
    ).toBeUndefined()

    // Auto-refresh tick (10 s) now refreshes using the committed target parameters.
    const callsBeforeTick = fetchMock.mock.calls.filter(([url]) => url.includes('api/jvm-tuning/advisor')).length
    vi.advanceTimersByTime(10_000)
    await flushPromises()
    const callsAfterTick = fetchMock.mock.calls.filter(([url]) => url.includes('api/jvm-tuning/advisor')).length
    expect(callsAfterTick).toBe(callsBeforeTick + 1)
    expect(fetchMock).toHaveBeenLastCalledWith(
      'api/jvm-tuning/advisor?targetJavaVersion=25&memoryBudgetMb=1024&objective=LATENCY&latencySloMs=50',
      expect.objectContaining({signal: expect.any(AbortSignal)})
    )

    // Resetting committed inputs reloads observed defaults immediately.
    await wrapper.get('#advisor-reset-btn').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenLastCalledWith(
      'api/jvm-tuning/advisor',
      expect.objectContaining({signal: expect.any(AbortSignal)})
    )
    expect(wrapper.find('[data-testid="active-target-badge"]').exists()).toBe(false)
  })

  it('ignores out-of-order stale advisor responses, clears scenario cards on HTTP 400, and keeps Observe populated from observedAdvisorReport', async () => {
    let resolveSlowJdk21
    const slowJdk21Promise = new Promise((resolve) => {
      resolveSlowJdk21 = resolve
    })

    const makeAdvisorBody = (flag) => ({
      status: 'AVAILABLE',
      unavailableReason: null,
      observedJavaFeatureVersion: 21,
      observedJvmVendor: 'Eclipse Adoptium',
      observedVmName: 'OpenJDK 64-Bit Server VM',
      observedAvailableProcessors: 4,
      targetJavaVersion: null,
      targetJvmVendor: null,
      targetCpuCores: null,
      targetMemoryBudgetMb: null,
      objective: null,
      latencySloMs: null,
      maskedJvmInputArguments: [],
      memoryPlanning: {
        budgetFeasible: true,
        infeasibilityReason: null,
        targetBudgetBytes: 1024 * MB,
        modeledReservedBytes: 560 * MB,
        observedHeapUsedBytes: 120 * MB,
        observedHeapCommittedBytes: 256 * MB,
        observedHeapMaxBytes: 512 * MB,
        observedMetaspaceUsedBytes: 40 * MB,
        observedMetaspaceCommittedBytes: 48 * MB,
        observedCodeCacheCommittedBytes: 32 * MB,
        observedDirectBufferUsedBytes: null,
        cgroupLimitBytes: null,
        cgroupCurrentBytes: null,
        recommendedMinHeapBytes: 240 * MB,
        recommendedMaxHeapBytes: 460 * MB,
        heapRangeBasis: 'Steady-state post-GC live set.',
        initialMaxHeapNote: null,
        metaspaceCapNote: null,
        kubernetesRequestsVsLimitsNote: null,
        accountingNotes: [],
        warnings: []
      },
      workloadEvidence: {
        journalEnabled: true,
        runId: 'run-obs',
        windowStartEpochMillis: 15000,
        windowEndEpochMillis: 45000,
        warmupMillis: 15000,
        steadyStateReached: true,
        windowQualificationNote: 'Steady-state window active.',
        collectorFamily: 'G1',
        collectorBeanNames: ['G1 Young Generation'],
        generationalCollector: true,
        organicStwGcCount: 3,
        organicStwGcTotalMillis: 40,
        organicStwGcMaxMillis: 18,
        organicStwGcP95Millis: 15,
        concurrentCycleCount: 0,
        concurrentCycleTotalMillis: 0,
        diagnosticGcExcludedCount: 0,
        unknownOriginGcCount: 0,
        allocationStallCount: 0,
        pauseQuantizationApplies: false,
        liveSetEstimateBytes: 96 * MB,
        liveSetBasis: 'Post-GC live set.',
        allocationRateBytesPerSec: 16 * MB,
        steadyStateRequestCount: 40,
        steadyStateErrorCount: 0,
        requestThroughputPerSec: 2.0,
        requestLatencyP50Micros: 2000,
        requestLatencyP95Micros: 8000,
        requestLatencyP99Micros: 15000,
        gcOverlappingRequestCount: 0,
        livePlatformThreads: 28,
        peakPlatformThreads: 32,
        cgroupCpuQuotaCores: null,
        cgroupCpuPeriods: null,
        cgroupCpuThrottledPeriods: null,
        cgroupCpuThrottledMillis: null,
        cgroupMemoryOomEvents: null,
        jfrSessionAvailable: false,
        jfrCpuSamples: null,
        jfrAllocatedBytes: null,
        jfrPinnedEvents: null,
        unavailableSignals: [],
        limitations: []
      },
      candidates: [
        {
          id: 'zgc',
          name: 'Generational ZGC',
          status: 'VIABLE',
          currentCollector: false,
          requiresRestart: true,
          confidence: 'Medium',
          jvmFlags: [flag],
          summary: 'Summary.',
          tradeoffs: [],
          evidence: ['Observed 40 steady-state requests.'],
          compatibilityNotes: []
        }
      ],
      runComparison: {
        status: 'NO_CLEAR_WINNER',
        comparable: true,
        recommendedWinner: null,
        summary: 'Select an optimization objective.',
        baselineSource: 'memory',
        baselineNote: null,
        previousRunId: 'r1',
        currentRunId: 'r2',
        previousCollector: 'G1 GC',
        currentCollector: 'Generational ZGC',
        previousMaxHeapBytes: null,
        currentMaxHeapBytes: null,
        previousUnits: 35,
        currentUnits: 35,
        routeMixDistance: 0.0,
        metrics: [],
        incomparabilityReasons: [],
        limitations: []
      },
      guidance: []
    })

    const fetchMock = vi.fn().mockImplementation((url) => {
      if (url.includes('cpuCores=-1')) {
        return Promise.resolve(
          new Response(JSON.stringify({error: 'cpuCores must be between 1 and 4096.'}), {
            status: 400,
            headers: {'content-type': 'application/json'}
          })
        )
      }
      if (url.includes('targetJavaVersion=21')) {
        return slowJdk21Promise
      }
      if (url.includes('targetJavaVersion=25')) {
        return Promise.resolve(jsonResponse(makeAdvisorBody('-XX:+UseZGC')))
      }
      if (url.includes('api/jvm-tuning/advisor')) {
        return Promise.resolve(jsonResponse(makeAdvisorBody('-XX:+UseG1GC')))
      }
      return Promise.resolve(jsonResponse(memoryReport()))
    })
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mountJvmTuning()
    await flushPromises()
    await selectTab(wrapper, 'gc')

    // Trigger slow JDK 21 request; while in flight, Apply and Copy flags stay locked until the response resolves.
    await wrapper.get('#advisor-target-jdk').setValue('21')
    await wrapper.get('.jvm-candidates-card form').trigger('submit')
    await flushPromises()
    expect(wrapper.get('[data-testid="evaluating-target-badge"]').text()).toBe('Evaluating target…')
    expect(
      wrapper
        .findAll('button')
        .find((b) => b.text().includes('Apply to Bare metal & Kubernetes'))
        .attributes('disabled')
    ).toBeDefined()
    expect(
      wrapper
        .findAll('button')
        .find((b) => b.text().includes('Copy flags'))
        .attributes('disabled')
    ).toBeDefined()

    // Supersede with JDK 25 before JDK 21 resolves.
    await wrapper.get('#advisor-target-jdk').setValue('25')
    await wrapper.get('.jvm-candidates-card form').trigger('submit')
    await flushPromises()
    expect(wrapper.text()).toContain('-XX:+UseZGC')

    // Resolve stale JDK 21 response late — must NOT overwrite JDK 25 flags.
    resolveSlowJdk21(jsonResponse(makeAdvisorBody('-XX:+UseZGC -XX:+ZGenerational')))
    await flushPromises()
    expect(wrapper.find('.candidate-flags').text()).toBe('-XX:+UseZGC')

    // Trigger HTTP 400 — clears stale candidate flags, shows recovery guidance, skips background auto-refresh retries
    // on GC & target, and propagates error to Compare, while Observe stays intact!
    await wrapper.get('#advisor-cpu-cores').setValue('-1')
    await wrapper.get('.jvm-candidates-card form').trigger('submit')
    await flushPromises()
    expect(wrapper.get('.jvm-candidates-card [role="alert"]').text()).toContain('cpuCores must be between 1 and 4096.')
    expect(wrapper.text()).toContain('The submitted target inputs could not be evaluated.')
    expect(wrapper.find('.candidate-flags').exists()).toBe(false)

    const advisorCallsOnError = fetchMock.mock.calls.filter(([url]) => url.includes('api/jvm-tuning/advisor')).length
    vi.advanceTimersByTime(10_000)
    await flushPromises()
    expect(fetchMock.mock.calls.filter(([url]) => url.includes('api/jvm-tuning/advisor'))).toHaveLength(
      advisorCallsOnError
    )

    await selectTab(wrapper, 'comparison')
    expect(wrapper.get('[role="alert"]').text()).toContain('cpuCores must be between 1 and 4096.')
    expect(wrapper.text()).not.toContain('Select an optimization objective.')

    // Observe continues displaying the running JVM's passive evidence and memory planning despite the scenario HTTP 400.
    await selectTab(wrapper, 'observe')
    expect(wrapper.text()).toContain('Passive workload & GC observations')
    expect(wrapper.text()).toContain('240.0 MB – 460.0 MB')
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
  })

  it('applies a selected GC candidate to Bare metal and Kubernetes tabs, warns on non-HotSpot targets, and resets cleanly', async () => {
    const makeAdvisor = ({jdk = null, vendor = null} = {}) => ({
      status: 'AVAILABLE',
      unavailableReason: null,
      observedJavaFeatureVersion: 21,
      observedJvmVendor: 'Eclipse Adoptium',
      observedVmName: 'OpenJDK 64-Bit Server VM',
      observedAvailableProcessors: 4,
      targetJavaVersion: jdk,
      targetJvmVendor: vendor,
      targetCpuCores: null,
      targetMemoryBudgetMb: null,
      objective: null,
      latencySloMs: null,
      maskedJvmInputArguments: [],
      memoryPlanning: null,
      workloadEvidence: null,
      candidates:
        vendor === 'native-image'
          ? [
              {
                id: 'native-image',
                name: 'GraalVM Native Image',
                status: 'CONDITIONAL',
                currentCollector: false,
                requiresRestart: true,
                confidence: 'Medium',
                jvmFlags: [],
                summary: 'Native executable runtime.',
                tradeoffs: [],
                evidence: [],
                compatibilityNotes: []
              }
            ]
          : [
              {
                id: 'zgc',
                name: 'Generational ZGC',
                status: 'RECOMMENDED',
                currentCollector: false,
                requiresRestart: true,
                confidence: 'Medium',
                jvmFlags: jdk === 25 ? ['-XX:+UseZGC'] : ['-XX:+UseZGC', '-XX:+ZGenerational'],
                summary: 'Low-pause collector.',
                tradeoffs: [],
                evidence: [],
                compatibilityNotes: []
              },
              {
                id: 'shenandoah',
                name: 'Generational Shenandoah GC',
                status: vendor === 'oracle' ? 'UNSUPPORTED' : 'VIABLE',
                currentCollector: false,
                requiresRestart: true,
                confidence: 'Medium',
                jvmFlags: vendor === 'oracle' ? [] : ['-XX:+UseShenandoahGC'],
                summary: 'Concurrent collector.',
                tradeoffs: [],
                evidence: [],
                compatibilityNotes: []
              }
            ],
      runComparison: null,
      guidance: []
    })

    const fetchMock = vi.fn().mockImplementation((url) => {
      if (url.includes('api/jvm-tuning/advisor')) {
        const params = new URL(url, 'http://localhost/').searchParams
        const jdk = params.has('targetJavaVersion') ? Number(params.get('targetJavaVersion')) : null
        const vendor = params.get('targetJvmVendor') || null
        return Promise.resolve(jsonResponse(makeAdvisor({jdk, vendor})))
      }
      return Promise.resolve(jsonResponse(memoryReport()))
    })
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mountJvmTuning()
    await flushPromises()
    await selectTab(wrapper, 'gc')

    const applyZgcBtn = wrapper.findAll('button').find((b) => b.text().includes('Apply to Bare metal & Kubernetes'))
    expect(applyZgcBtn.attributes('aria-pressed')).toBe('false')

    await applyZgcBtn.trigger('click')
    await flushPromises()
    expect(applyZgcBtn.attributes('aria-pressed')).toBe('true')
    expect(wrapper.get('[data-testid="applied-gc-banner"]').text()).toContain('-XX:+UseZGC -XX:+ZGenerational')

    // Bare metal and Kubernetes tabs reflect the applied Java 21 Generational ZGC flags.
    await selectTab(wrapper, 'bare-metal')
    expect(wrapper.get('#bare-metal-options-card .options-box code').text()).toBe(
      '-XX:+UseZGC -XX:+ZGenerational -Xms512m -Xmx512m -XX:MaxMetaspaceSize=64m'
    )
    expect(wrapper.text()).toContain('Collector: Generational ZGC')
    expect(wrapper.text()).toContain('elastic ZGC heap uncommit')

    await selectTab(wrapper, 'kubernetes')
    expect(wrapper.get('#kubernetes-calculator-card .options-box code').text()).toContain(
      '-XX:+UseZGC -XX:+ZGenerational -XX:MaxRAMPercentage=50 -XX:MinRAMPercentage=50 -XX:InitialRAMPercentage=50'
    )
    expect(wrapper.get('[data-testid="kubernetes-shared-context"]').text()).toContain('Applied GC: Generational ZGC')

    // Updating target Java version to 25 and submitting Evaluate target updates the applied ZGC flags across tabs.
    await selectTab(wrapper, 'gc')
    await wrapper.get('#advisor-target-jdk').setValue('25')
    await wrapper.get('.jvm-candidates-card form').trigger('submit')
    await flushPromises()

    await selectTab(wrapper, 'bare-metal')
    expect(wrapper.get('#bare-metal-options-card .options-box code').text()).toBe(
      '-XX:+UseZGC -Xms512m -Xmx512m -XX:MaxMetaspaceSize=64m'
    )
    expect(wrapper.get('[data-testid="bare-metal-shared-context"]').text()).toContain('(Java 25)')

    // Applying Shenandoah and submitting vendor=oracle (with target JDK cleared) clears the invalid collector with a
    // single live status announcement and labels vendor-only provenance accurately.
    await selectTab(wrapper, 'gc')
    await wrapper.get('#advisor-target-jdk').setValue('')
    await wrapper.get('.jvm-candidates-card form').trigger('submit')
    await flushPromises()
    const applyShenandoahBtn = wrapper
      .findAll('.candidate-item')
      .find((item) => item.text().includes('Generational Shenandoah GC'))
      .findAll('button')
      .find((b) => b.text().includes('Apply to Bare metal & Kubernetes'))
    await applyShenandoahBtn.trigger('click')
    await wrapper.get('#advisor-target-vendor').setValue('oracle')
    await wrapper.get('.jvm-candidates-card form').trigger('submit')
    await flushPromises()

    const clearedNotices = wrapper
      .findAll('[role="status"]')
      .filter((el) => el.text().includes('Cleared applied collector (Generational Shenandoah GC)'))
    expect(clearedNotices).toHaveLength(1)
    expect(wrapper.get('[data-testid="candidate-evaluation-basis"]').text()).toContain(
      'Running Java 21 · target vendor oracle'
    )
    await selectTab(wrapper, 'bare-metal')
    expect(wrapper.get('#bare-metal-options-card .options-box code').text()).toBe(
      '-Xms512m -Xmx512m -XX:MaxMetaspaceSize=64m'
    )
    expect(wrapper.text()).toContain('Collector unchanged')

    // Evaluating vendor=native-image surfaces explicit non-HotSpot warnings on both Bare metal and Kubernetes.
    await selectTab(wrapper, 'gc')
    await wrapper.get('#advisor-target-vendor').setValue('native-image')
    await wrapper.get('.jvm-candidates-card form').trigger('submit')
    await flushPromises()
    await selectTab(wrapper, 'bare-metal')
    expect(wrapper.get('[data-testid="bare-metal-non-hotspot-warning"]').text()).toContain('GraalVM Native Image')
    await selectTab(wrapper, 'kubernetes')
    expect(wrapper.get('[data-testid="kubernetes-non-hotspot-warning"]').text()).toContain('GraalVM Native Image')

    // Resetting vendor clears the warning; re-applying ZGC and hitting HTTP 400 clears the applied collector cleanly.
    await selectTab(wrapper, 'gc')
    await wrapper.get('#advisor-reset-btn').trigger('click')
    await flushPromises()
    await selectTab(wrapper, 'bare-metal')
    expect(wrapper.find('[data-testid="bare-metal-non-hotspot-warning"]').exists()).toBe(false)

    await selectTab(wrapper, 'gc')
    fetchMock.mockImplementationOnce(() =>
      Promise.resolve(
        new Response(JSON.stringify({error: 'cpuCores must be between 1 and 4096.'}), {
          status: 400,
          headers: {'content-type': 'application/json'}
        })
      )
    )
    const reapplyZgcBtn = wrapper
      .findAll('.candidate-item')
      .find((item) => item.text().includes('Generational ZGC'))
      .findAll('button')
      .find((b) => b.text().includes('Apply to Bare metal & Kubernetes'))
    await reapplyZgcBtn.trigger('click')
    await wrapper.get('#advisor-cpu-cores').setValue('0')
    await wrapper.get('.jvm-candidates-card form').trigger('submit')
    await flushPromises()

    expect(wrapper.text()).toContain('Cleared applied collector (Generational ZGC)')
    await selectTab(wrapper, 'bare-metal')
    expect(wrapper.get('#bare-metal-options-card .options-box code').text()).toBe(
      '-Xms512m -Xmx512m -XX:MaxMetaspaceSize=64m'
    )

    // Compare offers a direct button back to GC & target when a target input caused the HTTP 400.
    await selectTab(wrapper, 'comparison')
    await wrapper.get('[data-testid="comparison-fix-target-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('#jvm-tuning-tab-gc').attributes('aria-selected')).toBe('true')
  })

  it('recovers Observe loading state when initial default request is superseded, preserves calculator edits during slow periodic advisor refresh, renders target budget infeasibility, and handles absent Kubernetes', async () => {
    let resolveInitialDefault
    let initialDefaultPending = true
    let resolvePeriodicAdvisor
    let holdNextAdvisor = false

    const baseMemory = memoryReport()
    delete baseMemory.kubernetes
    const updatedMemory = memoryReport()
    delete updatedMemory.kubernetes
    updatedMemory.calculation = {...updatedMemory.calculation, totalMemoryBytes: 2048 * MB, heapBytes: 1400 * MB}

    const makeBody = ({budgetMb = null, vendor = null, steadyCount = 25} = {}) => ({
      status: 'AVAILABLE',
      unavailableReason: null,
      observedJavaFeatureVersion: 21,
      observedJvmVendor: 'Eclipse Adoptium',
      observedVmName: 'OpenJDK 64-Bit Server VM',
      observedAvailableProcessors: 4,
      targetJavaVersion: null,
      targetJvmVendor: vendor,
      targetCpuCores: null,
      targetMemoryBudgetMb: budgetMb,
      objective: null,
      latencySloMs: null,
      maskedJvmInputArguments: [],
      memoryPlanning: {
        budgetFeasible: budgetMb !== 128,
        infeasibilityReason:
          budgetMb === 128 ? 'Target budget 128 MiB cannot reserve non-heap regions and 250 thread stacks.' : null,
        targetBudgetBytes: (budgetMb ?? 1024) * MB,
        modeledReservedBytes: 560 * MB,
        observedHeapUsedBytes: 120 * MB,
        observedHeapCommittedBytes: 256 * MB,
        observedHeapMaxBytes: 512 * MB,
        observedMetaspaceUsedBytes: 40 * MB,
        observedMetaspaceCommittedBytes: 48 * MB,
        observedCodeCacheCommittedBytes: 32 * MB,
        observedDirectBufferUsedBytes: null,
        cgroupLimitBytes: null,
        cgroupCurrentBytes: null,
        recommendedMinHeapBytes: 240 * MB,
        recommendedMaxHeapBytes: 460 * MB,
        heapRangeBasis: 'Post-GC live set.',
        initialMaxHeapNote: null,
        metaspaceCapNote: null,
        kubernetesRequestsVsLimitsNote: null,
        accountingNotes: [],
        warnings: budgetMb != null ? ['Verify container memory limit matches target budget.'] : []
      },
      workloadEvidence: {
        journalEnabled: true,
        runId: 'run-x',
        windowStartEpochMillis: 15000,
        windowEndEpochMillis: 45000,
        warmupMillis: 15000,
        steadyStateReached: steadyCount >= 20,
        windowQualificationNote: 'Steady-state window.',
        collectorFamily: 'G1',
        collectorBeanNames: ['G1 Young Generation'],
        generationalCollector: true,
        organicStwGcCount: 1,
        organicStwGcTotalMillis: 10,
        organicStwGcMaxMillis: 10,
        organicStwGcP95Millis: 10,
        concurrentCycleCount: 0,
        concurrentCycleTotalMillis: 0,
        diagnosticGcExcludedCount: 0,
        unknownOriginGcCount: 0,
        allocationStallCount: 0,
        pauseQuantizationApplies: false,
        liveSetEstimateBytes: 96 * MB,
        liveSetBasis: 'Post-GC live set.',
        allocationRateBytesPerSec: 8 * MB,
        steadyStateRequestCount: steadyCount,
        steadyStateErrorCount: 0,
        requestThroughputPerSec: 1.0,
        requestLatencyP50Micros: 2000,
        requestLatencyP95Micros: 5000,
        requestLatencyP99Micros: 9000,
        gcOverlappingRequestCount: 0,
        livePlatformThreads: 20,
        peakPlatformThreads: 24,
        cgroupCpuQuotaCores: null,
        cgroupCpuPeriods: null,
        cgroupCpuThrottledPeriods: null,
        cgroupCpuThrottledMillis: null,
        cgroupMemoryOomEvents: null,
        jfrSessionAvailable: false,
        jfrCpuSamples: null,
        jfrAllocatedBytes: null,
        jfrPinnedEvents: null,
        unavailableSignals: [],
        limitations: []
      },
      candidates:
        vendor === 'semeru'
          ? [
              {
                id: 'openj9',
                name: 'Eclipse OpenJ9 GC',
                status: 'CONDITIONAL',
                currentCollector: false,
                requiresRestart: true,
                confidence: 'Medium',
                jvmFlags: [],
                summary: 'OpenJ9 balanced/gencon.',
                tradeoffs: [],
                evidence: [],
                compatibilityNotes: []
              }
            ]
          : [
              {
                id: 'zgc',
                name: 'Generational ZGC',
                status: 'RECOMMENDED',
                currentCollector: false,
                requiresRestart: true,
                confidence: 'Medium',
                jvmFlags: budgetMb === 128 ? [] : ['-XX:+UseZGC'],
                summary: 'Low-pause collector.',
                tradeoffs: [],
                evidence: [],
                compatibilityNotes: []
              }
            ],
      runComparison: null,
      guidance: []
    })

    const fetchMock = vi.fn().mockImplementation((url) => {
      if (url.includes('api/jvm-tuning/advisor')) {
        const params = new URL(url, 'http://localhost/').searchParams
        if (initialDefaultPending && params.toString() === '') {
          initialDefaultPending = false
          return new Promise((resolve) => {
            resolveInitialDefault = resolve
          })
        }
        if (holdNextAdvisor) {
          holdNextAdvisor = false
          return new Promise((resolve) => {
            resolvePeriodicAdvisor = resolve
          })
        }
        const budgetMb = params.has('memoryBudgetMb') ? Number(params.get('memoryBudgetMb')) : null
        const vendor = params.get('targetJvmVendor') || null
        const steadyCount = params.toString() === '' ? 5 : 42
        return Promise.resolve(jsonResponse(makeBody({budgetMb, vendor, steadyCount})))
      }
      if (url.includes('totalMemoryMb=2048')) {
        return Promise.resolve(jsonResponse(updatedMemory))
      }
      return Promise.resolve(jsonResponse(baseMemory))
    })
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mountJvmTuning()
    await flushPromises()

    // Supersede the still-pending initial default advisor request with a custom infeasible target budget.
    await selectTab(wrapper, 'gc')
    await wrapper.get('#advisor-memory-budget').setValue('128')
    await wrapper.get('.jvm-candidates-card form').trigger('submit')
    await flushPromises()
    resolveInitialDefault(jsonResponse(makeBody({steadyCount: 5})))
    await flushPromises()

    // PanelHeader Refresh is NOT stuck disabled, and target-budget infeasibility + warning are displayed!
    expect(wrapper.get('button[aria-label="Refresh panel"]').attributes('disabled')).toBeUndefined()
    expect(wrapper.get('[data-testid="target-budget-infeasible-alert"]').text()).toContain(
      'Target budget 128 MiB cannot reserve non-heap regions and 250 thread stacks.'
    )
    expect(wrapper.get('[data-testid="target-budget-warnings"]').text()).toContain(
      'Verify container memory limit matches target budget.'
    )

    // Returning to Observe triggers loadObservedBaseline cleanly rather than stranding on Loading.
    await selectTab(wrapper, 'observe')
    expect(wrapper.text()).toContain('Passive workload & GC observations')

    // Compare uses the fresher scenario workloadEvidence (42 req -> Steady-state ready) over stale observed (5 req).
    await selectTab(wrapper, 'comparison')
    expect(wrapper.text()).toContain('Steady-state ready (42 req)')

    // Absent Kubernetes hides the Kubernetes tab and View Kubernetes button, renders "Applied to Bare metal:", and shows OpenJ9 warning on Bare metal.
    expect(wrapper.find('#jvm-tuning-tab-kubernetes').exists()).toBe(false)
    await selectTab(wrapper, 'gc')
    await wrapper.get('#advisor-memory-budget').setValue('2048')
    await wrapper.get('.jvm-candidates-card form').trigger('submit')
    await flushPromises()
    const applyBtn = wrapper.findAll('button').find((b) => b.text().includes('Apply to Bare metal'))
    await applyBtn.trigger('click')
    expect(wrapper.get('[data-testid="applied-gc-banner"]').text()).toContain('Applied to Bare metal:')
    expect(wrapper.findAll('button').some((b) => b.text() === 'View Kubernetes')).toBe(false)

    await wrapper.get('#advisor-target-vendor').setValue('semeru')
    await wrapper.get('.jvm-candidates-card form').trigger('submit')
    await flushPromises()
    await selectTab(wrapper, 'bare-metal')
    expect(wrapper.get('[data-testid="bare-metal-non-hotspot-warning"]').text()).toContain(
      'Eclipse OpenJ9 / IBM Semeru'
    )

    // Editing #jvm-target-memory during an in-flight periodic advisor refresh is never dropped and does not refetch advisor.
    await selectTab(wrapper, 'gc')
    holdNextAdvisor = true
    vi.advanceTimersByTime(10_000)
    await flushPromises()
    const advisorCallsBeforeCalcEdit = fetchMock.mock.calls.filter(([url]) =>
      url.includes('api/jvm-tuning/advisor')
    ).length

    await selectTab(wrapper, 'budget')
    await wrapper.get('#jvm-target-memory').setValue('2048')
    vi.advanceTimersByTime(300)
    await flushPromises()

    expect(
      fetchMock.mock.calls.some(([url]) => url.includes('api/jvm-tuning?') && url.includes('totalMemoryMb=2048'))
    ).toBe(true)
    expect(fetchMock.mock.calls.filter(([url]) => url.includes('api/jvm-tuning/advisor'))).toHaveLength(
      advisorCallsBeforeCalcEdit
    )
    resolvePeriodicAdvisor(jsonResponse(makeBody({budgetMb: 2048, vendor: 'semeru'})))
    await flushPromises()
  })

  it('heals a failed initial advisor load on Observe refresh, clears budget-dropped GC notice once budget recovers, and renders Budget fallback when calculation is absent', async () => {
    let failAdvisorOnce = true
    const smallMemory = memoryReport()
    smallMemory.calculation = {...smallMemory.calculation, totalMemoryBytes: 700 * MB, heapBytes: 256 * MB}
    const advisorBody = {
      status: 'AVAILABLE',
      unavailableReason: null,
      observedJavaFeatureVersion: 21,
      observedJvmVendor: 'Eclipse Adoptium',
      observedVmName: 'OpenJDK 64-Bit Server VM',
      observedAvailableProcessors: 4,
      targetJavaVersion: null,
      targetJvmVendor: null,
      targetCpuCores: null,
      targetMemoryBudgetMb: null,
      objective: null,
      latencySloMs: null,
      maskedJvmInputArguments: [],
      memoryPlanning: null,
      workloadEvidence: {
        journalEnabled: true,
        runId: 'r-ok',
        windowStartEpochMillis: 15000,
        windowEndEpochMillis: 45000,
        warmupMillis: 15000,
        steadyStateReached: true,
        windowQualificationNote: 'Steady-state window.',
        collectorFamily: 'G1',
        collectorBeanNames: ['G1 Young Generation'],
        generationalCollector: true,
        organicStwGcCount: 1,
        organicStwGcTotalMillis: 8,
        organicStwGcMaxMillis: 8,
        organicStwGcP95Millis: 8,
        concurrentCycleCount: 0,
        concurrentCycleTotalMillis: 0,
        diagnosticGcExcludedCount: 0,
        unknownOriginGcCount: 0,
        allocationStallCount: 0,
        pauseQuantizationApplies: false,
        liveSetEstimateBytes: 80 * MB,
        liveSetBasis: 'Post-GC live set.',
        allocationRateBytesPerSec: 8 * MB,
        steadyStateRequestCount: 35,
        steadyStateErrorCount: 0,
        requestThroughputPerSec: 1.0,
        requestLatencyP50Micros: 2000,
        requestLatencyP95Micros: 5000,
        requestLatencyP99Micros: 9000,
        gcOverlappingRequestCount: 0,
        livePlatformThreads: 20,
        peakPlatformThreads: 24,
        cgroupCpuQuotaCores: null,
        cgroupCpuPeriods: null,
        cgroupCpuThrottledPeriods: null,
        cgroupCpuThrottledMillis: null,
        cgroupMemoryOomEvents: null,
        jfrSessionAvailable: false,
        jfrCpuSamples: null,
        jfrAllocatedBytes: null,
        jfrPinnedEvents: null,
        unavailableSignals: [],
        limitations: []
      },
      candidates: [
        {
          id: 'zgc',
          name: 'Generational ZGC',
          status: 'RECOMMENDED',
          currentCollector: false,
          requiresRestart: true,
          confidence: 'Medium',
          jvmFlags: ['-XX:+UseZGC'],
          summary: 'Low-pause collector.',
          tradeoffs: [],
          evidence: [],
          compatibilityNotes: []
        }
      ],
      runComparison: null,
      guidance: []
    }

    let noCalculation = false
    const fetchMock = vi.fn().mockImplementation((url) => {
      if (url.includes('api/jvm-tuning/advisor')) {
        if (failAdvisorOnce) {
          failAdvisorOnce = false
          return Promise.resolve(
            new Response(JSON.stringify({error: 'Service temporarily unavailable.'}), {
              status: 503,
              headers: {'content-type': 'application/json'}
            })
          )
        }
        return Promise.resolve(jsonResponse(advisorBody))
      }
      if (noCalculation) {
        const absent = memoryReport()
        absent.calculation = null
        return Promise.resolve(jsonResponse(absent))
      }
      if (url.includes('totalMemoryMb=700')) {
        return Promise.resolve(jsonResponse(smallMemory))
      }
      return Promise.resolve(jsonResponse(memoryReport()))
    })
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mountJvmTuning()
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('Service temporarily unavailable.')

    // Manual Refresh panel on Observe recovers BOTH Observe AND GC & target / Compare!
    wrapper.getComponent(PanelHeader).vm.$emit('refresh')
    await flushPromises()
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    expect(wrapper.text()).toContain('Passive workload & GC observations')

    await selectTab(wrapper, 'gc')
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    const applyBtn = wrapper.findAll('button').find((b) => b.text().includes('Apply to Bare metal & Kubernetes'))
    await applyBtn.trigger('click')
    expect(applyBtn.attributes('aria-pressed')).toBe('true')

    // Shrinking Budget to 700 MiB (256 MiB heap < 384 MiB ZGC floor) clears ZGC and displays appliedGcNotice on Budget,
    // Bare metal, and Kubernetes; restoring 1024 MiB automatically clears the stale notice!
    await selectTab(wrapper, 'budget')
    await wrapper.get('#jvm-target-memory').setValue('700')
    vi.advanceTimersByTime(300)
    await flushPromises()
    expect(wrapper.get('.alert[role="status"]').text()).toContain("below ZGC's 384 MiB minimum")

    await selectTab(wrapper, 'bare-metal')
    expect(wrapper.get('.alert[role="status"]').text()).toContain("below ZGC's 384 MiB minimum")
    await selectTab(wrapper, 'kubernetes')
    expect(wrapper.get('.alert[role="status"]').text()).toContain("below ZGC's 384 MiB minimum")

    await selectTab(wrapper, 'budget')
    await wrapper.get('#jvm-target-memory').setValue('1024')
    vi.advanceTimersByTime(300)
    await flushPromises()
    expect(wrapper.text()).not.toContain("below ZGC's 384 MiB minimum")

    // Absent calculation on Budget renders UnavailableState without a native title tooltip attribute.
    wrapper.unmount()
    noCalculation = true
    wrapper = mountJvmTuning()
    await flushPromises()
    await selectTab(wrapper, 'budget')
    expect(wrapper.text()).toContain('Memory calculation data is not available for this runtime.')
    expect(wrapper.get('[role="alert"]').attributes('title')).toBeUndefined()
  })

  it('lists local development suggestions apart from collector flags and keeps Kubernetes for the development objective', async () => {
    const advisor = (objective) => ({
      status: 'AVAILABLE',
      unavailableReason: null,
      observedJavaFeatureVersion: 25,
      observedJvmVendor: 'Eclipse Adoptium',
      observedVmName: 'OpenJDK 64-Bit Server VM',
      observedAvailableProcessors: 8,
      targetJavaVersion: null,
      targetJvmVendor: null,
      targetCpuCores: null,
      targetMemoryBudgetMb: null,
      objective,
      latencySloMs: null,
      maskedJvmInputArguments: [],
      memoryPlanning: null,
      workloadEvidence: null,
      candidates: [
        {
          id: 'serial',
          name: 'Serial GC',
          status: 'VIABLE',
          currentCollector: false,
          requiresRestart: true,
          confidence: 'Low',
          jvmFlags: ['-XX:+UseSerialGC'],
          summary: 'Lightest choice for local development.',
          tradeoffs: [],
          evidence: [],
          compatibilityNotes: []
        }
      ],
      runComparison: null,
      guidance: [],
      developmentAdvice:
        objective === 'DEVELOPMENT'
          ? [
              {
                id: 'DEV-TIERED-C1',
                title: 'Compile with the fast JIT tier only',
                detail: 'Shortens start-up and lowers CPU use.',
                jvmFlags: ['-XX:TieredStopAtLevel=1'],
                applied: true
              },
              {
                id: 'DEV-CDS',
                title: 'Reuse loaded classes across JVM restarts',
                detail: 'The JVM writes a class data archive on the first run.',
                jvmFlags: ['-XX:+AutoCreateSharedArchive', '-XX:SharedArchiveFile=target/app.jsa'],
                applied: false
              }
            ]
          : []
    })
    const fetchMock = vi.fn().mockImplementation((url) => {
      if (url.includes('api/jvm-tuning/advisor')) {
        return Promise.resolve(jsonResponse(advisor(url.includes('objective=DEVELOPMENT') ? 'DEVELOPMENT' : null)))
      }
      return Promise.resolve(jsonResponse(memoryReport()))
    })
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mountJvmTuning()
    await flushPromises()
    expect(wrapper.find('#jvm-tuning-tab-kubernetes').exists()).toBe(true)

    await selectTab(wrapper, 'gc')
    expect(wrapper.find('[data-testid="development-advice"]').exists()).toBe(false)
    await wrapper.get('#advisor-objective').setValue('DEVELOPMENT')
    await wrapper.get('.jvm-candidates-card form').trigger('submit')
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      'api/jvm-tuning/advisor?objective=DEVELOPMENT',
      expect.objectContaining({signal: expect.any(AbortSignal)})
    )
    const advice = wrapper.get('[data-testid="development-advice"]')
    expect(advice.text()).toContain('Local development only')
    expect(advice.text()).toContain('-XX:TieredStopAtLevel=1')
    const adviceItems = advice.findAll('.candidate-item')
    expect(adviceItems[0].text()).toContain('Already in use')
    expect(adviceItems[1].text()).not.toContain('Already in use')
    expect(wrapper.find('#jvm-tuning-tab-kubernetes').exists()).toBe(true)
    const applyButton = wrapper.findAll('button').find((b) => b.text().startsWith('Apply to Bare metal'))
    expect(applyButton.text()).toBe('Apply to Bare metal & Kubernetes')

    await selectTab(wrapper, 'bare-metal')
    expect(wrapper.get('#bare-metal-options-card').text()).not.toContain('TieredStopAtLevel')

    await selectTab(wrapper, 'kubernetes')
    expect(wrapper.get('#jvm-tuning-panel-kubernetes').text()).not.toContain('TieredStopAtLevel')

    await selectTab(wrapper, 'comparison')
    expect(wrapper.get('[data-testid="comparison-development-hint"]').text()).toContain('two cold JVM starts')
  })

  it('explains why keeping the active collector is recommended, explains Low evidence confidence once, and differentiates card button hierarchy on lightly loaded apps', async () => {
    const sampleAppAdvisor = {
      status: 'AVAILABLE',
      unavailableReason: null,
      observedJavaFeatureVersion: 25,
      observedJvmVendor: 'Eclipse Adoptium',
      observedVmName: 'OpenJDK 64-Bit Server VM',
      observedAvailableProcessors: 8,
      targetJavaVersion: null,
      targetJvmVendor: null,
      targetCpuCores: null,
      targetMemoryBudgetMb: null,
      objective: null,
      latencySloMs: null,
      maskedJvmInputArguments: [],
      memoryPlanning: null,
      workloadEvidence: {
        journalEnabled: true,
        runId: 'sample-1',
        windowStartEpochMillis: 15000,
        windowEndEpochMillis: 25000,
        warmupMillis: 15000,
        steadyStateReached: true,
        windowQualificationNote: 'Steady-state window.',
        collectorFamily: 'G1',
        collectorBeanNames: ['G1 Young Generation', 'G1 Old Generation'],
        generationalCollector: true,
        organicStwGcCount: 1,
        organicStwGcTotalMillis: 6,
        organicStwGcMaxMillis: 6,
        organicStwGcP95Millis: null,
        concurrentCycleCount: 0,
        concurrentCycleTotalMillis: 0,
        diagnosticGcExcludedCount: 0,
        unknownOriginGcCount: 0,
        allocationStallCount: 0,
        pauseQuantizationApplies: false,
        liveSetEstimateBytes: null,
        liveSetBasis: 'Young GC only.',
        allocationRateBytesPerSec: 4 * MB,
        steadyStateRequestCount: 3,
        steadyStateErrorCount: 0,
        requestThroughputPerSec: 0.3,
        requestLatencyP50Micros: 2000,
        requestLatencyP95Micros: 4000,
        requestLatencyP99Micros: 5000,
        gcOverlappingRequestCount: 0,
        livePlatformThreads: 28,
        peakPlatformThreads: 30,
        cgroupCpuQuotaCores: null,
        cgroupCpuPeriods: null,
        cgroupCpuThrottledPeriods: null,
        cgroupCpuThrottledMillis: null,
        cgroupMemoryOomEvents: null,
        jfrSessionAvailable: false,
        jfrCpuSamples: null,
        jfrAllocatedBytes: null,
        jfrPinnedEvents: null,
        unavailableSignals: [],
        limitations: []
      },
      candidates: [
        {
          id: 'g1',
          name: 'G1 GC',
          status: 'BASELINE',
          currentCollector: true,
          requiresRestart: false,
          confidence: 'Low',
          jvmFlags: ['-XX:+UseG1GC'],
          summary: 'No reason to switch yet: keep G1 GC unless representative traffic shows GC pauses missing target.',
          tradeoffs: ['Balances throughput, footprint, and bounded pause targets.'],
          evidence: ['Observed 3/20 post-warmup HTTP requests.'],
          compatibilityNotes: ['Flags target the running JVM Java 25.']
        },
        {
          id: 'zgc',
          name: 'Generational ZGC',
          status: 'VIABLE',
          currentCollector: false,
          requiresRestart: true,
          confidence: 'Low',
          jvmFlags: ['-XX:+UseZGC'],
          summary: 'Use for sub-millisecond pause ceilings.',
          tradeoffs: ['Consumes concurrent GC CPU threads.'],
          evidence: ['Observed 3/20 post-warmup HTTP requests.'],
          compatibilityNotes: ['Java 25 runs Generational ZGC exclusively (JEP 490).']
        },
        {
          id: 'serial',
          name: 'Serial GC',
          status: 'NOT_RECOMMENDED',
          currentCollector: false,
          requiresRestart: true,
          confidence: 'Low',
          jvmFlags: [],
          summary: 'Not recommended on multi-core services.',
          tradeoffs: ['Lowest collector native-memory footprint.'],
          evidence: ['Observed 3/20 post-warmup HTTP requests.'],
          compatibilityNotes: []
        }
      ],
      runComparison: null,
      guidance: ['Benchmark collector or heap changes before adopting them in production.']
    }

    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockImplementation((url) =>
          Promise.resolve(jsonResponse(url.includes('api/jvm-tuning/advisor') ? sampleAppAdvisor : memoryReport()))
        )
    )

    wrapper = mountJvmTuning()
    await flushPromises()
    await selectTab(wrapper, 'gc')

    // Top-level verdict explicitly recommends keeping G1 GC.
    const verdict = wrapper.get('[data-testid="advisor-verdict"]').text()
    expect(verdict).toContain('Recommendation: Keep G1 GC (active default).')
    expect(verdict).toContain('20+ post-warmup requests')

    // Basis banner explains Low confidence once with exact progress (3/20) and deduplicated workload stats.
    expect(wrapper.get('[data-testid="advisor-workload-summary"]').text()).toBe(
      'Observed workload: 3/20 post-warmup requests · 1 organic STW pause(s) · max STW 6 ms'
    )
    const confidenceRow = wrapper.get('[data-testid="advisor-evidence-confidence"]').text()
    expect(confidenceRow).toContain('Preliminary evidence')
    expect(confidenceRow).toContain(
      'Set Target Java version and run 20+ post-warmup requests (currently 3/20) to reach Medium.'
    )

    const items = wrapper.findAll('.candidate-item')
    expect(items).toHaveLength(3)
    const [g1Card, zgcCard, serialCard] = items

    // G1 wears one green 'Keep current (active)' badge without duplicate 'Active in this JVM' or repeated confidence badges.
    expect(g1Card.text()).toContain('Keep current (active)')
    expect(g1Card.text()).not.toContain('Active in this JVM')
    expect(g1Card.text()).not.toContain('Low confidence')
    expect(g1Card.text()).not.toContain('Preliminary evidence')
    expect(g1Card.find('.badge').classes()).toContain('text-bg-success')
    expect(
      g1Card
        .findAll('button')
        .find((b) => b.text().includes('Apply to Bare metal & Kubernetes'))
        .classes()
    ).toContain('btn-outline-secondary')

    // ZGC wears 'Alternative' with outline button, and <details> focuses on tradeoffs & compatibility without duplicating evidence.
    expect(zgcCard.text()).toContain('Alternative')
    expect(zgcCard.text()).not.toContain('Preliminary evidence')
    expect(
      zgcCard
        .findAll('button')
        .find((b) => b.text().includes('Apply to Bare metal & Kubernetes'))
        .classes()
    ).toContain('btn-outline-secondary')
    expect(zgcCard.find('details summary').text()).toBe('Tradeoffs & JDK compatibility')
    expect(zgcCard.find('details').text()).not.toContain('Observed 3/20 post-warmup HTTP requests.')

    // Serial GC ('Not recommended') never carries a confidence badge.
    expect(serialCard.text()).toContain('Not recommended')
    expect(serialCard.text()).not.toContain('Preliminary evidence')
    expect(serialCard.text()).not.toContain('confidence')
  })
})
