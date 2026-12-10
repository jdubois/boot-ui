import {computed, onBeforeUnmount, ref, watch} from 'vue'
import {resolveBootUiApiUrl} from './bootUiPath.js'
import {formatLoadError} from './loadError.js'
import {useAutoRefresh} from './useAutoRefresh.js'

const MB = 1024 * 1024

function bytesToMb(bytes) {
  return Math.round(bytes / MB)
}

export function formatBytes(bytes) {
  if (bytes == null || bytes < 0) return 'N/A'
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`
}

export function memoryProgressClass(pct) {
  if (pct >= 90) return 'bg-danger'
  if (pct >= 75) return 'bg-warning'
  return 'bg-success'
}

export function confidenceBadgeClass(confidence) {
  if (confidence === 'High') return 'text-bg-success'
  if (confidence === 'Medium') return 'text-bg-warning'
  if (confidence === 'Low') return 'text-bg-secondary'
  return 'text-bg-secondary'
}

export function useMemoryReport({endpoint = 'api/live-memory', tuningInputs = false, onPeriodicRefresh = null} = {}) {
  const data = ref(null)
  const error = ref(null)
  const lastUpdated = ref(null)
  const totalMemoryMbOverride = ref(null)
  const threadCountOverride = ref(null)
  const headRoomPercentOverride = ref(null)
  const totalMemoryMb = computed({
    get: () =>
      totalMemoryMbOverride.value ??
      (data.value?.calculation ? bytesToMb(data.value.calculation.totalMemoryBytes) : null),
    set: (value) => {
      totalMemoryMbOverride.value = value
    }
  })
  const threadCount = computed({
    get: () => threadCountOverride.value ?? data.value?.calculation?.threadCount ?? null,
    set: (value) => {
      threadCountOverride.value = value
    }
  })
  const headRoomPercent = computed({
    get: () => headRoomPercentOverride.value ?? data.value?.calculation?.headRoomPercent ?? null,
    set: (value) => {
      headRoomPercentOverride.value = value
    }
  })
  const kubernetesBurstableEnabled = ref(false)
  const kubernetesActuatorEnabled = ref(true)
  const inputsInitialized = ref(false)
  let debounceHandle = null
  let initializingInputs = false

  function buildQuery() {
    if (!tuningInputs) return ''
    if (!inputsInitialized.value) return ''
    const params = new URLSearchParams()
    params.set('kubernetesBurstableEnabled', String(kubernetesBurstableEnabled.value))
    params.set('kubernetesActuatorEnabled', String(kubernetesActuatorEnabled.value))
    if (totalMemoryMbOverride.value != null) params.set('totalMemoryMb', String(totalMemoryMbOverride.value))
    if (threadCountOverride.value != null) params.set('threadCount', String(threadCountOverride.value))
    if (headRoomPercentOverride.value != null) params.set('headRoomPercent', String(headRoomPercentOverride.value))
    const query = params.toString()
    return query ? `?${query}` : ''
  }

  async function fetchMemory(options = {}) {
    const wasLoaded = lastUpdated.value != null
    try {
      const res = await fetch(resolveBootUiApiUrl(endpoint + buildQuery()))
      if (!res.ok) throw new Error(`HTTP ${res.status}`)
      const payload = await res.json()
      data.value = payload
      lastUpdated.value = new Date()
      error.value = null
      if (tuningInputs && !inputsInitialized.value && payload.calculation) {
        initializingInputs = true
        kubernetesBurstableEnabled.value = payload.kubernetes?.burstableEnabled ?? false
        kubernetesActuatorEnabled.value = payload.kubernetes?.healthProbesEnabled ?? true
        inputsInitialized.value = true
        queueMicrotask(() => {
          initializingInputs = false
        })
      }
      if (wasLoaded && !options?.debouncedInput && !options?.manual && typeof onPeriodicRefresh === 'function') {
        void Promise.resolve(onPeriodicRefresh()).catch(() => {})
      }
    } catch (e) {
      error.value = formatLoadError(e, 'Unable to load memory data')
    }
  }

  function scheduleReload() {
    if (debounceHandle) clearTimeout(debounceHandle)
    debounceHandle = setTimeout(() => {
      loadAfterCurrent({debouncedInput: true})
    }, 300)
  }

  if (tuningInputs) {
    watch(
      [
        totalMemoryMbOverride,
        threadCountOverride,
        headRoomPercentOverride,
        kubernetesBurstableEnabled,
        kubernetesActuatorEnabled
      ],
      () => {
        if (inputsInitialized.value && !initializingInputs) scheduleReload()
      }
    )
  }

  const {autoRefresh, loading, hasLoaded, initialLoading, load, loadAfterCurrent} = useAutoRefresh(fetchMemory)

  onBeforeUnmount(() => {
    if (debounceHandle) clearTimeout(debounceHandle)
  })

  return {
    data,
    error,
    lastUpdated,
    totalMemoryMb,
    threadCount,
    headRoomPercent,
    kubernetesBurstableEnabled,
    kubernetesActuatorEnabled,
    autoRefresh,
    loading,
    hasLoaded,
    initialLoading,
    load
  }
}
