<script setup>
import {computed} from 'vue'
import UnavailableState from './UnavailableState.vue'
import {formatNumber} from '../../utils/format.js'
import {formatBytes} from '../../utils/memoryReport.js'

const props = defineProps({
  report: {type: Object, default: null},
  loading: {type: Boolean, default: false},
  error: {type: String, default: null}
})

const emit = defineEmits(['navigate-budget'])

const planning = computed(() => props.report?.memoryPlanning ?? null)
const evidence = computed(() => props.report?.workloadEvidence ?? null)

const planningBadge = computed(() => {
  if (!planning.value) return {label: 'Unavailable', cls: 'text-bg-secondary'}
  if (!planning.value.budgetFeasible) return {label: 'Budget infeasible', cls: 'text-bg-danger'}
  if (planning.value.targetBudgetBytes != null) return {label: 'Container budget feasible', cls: 'text-bg-success'}
  return {label: 'No container limit detected', cls: 'text-bg-secondary'}
})

const evidenceWindowBadge = computed(() => {
  if (!evidence.value) return {label: 'Unavailable', cls: 'text-bg-secondary'}
  if (!evidence.value.journalEnabled) return {label: 'Journal disabled', cls: 'text-bg-warning'}
  if (evidence.value.steadyStateReached) return {label: 'Steady-state window', cls: 'text-bg-success'}
  return {label: 'Warmup / awaiting load', cls: 'text-bg-secondary'}
})

const cgroupCpuUnavailable = computed(() =>
  Boolean(evidence.value?.unavailableSignals?.some((signal) => String(signal).toLowerCase().includes('cgroup cpu')))
)

function formatOptionalBytes(bytes) {
  if (bytes == null || bytes < 0) return 'Unavailable'
  return formatBytes(bytes)
}

function formatMicros(micros) {
  if (micros == null) return 'Unavailable'
  if (micros >= 1000) {
    return `${(micros / 1000).toFixed(2).replace(/\.?0+$/, '')} ms`
  }
  return `${formatNumber(micros)} µs`
}

function formatRateBytes(bytesPerSec) {
  if (bytesPerSec == null) return 'Unavailable'
  return `${formatBytes(bytesPerSec)}/s`
}

function formatThroughput(rate) {
  if (rate == null) return 'Unavailable'
  return `${Number(rate).toFixed(1)} req/s`
}

function formatCpuCores(cores) {
  if (cores == null) return null
  return Number(cores)
    .toFixed(2)
    .replace(/\.?0+$/, '')
}
</script>

<template>
  <div class="jvm-observe-stack">
    <div v-if="loading && !report && !error" class="card">
      <div class="card-body text-muted small" role="status" aria-live="polite">
        Loading passive JVM workload and memory observations…
      </div>
    </div>

    <div v-else-if="error && !report" role="alert" class="alert alert-warning small mb-0">
      <i class="bi bi-exclamation-triangle me-1" aria-hidden="true"></i>{{ error }}
    </div>

    <template v-else-if="report">
      <div v-if="report.status === 'UNAVAILABLE'" class="alert alert-secondary small mb-3">
        <i class="bi bi-info-circle me-1" aria-hidden="true"></i>{{ report.unavailableReason }}
      </div>

      <div v-if="evidence" :class="['card', {'mb-3': Boolean(planning)}, 'jvm-evidence-card']">
        <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
          <h3>
            <i class="bi bi-activity me-2 text-success" aria-hidden="true"></i>Passive workload &amp; GC observations
          </h3>
          <div class="d-flex flex-wrap align-items-center gap-2">
            <span :class="['badge', evidenceWindowBadge.cls]">
              {{ evidenceWindowBadge.label }}
            </span>
            <router-link to="/runtime-insights" class="btn btn-outline-secondary btn-sm">
              Runtime Insights
            </router-link>
            <button
              type="button"
              class="btn btn-primary btn-sm"
              data-testid="observe-to-budget-btn"
              @click="emit('navigate-budget')"
            >
              Set budget
              <i class="bi bi-arrow-right ms-1" aria-hidden="true"></i>
            </button>
          </div>
        </div>
        <div class="card-body">
          <p class="text-muted small mb-3 jvm-prose">
            {{ evidence.windowQualificationNote }}
            <template v-if="evidence.journalEnabled && !evidence.steadyStateReached">
              Exercise representative traffic to populate steady-state pause and latency percentiles, or proceed to
              <strong>Budget</strong> and <strong>GC &amp; target</strong> to model a memory budget and collector flags
              now.
            </template>
          </p>

          <dl class="advisor-fact-grid mb-3">
            <div class="advisor-fact-tile">
              <dt class="text-muted small">Running JVM &amp; collector</dt>
              <dd class="fw-semibold mb-0">
                <span class="font-monospace">{{ evidence.collectorFamily }}</span>
                <span class="text-muted small ms-1">
                  ({{ evidence.generationalCollector ? 'generational' : 'single-generation' }} · Java
                  {{ report.observedJavaFeatureVersion }})
                </span>
              </dd>
            </div>
            <div class="advisor-fact-tile">
              <dt class="text-muted small">Organic STW pauses</dt>
              <dd class="fw-semibold font-monospace mb-0">
                {{ formatNumber(evidence.organicStwGcCount) }}
                <span v-if="evidence.organicStwGcP95Millis != null" class="text-muted fw-normal small">
                  · p95 {{ formatNumber(evidence.organicStwGcP95Millis) }} ms
                </span>
                <span v-if="evidence.organicStwGcMaxMillis != null" class="text-muted fw-normal small">
                  · max {{ formatNumber(evidence.organicStwGcMaxMillis) }} ms
                </span>
                <span v-if="evidence.diagnosticGcExcludedCount > 0" class="text-muted fw-normal small">
                  · {{ formatNumber(evidence.diagnosticGcExcludedCount) }} diagnostic excluded
                </span>
              </dd>
            </div>
            <div class="advisor-fact-tile">
              <dt class="text-muted small">Concurrent GC cycles</dt>
              <dd class="fw-semibold font-monospace mb-0">
                {{ formatNumber(evidence.concurrentCycleCount) }}
                <span v-if="evidence.concurrentCycleCount > 0" class="text-muted fw-normal small">
                  ({{ formatNumber(evidence.concurrentCycleTotalMillis) }} ms elapsed, non-STW)
                </span>
              </dd>
            </div>
            <div class="advisor-fact-tile">
              <dt class="text-muted small">Post-reclaiming-GC live set</dt>
              <dd class="fw-semibold font-monospace mb-0">
                {{
                  evidence.liveSetEstimateBytes != null ? formatBytes(evidence.liveSetEstimateBytes) : 'Not established'
                }}
              </dd>
            </div>
            <div class="advisor-fact-tile">
              <dt class="text-muted small">Steady-state HTTP traffic</dt>
              <dd class="fw-semibold font-monospace mb-0">
                {{ formatNumber(evidence.steadyStateRequestCount) }} req ·
                {{ formatThroughput(evidence.requestThroughputPerSec) }}
                <span v-if="evidence.steadyStateErrorCount > 0" class="text-muted fw-normal small">
                  · {{ formatNumber(evidence.steadyStateErrorCount) }} 5xx
                </span>
              </dd>
            </div>
            <div class="advisor-fact-tile">
              <dt class="text-muted small">HTTP latency p50 / p95 / p99</dt>
              <dd class="fw-semibold font-monospace mb-0">
                {{ formatMicros(evidence.requestLatencyP50Micros) }} /
                {{ formatMicros(evidence.requestLatencyP95Micros) }} /
                {{ formatMicros(evidence.requestLatencyP99Micros) }}
              </dd>
            </div>
            <div class="advisor-fact-tile">
              <dt class="text-muted small">Allocation rate &amp; stalls</dt>
              <dd class="fw-semibold font-monospace mb-0">
                {{ formatRateBytes(evidence.allocationRateBytesPerSec) }} ·
                {{ formatNumber(evidence.allocationStallCount) }} stall(s)
              </dd>
            </div>
            <div class="advisor-fact-tile">
              <dt class="text-muted small">Platform threads (live / peak)</dt>
              <dd class="fw-semibold font-monospace mb-0">
                {{ formatNumber(evidence.livePlatformThreads) }} / {{ formatNumber(evidence.peakPlatformThreads) }}
              </dd>
            </div>
            <div class="advisor-fact-tile">
              <dt class="text-muted small">Container CPU quota / throttled</dt>
              <dd class="fw-semibold font-monospace mb-0">
                <template v-if="evidence.cgroupCpuQuotaCores != null">
                  {{ formatCpuCores(evidence.cgroupCpuQuotaCores) }} cores
                </template>
                <template v-else-if="cgroupCpuUnavailable">Unavailable</template>
                <template v-else>Unthrottled (max)</template>
                <span v-if="evidence.cgroupCpuThrottledPeriods != null" class="text-muted fw-normal small">
                  · {{ formatNumber(evidence.cgroupCpuThrottledPeriods) }} throttled
                </span>
              </dd>
            </div>
          </dl>

          <p class="text-muted small mb-2 jvm-prose">{{ evidence.liveSetBasis }}</p>

          <details
            v-if="evidence.limitations?.length || evidence.unavailableSignals?.length"
            class="advisor-details small"
          >
            <summary class="fw-semibold">Observation coverage &amp; methodological limits</summary>
            <div class="mt-2 text-muted jvm-prose">
              <div v-if="evidence.unavailableSignals?.length" class="mb-2">
                <span class="fw-semibold">Unavailable signals:</span>
                {{ evidence.unavailableSignals.join(' · ') }}
              </div>
              <ul v-if="evidence.limitations?.length" class="mb-0 ps-3">
                <li v-for="limitation in evidence.limitations" :key="limitation">{{ limitation }}</li>
              </ul>
            </div>
          </details>
        </div>
      </div>

      <div v-if="planning" class="card jvm-planning-card">
        <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
          <h3><i class="bi bi-layers me-2 text-primary" aria-hidden="true"></i>Memory accounting &amp; heap bounds</h3>
          <span :class="['badge', planningBadge.cls]">
            {{ planningBadge.label }}
          </span>
        </div>
        <div class="card-body">
          <p class="small mb-3 jvm-prose">
            {{ planning.heapRangeBasis }}
          </p>

          <dl class="advisor-fact-grid mb-3">
            <div class="advisor-fact-tile">
              <dt class="text-muted small">Starting heap bounds</dt>
              <dd class="fw-semibold font-monospace mb-0">
                <template v-if="planning.recommendedMinHeapBytes != null && planning.recommendedMaxHeapBytes != null">
                  {{ formatBytes(planning.recommendedMinHeapBytes) }} –
                  {{ formatBytes(planning.recommendedMaxHeapBytes) }}
                </template>
                <template v-else-if="planning.recommendedMinHeapBytes != null">
                  &ge; {{ formatBytes(planning.recommendedMinHeapBytes) }}
                </template>
                <template v-else-if="planning.recommendedMaxHeapBytes != null">
                  &le; {{ formatBytes(planning.recommendedMaxHeapBytes) }}
                </template>
                <template v-else>Undetermined</template>
              </dd>
            </div>
            <div class="advisor-fact-tile">
              <dt class="text-muted small">Modeled non-heap reserve</dt>
              <dd class="fw-semibold font-monospace mb-0">{{ formatOptionalBytes(planning.modeledReservedBytes) }}</dd>
            </div>
            <div class="advisor-fact-tile">
              <dt class="text-muted small">Heap used / committed / max</dt>
              <dd class="fw-semibold font-monospace mb-0">
                {{ formatOptionalBytes(planning.observedHeapUsedBytes) }} /
                {{ formatOptionalBytes(planning.observedHeapCommittedBytes) }} /
                {{ formatOptionalBytes(planning.observedHeapMaxBytes) }}
              </dd>
            </div>
            <div class="advisor-fact-tile">
              <dt class="text-muted small">Metaspace committed</dt>
              <dd class="fw-semibold font-monospace mb-0">
                {{ formatOptionalBytes(planning.observedMetaspaceCommittedBytes) }}
              </dd>
            </div>
            <div class="advisor-fact-tile">
              <dt class="text-muted small">Direct NIO buffers</dt>
              <dd class="fw-semibold font-monospace mb-0">
                {{ formatOptionalBytes(planning.observedDirectBufferUsedBytes) }}
              </dd>
            </div>
            <div class="advisor-fact-tile">
              <dt class="text-muted small">Container cgroup current / limit</dt>
              <dd class="fw-semibold font-monospace mb-0">
                {{ formatOptionalBytes(planning.cgroupCurrentBytes) }} /
                {{ formatOptionalBytes(planning.cgroupLimitBytes) }}
              </dd>
            </div>
          </dl>

          <ul v-if="planning.warnings?.length" class="advisor-warning-list list-unstyled mb-3">
            <li v-for="warning in planning.warnings" :key="warning" class="advisor-warning-item small jvm-prose">
              <i class="bi bi-exclamation-triangle me-2" aria-hidden="true"></i>{{ warning }}
            </li>
          </ul>

          <details class="advisor-details small">
            <summary class="fw-semibold">Fixed vs. percentage heap, Metaspace caps, and Kubernetes QoS notes</summary>
            <div class="mt-2 text-muted jvm-prose">
              <p class="mb-2">{{ planning.initialMaxHeapNote }}</p>
              <p class="mb-2">{{ planning.metaspaceCapNote }}</p>
              <p class="mb-2">{{ planning.kubernetesRequestsVsLimitsNote }}</p>
              <ul v-if="planning.accountingNotes?.length" class="mb-0 ps-3">
                <li v-for="note in planning.accountingNotes" :key="note">{{ note }}</li>
              </ul>
            </div>
          </details>
        </div>
      </div>
    </template>

    <UnavailableState v-else message="Passive JVM observation data is unavailable. Refresh this panel to retry." />
  </div>
</template>

<style scoped>
.jvm-prose {
  max-width: 72ch;
}

.advisor-fact-grid {
  display: grid;
  gap: 0.65rem;
  grid-template-columns: repeat(auto-fit, minmax(14rem, 1fr));
}

.advisor-fact-tile {
  background: var(--bootui-surface-alt);
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-md);
  font-variant-numeric: tabular-nums;
  padding: 0.65rem 0.85rem;
}

.advisor-fact-tile dt {
  font-weight: 500;
  margin-bottom: 0.15rem;
}

.advisor-warning-list {
  display: grid;
  gap: 0.5rem;
}

.advisor-warning-item {
  background: var(--bootui-surface-alt);
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-md);
  color: var(--bootui-warning-text-strong, inherit);
  padding: 0.6rem 0.85rem;
}

.advisor-details summary {
  cursor: pointer;
}
</style>
