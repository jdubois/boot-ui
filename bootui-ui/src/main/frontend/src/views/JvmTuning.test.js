import {flushPromises, mount} from '@vue/test-utils'
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest'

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

  it('organizes JVM and Kubernetes tuning into tabs over one shared memory budget', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(memoryReport())))

    wrapper = mount(JvmTuning)
    await flushPromises()

    expect(fetch).toHaveBeenCalledWith('api/jvm-tuning')
    const tablist = wrapper.get('[role="tablist"]')
    expect(tablist.attributes('aria-label')).toBe('JVM tuning sections')
    const tabs = tablist.findAll('[role="tab"]')
    expect(tabs.map((tab) => tab.text())).toEqual(['Bare metal', 'Kubernetes', 'JVM arguments0'])
    expect(tabs.map((tab) => tab.attributes('aria-selected'))).toEqual(['true', 'false', 'false'])
    expect(tabs.map((tab) => tab.attributes('tabindex'))).toEqual(['0', '-1', '-1'])
    expect(wrapper.findAll('[role="tabpanel"]')).toHaveLength(1)
    expect(wrapper.get('[role="tabpanel"]').attributes('aria-labelledby')).toBe('jvm-tuning-tab-bare-metal')

    const bareMetalText = wrapper.text()
    expect(bareMetalText.indexOf('JVM memory budget')).toBeLessThan(bareMetalText.indexOf('Bare metal JVM options'))
    expect(bareMetalText).toContain('observed committed metadata plus 25%, when available')
    expect(bareMetalText).not.toContain('metaspace sized for')
    expect(bareMetalText).not.toContain('Garbage collector:')
    expect(wrapper.find('#kubernetesBurstableEnabled').exists()).toBe(false)

    const virtualThreadsStatus = wrapper.find('.virtual-threads-status')
    expect(virtualThreadsStatus.classes()).toContain('alert-warning')
    expect(virtualThreadsStatus.text()).toContain('Virtual threads not enabled')
    expect(virtualThreadsStatus.text()).toContain('representative load')
    expect(wrapper.find('#virtualThreadsEnabled').exists()).toBe(false)

    const bareMetalOptions = wrapper.get('.options-box code').text()
    expect(bareMetalOptions).toContain('-Xms512m -Xmx512m')
    expect(bareMetalOptions).not.toContain('spring.threads.virtual.enabled=true')

    const memorySegments = wrapper.findAll('.breakdown-bar .progress-bar')
    expect(
      memorySegments.find((segment) => segment.attributes('title').startsWith('Direct')).attributes('style')
    ).toContain('color: rgb(33, 37, 41)')
    expect(
      memorySegments.find((segment) => segment.attributes('title').startsWith('Thread stacks')).attributes('style')
    ).toContain('color: rgb(33, 37, 41)')

    await tabs[0].trigger('keydown', {key: 'ArrowRight'})
    await flushPromises()

    expect(wrapper.get('#jvm-tuning-tab-kubernetes').attributes('aria-selected')).toBe('true')
    expect(wrapper.get('[role="tabpanel"]').attributes('aria-labelledby')).toBe('jvm-tuning-tab-kubernetes')
    expect(wrapper.find('#jvm-target-memory').exists()).toBe(true)
    expect(wrapper.text()).not.toContain('Bare metal JVM options')

    const kubernetesText = wrapper.text()
    expect(kubernetesText).toContain('1024Mi')
    expect(kubernetesText).toContain('Depends on CPU')
    expect(kubernetesText).not.toContain('Burstable alternative')
    expect(kubernetesText).toContain('Medium model confidence')
    expect(kubernetesText).toContain('CPU request and limit')
    expect(kubernetesText).toContain('OutOfMemoryError: Metaspace')
    expect(wrapper.get('.jvm-sizing-notes').text()).toContain('Sizing notes')
    expect(kubernetesText.indexOf('Deployment snippet')).toBeLessThan(kubernetesText.indexOf('Sizing notes'))
    expect(kubernetesText).toContain('Burstable resources')
    expect(kubernetesText).toContain('Kubernetes health probes')
    expect(wrapper.find('#kubernetesBurstableEnabled').element.checked).toBe(false)
    expect(wrapper.find('#kubernetesActuatorEnabled').element.checked).toBe(true)

    const yamlText = wrapper.get('.options-box code').text()
    expect(yamlText).toContain('JAVA_TOOL_OPTIONS')
    expect(yamlText).toContain('MaxRAMPercentage=50')
    expect(yamlText).toContain('MinRAMPercentage=50')
    expect(yamlText).toContain('MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED')
    expect(yamlText).not.toContain('spring.threads.virtual.enabled=true')
    expect(wrapper.html()).not.toContain('value: &quot;-Xms512m')
    expect(kubernetesText).toContain('50%')
    expect(wrapper.get('.kubernetes-heap-model').text()).toContain('MODEL: 512 MiB heap')
    expect(wrapper.get('.kubernetes-heap-model').text()).toContain('Assumes 1024 MiB memory limit')
    expect(kubernetesText).toContain('Initial RAM percentage: 50%')
    const heapGuidance = wrapper.get('.kubernetes-heap-guidance').text()
    expect(heapGuidance).toContain('Recalculate and replace the snippet whenever the memory limit changes')
    expect(heapGuidance).toContain('not actual JVM -Xmx or a peak-workload guarantee')
    expect(heapGuidance).toContain('JVM alignment/rounding and merged launcher flags')
  })

  it('shows an information bubble when virtual threads are detected', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(memoryReport({virtualThreadsEnabled: true}))))

    wrapper = mount(JvmTuning)
    await flushPromises()

    expect(fetch).toHaveBeenCalledWith('api/jvm-tuning')
    const virtualThreadsStatus = wrapper.find('.virtual-threads-status')
    expect(virtualThreadsStatus.classes()).toContain('jvm-sunken-tile')
    expect(virtualThreadsStatus.classes()).not.toContain('alert-warning')
    expect(virtualThreadsStatus.text()).toContain('Virtual threads enabled')
    expect(virtualThreadsStatus.text()).toContain('conservative platform-thread reserve')
    expect(wrapper.find('#virtualThreadsEnabled').exists()).toBe(false)
    expect(wrapper.text()).toContain('1024 KiB per platform thread')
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

    wrapper = mount(JvmTuning)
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
      const fetchMock = vi.fn().mockResolvedValueOnce(jsonResponse(report)).mockResolvedValue(jsonResponse(changed))
      vi.stubGlobal('fetch', fetchMock)

      wrapper = mount(JvmTuning)
      await flushPromises()
      await selectTab(wrapper, 'kubernetes')
      await wrapper.get('#jvm-target-memory').setValue('2048')
      expect(wrapper.get('.kubernetes-heap-model').text()).toContain('Assumes 1024 MiB memory limit')

      vi.advanceTimersByTime(300)
      await flushPromises()

      expect(fetchMock).toHaveBeenLastCalledWith(
        'api/jvm-tuning?kubernetesBurstableEnabled=false&kubernetesActuatorEnabled=true&totalMemoryMb=2048'
      )
      expect(wrapper.get('.kubernetes-heap-model').text()).toContain('MODEL: 1536.5 MiB heap')
      expect(wrapper.get('.kubernetes-heap-model').text()).toContain('Assumes 2048 MiB memory limit')
      expect(wrapper.get('.kubernetes-heap-model').text()).not.toContain('1024')
      expect(wrapper.text()).toContain('75.024%')
      expect(wrapper.text()).toContain('Initial RAM percentage: 75.024%')
      expect(wrapper.text()).toContain('Detected cgroup memory limit: 1024Mi')
      expect(wrapper.get('.kubernetes-heap-guidance').text()).toContain('merged launcher flags')
      const kubernetesCard = wrapper.findAll('.card').find((card) => card.text().includes('Kubernetes calculator'))
      expect(kubernetesCard.get('.options-box code').text()).toBe(changed.kubernetes.yaml)

      await selectTab(wrapper, 'arguments')
      expect(wrapper.get('#jvm-tuning-tab-arguments').text()).toContain('2')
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

    wrapper = mount(JvmTuning)
    await flushPromises()
    await selectTab(wrapper, 'kubernetes')

    expect(wrapper.get('.kubernetes-heap-model').text()).toContain('MODEL: 2 MiB heap')
    expect(wrapper.get('.kubernetes-heap-model').text()).toContain('Assumes 400 MiB memory limit')
    expect(wrapper.text()).toContain('0.5%')
    expect(wrapper.get('.kubernetes-heap-guidance').text()).toContain('not actual JVM -Xmx')
  })

  it('hides the virtual-threads advisory when no app-wide switch exists (Quarkus)', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(memoryReport({virtualThreadsProperty: null}))))

    wrapper = mount(JvmTuning)
    await flushPromises()

    expect(fetch).toHaveBeenCalledWith('api/jvm-tuning')
    expect(wrapper.find('.virtual-threads-status').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('Virtual threads not enabled')
    await selectTab(wrapper, 'kubernetes')
    expect(wrapper.text()).toContain('Kubernetes health probes')
    expect(wrapper.find('#kubernetesActuatorEnabled').exists()).toBe(true)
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

    wrapper = mount(JvmTuning)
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

    wrapper = mount(JvmTuning)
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

    wrapper = mount(JvmTuning)
    await flushPromises()

    const bareMetalCard = wrapper.findAll('.card').find((card) => card.text().includes('Bare metal JVM options'))
    expect(bareMetalCard.get('.options-box code').text()).toBe(report.suggestedJvmOptions)
    expect(bareMetalCard.get('button').attributes('disabled')).toBeUndefined()

    await selectTab(wrapper, 'kubernetes')
    const kubernetesCard = wrapper.findAll('.card').find((card) => card.text().includes('Kubernetes calculator'))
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
    expect(kubernetesCard.get('button').attributes('disabled')).toBeDefined()
  })

  it('reloads recommendations when Kubernetes toggles are changed', async () => {
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse(memoryReport()))
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mount(JvmTuning)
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
      const bareMetalCard = wrapper.findAll('.card').find((card) => card.text().includes('Bare metal JVM options'))
      expect(wrapper.text()).toContain(invalid.calculation.error)
      expect(bareMetalCard.get('button').attributes('disabled')).toBeDefined()

      await selectTab(wrapper, 'kubernetes')
      const kubernetesCard = wrapper.findAll('.card').find((card) => card.text().includes('Kubernetes calculator'))
      expect(wrapper.text()).toContain(invalid.calculation.error)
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
      expect(kubernetesCard.get('button').attributes('disabled')).toBeDefined()
    }

    wrapper = mount(JvmTuning)
    await flushPromises()
    expect(wrapper.get('#jvm-target-memory').element.value).toBe('2048')
    await expectInvalidDefaultState()

    for (let refresh = 0; refresh < 2; refresh++) {
      vi.advanceTimersByTime(10_000)
      await flushPromises()
      await expectInvalidDefaultState()
      expect(wrapper.text()).not.toContain('-Xms512m')
    }
    // One memory report on mount, two auto-refreshes, and the start-up check once after the first report.
    expect(fetchMock).toHaveBeenCalledTimes(4)
    expect(fetchMock).toHaveBeenCalledWith('api/jvm-tuning/startup-check')
    for (const [url] of fetchMock.mock.calls) {
      const params = new URL(url, 'http://localhost/').searchParams
      expect(params.has('totalMemoryMb')).toBe(false)
      expect(params.has('threadCount')).toBe(false)
      expect(params.has('headRoomPercent')).toBe(false)
    }

    await wrapper.get('#jvm-target-memory').setValue('2048')
    vi.advanceTimersByTime(300)
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      'api/jvm-tuning?kubernetesBurstableEnabled=false&kubernetesActuatorEnabled=true&totalMemoryMb=2048'
    )
    expect(wrapper.text()).not.toContain(invalid.calculation.error)
    expect(wrapper.text()).not.toContain('Adjust calculator inputs until a valid heap is available.')
    expect(wrapper.text()).not.toContain('No memory request generated')
    const kubernetesCard = wrapper.findAll('.card').find((card) => card.text().includes('Kubernetes calculator'))
    expect(kubernetesCard.text()).toContain('Memory request equals limit')
    expect(kubernetesCard.get('.options-box code').text()).toContain('JAVA_TOOL_OPTIONS')
    expect(kubernetesCard.get('button').attributes('disabled')).toBeUndefined()

    await selectTab(wrapper, 'bare-metal')
    const bareMetalCard = wrapper.findAll('.card').find((card) => card.text().includes('Bare metal JVM options'))
    expect(wrapper.text()).toContain('-Xms512m')
    expect(bareMetalCard.get('button').attributes('disabled')).toBeUndefined()
  })

  it('refreshes untouched displayed defaults while preserving only actual sizing overrides', async () => {
    const updated = memoryReport()
    updated.calculation = {...updated.calculation, totalMemoryBytes: 1280 * MB, threadCount: 300, headRoomPercent: 15}
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse(memoryReport()))
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mount(JvmTuning)
    await flushPromises()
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

    expect(fetchMock).toHaveBeenLastCalledWith(
      'api/jvm-tuning?kubernetesBurstableEnabled=false&kubernetesActuatorEnabled=true&totalMemoryMb=704&threadCount=100&headRoomPercent=0'
    )
    expect(wrapper.get('#jvm-target-memory').element.value).toBe('704')
    expect(wrapper.get('#jvm-thread-budget').element.value).toBe('100')
    expect(wrapper.get('#jvm-headroom').element.value).toBe('0')
  })

  it('renders the start-up check tab with finding count once, after the memory report', async () => {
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

    wrapper = mount(JvmTuning)
    await flushPromises()

    const startupTab = wrapper.get('#jvm-tuning-tab-startup')
    expect(startupTab.text()).toContain('Start-up check')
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

    vi.advanceTimersByTime(10_000)
    await flushPromises()
    expect(fetchMock.mock.calls.filter(([url]) => url.includes('startup-check'))).toHaveLength(1)
  })

  it('shows why the start-up check does not apply and hides the tab for an unexpected payload', async () => {
    let startupCheck = {applicable: false, notApplicableReason: 'Runs as a native image.', signals: null, findings: []}
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockImplementation((url) =>
          Promise.resolve(jsonResponse(url.includes('startup-check') ? startupCheck : memoryReport()))
        )
    )

    wrapper = mount(JvmTuning)
    await flushPromises()
    expect(wrapper.get('#jvm-tuning-tab-startup').find('.bootui-tabs__count').exists()).toBe(false)
    await selectTab(wrapper, 'startup')
    expect(wrapper.get('.startup-check').text()).toContain('Runs as a native image.')
    wrapper.unmount()

    startupCheck = {error: 'Not found'}
    wrapper = mount(JvmTuning)
    await flushPromises()
    expect(wrapper.find('#jvm-tuning-tab-startup').exists()).toBe(false)
    expect(wrapper.find('.startup-check').exists()).toBe(false)
    await selectTab(wrapper, 'kubernetes')
    expect(wrapper.text()).toContain('Kubernetes calculator')
  })

  it('offers the shared BootUI memory offload in the header and recalculates after it ran', async () => {
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse(memoryReport()))
    vi.stubGlobal('fetch', fetchMock)

    wrapper = mount(JvmTuning)
    await flushPromises()
    const calls = fetchMock.mock.calls.length

    wrapper.getComponent(PanelHeader).getComponent(MemoryOffloadButton).vm.$emit('offloaded', {reclaimedBytes: 0})
    await flushPromises()

    expect(fetchMock.mock.calls.length).toBe(calls + 1)
  })
})
