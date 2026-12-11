<script setup>
import {computed, nextTick, onBeforeUnmount, ref, watch} from 'vue'
import JvmGcAdvisorTab from './components/JvmGcAdvisorTab.vue'
import JvmObserveTab from './components/JvmObserveTab.vue'
import JvmRunComparisonTab from './components/JvmRunComparisonTab.vue'
import LowFootprintBanner from './components/LowFootprintBanner.vue'
import MemoryOffloadButton from './components/MemoryOffloadButton.vue'
import PanelHeader from './components/PanelHeader.vue'
import PanelSkeleton from './components/PanelSkeleton.vue'
import PanelTabs from './components/PanelTabs.vue'
import StartupCheckCard from './components/StartupCheckCard.vue'
import UnavailableState from './components/UnavailableState.vue'
import {resolveBootUiApiUrl} from '../utils/bootUiPath.js'
import {formatNumber} from '../utils/format.js'
import {useCopyToClipboard} from '../utils/useCopyToClipboard.js'
import {confidenceBadgeClass, formatBytes, useMemoryReport} from '../utils/memoryReport.js'

const {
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
  initialLoading,
  load
} = useMemoryReport({
  endpoint: 'api/jvm-tuning',
  tuningInputs: true,
  onPeriodicRefresh: handlePeriodicAdvisorRefresh
})
const {copiedKey, copyToClipboard} = useCopyToClipboard(2000)

const activeTab = ref('observe')
const startupReport = ref(null)
let startupCheckRequested = false

const observedAdvisorReport = ref(null)
const observedBaselineLoading = ref(false)
const observedAdvisorError = ref(null)

const advisorReport = ref(null)
const advisorLoading = ref(false)
const advisorLoadIsDefault = ref(false)
const advisorError = ref(null)
const observedAdvisorLoading = computed(
  () => observedBaselineLoading.value || (advisorLoading.value && advisorLoadIsDefault.value)
)
const advisorTargetJdk = ref('')
const advisorTargetVendor = ref('')
const advisorCpuCores = ref('')
const advisorMemoryBudgetMb = ref('')
const advisorObjective = ref('')
const advisorLatencySloMs = ref('')
const committedAdvisorInputs = ref(emptyAdvisorInputs())
const appliedGc = ref(null)
const appliedGcNotice = ref(null)
const budgetClearedGc = ref(null)
const advisorSyncPending = ref(false)
let advisorRequested = false
let advisorRequestSeq = 0
let advisorAbortController = null
let observedGeneration = 0
let observedAbortController = null

function emptyAdvisorInputs() {
  return {
    targetJavaVersion: '',
    targetJvmVendor: '',
    cpuCores: '',
    memoryBudgetMb: '',
    objective: '',
    latencySloMs: ''
  }
}

function normalizeAdvisorInput(value) {
  return value == null ? '' : String(value).trim()
}

const draftAdvisorInputs = computed(() => ({
  targetJavaVersion: normalizeAdvisorInput(advisorTargetJdk.value),
  targetJvmVendor: normalizeAdvisorInput(advisorTargetVendor.value),
  cpuCores: normalizeAdvisorInput(advisorCpuCores.value),
  memoryBudgetMb: normalizeAdvisorInput(advisorMemoryBudgetMb.value),
  objective: normalizeAdvisorInput(advisorObjective.value),
  latencySloMs: normalizeAdvisorInput(advisorLatencySloMs.value)
}))

const hasDraftAdvisorChanges = computed(() => {
  const draft = draftAdvisorInputs.value
  const committed = committedAdvisorInputs.value
  return (
    draft.targetJavaVersion !== committed.targetJavaVersion ||
    draft.targetJvmVendor !== committed.targetJvmVendor ||
    draft.cpuCores !== committed.cpuCores ||
    draft.memoryBudgetMb !== committed.memoryBudgetMb ||
    draft.objective !== committed.objective ||
    draft.latencySloMs !== committed.latencySloMs
  )
})

const hasCommittedAdvisorInputs = computed(() =>
  Object.values(committedAdvisorInputs.value).some((value) => value !== '')
)

const hasComparisonCriteriaChanges = computed(() => {
  const draft = draftAdvisorInputs.value
  const committed = committedAdvisorInputs.value
  return draft.objective !== committed.objective || draft.latencySloMs !== committed.latencySloMs
})

const hasCommittedComparisonCriteria = computed(
  () => committedAdvisorInputs.value.objective !== '' || committedAdvisorInputs.value.latencySloMs !== ''
)

const hasCommittedTargetOnlyInputs = computed(
  () =>
    committedAdvisorInputs.value.targetJavaVersion !== '' ||
    committedAdvisorInputs.value.targetJvmVendor !== '' ||
    committedAdvisorInputs.value.cpuCores !== '' ||
    committedAdvisorInputs.value.memoryBudgetMb !== ''
)

function cancelInFlightAdvisor() {
  if (advisorAbortController != null) {
    advisorAbortController.abort()
    advisorAbortController = null
  }
}

function cancelInFlightObserved() {
  if (observedAbortController != null) {
    observedAbortController.abort()
    observedAbortController = null
  }
}

onBeforeUnmount(() => {
  advisorRequestSeq += 1
  observedGeneration += 1
  cancelInFlightAdvisor()
  cancelInFlightObserved()
})

function buildAdvisorUrl(inputs = committedAdvisorInputs.value) {
  const params = new URLSearchParams()
  if (inputs.targetJavaVersion) {
    params.set('targetJavaVersion', inputs.targetJavaVersion)
  }
  if (inputs.targetJvmVendor) {
    params.set('targetJvmVendor', inputs.targetJvmVendor)
  }
  if (inputs.cpuCores) {
    params.set('cpuCores', inputs.cpuCores)
  }
  if (inputs.memoryBudgetMb) {
    params.set('memoryBudgetMb', inputs.memoryBudgetMb)
  }
  if (inputs.objective) {
    params.set('objective', inputs.objective)
  }
  if (inputs.latencySloMs) {
    params.set('latencySloMs', inputs.latencySloMs)
  }
  const qs = params.toString()
  return resolveBootUiApiUrl(qs ? `api/jvm-tuning/advisor?${qs}` : 'api/jvm-tuning/advisor')
}

async function loadObservedBaseline() {
  cancelInFlightObserved()
  const gen = ++observedGeneration
  const ac = typeof AbortController !== 'undefined' ? new AbortController() : null
  observedAbortController = ac
  observedBaselineLoading.value = true
  observedAdvisorError.value = null
  try {
    const res = await fetch(resolveBootUiApiUrl('api/jvm-tuning/advisor'), ac ? {signal: ac.signal} : undefined)
    if (gen !== observedGeneration) return
    const body = await res.json().catch(() => null)
    if (gen !== observedGeneration) return
    if (!res.ok) {
      if (!observedAdvisorReport.value) {
        observedAdvisorError.value = body?.error || `Observation request failed (HTTP ${res.status}).`
      }
      return
    }
    if (body && typeof body.status === 'string' && Array.isArray(body.candidates)) {
      observedAdvisorReport.value = body
    } else if (!observedAdvisorReport.value) {
      observedAdvisorReport.value = null
    }
  } catch (err) {
    if (gen !== observedGeneration || err?.name === 'AbortError') return
    if (!observedAdvisorReport.value) {
      observedAdvisorError.value = err?.message || 'Failed to load passive JVM observations.'
    }
  } finally {
    if (observedAbortController === ac) {
      observedAbortController = null
    }
    if (gen === observedGeneration) {
      observedBaselineLoading.value = false
    }
  }
}

async function loadAdvisor() {
  cancelInFlightAdvisor()
  const isDefaultScenario = !hasCommittedAdvisorInputs.value
  const seq = ++advisorRequestSeq
  const obsGen = isDefaultScenario ? (cancelInFlightObserved(), ++observedGeneration) : null
  const ac = typeof AbortController !== 'undefined' ? new AbortController() : null
  advisorAbortController = ac
  advisorRequested = true
  advisorLoadIsDefault.value = isDefaultScenario
  advisorLoading.value = true
  advisorError.value = null
  if (isDefaultScenario) {
    observedBaselineLoading.value = false
    observedAdvisorError.value = null
  }
  try {
    const res = await fetch(buildAdvisorUrl(), ac ? {signal: ac.signal} : undefined)
    if (seq !== advisorRequestSeq) return
    const body = await res.json().catch(() => null)
    if (seq !== advisorRequestSeq) return
    if (!res.ok) {
      advisorReport.value = null
      const message = body?.error || `Advisor request failed (HTTP ${res.status}).`
      advisorError.value = message
      if (isDefaultScenario && obsGen === observedGeneration && !observedAdvisorReport.value) {
        observedAdvisorError.value = message
      }
      clearAppliedGcWithNotice(
        appliedGc.value
          ? `Cleared applied collector (${appliedGc.value.name}) because advisor target inputs failed validation.`
          : null
      )
      return
    }
    if (body && typeof body.status === 'string' && Array.isArray(body.candidates)) {
      advisorReport.value = body
      if (isDefaultScenario && obsGen === observedGeneration) {
        observedAdvisorReport.value = body
      }
      if (body.status === 'UNAVAILABLE') {
        clearAppliedGcWithNotice(
          appliedGc.value
            ? `Cleared applied collector (${appliedGc.value.name}) because the advisor is unavailable.`
            : null
        )
      } else {
        syncAppliedGcWithReport(body)
      }
    } else {
      advisorReport.value = null
      if (isDefaultScenario && obsGen === observedGeneration && !observedAdvisorReport.value) {
        observedAdvisorReport.value = null
      }
      clearAppliedGcWithNotice(
        appliedGc.value
          ? `Cleared applied collector (${appliedGc.value.name}) because the advisor response was empty.`
          : null
      )
    }
  } catch (err) {
    if (seq !== advisorRequestSeq || err?.name === 'AbortError') return
    advisorReport.value = null
    const message = err?.message || 'Failed to load JVM tuning advisor.'
    advisorError.value = message
    if (isDefaultScenario && obsGen === observedGeneration && !observedAdvisorReport.value) {
      observedAdvisorError.value = message
    }
    clearAppliedGcWithNotice(
      appliedGc.value ? `Cleared applied collector (${appliedGc.value.name}) because advisor refresh failed.` : null
    )
  } finally {
    if (advisorAbortController === ac) {
      advisorAbortController = null
    }
    if (seq === advisorRequestSeq) {
      advisorLoading.value = false
      advisorLoadIsDefault.value = false
      advisorSyncPending.value = false
    }
  }
}

function clearAppliedGcWithNotice(reason) {
  if (!appliedGc.value) return
  appliedGc.value = null
  budgetClearedGc.value = null
  if (reason) {
    appliedGcNotice.value = reason
  }
}

function checkCollectorFitsSharedBudget(candidateId, candidateName) {
  const calc = data.value?.calculation
  if (!calc) return null
  if (!calc.valid) {
    return `Cannot apply ${candidateName} while the shared Budget is invalid; adjust Budget first.`
  }
  const heapBytes = calc.heapBytes || 0
  const liveSet = advisorReport.value?.workloadEvidence?.liveSetEstimateBytes ?? null
  if (candidateId === 'zgc') {
    if (heapBytes < 384 * 1024 * 1024) {
      return `Cannot apply ${candidateName}: the shared Budget leaves ${formatMiB(heapBytes)} of modeled heap, below ZGC's 384 MiB minimum. Increase Budget first.`
    }
    if (liveSet != null && liveSet > 0 && heapBytes < liveSet * 2) {
      return `Cannot apply ${candidateName}: the shared Budget leaves ${formatMiB(heapBytes)} of modeled heap, below 2.0x the observed post-GC live set (${formatMiB(liveSet)}).`
    }
  } else if (candidateId === 'shenandoah') {
    if (heapBytes < 256 * 1024 * 1024) {
      return `Cannot apply ${candidateName}: the shared Budget leaves ${formatMiB(heapBytes)} of modeled heap, below Shenandoah's 256 MiB minimum. Increase Budget first.`
    }
    if (liveSet != null && liveSet > 0 && heapBytes < liveSet * 1.8) {
      return `Cannot apply ${candidateName}: the shared Budget leaves ${formatMiB(heapBytes)} of modeled heap, below 1.8x the observed post-GC live set (${formatMiB(liveSet)}).`
    }
  }
  return null
}

function syncAppliedGcWithReport(body) {
  if (!appliedGc.value) return
  const match = Array.isArray(body?.candidates)
    ? body.candidates.find((candidate) => candidate.id === appliedGc.value.id)
    : null
  if (!match || !Array.isArray(match.jvmFlags) || match.jvmFlags.length === 0) {
    const previousName = appliedGc.value.name
    appliedGc.value = null
    budgetClearedGc.value = null
    appliedGcNotice.value = `Cleared applied collector (${previousName}) because its flags are no longer emitted for the current inputs.`
    return
  }
  const budgetMismatch = checkCollectorFitsSharedBudget(match.id, match.name)
  if (budgetMismatch) {
    budgetClearedGc.value = {id: match.id, name: match.name}
    appliedGc.value = null
    appliedGcNotice.value = budgetMismatch
    return
  }
  budgetClearedGc.value = null
  appliedGc.value = {
    id: match.id,
    name: match.name,
    jvmFlags: [...match.jvmFlags],
    targetJavaVersion: body.targetJavaVersion ?? null,
    observedJavaFeatureVersion: body.observedJavaFeatureVersion ?? null,
    targetJvmVendor: body.targetJvmVendor ?? null
  }
}

function applyGcCandidate(candidate) {
  if (!candidate?.jvmFlags?.length || advisorSyncPending.value || hasDraftAdvisorChanges.value) return
  const budgetMismatch = checkCollectorFitsSharedBudget(candidate.id, candidate.name)
  if (budgetMismatch) {
    budgetClearedGc.value = {id: candidate.id, name: candidate.name}
    appliedGc.value = null
    appliedGcNotice.value = budgetMismatch
    return
  }
  budgetClearedGc.value = null
  appliedGcNotice.value = null
  appliedGc.value = {
    id: candidate.id,
    name: candidate.name,
    jvmFlags: [...candidate.jvmFlags],
    targetJavaVersion: advisorReport.value?.targetJavaVersion ?? null,
    observedJavaFeatureVersion: advisorReport.value?.observedJavaFeatureVersion ?? null,
    targetJvmVendor: advisorReport.value?.targetJvmVendor ?? null
  }
}

const effectiveSharedBudgetMb = computed(() => {
  const bytes = data.value?.calculation?.totalMemoryBytes
  if (bytes == null || bytes <= 0) return null
  return Math.round(bytes / (1024 * 1024))
})

const appliedGcTargetLabel = computed(() => {
  if (!appliedGc.value) return null
  const parts = []
  if (appliedGc.value.targetJavaVersion != null) {
    parts.push(`Java ${appliedGc.value.targetJavaVersion}`)
  } else if (appliedGc.value.observedJavaFeatureVersion != null) {
    parts.push(`Java ${appliedGc.value.observedJavaFeatureVersion} running JVM`)
  }
  if (appliedGc.value.targetJvmVendor) {
    parts.push(appliedGc.value.targetJvmVendor)
  }
  return parts.length ? parts.join(', ') : null
})

async function clearAppliedGc(focusSelector = null) {
  budgetClearedGc.value = null
  appliedGcNotice.value = null
  appliedGc.value = null
  if (focusSelector) {
    await nextTick()
    document.querySelector(focusSelector)?.focus()
  }
}

async function navigateToTab(tabId, focusSelector = null) {
  activeTab.value = tabId
  await nextTick()
  const target =
    (focusSelector && document.querySelector(focusSelector)) || document.getElementById(`jvm-tuning-tab-${tabId}`)
  target?.focus()
}

function viewOutputTab(target) {
  if (target === 'kubernetes') {
    navigateToTab('kubernetes', '#kubernetesBurstableEnabled, #kubernetes-copy-yaml-btn:not([disabled])')
    return
  }
  navigateToTab('bare-metal', '#bare-metal-copy-btn:not([disabled]), #bare-metal-edit-budget')
}

async function submitAdvisorInputs() {
  budgetClearedGc.value = null
  appliedGcNotice.value = null
  committedAdvisorInputs.value = {...draftAdvisorInputs.value}
  advisorSyncPending.value = true
  await loadAdvisor()
}

async function resetAdvisorInputs() {
  const shouldReload = hasCommittedAdvisorInputs.value || Boolean(advisorError.value)
  budgetClearedGc.value = null
  appliedGcNotice.value = null
  advisorTargetJdk.value = ''
  advisorTargetVendor.value = ''
  advisorCpuCores.value = ''
  advisorMemoryBudgetMb.value = ''
  advisorObjective.value = ''
  advisorLatencySloMs.value = ''
  if (shouldReload) {
    committedAdvisorInputs.value = emptyAdvisorInputs()
    advisorSyncPending.value = true
    await loadAdvisor()
  }
}

async function submitComparisonCriteria() {
  budgetClearedGc.value = null
  appliedGcNotice.value = null
  committedAdvisorInputs.value = {
    ...committedAdvisorInputs.value,
    objective: draftAdvisorInputs.value.objective,
    latencySloMs: draftAdvisorInputs.value.latencySloMs
  }
  advisorSyncPending.value = true
  await loadAdvisor()
}

async function resetComparisonCriteria() {
  const shouldReload = hasCommittedComparisonCriteria.value || Boolean(advisorError.value)
  advisorObjective.value = ''
  advisorLatencySloMs.value = ''
  if (shouldReload) {
    committedAdvisorInputs.value = {
      ...committedAdvisorInputs.value,
      objective: '',
      latencySloMs: ''
    }
    advisorSyncPending.value = true
    await loadAdvisor()
  }
}

async function handlePeriodicAdvisorRefresh() {
  if (resolvedTab.value === 'observe') {
    if (hasCommittedAdvisorInputs.value || advisorError.value) {
      await loadObservedBaseline()
    } else {
      await loadAdvisor()
    }
    return
  }
  const activeWithAppliedGc =
    Boolean(appliedGc.value) &&
    (resolvedTab.value === 'budget' || resolvedTab.value === 'bare-metal' || resolvedTab.value === 'kubernetes')
  if (
    !advisorError.value &&
    (resolvedTab.value === 'gc' || resolvedTab.value === 'comparison' || activeWithAppliedGc)
  ) {
    await loadAdvisor()
  }
}

async function refreshAll() {
  await load({manual: true})
  if (resolvedTab.value === 'observe' && hasCommittedAdvisorInputs.value) {
    await Promise.all([loadObservedBaseline(), ...(!advisorError.value ? [loadAdvisor()] : [])])
  } else if (
    advisorRequested ||
    resolvedTab.value === 'observe' ||
    resolvedTab.value === 'gc' ||
    resolvedTab.value === 'comparison'
  ) {
    await loadAdvisor()
  }
}

watch(
  () => Boolean(data.value),
  async (loaded) => {
    if (!loaded || startupCheckRequested) return
    startupCheckRequested = true
    try {
      const res = await fetch(resolveBootUiApiUrl('api/jvm-tuning/startup-check'))
      if (res.ok) startupReport.value = await res.json()
    } catch {
      startupReport.value = null
    }
  },
  {immediate: true}
)

const startupCheckValid = computed(
  () => typeof startupReport.value?.applicable === 'boolean' && Array.isArray(startupReport.value?.findings)
)

// Local-development flags must never reach Kubernetes output, so its tab hides while that objective applies.
const developmentObjective = computed(() => committedAdvisorInputs.value.objective === 'DEVELOPMENT')
const showKubernetesTab = computed(() => Boolean(data.value?.kubernetes) && !developmentObjective.value)

const tuningTabs = computed(() => [
  {id: 'observe', label: 'Observe', icon: 'bi-activity'},
  {
    id: 'startup',
    label: 'Startup',
    icon: 'bi-speedometer2',
    count: startupCheckValid.value && startupReport.value.applicable ? startupReport.value.findings.length : null
  },
  {id: 'budget', label: 'Budget', icon: 'bi-pie-chart'},
  {id: 'gc', label: 'GC & target', icon: 'bi-cpu'},
  {id: 'bare-metal', label: 'Bare metal', icon: 'bi-rocket-takeoff'},
  ...(showKubernetesTab.value ? [{id: 'kubernetes', label: 'Kubernetes', icon: 'bi-box-seam'}] : []),
  {id: 'comparison', label: 'Compare', icon: 'bi-arrow-left-right'}
])

const resolvedTab = computed(() => {
  if (tuningTabs.value.some((tab) => tab.id === activeTab.value)) return activeTab.value
  if (activeTab.value === 'kubernetes' && developmentObjective.value) return 'bare-metal'
  return tuningTabs.value[0]?.id ?? 'observe'
})

watch(
  resolvedTab,
  (tab) => {
    if ((tab === 'observe' || tab === 'gc' || tab === 'comparison') && !advisorRequested) {
      loadAdvisor()
    } else if (tab === 'observe' && !observedAdvisorReport.value && !observedAdvisorLoading.value) {
      loadObservedBaseline()
    }
  },
  {immediate: true}
)

watch(
  () => [data.value?.calculation?.valid, data.value?.calculation?.heapBytes],
  () => {
    if (!appliedGc.value) {
      if (
        budgetClearedGc.value &&
        !checkCollectorFitsSharedBudget(budgetClearedGc.value.id, budgetClearedGc.value.name)
      ) {
        budgetClearedGc.value = null
        appliedGcNotice.value = null
      }
      return
    }
    const budgetMismatch = checkCollectorFitsSharedBudget(appliedGc.value.id, appliedGc.value.name)
    if (budgetMismatch) {
      budgetClearedGc.value = {id: appliedGc.value.id, name: appliedGc.value.name}
      appliedGc.value = null
      appliedGcNotice.value = budgetMismatch
    }
  }
)
const virtualThreadsProperty = computed(() => data.value?.calculation?.virtualThreadsProperty ?? null)
const virtualThreadsActive = computed(() => data.value?.calculation?.virtualThreadsEnabled === true)
const kubernetesRecommendationAvailable = computed(() => {
  const recommendation = data.value?.kubernetes
  return Boolean(recommendation?.yaml) && recommendation.qosClass !== 'Unavailable'
})
const kubernetesRequestBelowLimit = computed(() => {
  const recommendation = data.value?.kubernetes
  return kubernetesRecommendationAvailable.value
    ? recommendation.requestMemoryBytes < recommendation.limitMemoryBytes
    : false
})
const kubernetesUnavailableMessage = computed(() =>
  data.value?.calculation?.valid
    ? 'Kubernetes recommendation is unavailable. Review the sizing notes below.'
    : 'Adjust calculator inputs until a valid heap is available.'
)

const nonHotSpotTargetLabel = computed(() => {
  const firstId = advisorReport.value?.candidates?.[0]?.id
  if (firstId === 'native-image') return 'GraalVM Native Image'
  if (firstId === 'openj9') return 'Eclipse OpenJ9 / IBM Semeru'
  return null
})

const effectiveBareMetalOptions = computed(() => {
  const base = data.value?.suggestedJvmOptions || ''
  if (!data.value?.calculation?.valid || !base) return ''
  if (!appliedGc.value?.jvmFlags?.length || advisorSyncPending.value) return base
  return `${appliedGc.value.jvmFlags.join(' ')} ${base}`
})

const effectiveKubernetesYaml = computed(() => {
  if (!kubernetesRecommendationAvailable.value) return ''
  const baseYaml = data.value.kubernetes.yaml
  if (!appliedGc.value?.jvmFlags?.length || advisorSyncPending.value) return baseYaml
  const gcFlags = appliedGc.value.jvmFlags.join(' ')
  const baseOpts = data.value.kubernetes.javaToolOptions
  if (baseOpts && baseYaml.includes(baseOpts)) {
    return baseYaml.replace(baseOpts, () => `${gcFlags} ${baseOpts}`)
  }
  return baseYaml
})

const breakdown = computed(() => {
  const c = data.value?.calculation
  if (!c) return []
  const segments = [
    {key: 'heap', label: 'Heap', bytes: c.heapBytes, color: '#198754', textColor: '#ffffff'},
    {key: 'metaspace', label: 'Metaspace', bytes: c.metaspaceBytes, color: '#0d6efd', textColor: '#ffffff'},
    {key: 'codeCache', label: 'Code cache', bytes: c.codeCacheBytes, color: '#6610f2', textColor: '#ffffff'},
    {key: 'directMemory', label: 'Direct', bytes: c.directMemoryBytes, color: '#fd7e14', textColor: '#212529'},
    {key: 'stacks', label: 'Thread stacks', bytes: c.stackBytesTotal, color: '#ffc107', textColor: '#212529'},
    {key: 'headroom', label: 'Headroom', bytes: c.headRoomBytes, color: '#6c757d', textColor: '#ffffff'}
  ]
  const total = segments.reduce((sum, s) => sum + Math.max(0, s.bytes || 0), 0)
  return segments.map((s) => ({
    ...s,
    bytes: Math.max(0, s.bytes || 0),
    percent: total > 0 ? (Math.max(0, s.bytes || 0) / total) * 100 : 0
  }))
})

function stepTotal(delta) {
  const next = Math.max(128, Math.min(65536, (totalMemoryMb.value || 0) + delta))
  totalMemoryMb.value = next
}

async function copyOptions() {
  if (effectiveBareMetalOptions.value) {
    await copyToClipboard(effectiveBareMetalOptions.value, 'jvm-options')
  }
}

async function copyKubernetesYaml() {
  if (effectiveKubernetesYaml.value) {
    await copyToClipboard(effectiveKubernetesYaml.value, 'kubernetes-yaml')
  }
}

async function copyJvmArguments() {
  if (data.value?.jvmInputArguments?.length) {
    await copyToClipboard(data.value.jvmInputArguments.join(' '), 'jvm-arguments')
  }
}

async function copyCandidateFlags({id, flags}) {
  if (flags) {
    await copyToClipboard(flags, `gc-${id}`)
  }
}

async function copyBaselineProperty(snippet) {
  if (snippet) {
    await copyToClipboard(snippet, 'baseline-file-prop')
  }
}

function formatPercentage(value) {
  if (value == null) return '—'
  return `${Number(value)
    .toFixed(3)
    .replace(/\.?0+$/, '')}%`
}

function formatMiB(bytes) {
  return `${(bytes / (1024 * 1024)).toFixed(3).replace(/\.?0+$/, '')} MiB`
}
</script>

<template>
  <div>
    <PanelHeader
      icon="bi-sliders2-vertical"
      title="JVM Tuning"
      subtitle="Observe passive GC and memory vitals, inspect startup signals and active flags, size bare-metal and Kubernetes budgets with target-gated collectors, and compare runs."
      :loading="loading || advisorLoading || observedAdvisorLoading"
      :error="error"
      :last-fetched="lastUpdated ? lastUpdated.getTime() : null"
      v-model:auto-refresh="autoRefresh"
      @refresh="refreshAll"
    >
      <template #actions>
        <MemoryOffloadButton @offloaded="refreshAll" />
      </template>
    </PanelHeader>

    <PanelSkeleton v-if="initialLoading" />

    <template v-else-if="data">
      <PanelTabs
        class="mb-3"
        :tabs="tuningTabs"
        :selected="resolvedTab"
        id-prefix="jvm-tuning"
        label="JVM tuning sections"
        @select="activeTab = $event"
      >
        <template #tab="{tab}">
          <i :class="['bi', tab.icon]" aria-hidden="true"></i>
          <span>{{ tab.label }}</span>
          <span v-if="tab.count != null" class="bootui-tabs__count">{{ formatNumber(tab.count) }}</span>
        </template>
      </PanelTabs>

      <div :id="`jvm-tuning-panel-${resolvedTab}`" :aria-labelledby="`jvm-tuning-tab-${resolvedTab}`" role="tabpanel">
        <template v-if="resolvedTab === 'observe'">
          <LowFootprintBanner class="mb-3" />
          <JvmObserveTab
            :report="observedAdvisorReport"
            :loading="observedAdvisorLoading"
            :error="observedAdvisorError"
            @navigate-budget="navigateToTab('budget', '#jvm-target-memory')"
          />
        </template>

        <div v-else-if="resolvedTab === 'startup'" class="jvm-startup-stack">
          <StartupCheckCard v-if="startupCheckValid" class="mb-3" :report="startupReport" />

          <div class="card">
            <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
              <div class="d-flex flex-wrap align-items-center gap-2">
                <h3><i class="bi bi-terminal me-2 text-muted" aria-hidden="true"></i>Current JVM Arguments</h3>
                <span class="badge text-bg-secondary">{{ formatNumber(data.jvmInputArguments?.length ?? 0) }}</span>
              </div>
              <button
                v-if="data.jvmInputArguments?.length"
                type="button"
                :class="['btn btn-sm', copiedKey === 'jvm-arguments' ? 'btn-success' : 'btn-outline-secondary']"
                @click="copyJvmArguments"
              >
                <i
                  :class="['bi', copiedKey === 'jvm-arguments' ? 'bi-check-lg' : 'bi-clipboard', 'me-1']"
                  aria-hidden="true"
                ></i>
                {{ copiedKey === 'jvm-arguments' ? 'Copied!' : 'Copy' }}
              </button>
            </div>
            <div class="card-body">
              <ul
                v-if="data.jvmInputArguments && data.jvmInputArguments.length"
                class="list-unstyled mb-0 jvm-arg-list"
              >
                <li v-for="(arg, index) in data.jvmInputArguments" :key="`${index}-${arg}`" class="jvm-arg-item">
                  <code class="bootui-break-anywhere">{{ arg }}</code>
                </li>
              </ul>
              <p v-else class="text-muted small mb-0">No explicit JVM arguments were passed at startup.</p>
            </div>
          </div>
        </div>

        <template v-else-if="resolvedTab === 'budget'">
          <div v-if="data.calculation" class="card jvm-budget-card">
            <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
              <h3><i class="bi bi-calculator me-2 text-primary" aria-hidden="true"></i>JVM memory budget</h3>
              <span class="text-muted small">Shared sizing model for bare metal and Kubernetes</span>
            </div>
            <div class="card-body">
              <div v-if="appliedGcNotice" role="status" class="alert alert-info small mb-3">
                <i class="bi bi-info-circle me-1" aria-hidden="true"></i>{{ appliedGcNotice }}
              </div>

              <p class="text-muted small mb-3 jvm-prose">
                Heap is fixed after subtracting modeled metaspace, code cache, direct memory, platform-thread stacks,
                and operator-selected headroom. Metaspace uses the larger of the class-count model and observed
                committed metadata plus 25%, when available. Direct memory uses the Paketo 10 MiB fallback or the
                current observed usage, whichever is larger.
              </p>

              <div class="row g-3 mb-3">
                <div class="col-md-5">
                  <label class="form-label small fw-semibold" for="jvm-target-memory">
                    Target JVM process memory (MiB)
                  </label>
                  <div class="input-group input-group-sm">
                    <button
                      aria-label="Decrease"
                      class="btn btn-outline-secondary"
                      type="button"
                      @click="stepTotal(-64)"
                    >
                      −
                    </button>
                    <input
                      id="jvm-target-memory"
                      v-model.number="totalMemoryMb"
                      class="form-control text-center"
                      max="65536"
                      min="128"
                      step="64"
                      type="number"
                    />
                    <button
                      aria-label="Increase"
                      class="btn btn-outline-secondary"
                      type="button"
                      @click="stepTotal(64)"
                    >
                      +
                    </button>
                    <span class="input-group-text">MiB</span>
                  </div>
                </div>
                <div class="col-md-4">
                  <label class="form-label small fw-semibold" for="jvm-thread-budget">
                    Platform thread budget
                    <span class="text-muted fw-normal"> (currently {{ data.calculation.liveThreadCount }}) </span>
                  </label>
                  <input
                    id="jvm-thread-budget"
                    v-model.number="threadCount"
                    class="form-control form-control-sm"
                    max="10000"
                    min="1"
                    step="10"
                    type="number"
                  />
                </div>
                <div class="col-md-3">
                  <label class="form-label small fw-semibold" for="jvm-headroom">Headroom (%)</label>
                  <input
                    id="jvm-headroom"
                    v-model.number="headRoomPercent"
                    class="form-control form-control-sm"
                    max="30"
                    min="0"
                    step="1"
                    type="number"
                  />
                </div>
              </div>

              <div
                v-if="virtualThreadsProperty"
                :class="[
                  'py-2 px-3 mb-3 virtual-threads-status',
                  virtualThreadsActive ? 'jvm-sunken-tile' : 'alert alert-warning'
                ]"
              >
                <div class="d-flex gap-2">
                  <i
                    :class="[
                      'bi',
                      virtualThreadsActive ? 'bi-check-circle text-success' : 'bi-exclamation-triangle',
                      'flex-shrink-0'
                    ]"
                    aria-hidden="true"
                  ></i>
                  <div class="jvm-prose">
                    <div class="fw-semibold small mb-1">
                      Virtual threads {{ virtualThreadsActive ? 'enabled' : 'not enabled' }}
                    </div>
                    <template v-if="virtualThreadsActive">
                      <p class="small mb-0">
                        This application is running with <code>{{ virtualThreadsProperty }}=true</code>. Virtual threads
                        decouple blocking-request concurrency from the platform-thread count, but the calculator keeps a
                        conservative platform-thread reserve and 1 MiB stacks because carrier and JVM helper threads
                        still use native stacks.
                      </p>
                    </template>
                    <template v-else>
                      <p class="small mb-2">
                        <code>{{ virtualThreadsProperty }}=true</code> is not active for this application. On Java 21+,
                        consider virtual threads for services dominated by blocking request or task-executor work, then
                        verify throughput, pinning, and memory under representative load.
                      </p>
                      <p class="small mb-0">
                        BootUI always uses the conservative platform-thread sizing model and never adds this application
                        property to generated JVM options.
                      </p>
                    </template>
                  </div>
                </div>
              </div>

              <div v-if="!data.calculation.valid" class="alert alert-warning small mb-0">
                <i class="bi bi-exclamation-triangle me-1" aria-hidden="true"></i>{{ data.calculation.error }}
              </div>

              <template v-else>
                <div aria-label="Memory breakdown" class="progress breakdown-bar mb-2" role="img">
                  <div
                    v-for="seg in breakdown"
                    :key="seg.key"
                    :style="{width: seg.percent + '%', backgroundColor: seg.color, color: seg.textColor}"
                    :title="seg.label + ': ' + formatBytes(seg.bytes)"
                    class="progress-bar"
                  >
                    <span v-if="seg.percent >= 8" class="small">{{ seg.label }}</span>
                  </div>
                </div>
                <div class="d-flex flex-wrap gap-3 small mb-2">
                  <div v-for="seg in breakdown" :key="'leg-' + seg.key" class="d-flex align-items-center">
                    <span :style="{backgroundColor: seg.color}" class="legend-swatch me-1"></span>
                    <span class="text-muted me-1">{{ seg.label }}:</span>
                    <span class="fw-semibold font-monospace">{{ formatBytes(seg.bytes) }}</span>
                  </div>
                </div>
                <div class="small text-muted">
                  Currently {{ data.calculation.liveLoadedClassCount.toLocaleString() }} classes loaded · class model
                  uses {{ data.calculation.loadedClasses.toLocaleString() }} classes with a 25% starting allowance ·
                  {{ data.calculation.stackBytesPerThread / 1024 }} KiB per platform thread
                </div>
              </template>

              <div class="d-flex flex-wrap justify-content-end gap-2 mt-3 pt-3 border-top">
                <button type="button" class="btn btn-outline-secondary btn-sm" @click="viewOutputTab('bare-metal')">
                  View Bare metal
                </button>
                <button
                  v-if="showKubernetesTab"
                  type="button"
                  class="btn btn-outline-secondary btn-sm"
                  @click="viewOutputTab('kubernetes')"
                >
                  View Kubernetes
                </button>
                <button
                  type="button"
                  class="btn btn-primary btn-sm"
                  data-testid="budget-to-gc-btn"
                  @click="navigateToTab('gc', '#advisor-target-jdk')"
                >
                  GC &amp; target
                  <i class="bi bi-arrow-right ms-1" aria-hidden="true"></i>
                </button>
              </div>
            </div>
          </div>
          <UnavailableState v-else message="Memory calculation data is not available for this runtime." />
        </template>

        <template v-else-if="resolvedTab === 'gc'">
          <LowFootprintBanner class="mb-3" />

          <JvmGcAdvisorTab
            v-model:target-java-version="advisorTargetJdk"
            v-model:target-jvm-vendor="advisorTargetVendor"
            v-model:cpu-cores="advisorCpuCores"
            v-model:memory-budget-mb="advisorMemoryBudgetMb"
            v-model:objective="advisorObjective"
            v-model:latency-slo-ms="advisorLatencySloMs"
            :report="advisorReport"
            :loading="advisorLoading"
            :error="advisorError"
            :copied-key="copiedKey"
            :has-draft-changes="hasDraftAdvisorChanges"
            :has-committed-inputs="hasCommittedAdvisorInputs"
            :sync-pending="advisorSyncPending"
            :applied-gc="appliedGc"
            :applied-gc-notice="appliedGcNotice"
            :shared-memory-budget-mb="effectiveSharedBudgetMb"
            :has-kubernetes="showKubernetesTab"
            :kubernetes-available="kubernetesRecommendationAvailable"
            @evaluate="submitAdvisorInputs"
            @reset-inputs="resetAdvisorInputs"
            @copy-flags="copyCandidateFlags"
            @apply-gc="applyGcCandidate"
            @clear-applied-gc="clearAppliedGc('#advisor-target-jdk')"
            @jump-output="viewOutputTab"
          />
        </template>

        <template v-else-if="resolvedTab === 'bare-metal'">
          <div id="bare-metal-options-card" class="card">
            <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
              <h3><i class="bi bi-rocket-takeoff me-2 text-success" aria-hidden="true"></i>Bare metal JVM options</h3>
              <button
                id="bare-metal-copy-btn"
                type="button"
                :class="['btn btn-sm', copiedKey === 'jvm-options' ? 'btn-success' : 'btn-outline-secondary']"
                :disabled="!effectiveBareMetalOptions"
                @click="copyOptions"
              >
                <i
                  :class="['bi', copiedKey === 'jvm-options' ? 'bi-check-lg' : 'bi-clipboard', 'me-1']"
                  aria-hidden="true"
                ></i>
                {{ copiedKey === 'jvm-options' ? 'Copied!' : 'Copy' }}
              </button>
            </div>
            <div class="card-body">
              <div
                v-if="nonHotSpotTargetLabel && !advisorSyncPending"
                class="alert alert-warning small mb-3"
                data-testid="bare-metal-non-hotspot-warning"
              >
                <i class="bi bi-exclamation-triangle me-1" aria-hidden="true"></i>
                Target runtime is set to <strong>{{ nonHotSpotTargetLabel }}</strong>; the generated HotSpot
                <code>-Xms</code>/<code>-Xmx</code>/<code>-XX</code> sizing flags below do not apply directly to that
                runtime.
              </div>

              <div v-if="appliedGcNotice" role="status" class="alert alert-info small mb-3">
                <i class="bi bi-info-circle me-1" aria-hidden="true"></i>{{ appliedGcNotice }}
              </div>

              <div
                v-if="developmentObjective && data.kubernetes"
                class="alert alert-info small mb-3"
                data-testid="bare-metal-development-notice"
              >
                <i class="bi bi-laptop me-1" aria-hidden="true"></i>
                The <strong>Local development</strong> objective is selected, so Kubernetes sizing is hidden. Local-only
                startup flags are listed under <strong>GC &amp; target</strong> and are never added here. Choose another
                objective to see Kubernetes sizing.
              </div>

              <div v-if="data.calculation" class="jvm-sunken-tile small mb-3" data-testid="bare-metal-shared-context">
                <div class="d-flex flex-wrap justify-content-between align-items-center gap-2">
                  <div>
                    <span class="text-muted">Shared budget:</span>
                    <span class="fw-semibold font-monospace ms-1">
                      {{ formatMiB(data.calculation.totalMemoryBytes) }}
                    </span>
                    <template v-if="data.calculation.valid">
                      <span class="text-muted">
                        · {{ formatMiB(data.calculation.heapBytes) }} heap ·
                        {{ formatNumber(data.calculation.threadCount) }} threads ·
                        {{ data.calculation.headRoomPercent }}% headroom
                      </span>
                    </template>
                    <span class="text-muted"> · </span>
                    <template v-if="appliedGc && !advisorSyncPending">
                      <span class="fw-semibold">Applied GC: {{ appliedGc.name }}</span>
                      <span v-if="appliedGcTargetLabel" class="text-muted"> ({{ appliedGcTargetLabel }})</span>
                      <code class="ms-1">{{ appliedGc.jvmFlags.join(' ') }}</code>
                    </template>
                    <span v-else class="text-muted">Collector unchanged</span>
                  </div>
                  <div class="d-flex flex-wrap gap-2">
                    <button
                      id="bare-metal-edit-budget"
                      type="button"
                      class="btn btn-outline-secondary btn-sm"
                      @click="navigateToTab('budget', '#jvm-target-memory')"
                    >
                      Edit memory budget
                    </button>
                    <button
                      id="bare-metal-choose-gc"
                      type="button"
                      class="btn btn-outline-secondary btn-sm"
                      @click="navigateToTab('gc', '#advisor-target-jdk')"
                    >
                      Choose GC
                    </button>
                    <button
                      type="button"
                      class="btn btn-outline-secondary btn-sm"
                      :disabled="!appliedGc"
                      @click="clearAppliedGc('#bare-metal-choose-gc')"
                    >
                      Reset collector
                    </button>
                  </div>
                </div>
              </div>

              <div v-if="data.calculation && !data.calculation.valid" class="alert alert-warning small mb-3">
                <i class="bi bi-exclamation-triangle me-1" aria-hidden="true"></i>{{ data.calculation.error }}
              </div>

              <p class="text-muted small mb-2 jvm-prose">
                <template v-if="appliedGc && !advisorSyncPending">
                  Generated as a starting point for a dedicated host with
                  <strong>{{ appliedGc.name }}</strong> (<code>{{ appliedGc.jvmFlags.join(' ') }}</code
                  >) applied alongside modeled heap, metaspace, code-cache, and stack bounds.
                </template>
                <template v-else>
                  Generated as a starting point for a dedicated host. <code>-Xms == -Xmx</code> fixes the modeled heap;
                  the running JVM's collector stays unchanged, and workload-specific GC, string deduplication,
                  compact-header, direct-memory-cap, pre-touch, and OOM policy flags are intentionally omitted.
                </template>
              </p>
              <pre
                :class="{'opacity-50': data.calculation && !data.calculation.valid}"
                class="bootui-code-pane p-3 mb-0 options-box"
              ><code>{{ effectiveBareMetalOptions || '—' }}</code></pre>
              <p
                v-if="appliedGc?.id === 'zgc' && !advisorSyncPending && effectiveBareMetalOptions"
                class="text-muted small mt-2 mb-0 jvm-prose"
              >
                Note: <code>-Xms</code> equal to <code>-Xmx</code> commits the full modeled heap up front; lower or omit
                <code>-Xms</code> when elastic ZGC heap uncommit matters.
              </p>
              <div class="d-flex flex-wrap gap-1 mt-2">
                <span class="badge text-bg-secondary"
                  ><i class="bi bi-calculator me-1" aria-hidden="true"></i>Sizing model</span
                >
                <span v-if="appliedGc && !advisorSyncPending" class="badge text-bg-primary"
                  ><i class="bi bi-cpu me-1" aria-hidden="true"></i>Collector: {{ appliedGc.name }}</span
                >
                <span v-else class="badge text-bg-secondary"
                  ><i class="bi bi-gear me-1" aria-hidden="true"></i>Collector unchanged</span
                >
                <span class="badge text-bg-secondary"
                  ><i class="bi bi-memory me-1" aria-hidden="true"></i>Fixed heap</span
                >
              </div>
            </div>
          </div>
        </template>

        <template v-else-if="resolvedTab === 'kubernetes' && data.kubernetes">
          <div id="kubernetes-calculator-card" class="card">
            <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
              <h3><i class="bi bi-box-seam me-2 text-primary" aria-hidden="true"></i>Kubernetes calculator</h3>
              <span :class="['badge', confidenceBadgeClass(data.kubernetes.confidence)]">
                {{ data.kubernetes.confidence }} model confidence
              </span>
            </div>
            <div class="card-body">
              <div
                v-if="nonHotSpotTargetLabel && !advisorSyncPending"
                class="alert alert-warning small mb-3"
                data-testid="kubernetes-non-hotspot-warning"
              >
                <i class="bi bi-exclamation-triangle me-1" aria-hidden="true"></i>
                Target runtime is set to <strong>{{ nonHotSpotTargetLabel }}</strong>; the generated HotSpot
                <code>JAVA_TOOL_OPTIONS</code> flags below do not apply directly to that runtime.
              </div>

              <div v-if="appliedGcNotice" role="status" class="alert alert-info small mb-3">
                <i class="bi bi-info-circle me-1" aria-hidden="true"></i>{{ appliedGcNotice }}
              </div>

              <div v-if="data.calculation" class="jvm-sunken-tile small mb-3" data-testid="kubernetes-shared-context">
                <div class="d-flex flex-wrap justify-content-between align-items-center gap-2">
                  <div>
                    <span class="text-muted">Shared budget:</span>
                    <span class="fw-semibold font-monospace ms-1">
                      {{ formatMiB(data.calculation.totalMemoryBytes) }}
                    </span>
                    <template v-if="data.calculation.valid">
                      <span class="text-muted">
                        · {{ formatMiB(data.calculation.heapBytes) }} heap ·
                        {{ formatNumber(data.calculation.threadCount) }} threads ·
                        {{ data.calculation.headRoomPercent }}% headroom
                      </span>
                    </template>
                    <span class="text-muted"> · </span>
                    <template v-if="appliedGc && !advisorSyncPending">
                      <span class="fw-semibold">Applied GC: {{ appliedGc.name }}</span>
                      <span v-if="appliedGcTargetLabel" class="text-muted"> ({{ appliedGcTargetLabel }})</span>
                      <code class="ms-1">{{ appliedGc.jvmFlags.join(' ') }}</code>
                    </template>
                    <span v-else class="text-muted">Collector unchanged</span>
                  </div>
                  <div class="d-flex flex-wrap gap-2">
                    <button
                      id="kubernetes-edit-budget"
                      type="button"
                      class="btn btn-outline-secondary btn-sm"
                      @click="navigateToTab('budget', '#jvm-target-memory')"
                    >
                      Edit memory budget
                    </button>
                    <button
                      id="kubernetes-choose-gc"
                      type="button"
                      class="btn btn-outline-secondary btn-sm"
                      @click="navigateToTab('gc', '#advisor-target-jdk')"
                    >
                      Choose GC
                    </button>
                    <button
                      type="button"
                      class="btn btn-outline-secondary btn-sm"
                      :disabled="!appliedGc"
                      @click="clearAppliedGc('#kubernetes-choose-gc')"
                    >
                      Reset collector
                    </button>
                  </div>
                </div>
              </div>

              <p class="text-muted small mb-3 jvm-prose">
                Uses the calculator total as the hard Kubernetes memory limit. By default, the generated manifest sets
                <code>requests.memory == limits.memory</code>; Kubernetes only assigns Guaranteed QoS when every
                container also has equal, non-zero CPU request and limit. The Burstable toggle changes only the memory
                request and can refuse an infeasible floor. The snippet requests heap sizing through
                <code>MaxRAMPercentage</code>/<code>MinRAMPercentage</code>/<code>InitialRAMPercentage</code> instead of
                fixed <code>-Xmx</code>/<code>-Xms</code>.
              </p>

              <div class="jvm-toggle-grid mb-3">
                <div class="jvm-sunken-tile">
                  <div class="d-flex justify-content-between gap-3">
                    <div>
                      <div class="fw-semibold">Burstable resources</div>
                      <div class="text-muted small">
                        Off by default. Uses the snapshot margin and a floor of modeled heap plus observed non-heap
                        committed, keeping the same limit. If the floor cannot fit, no snippet is generated. Use only
                        when your cluster intentionally overcommits memory.
                      </div>
                    </div>
                    <div class="form-check form-switch mb-0 flex-shrink-0">
                      <input
                        id="kubernetesBurstableEnabled"
                        v-model="kubernetesBurstableEnabled"
                        class="form-check-input"
                        type="checkbox"
                      />
                      <label class="form-check-label small fw-semibold" for="kubernetesBurstableEnabled">
                        {{ kubernetesBurstableEnabled ? 'On' : 'Off' }}
                      </label>
                    </div>
                  </div>
                </div>
                <div class="jvm-sunken-tile">
                  <div class="d-flex justify-content-between gap-3">
                    <div>
                      <div class="fw-semibold">Kubernetes health probes</div>
                      <div class="text-muted small">
                        Initialized from the current health capability. The fragment uses framework-default paths and
                        the named container port <code>http</code>; verify both when application or management settings
                        differ.
                      </div>
                    </div>
                    <div class="form-check form-switch mb-0 flex-shrink-0">
                      <input
                        id="kubernetesActuatorEnabled"
                        v-model="kubernetesActuatorEnabled"
                        class="form-check-input"
                        type="checkbox"
                      />
                      <label class="form-check-label small fw-semibold" for="kubernetesActuatorEnabled">
                        {{ kubernetesActuatorEnabled ? 'On' : 'Off' }}
                      </label>
                    </div>
                  </div>
                </div>
              </div>

              <div v-if="data.kubernetes.detectedContainerLimitMemory" class="jvm-sunken-tile small mb-3">
                <i class="bi bi-hdd-network me-1 text-muted" aria-hidden="true"></i>
                Detected cgroup memory limit:
                <strong class="font-monospace">{{ data.kubernetes.detectedContainerLimitMemory }}</strong>
              </div>

              <div class="jvm-kpi-grid mb-3">
                <div class="jvm-sunken-tile">
                  <div class="text-muted small">Request memory</div>
                  <div class="fs-5 fw-semibold jvm-kpi-value">
                    {{ kubernetesRecommendationAvailable ? data.kubernetes.requestMemory : '—' }}
                  </div>
                  <div v-if="kubernetesRecommendationAvailable" class="text-muted small">
                    {{ kubernetesRequestBelowLimit ? 'Burstable scheduling request' : 'Memory request equals limit' }}
                  </div>
                  <div v-else class="text-muted small">No memory request generated</div>
                </div>
                <div class="jvm-sunken-tile">
                  <div class="text-muted small">Limit memory</div>
                  <div class="fs-5 fw-semibold jvm-kpi-value">{{ data.kubernetes.limitMemory }}</div>
                  <div class="text-muted small">Container OOM boundary</div>
                </div>
                <div class="jvm-sunken-tile">
                  <div class="text-muted small">Heap percentage</div>
                  <div class="fs-5 fw-semibold jvm-kpi-value">
                    {{ kubernetesRecommendationAvailable ? formatPercentage(data.kubernetes.maxRamPercentage) : '—' }}
                  </div>
                  <template v-if="kubernetesRecommendationAvailable">
                    <div class="text-muted small">Max/Min RAM percentage</div>
                    <div class="text-muted small">
                      Initial RAM percentage: {{ formatPercentage(data.kubernetes.initialRamPercentage) }}
                    </div>
                    <div v-if="data.calculation?.valid" class="small mt-2 kubernetes-heap-model">
                      <strong>MODEL: {{ formatMiB(data.calculation.heapBytes) }} heap</strong>
                      <div>Assumes {{ formatMiB(data.kubernetes.limitMemoryBytes) }} memory limit</div>
                    </div>
                  </template>
                  <div v-else class="text-muted small">No heap percentage generated</div>
                </div>
                <div class="jvm-sunken-tile">
                  <div class="text-muted small">Pod QoS</div>
                  <div class="fs-5 fw-semibold jvm-kpi-value">
                    {{ kubernetesRecommendationAvailable ? data.kubernetes.qosClass : 'Unavailable' }}
                  </div>
                  <div v-if="kubernetesRecommendationAvailable" class="text-muted small">
                    {{ kubernetesRequestBelowLimit ? 'Determined by memory settings' : 'CPU settings also required' }}
                  </div>
                  <div v-else class="text-muted small">No QoS recommendation</div>
                </div>
                <div class="jvm-sunken-tile">
                  <div class="text-muted small">Observed baseline</div>
                  <div class="fs-5 fw-semibold jvm-kpi-value">{{ data.kubernetes.currentSnapshotMemory }}</div>
                  <div class="text-muted small">cgroup total when available; JVM-pool fallback otherwise</div>
                </div>
              </div>

              <p
                v-if="kubernetesRecommendationAvailable"
                class="small text-muted mb-3 jvm-prose kubernetes-heap-guidance"
              >
                Recalculate and replace the snippet whenever the memory limit changes. This MODEL is not actual JVM
                <code>-Xmx</code> or a peak-workload guarantee: JVM alignment/rounding and merged launcher flags can
                change the effective heap. Verify the final JVM settings in your target image.
              </p>

              <div class="d-flex justify-content-between align-items-center mb-2">
                <div class="small fw-semibold">Deployment snippet</div>
                <button
                  id="kubernetes-copy-yaml-btn"
                  type="button"
                  :class="['btn btn-sm', copiedKey === 'kubernetes-yaml' ? 'btn-success' : 'btn-outline-secondary']"
                  :disabled="!kubernetesRecommendationAvailable"
                  @click="copyKubernetesYaml"
                >
                  <i
                    :class="['bi', copiedKey === 'kubernetes-yaml' ? 'bi-check-lg' : 'bi-clipboard', 'me-1']"
                    aria-hidden="true"
                  ></i>
                  {{ copiedKey === 'kubernetes-yaml' ? 'Copied!' : 'Copy YAML' }}
                </button>
              </div>
              <pre
                :class="{'opacity-50': !kubernetesRecommendationAvailable}"
                class="bootui-code-pane p-3 mb-3 options-box"
              ><code>{{ kubernetesRecommendationAvailable ? effectiveKubernetesYaml : kubernetesUnavailableMessage }}</code></pre>

              <div v-if="data.kubernetes.warnings?.length" class="jvm-sunken-tile small jvm-sizing-notes">
                <div class="fw-semibold mb-1">
                  <i class="bi bi-info-circle me-1 text-muted" aria-hidden="true"></i>Sizing notes
                </div>
                <ul class="mb-0 ps-3 text-muted">
                  <li v-for="warning in data.kubernetes.warnings" :key="warning" class="jvm-prose">{{ warning }}</li>
                </ul>
              </div>
            </div>
          </div>
        </template>

        <template v-else-if="resolvedTab === 'comparison'">
          <LowFootprintBanner class="mb-3" />
          <JvmRunComparisonTab
            v-model:objective="advisorObjective"
            v-model:latency-slo-ms="advisorLatencySloMs"
            :comparison="advisorReport?.runComparison ?? null"
            :evidence="advisorReport?.workloadEvidence ?? observedAdvisorReport?.workloadEvidence ?? null"
            :loading="advisorLoading"
            :sync-pending="advisorSyncPending"
            :error="advisorError"
            :has-invalid-target-inputs="Boolean(advisorError && hasCommittedTargetOnlyInputs)"
            :unavailable-reason="advisorReport?.unavailableReason ?? null"
            :copied-key="copiedKey"
            :has-criteria-changes="hasComparisonCriteriaChanges"
            :has-committed-criteria="hasCommittedComparisonCriteria"
            @evaluate-criteria="submitComparisonCriteria"
            @reset-criteria="resetComparisonCriteria"
            @review-target-inputs="navigateToTab('gc', '#advisor-target-jdk')"
            @copy-baseline-prop="copyBaselineProperty"
          />
        </template>
      </div>
    </template>

    <UnavailableState v-else-if="!error" message="Tuning advisor data is unavailable. Retry or refresh this panel." />
  </div>
</template>

<style scoped>
.jvm-prose {
  max-width: 72ch;
}

.options-box {
  font-size: 0.85rem;
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}

.breakdown-bar {
  height: 1.5rem;
}

.breakdown-bar .progress-bar {
  font-weight: 500;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.legend-swatch {
  border-radius: var(--bootui-radius-xs);
  display: inline-block;
  height: 12px;
  width: 12px;
}

.jvm-toggle-grid {
  display: grid;
  gap: 0.75rem;
  grid-template-columns: repeat(auto-fit, minmax(18rem, 1fr));
}

.jvm-kpi-grid {
  display: grid;
  gap: 0.75rem;
  grid-template-columns: repeat(auto-fit, minmax(11.5rem, 1fr));
}

.jvm-sunken-tile {
  background: var(--bootui-surface-alt);
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-md);
  padding: 0.85rem 1rem;
}

.jvm-kpi-value {
  font-variant-numeric: tabular-nums;
}

.jvm-arg-list {
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-md);
  overflow: hidden;
}

.jvm-arg-item {
  background: var(--bootui-surface-alt);
  padding: 0.55rem 0.85rem;
}

.jvm-arg-item + .jvm-arg-item {
  border-top: 1px solid var(--bootui-border-subtle);
}
</style>
