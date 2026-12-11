<script setup>
import {computed, nextTick, ref} from 'vue'
import UnavailableState from './UnavailableState.vue'
import {formatNumber} from '../../utils/format.js'
import {formatBytes} from '../../utils/memoryReport.js'

const props = defineProps({
  comparison: {type: Object, default: null},
  evidence: {type: Object, default: null},
  loading: {type: Boolean, default: false},
  syncPending: {type: Boolean, default: false},
  error: {type: String, default: null},
  hasInvalidTargetInputs: {type: Boolean, default: false},
  unavailableReason: {type: String, default: null},
  copiedKey: {type: String, default: null},
  objective: {type: String, default: ''},
  latencySloMs: {type: [String, Number], default: ''},
  hasCriteriaChanges: {type: Boolean, default: false},
  hasCommittedCriteria: {type: Boolean, default: false}
})

const emit = defineEmits([
  'update:objective',
  'update:latencySloMs',
  'evaluate-criteria',
  'reset-criteria',
  'review-target-inputs',
  'copy-baseline-prop'
])

const scoreButtonRef = ref(null)

const hasDraftCriteria = computed(
  () => String(props.objective ?? '').trim() !== '' || String(props.latencySloMs ?? '').trim() !== ''
)
const canScore = computed(() => props.hasCriteriaChanges || (!props.loading && Boolean(props.error)))
const canResetCriteria = computed(() => hasDraftCriteria.value || props.hasCommittedCriteria || Boolean(props.error))

async function handleScoreSubmit() {
  if (!canScore.value) return
  const fromButton = document.activeElement === scoreButtonRef.value
  emit('evaluate-criteria')
  await nextTick()
  if (fromButton || !document.activeElement || document.activeElement === document.body) {
    document.getElementById('comparison-objective')?.focus()
  }
}

async function handleResetCriteria() {
  emit('reset-criteria')
  await nextTick()
  document.getElementById('comparison-objective')?.focus()
}

function emitField(eventName, event) {
  emit(eventName, event.target.value)
}

const steadyStateBadge = computed(() => {
  if (!props.evidence) return null
  if (!props.evidence.journalEnabled) return {label: 'Journal disabled', cls: 'text-bg-warning'}
  const count = props.evidence.steadyStateRequestCount ?? 0
  if (props.evidence.steadyStateReached && count >= 20) {
    return {label: `Steady-state ready (${formatNumber(count)} req)`, cls: 'text-bg-success'}
  }
  return {label: `Warmup (${formatNumber(count)} / 20 post-warmup req)`, cls: 'text-bg-secondary'}
})

const STATUS_BADGE = {
  CURRENT_BETTER: 'text-bg-success',
  BASELINE_BETTER: 'text-bg-primary',
  NO_CLEAR_WINNER: 'text-bg-secondary',
  INSUFFICIENT_EVIDENCE: 'text-bg-warning',
  INCOMPARABLE: 'text-bg-warning',
  NO_BASELINE: 'text-bg-secondary',
  UNAVAILABLE: 'text-bg-secondary'
}

const STATUS_LABEL = {
  CURRENT_BETTER: 'Current run outperformed baseline',
  BASELINE_BETTER: 'Baseline run outperformed current',
  NO_CLEAR_WINNER: 'No clear winner',
  INSUFFICIENT_EVIDENCE: 'Insufficient evidence',
  INCOMPARABLE: 'Workloads or constraints incomparable',
  NO_BASELINE: 'No baseline run yet',
  UNAVAILABLE: 'Comparison unavailable'
}

const METRIC_BADGE = {
  IMPROVED: 'text-bg-success',
  REGRESSED: 'text-bg-danger',
  UNCHANGED: 'text-bg-secondary',
  UNAVAILABLE: 'text-bg-secondary',
  INFO: 'text-bg-secondary'
}

const METRIC_LABEL = {
  IMPROVED: 'Improved',
  REGRESSED: 'Regressed',
  UNCHANGED: 'Unchanged',
  UNAVAILABLE: 'Unavailable',
  INFO: 'Observed'
}

const BASELINE_SNIPPET = 'bootui.runtime-journal.baseline-file=target/bootui-baseline.bin'

const hasRunMetadata = computed(() => Boolean(props.comparison?.previousRunId || props.comparison?.currentRunId))

function formatOptionalBytes(bytes) {
  if (bytes == null || bytes <= 0) return 'Unspecified'
  return formatBytes(bytes)
}
</script>

<template>
  <div class="jvm-run-comparison">
    <div class="card mb-3 jvm-comparison-criteria-card">
      <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
        <h3><i class="bi bi-bullseye me-2 text-primary" aria-hidden="true"></i>Comparison scoring criteria</h3>
        <div class="d-flex flex-wrap align-items-center gap-2">
          <span v-if="hasCriteriaChanges" class="badge text-bg-primary" data-testid="comparison-unapplied-badge">
            Unapplied edits
          </span>
          <span v-else-if="syncPending" class="badge text-bg-secondary">Scoring…</span>
          <span v-if="steadyStateBadge" :class="['badge', steadyStateBadge.cls]">
            {{ steadyStateBadge.label }}
          </span>
        </div>
      </div>
      <div class="card-body">
        <form novalidate @submit.prevent="handleScoreSubmit">
          <div class="row g-3 align-items-end">
            <div class="col-sm-5">
              <label class="form-label small fw-semibold" for="comparison-objective">Optimization objective</label>
              <select
                id="comparison-objective"
                :value="objective"
                class="form-select form-select-sm"
                @change="emitField('update:objective', $event)"
              >
                <option value="">Unspecified (metric deltas only)</option>
                <option value="LATENCY">Low tail latency</option>
                <option value="THROUGHPUT">Request / batch throughput</option>
                <option value="FOOTPRINT">Minimal memory footprint</option>
                <option value="BALANCED">Balanced</option>
                <option value="DEVELOPMENT">Local development (laptop)</option>
              </select>
            </div>
            <div class="col-sm-4">
              <label class="form-label small fw-semibold" for="comparison-latency-slo">p99 latency SLO (ms)</label>
              <input
                id="comparison-latency-slo"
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
            <div class="col-sm-3 d-flex flex-wrap gap-2">
              <button
                id="comparison-evaluate-btn"
                ref="scoreButtonRef"
                type="submit"
                class="btn btn-primary btn-sm"
                :disabled="!canScore"
              >
                Score
              </button>
              <button
                id="comparison-reset-btn"
                type="button"
                class="btn btn-outline-secondary btn-sm"
                :disabled="!canResetCriteria"
                @click="handleResetCriteria"
              >
                Reset
              </button>
            </div>
          </div>
          <p
            v-if="objective === 'DEVELOPMENT'"
            class="small text-muted mt-2 mb-0"
            data-testid="comparison-development-hint"
          >
            <i class="bi bi-laptop me-1" aria-hidden="true"></i>
            Local development scores <strong>Time to ready</strong> and post-GC heap between two cold JVM starts, with
            no traffic minimum. Restart the JVM, not DevTools or live reload, with one launch flag changed.
          </p>
        </form>

        <div v-if="error" role="alert" class="alert alert-warning small mt-3 mb-0">
          <div class="d-flex flex-wrap justify-content-between align-items-center gap-2">
            <div>
              <i class="bi bi-exclamation-triangle me-1" aria-hidden="true"></i>{{ error }}
              <span v-if="hasInvalidTargetInputs" class="d-block mt-1">
                A target runtime input in <strong>GC &amp; target</strong> failed validation. Update or reset it there
                to resume run comparison.
              </span>
            </div>
            <button
              v-if="hasInvalidTargetInputs"
              type="button"
              class="btn btn-outline-secondary btn-sm"
              data-testid="comparison-fix-target-btn"
              @click="emit('review-target-inputs')"
            >
              Fix target inputs in GC &amp; target
            </button>
          </div>
        </div>
      </div>
    </div>

    <div v-if="loading && !comparison && !error" class="card mb-3">
      <div class="card-body text-muted small" role="status" aria-live="polite">Loading run comparison…</div>
    </div>

    <div v-else-if="unavailableReason && !comparison && !error" class="alert alert-secondary small mb-3">
      <i class="bi bi-info-circle me-1" aria-hidden="true"></i>{{ unavailableReason }}
    </div>

    <template v-else-if="comparison && !error">
      <div class="card mb-3 jvm-comparison-verdict-card">
        <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
          <h3>
            <i class="bi bi-arrow-left-right me-2 text-primary" aria-hidden="true"></i>Controlled before/after run
            comparison
          </h3>
          <span :class="['badge', STATUS_BADGE[comparison.status] || 'text-bg-secondary']">
            {{ STATUS_LABEL[comparison.status] || comparison.status }}
          </span>
        </div>
        <div class="card-body">
          <p class="small mb-2 jvm-prose fw-semibold">{{ comparison.summary }}</p>
          <p
            v-if="comparison.baselineNote && comparison.baselineNote !== comparison.summary"
            class="text-muted small mb-3 jvm-prose"
          >
            {{ comparison.baselineNote }}
          </p>

          <div v-if="comparison.recommendedWinner" class="comparison-winner-tile mb-3 small">
            <i class="bi bi-check2-circle me-2 text-success" aria-hidden="true"></i>
            <span class="fw-semibold">Measured winner:</span>
            <code class="ms-1">{{
              comparison.recommendedWinner === 'current' ? 'Current run' : 'Baseline (previous) run'
            }}</code>
          </div>

          <div v-if="comparison.status === 'NO_BASELINE'" class="comparison-setup-tile mb-3">
            <div class="d-flex flex-wrap justify-content-between align-items-center gap-2 mb-2">
              <span class="small fw-semibold">Persist a baseline run across full JVM restarts</span>
              <button
                type="button"
                :class="['btn btn-sm', copiedKey === 'baseline-file-prop' ? 'btn-success' : 'btn-outline-secondary']"
                @click="emit('copy-baseline-prop', BASELINE_SNIPPET)"
              >
                <i
                  :class="['bi', copiedKey === 'baseline-file-prop' ? 'bi-check-lg' : 'bi-clipboard', 'me-1']"
                  aria-hidden="true"
                ></i>
                {{ copiedKey === 'baseline-file-prop' ? 'Copied!' : 'Copy property' }}
              </button>
            </div>
            <pre class="bootui-code-pane p-2 mb-2 small"><code>{{ BASELINE_SNIPPET }}</code></pre>
            <p class="text-muted small mb-0 jvm-prose">
              Run your representative open-loop workload on the baseline JVM flags, stop the application cleanly so the
              baseline summary is written, then restart with one candidate flag set and repeat the identical workload.
            </p>
          </div>

          <dl v-if="hasRunMetadata" class="comparison-meta-grid mb-3">
            <div class="comparison-meta-tile">
              <dt class="text-muted small">Baseline (previous) run</dt>
              <dd class="mb-0 small">
                <span class="fw-semibold">{{ comparison.previousCollector || 'Unknown collector' }}</span>
                <span class="text-muted"> · max heap {{ formatOptionalBytes(comparison.previousMaxHeapBytes) }}</span>
                <div class="font-monospace text-muted">
                  {{ comparison.previousRunId || 'none' }} · {{ formatNumber(comparison.previousUnits) }} unit(s)
                </div>
              </dd>
            </div>
            <div class="comparison-meta-tile">
              <dt class="text-muted small">Current run</dt>
              <dd class="mb-0 small">
                <span class="fw-semibold">{{ comparison.currentCollector || 'Unknown collector' }}</span>
                <span class="text-muted"> · max heap {{ formatOptionalBytes(comparison.currentMaxHeapBytes) }}</span>
                <div class="font-monospace text-muted">
                  {{ comparison.currentRunId || 'current' }} · {{ formatNumber(comparison.currentUnits) }} unit(s)
                </div>
              </dd>
            </div>
            <div v-if="comparison.routeMixDistance != null" class="comparison-meta-tile">
              <dt class="text-muted small">Route-mix total-variation distance</dt>
              <dd class="fw-semibold font-monospace mb-0">
                {{ Number(comparison.routeMixDistance).toFixed(2) }}
                <span class="text-muted fw-normal small">(0.00 = identical route mix; &le; 0.25 required)</span>
              </dd>
            </div>
          </dl>

          <div v-if="comparison.incomparabilityReasons?.length" class="alert alert-warning small mb-0">
            <div class="fw-semibold mb-1">Why these runs cannot declare a winner:</div>
            <ul class="mb-0 ps-3">
              <li v-for="reason in comparison.incomparabilityReasons" :key="reason" class="jvm-prose">{{ reason }}</li>
            </ul>
          </div>
        </div>
      </div>

      <div v-if="comparison.metrics?.length" class="card mb-3 jvm-comparison-metrics-card">
        <div class="card-header">
          <h3><i class="bi bi-table me-2 text-primary" aria-hidden="true"></i>Before vs. after workload metrics</h3>
        </div>
        <div class="card-body p-0">
          <div class="table-responsive">
            <table class="table table-sm align-middle mb-0">
              <thead>
                <tr>
                  <th scope="col" class="ps-3">Metric</th>
                  <th scope="col">Previous (baseline)</th>
                  <th scope="col">Current</th>
                  <th scope="col">Delta</th>
                  <th scope="col" class="pe-3">Assessment</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="row in comparison.metrics" :key="row.metric">
                  <th scope="row" class="ps-3 fw-normal">{{ row.label }}</th>
                  <td class="font-monospace small">{{ row.previousValue }}</td>
                  <td class="font-monospace small">{{ row.currentValue }}</td>
                  <td class="font-monospace small">{{ row.delta }}</td>
                  <td class="pe-3">
                    <span :class="['badge', METRIC_BADGE[row.assessment] || 'text-bg-secondary']">
                      {{ METRIC_LABEL[row.assessment] || row.assessment }}
                    </span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </div>

      <div v-if="comparison.limitations?.length" class="card">
        <div class="card-header">
          <h3>
            <i class="bi bi-shield-check me-2 text-muted" aria-hidden="true"></i>Comparison methodology &amp; limits
          </h3>
        </div>
        <div class="card-body">
          <ul class="mb-0 ps-3 text-muted small">
            <li v-for="item in comparison.limitations" :key="item" class="mb-1 jvm-prose">{{ item }}</li>
          </ul>
        </div>
      </div>
    </template>

    <UnavailableState v-else-if="!error" message="Run comparison data is unavailable. Refresh this panel to retry." />
  </div>
</template>

<style scoped>
.jvm-prose {
  max-width: 72ch;
}

.comparison-winner-tile,
.comparison-setup-tile,
.comparison-meta-tile {
  background: var(--bootui-surface-alt);
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-md);
  padding: 0.75rem 0.95rem;
}

.comparison-meta-grid {
  display: grid;
  gap: 0.65rem;
  grid-template-columns: repeat(auto-fit, minmax(15rem, 1fr));
}

.comparison-meta-tile dt {
  font-weight: 500;
  margin-bottom: 0.15rem;
}
</style>
