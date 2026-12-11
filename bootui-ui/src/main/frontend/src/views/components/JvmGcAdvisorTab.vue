<script setup>
import {computed, nextTick, ref} from 'vue'
import UnavailableState from './UnavailableState.vue'
import {formatNumber} from '../../utils/format.js'
import {confidenceBadgeClass, formatBytes} from '../../utils/memoryReport.js'

const props = defineProps({
  report: {type: Object, default: null},
  loading: {type: Boolean, default: false},
  error: {type: String, default: null},
  copiedKey: {type: String, default: null},
  hasDraftChanges: {type: Boolean, default: false},
  hasCommittedInputs: {type: Boolean, default: false},
  syncPending: {type: Boolean, default: false},
  appliedGc: {type: Object, default: null},
  appliedGcNotice: {type: String, default: null},
  sharedMemoryBudgetMb: {type: [String, Number], default: null},
  hasKubernetes: {type: Boolean, default: false},
  kubernetesAvailable: {type: Boolean, default: true},
  targetJavaVersion: {type: [String, Number], default: ''},
  targetJvmVendor: {type: String, default: ''},
  cpuCores: {type: [String, Number], default: ''},
  memoryBudgetMb: {type: [String, Number], default: ''},
  objective: {type: String, default: ''},
  latencySloMs: {type: [String, Number], default: ''}
})

const emit = defineEmits([
  'update:targetJavaVersion',
  'update:targetJvmVendor',
  'update:cpuCores',
  'update:memoryBudgetMb',
  'update:objective',
  'update:latencySloMs',
  'evaluate',
  'reset-inputs',
  'copy-flags',
  'apply-gc',
  'clear-applied-gc',
  'jump-output'
])

const evaluateButtonRef = ref(null)

function emitField(eventName, event) {
  emit(eventName, event.target.value)
}

const showSyncSharedBudget = computed(() => {
  const shared = Number(props.sharedMemoryBudgetMb)
  return Number.isFinite(shared) && shared >= 128 && String(props.memoryBudgetMb).trim() !== String(shared)
})

const hasDraftInputs = computed(() =>
  Boolean(
    String(props.targetJavaVersion ?? '').trim() !== '' ||
    String(props.targetJvmVendor ?? '').trim() !== '' ||
    String(props.cpuCores ?? '').trim() !== '' ||
    String(props.memoryBudgetMb ?? '').trim() !== '' ||
    String(props.objective ?? '').trim() !== '' ||
    String(props.latencySloMs ?? '').trim() !== ''
  )
)

const canEvaluate = computed(() => props.hasDraftChanges || (!props.loading && Boolean(props.error)))
const canResetInputs = computed(() => hasDraftInputs.value || props.hasCommittedInputs || Boolean(props.error))

async function handleEvaluate() {
  if (!canEvaluate.value) return
  const activatedFromButton = document.activeElement === evaluateButtonRef.value
  emit('evaluate')
  await nextTick()
  if (activatedFromButton || !document.activeElement || document.activeElement === document.body) {
    document.getElementById('advisor-target-jdk')?.focus()
  }
}

async function syncFromSharedBudget() {
  emit('update:memoryBudgetMb', String(props.sharedMemoryBudgetMb))
  await nextTick()
  document.getElementById('advisor-memory-budget')?.focus()
}

async function handleResetInputs() {
  emit('reset-inputs')
  await nextTick()
  document.getElementById('advisor-target-jdk')?.focus()
}

const planning = computed(() => props.report?.memoryPlanning ?? null)
const evidence = computed(() => props.report?.workloadEvidence ?? null)
const candidates = computed(() => (Array.isArray(props.report?.candidates) ? props.report.candidates : []))
const guidance = computed(() => (Array.isArray(props.report?.guidance) ? props.report.guidance : []))
const developmentAdvice = computed(() =>
  Array.isArray(props.report?.developmentAdvice) ? props.report.developmentAdvice : []
)

const recommendedCandidates = computed(() => candidates.value.filter((candidate) => candidate.status === 'RECOMMENDED'))
const hasRecommendedCandidate = computed(() => recommendedCandidates.value.length > 0)
const baselineCandidate = computed(
  () =>
    candidates.value.find((candidate) => candidate.status === 'BASELINE') ||
    candidates.value.find((candidate) => candidate.currentCollector) ||
    null
)

function formatCandidateNames(items) {
  const names = items.map((item) => item.name)
  if (names.length <= 1) return names[0] || ''
  if (names.length === 2) return `${names[0]} or ${names[1]}`
  return `${names.slice(0, -1).join(', ')}, or ${names.at(-1)}`
}

function candidateStatusBadge(candidate) {
  switch (candidate.status) {
    case 'RECOMMENDED':
      return 'text-bg-success'
    case 'BASELINE':
      return hasRecommendedCandidate.value ? 'text-bg-primary' : 'text-bg-success'
    case 'CONDITIONAL':
      return 'text-bg-warning'
    case 'VIABLE':
    case 'NOT_RECOMMENDED':
    case 'UNSUPPORTED':
    default:
      return 'text-bg-secondary'
  }
}

function candidateStatusLabel(candidate) {
  switch (candidate.status) {
    case 'RECOMMENDED':
      return 'Recommended to test'
    case 'BASELINE':
      if (hasRecommendedCandidate.value) {
        return candidate.currentCollector ? 'Current collector' : 'Current baseline'
      }
      return candidate.currentCollector ? 'Keep current (active)' : 'Keep baseline'
    case 'VIABLE':
      return 'Alternative'
    case 'CONDITIONAL':
      return 'Conditional'
    case 'NOT_RECOMMENDED':
      return 'Not recommended'
    case 'UNSUPPORTED':
      return 'Unsupported'
    default:
      return candidate.status
  }
}

function applyButtonClass(candidate) {
  if (props.appliedGc?.id === candidate.id) return 'btn-success'
  if (candidate.status === 'RECOMMENDED') return 'btn-primary'
  return 'btn-outline-secondary'
}

function isConfidenceEligible(candidate) {
  return (
    candidate.status !== 'NOT_RECOMMENDED' &&
    candidate.status !== 'UNSUPPORTED' &&
    candidate.id !== 'native-image' &&
    candidate.id !== 'openj9'
  )
}

const advisorVerdict = computed(() => {
  const r = props.report
  if (!r || r.status === 'UNAVAILABLE') return null
  if (planning.value && !planning.value.budgetFeasible) return null
  if (!candidates.value.length) return null

  if (candidates.value.length === 1 && candidates.value[0].id === 'native-image') {
    return {
      icon: 'bi-info-circle text-secondary',
      headline: 'HotSpot collector flags do not apply to GraalVM Native Image.',
      detail:
        'Native executables choose their collector at native-image build time (Serial GC by default; --gc=G1 on supported Linux targets).'
    }
  }
  if (candidates.value.length === 1 && candidates.value[0].id === 'openj9') {
    return {
      icon: 'bi-info-circle text-secondary',
      headline: 'HotSpot collector flags are omitted for Eclipse OpenJ9 / IBM Semeru.',
      detail:
        'OpenJ9 selects policies via -Xgcpolicy (gencon by default, balanced, optthruput, or metronome) rather than -XX:+Use*GC.'
    }
  }

  if (recommendedCandidates.value.length > 0) {
    const names = formatCandidateNames(recommendedCandidates.value)
    const detail = baselineCandidate.value
      ? `Observed GC behavior conflicts with your target goal on ${baselineCandidate.value.name} — apply a candidate below, restart, and verify before/after impact in Compare.`
      : 'Matches your target runtime and optimization goal — apply a candidate below, restart, and verify before/after impact in Compare.'
    return {
      icon: 'bi-bullseye text-success',
      headline: `Recommended to benchmark: ${names}.`,
      detail
    }
  }

  const steadyCount = evidence.value?.steadyStateRequestCount ?? 0
  const steadyReady = Boolean(evidence.value?.steadyStateReached && steadyCount >= 20)

  if (baselineCandidate.value) {
    const suffix = baselineCandidate.value.currentCollector ? ' (active default).' : '.'
    let detail
    if (steadyReady && (r.objective != null || r.latencySloMs != null)) {
      detail =
        'Observed steady-state pauses fit your target — no collector switch is needed unless a controlled run comparison proves a gain.'
    } else if (steadyReady) {
      detail = `No GC pause or stall bottleneck was observed across ${formatNumber(steadyCount)} steady-state requests. Set an optimization objective above only if you want to test specific latency, throughput, or footprint goals.`
    } else {
      detail =
        'No reason to switch yet — BootUI only suggests another collector when steady-state load (20+ post-warmup requests) and an optimization goal show GC pauses or stalls hurting your target.'
    }
    return {
      icon: 'bi-check2-circle text-success',
      headline: `Recommendation: Keep ${baselineCandidate.value.name}${suffix}`,
      detail
    }
  }

  if (candidates.value.some((candidate) => candidate.status === 'VIABLE')) {
    return {
      icon: 'bi-info-circle text-primary',
      headline: 'No collector switch is recommended yet.',
      detail:
        'Set an optimization objective and exercise 20+ post-warmup requests to test whether switching collectors improves on your baseline.'
    }
  }

  return {
    icon: 'bi-exclamation-circle text-warning',
    headline: 'No unconditional collector candidate fits these target constraints.',
    detail: 'Review the compatibility and constraint notes on each collector below.'
  }
})

const workloadSummaryText = computed(() => {
  const ev = evidence.value
  if (!ev) return null
  if (!ev.journalEnabled) {
    return 'Runtime journal disabled (no request or GC pause history)'
  }
  const reqCount = ev.steadyStateRequestCount ?? 0
  const stwCount = ev.organicStwGcCount ?? 0
  const parts = []
  if (!ev.steadyStateReached) {
    parts.push(`Warmup window (${formatNumber(reqCount)}/20 post-warmup requests)`)
  } else if (reqCount < 20) {
    parts.push(`${formatNumber(reqCount)}/20 post-warmup requests`)
    parts.push(`${formatNumber(stwCount)} organic STW pause(s)`)
  } else {
    parts.push(`${formatNumber(reqCount)} steady-state requests`)
    parts.push(`${formatNumber(stwCount)} organic STW pause(s)`)
  }
  if (ev.organicStwGcMaxMillis != null) {
    const p95 = ev.organicStwGcP95Millis != null ? ` (p95 ${formatNumber(ev.organicStwGcP95Millis)} ms)` : ''
    parts.push(`max STW ${formatNumber(ev.organicStwGcMaxMillis)} ms${p95}`)
  }
  if ((ev.allocationStallCount ?? 0) > 0) {
    parts.push(`${formatNumber(ev.allocationStallCount)} allocation stall(s)`)
  }
  return parts.join(' · ')
})

const evidenceConfidenceInfo = computed(() => {
  const r = props.report
  if (!r || r.status === 'UNAVAILABLE') return null
  const eligible = candidates.value.filter(isConfidenceEligible)
  if (!eligible.length) return null

  const level = eligible.some((candidate) => candidate.confidence === 'Medium') ? 'Medium' : 'Low'
  const ev = evidence.value
  const reqCount = ev?.steadyStateRequestCount ?? 0

  if (level === 'Medium') {
    let explanation
    if (r.targetJavaVersion != null && ev) {
      explanation = `Target Java ${r.targetJavaVersion} and ${formatNumber(reqCount)} post-warmup requests observed (local runs cap at Medium; verify in Compare).`
    } else if (ev) {
      explanation = `${formatNumber(reqCount)} post-warmup requests observed (local runs cap at Medium; verify in Compare).`
    } else {
      explanation = 'Target runtime constraints specified (local runs cap at Medium; verify in Compare).'
    }
    return {level, badgeLabel: 'Medium evidence', explanation}
  }

  const missingJdk = r.targetJavaVersion == null
  const journalOff = ev != null && !ev.journalEnabled
  const inWarmup = ev != null && ev.journalEnabled && !ev.steadyStateReached
  const fewRequests = !ev || !ev.steadyStateReached || reqCount < 20

  let explanation
  if (journalOff) {
    explanation = missingJdk
      ? 'Set Target Java version, enable the runtime journal, and run 20+ post-warmup requests to reach Medium.'
      : 'Enable the runtime journal and run 20+ post-warmup requests to reach Medium.'
  } else if (missingJdk && inWarmup) {
    explanation = `Set Target Java version and run 20+ post-warmup requests after the 15s warmup window (currently ${formatNumber(reqCount)}/20) to reach Medium.`
  } else if (missingJdk && fewRequests) {
    explanation = `Set Target Java version and run 20+ post-warmup requests (currently ${formatNumber(reqCount)}/20) to reach Medium.`
  } else if (missingJdk) {
    explanation = `Set Target Java version above to confirm your deployment JDK and reach Medium (${formatNumber(reqCount)} post-warmup requests recorded).`
  } else if (inWarmup) {
    explanation = `Run 20+ post-warmup requests after the 15s warmup window (currently ${formatNumber(reqCount)}/20) to reach Medium.`
  } else if (fewRequests) {
    explanation = `Run 20+ post-warmup requests (currently ${formatNumber(reqCount)}/20) to reach Medium.`
  } else {
    explanation = 'Select a verified Target JVM distribution to reach Medium.'
  }

  return {level, badgeLabel: 'Preliminary evidence', explanation}
})

function showCardConfidence(candidate) {
  if (!isConfidenceEligible(candidate) || !evidenceConfidenceInfo.value) return false
  return candidate.confidence !== evidenceConfidenceInfo.value.level
}

function cardConfidenceLabel(confidence) {
  return confidence === 'Medium' ? 'Medium evidence' : 'Preliminary evidence'
}

const evaluationBasisText = computed(() => {
  const r = props.report
  if (!r) return null
  const jdkPart =
    r.targetJavaVersion != null
      ? `Target Java ${r.targetJavaVersion}${r.targetJvmVendor ? ` (${r.targetJvmVendor})` : ''}`
      : r.targetJvmVendor
        ? `Running Java ${r.observedJavaFeatureVersion} · target vendor ${r.targetJvmVendor}`
        : `Running Java ${r.observedJavaFeatureVersion} (${r.observedJvmVendor})`

  let cpuPart
  if (r.targetCpuCores != null) {
    cpuPart = `${formatNumber(r.targetCpuCores)} target core(s)`
  } else if (evidence.value?.cgroupCpuQuotaCores != null) {
    const quota = Number(evidence.value.cgroupCpuQuotaCores)
      .toFixed(2)
      .replace(/\.?0+$/, '')
    cpuPart = `${quota} cgroup quota core(s)`
  } else {
    cpuPart = `${formatNumber(r.observedAvailableProcessors)} visible processor(s)`
  }

  let budgetPart
  if (r.targetMemoryBudgetMb != null) {
    budgetPart = `${formatNumber(r.targetMemoryBudgetMb)} MiB stated target budget (advisor models >=250 threads & 10% headroom)`
  } else if (planning.value?.cgroupLimitBytes != null) {
    budgetPart = `${formatBytes(planning.value.cgroupLimitBytes)} detected cgroup limit`
  } else if (planning.value?.observedHeapMaxBytes != null) {
    budgetPart = `${formatBytes(planning.value.observedHeapMaxBytes)} observed max heap (no advisor target budget set)`
  } else {
    budgetPart = 'no advisor target budget set'
  }

  const goalPart = r.objective
    ? `objective: ${r.objective}${r.latencySloMs != null ? ` (${formatNumber(r.latencySloMs)} ms SLO)` : ''}`
    : r.latencySloMs != null
      ? `${formatNumber(r.latencySloMs)} ms p99 SLO`
      : 'objective unspecified'

  return `${jdkPart} · ${cpuPart} · ${budgetPart} · ${goalPart}`
})
</script>

<template>
  <div class="card mb-3 jvm-candidates-card">
    <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
      <h3><i class="bi bi-cpu me-2 text-primary" aria-hidden="true"></i>Garbage collector &amp; target runtime</h3>
      <div class="d-flex flex-wrap align-items-center gap-2">
        <span v-if="hasDraftChanges" class="badge text-bg-primary" data-testid="unapplied-edits-badge">
          Unapplied edits
        </span>
        <span v-else-if="syncPending" class="badge text-bg-secondary" data-testid="evaluating-target-badge">
          Evaluating target…
        </span>
        <span
          v-else-if="hasCommittedInputs && !error"
          class="badge text-bg-secondary"
          data-testid="active-target-badge"
        >
          Custom target active
        </span>
        <button
          type="button"
          class="btn btn-outline-secondary btn-sm"
          :disabled="!appliedGc"
          @click="emit('clear-applied-gc')"
        >
          Reset collector
        </button>
      </div>
    </div>
    <div class="card-body" :aria-busy="syncPending ? 'true' : undefined">
      <p class="text-muted small mb-3 jvm-prose">
        By default, BootUI checks whether your active collector is healthy and lists compatible alternatives. Set your
        deployment target and goal below, then click <strong>Evaluate target</strong> to test production constraints.
        Collector changes require a JVM restart.
      </p>

      <form novalidate @submit.prevent="handleEvaluate">
        <div class="row g-3">
          <div class="col-sm-6 col-lg-4">
            <label class="form-label small fw-semibold" for="advisor-target-jdk">Target Java version</label>
            <input
              id="advisor-target-jdk"
              :value="targetJavaVersion"
              class="form-control form-control-sm"
              min="17"
              max="27"
              step="1"
              type="number"
              :placeholder="report ? `Running Java ${report.observedJavaFeatureVersion}` : 'e.g. 25'"
              @input="emitField('update:targetJavaVersion', $event)"
            />
          </div>
          <div class="col-sm-6 col-lg-4">
            <label class="form-label small fw-semibold" for="advisor-target-vendor">Target JVM distribution</label>
            <select
              id="advisor-target-vendor"
              :value="targetJvmVendor"
              class="form-select form-select-sm"
              @change="emitField('update:targetJvmVendor', $event)"
            >
              <option value="">
                {{ report ? `Running JVM (${report.observedJvmVendor})` : 'Use running JVM' }}
              </option>
              <option value="temurin">Eclipse Temurin / Adoptium</option>
              <option value="redhat">Red Hat / UBI OpenJDK</option>
              <option value="corretto">Amazon Corretto</option>
              <option value="zulu">Azul Zulu</option>
              <option value="liberica">BellSoft Liberica</option>
              <option value="microsoft">Microsoft Build of OpenJDK</option>
              <option value="oracle">Oracle JDK</option>
              <option value="semeru">IBM Semeru (Eclipse OpenJ9)</option>
              <option value="native-image">GraalVM Native Image</option>
            </select>
          </div>
          <div class="col-sm-6 col-lg-4">
            <label class="form-label small fw-semibold" for="advisor-objective">Optimization objective</label>
            <select
              id="advisor-objective"
              :value="objective"
              class="form-select form-select-sm"
              @change="emitField('update:objective', $event)"
            >
              <option value="">Unspecified (keep unknown)</option>
              <option value="DEVELOPMENT">Local development (laptop)</option>
              <option value="LATENCY">Low tail latency</option>
              <option value="THROUGHPUT">Request / batch throughput</option>
              <option value="FOOTPRINT">Minimal memory footprint</option>
              <option value="BALANCED">Balanced</option>
            </select>
          </div>
          <div class="col-sm-4">
            <label class="form-label small fw-semibold" for="advisor-cpu-cores">Target CPU cores</label>
            <input
              id="advisor-cpu-cores"
              :value="cpuCores"
              class="form-control form-control-sm"
              min="1"
              max="4096"
              step="1"
              type="number"
              :placeholder="report ? `${report.observedAvailableProcessors} visible` : 'e.g. 4'"
              @input="emitField('update:cpuCores', $event)"
            />
          </div>
          <div class="col-sm-4">
            <label class="form-label small fw-semibold" for="advisor-memory-budget">
              Advisor target budget (MiB)
            </label>
            <input
              id="advisor-memory-budget"
              :value="memoryBudgetMb"
              class="form-control form-control-sm"
              min="128"
              max="65536"
              step="64"
              type="number"
              placeholder="Unset (optional container limit)"
              @input="emitField('update:memoryBudgetMb', $event)"
            />
            <button
              v-if="showSyncSharedBudget"
              id="advisor-use-shared-budget-btn"
              type="button"
              class="btn btn-outline-secondary btn-sm mt-1"
              @click="syncFromSharedBudget"
            >
              Use {{ sharedMemoryBudgetMb }} MiB from Budget
            </button>
          </div>
          <div class="col-sm-4">
            <label class="form-label small fw-semibold" for="advisor-latency-slo">p99 latency SLO (ms)</label>
            <input
              id="advisor-latency-slo"
              :value="latencySloMs"
              class="form-control form-control-sm"
              min="1"
              max="60000"
              step="1"
              type="number"
              placeholder="Optional, e.g. 50"
              @input="emitField('update:latencySloMs', $event)"
            />
          </div>
        </div>

        <div class="d-flex flex-wrap align-items-center justify-content-between gap-2 mt-3 pt-3 border-top">
          <span class="text-muted small" role="status" aria-live="polite">
            <template v-if="hasDraftChanges">
              Click <strong>Evaluate target</strong> (or press Enter) to re-rank collector candidates.
            </template>
            <template v-else-if="syncPending"> Evaluating target inputs against observed workload evidence… </template>
            <template v-else-if="error && hasCommittedInputs">
              The submitted target inputs could not be evaluated. Fix the fields above and click
              <strong>Evaluate target</strong>, or click <strong>Reset target inputs</strong> for observed defaults.
            </template>
            <template v-else-if="error">
              Advisor data could not be loaded. Click <strong>Refresh panel</strong> above to retry.
            </template>
            <template v-else-if="hasCommittedInputs">
              Candidates reflect this target runtime; Compare scores observed runs against any selected objective and
              SLO.
            </template>
            <template v-else> Evaluating against the running JVM with no assumed target constraints. </template>
          </span>
          <div class="d-flex flex-wrap gap-2">
            <button
              id="advisor-reset-btn"
              type="button"
              class="btn btn-outline-secondary btn-sm"
              :disabled="!canResetInputs"
              @click="handleResetInputs"
            >
              Reset target inputs
            </button>
            <button
              id="advisor-evaluate-btn"
              ref="evaluateButtonRef"
              type="submit"
              class="btn btn-primary btn-sm"
              :disabled="!canEvaluate"
            >
              <i class="bi bi-check2 me-1" aria-hidden="true"></i>Evaluate target
            </button>
          </div>
        </div>
      </form>

      <div v-if="error" role="alert" class="alert alert-warning small mt-3 mb-0">
        <i class="bi bi-exclamation-triangle me-1" aria-hidden="true"></i>{{ error }}
      </div>

      <div v-if="appliedGcNotice && error" role="status" class="alert alert-info small mt-2 mb-0">
        <i class="bi bi-info-circle me-1" aria-hidden="true"></i>{{ appliedGcNotice }}
      </div>

      <template v-if="loading && !report && !error">
        <hr class="my-3" />
        <div class="text-muted small" role="status" aria-live="polite">Loading garbage collector candidates…</div>
      </template>

      <template v-else-if="report && !error">
        <hr class="my-3" />

        <div v-if="report.status === 'UNAVAILABLE'" class="alert alert-secondary small mb-3">
          <i class="bi bi-info-circle me-1" aria-hidden="true"></i>{{ report.unavailableReason }}
        </div>

        <div v-if="advisorVerdict" class="advisor-verdict-banner mb-3 small" data-testid="advisor-verdict">
          <div class="d-flex align-items-start gap-2 jvm-prose">
            <i :class="['bi', advisorVerdict.icon, 'flex-shrink-0', 'mt-1']" aria-hidden="true"></i>
            <div>
              <div class="fw-semibold text-body">{{ advisorVerdict.headline }}</div>
              <div class="text-muted mt-1">{{ advisorVerdict.detail }}</div>
            </div>
          </div>
        </div>

        <div
          v-if="evaluationBasisText"
          class="evaluation-basis-tile small text-muted mb-3"
          data-testid="candidate-evaluation-basis"
        >
          <div>
            <span class="fw-semibold text-body">Candidate evaluation basis:</span>
            {{ evaluationBasisText }}
          </div>
          <div v-if="workloadSummaryText" class="mt-1" data-testid="advisor-workload-summary">
            <span class="fw-semibold text-body">Observed workload:</span>
            {{ workloadSummaryText }}
          </div>
          <div
            v-if="evidenceConfidenceInfo"
            class="mt-1 d-flex flex-wrap align-items-center gap-2"
            data-testid="advisor-evidence-confidence"
          >
            <span class="fw-semibold text-body">Evidence confidence:</span>
            <span :class="['badge', confidenceBadgeClass(evidenceConfidenceInfo.level)]">
              {{ evidenceConfidenceInfo.badgeLabel }}
            </span>
            <span>{{ evidenceConfidenceInfo.explanation }}</span>
          </div>
        </div>

        <div
          v-if="!syncPending && planning && !planning.budgetFeasible"
          role="alert"
          class="alert alert-warning small mb-3"
          data-testid="target-budget-infeasible-alert"
        >
          <i class="bi bi-exclamation-triangle me-1" aria-hidden="true"></i>
          {{ planning.infeasibilityReason || 'The specified advisor target memory budget is infeasible.' }}
        </div>

        <ul
          v-if="!syncPending && report.targetMemoryBudgetMb != null && planning?.warnings?.length"
          class="advisor-warning-list list-unstyled mb-3"
          data-testid="target-budget-warnings"
        >
          <li v-for="(warning, idx) in planning.warnings" :key="idx" class="advisor-warning-item small jvm-prose">
            <i class="bi bi-exclamation-triangle me-2" aria-hidden="true"></i>{{ warning }}
          </li>
        </ul>

        <div v-if="hasDraftChanges" role="status" class="alert alert-info small mb-3">
          <i class="bi bi-sliders me-1" aria-hidden="true"></i>
          Target inputs above have unapplied edits. Click <strong>Evaluate target</strong> above to refresh candidate
          flags before applying or copying a collector.
        </div>
        <div v-else-if="syncPending" role="status" class="alert alert-info small mb-3">
          <i class="bi bi-hourglass-split me-1" aria-hidden="true"></i>
          Evaluating updated target inputs — candidate actions unlock once the refreshed flags arrive.
        </div>

        <div v-if="appliedGcNotice" role="status" class="alert alert-info small mb-3">
          <i class="bi bi-info-circle me-1" aria-hidden="true"></i>{{ appliedGcNotice }}
        </div>

        <div
          v-if="appliedGc"
          class="applied-gc-banner mb-3 small d-flex flex-wrap justify-content-between align-items-center gap-2"
          data-testid="applied-gc-banner"
        >
          <div>
            <i class="bi bi-check2-circle me-1 text-success" aria-hidden="true"></i>
            <span class="fw-semibold">{{
              hasKubernetes && kubernetesAvailable ? 'Applied to Bare metal & Kubernetes:' : 'Applied to Bare metal:'
            }}</span>
            <span class="ms-1">{{ appliedGc.name }}</span>
            <code class="ms-2">{{ appliedGc.jvmFlags.join(' ') }}</code>
            <span v-if="hasKubernetes && !kubernetesAvailable" class="text-muted ms-1">
              (Kubernetes YAML is unavailable for the current budget)
            </span>
          </div>
          <div class="d-flex flex-wrap gap-2">
            <button type="button" class="btn btn-outline-secondary btn-sm" @click="emit('jump-output', 'bare-metal')">
              View Bare metal
            </button>
            <button
              v-if="hasKubernetes"
              type="button"
              class="btn btn-outline-secondary btn-sm"
              @click="emit('jump-output', 'kubernetes')"
            >
              View Kubernetes
            </button>
          </div>
        </div>

        <section
          v-if="developmentAdvice.length"
          class="development-advice mb-3"
          aria-labelledby="development-advice-heading"
          data-testid="development-advice"
        >
          <h4 id="development-advice-heading" class="h6 mb-1">
            <i class="bi bi-laptop me-1" aria-hidden="true"></i>Local development only
          </h4>
          <p class="small text-muted mb-2 jvm-prose">
            These suggestions shorten the edit-restart loop on your machine. They are never added to the Bare metal or
            Kubernetes output; keep them out of production launch options.
          </p>
          <ul class="candidate-list list-unstyled mb-0">
            <li v-for="advice in developmentAdvice" :key="advice.id" class="candidate-item">
              <div class="d-flex flex-wrap justify-content-between align-items-start gap-2 mb-2">
                <div class="d-flex flex-wrap align-items-center gap-2">
                  <span class="fw-semibold">{{ advice.title }}</span>
                  <span v-if="advice.applied" class="badge text-bg-success">Already in use</span>
                </div>
                <button
                  v-if="advice.jvmFlags?.length"
                  type="button"
                  :class="['btn btn-sm', copiedKey === `gc-dev-${advice.id}` ? 'btn-success' : 'btn-outline-secondary']"
                  @click="emit('copy-flags', {id: `dev-${advice.id}`, flags: advice.jvmFlags.join(' ')})"
                >
                  <i
                    :class="['bi', copiedKey === `gc-dev-${advice.id}` ? 'bi-check-lg' : 'bi-clipboard', 'me-1']"
                    aria-hidden="true"
                  ></i>
                  {{ copiedKey === `gc-dev-${advice.id}` ? 'Copied!' : 'Copy flags' }}
                </button>
              </div>
              <p class="small mb-2 jvm-prose">{{ advice.detail }}</p>
              <pre v-if="advice.jvmFlags?.length" class="bootui-code-pane p-2 mb-0 candidate-flags"><code
                >{{ advice.jvmFlags.join(' ') }}</code
              ></pre>
            </li>
          </ul>
        </section>

        <ul v-if="candidates.length" class="candidate-list list-unstyled mb-0">
          <li v-for="candidate in candidates" :key="candidate.id" class="candidate-item">
            <div class="d-flex flex-wrap justify-content-between align-items-start gap-2 mb-2">
              <div class="d-flex flex-wrap align-items-center gap-2">
                <span class="fw-semibold">{{ candidate.name }}</span>
                <span :class="['badge', candidateStatusBadge(candidate)]">
                  {{ candidateStatusLabel(candidate) }}
                </span>
                <span
                  v-if="candidate.currentCollector && candidate.status !== 'BASELINE'"
                  class="badge text-bg-secondary"
                >
                  Active in this JVM
                </span>
                <span v-if="candidate.requiresRestart" class="badge text-bg-secondary">Restart required</span>
                <span
                  v-if="showCardConfidence(candidate)"
                  :class="['badge', confidenceBadgeClass(candidate.confidence)]"
                >
                  {{ cardConfidenceLabel(candidate.confidence) }}
                </span>
              </div>
              <div v-if="candidate.jvmFlags?.length" class="d-flex flex-wrap gap-2">
                <button
                  type="button"
                  :class="['btn btn-sm', applyButtonClass(candidate)]"
                  :aria-pressed="appliedGc?.id === candidate.id ? 'true' : 'false'"
                  :disabled="(hasDraftChanges || syncPending) && appliedGc?.id !== candidate.id"
                  @click="appliedGc?.id === candidate.id ? emit('clear-applied-gc') : emit('apply-gc', candidate)"
                >
                  <i
                    :class="['bi', appliedGc?.id === candidate.id ? 'bi-check2-circle' : 'bi-sliders', 'me-1']"
                    aria-hidden="true"
                  ></i>
                  {{
                    `${appliedGc?.id === candidate.id ? 'Applied' : 'Apply'} to Bare metal${hasKubernetes ? ' & Kubernetes' : ''}`
                  }}
                </button>
                <button
                  type="button"
                  :class="['btn btn-sm', copiedKey === `gc-${candidate.id}` ? 'btn-success' : 'btn-outline-secondary']"
                  :disabled="hasDraftChanges || syncPending"
                  @click="emit('copy-flags', {id: candidate.id, flags: candidate.jvmFlags.join(' ')})"
                >
                  <i
                    :class="['bi', copiedKey === `gc-${candidate.id}` ? 'bi-check-lg' : 'bi-clipboard', 'me-1']"
                    aria-hidden="true"
                  ></i>
                  {{ copiedKey === `gc-${candidate.id}` ? 'Copied!' : 'Copy flags' }}
                </button>
              </div>
            </div>

            <p class="small mb-2 jvm-prose">{{ candidate.summary }}</p>

            <pre v-if="candidate.jvmFlags?.length" class="bootui-code-pane p-2 mb-2 candidate-flags"><code
              >{{ candidate.jvmFlags.join(' ') }}</code
            ></pre>

            <details
              v-if="candidate.compatibilityNotes?.length || candidate.tradeoffs?.length"
              class="advisor-details small"
            >
              <summary class="text-muted">Tradeoffs &amp; JDK compatibility</summary>
              <div class="mt-2 text-muted jvm-prose">
                <ul v-if="candidate.compatibilityNotes?.length" class="mb-2 ps-3">
                  <li v-for="note in candidate.compatibilityNotes" :key="note">{{ note }}</li>
                </ul>
                <ul v-if="candidate.tradeoffs?.length" class="mb-0 ps-3">
                  <li v-for="tradeoff in candidate.tradeoffs" :key="tradeoff">{{ tradeoff }}</li>
                </ul>
              </div>
            </details>
          </li>
        </ul>
        <p v-else class="text-muted small mb-0">No garbage collector candidates available.</p>

        <div v-if="guidance.length" class="mt-3 pt-3 border-top small text-muted">
          <div class="fw-semibold mb-1">Advisor verification guidance</div>
          <ul class="mb-0 ps-3">
            <li v-for="item in guidance" :key="item" class="jvm-prose">{{ item }}</li>
          </ul>
        </div>
      </template>

      <template v-else-if="!error">
        <hr class="my-3" />
        <UnavailableState message="JVM collector advisor data could not be loaded. Refresh this panel to retry." />
      </template>
    </div>
  </div>
</template>

<style scoped>
.jvm-prose {
  max-width: 72ch;
}

.advisor-verdict-banner,
.evaluation-basis-tile,
.applied-gc-banner {
  background: var(--bootui-surface-alt);
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-md);
  padding: 0.65rem 0.85rem;
}

.candidate-list {
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-md);
  overflow: hidden;
}

.candidate-item {
  padding: 0.9rem 1rem;
}

.candidate-item + .candidate-item {
  border-top: 1px solid var(--bootui-border-subtle);
}

.candidate-flags {
  font-size: 0.84rem;
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}

.advisor-details summary {
  cursor: pointer;
}
</style>
