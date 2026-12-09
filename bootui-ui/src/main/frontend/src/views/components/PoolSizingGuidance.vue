<script setup>
import {computed, nextTick, ref, useId, watch} from 'vue'
import {formatNumber} from '../../utils/format.js'
import {poolSizingMarkdown} from '../../utils/markdownExport.js'
import {useCopyToClipboard} from '../../utils/useCopyToClipboard.js'
import AiExportPreview from './AiExportPreview.vue'

const props = defineProps({
  pool: {type: Object, required: true},
  recommendation: {type: Object, default: null},
  framework: {type: String, default: null},
  loading: {type: Boolean, default: false},
  error: {type: Object, default: null},
  runtimeInsightsAvailable: {type: Boolean, default: false}
})

const emit = defineEmits(['retry'])

const sectionId = `pool-sizing-${useId()}`
const {copiedKey, copyToClipboard} = useCopyToClipboard(2000)
const copyAnnouncement = ref('')
const configCopyFailed = ref(false)
const snippetPreRef = ref(null)
const copyAiTriggerRef = ref(null)
const aiPreviewOpen = ref(false)

const STATUS_META = {
  INSUFFICIENT_EVIDENCE: {label: 'Insufficient evidence', badgeClass: 'text-bg-secondary'},
  NO_RESIZE_NEEDED: {label: 'No resize needed', badgeClass: 'text-bg-success'},
  SHORTEN_HOLD_TIME_FIRST: {label: 'Shorten hold time first', badgeClass: 'text-bg-warning'},
  CANDIDATE_EXPERIMENT: {label: 'Candidate experiment', badgeClass: 'text-bg-primary'}
}

const statusMeta = computed(() => {
  const status = props.recommendation?.status
  return STATUS_META[status] || {label: status || 'Pending', badgeClass: 'text-bg-secondary'}
})

const snippet = computed(() => props.recommendation?.configuration?.snippet || null)

const evidenceRoute = computed(() => {
  if (!props.runtimeInsightsAvailable) return null
  const insight = props.recommendation?.runtimeInsightsObservationId
  return {
    path: '/runtime-insights',
    query: {
      theme: 'transactions',
      ...(insight ? {insight} : {}),
      all: '1'
    }
  }
})

const aiExport = computed(() => {
  if (!props.recommendation) return null
  return poolSizingMarkdown(props.recommendation, {framework: props.framework})
})

const workflowOpenByDefault = computed(() => {
  const status = props.recommendation?.status
  return status === 'CANDIDATE_EXPERIMENT' || status === 'SHORTEN_HOLD_TIME_FIRST'
})

function formatMillis(value) {
  if (value === null || value === undefined || value < 0) return '—'
  if (value === 0) return '0 ms'
  if (value >= 1000) return `${(value / 1000).toLocaleString(undefined, {maximumFractionDigits: 1})} s`
  return `${value} ms`
}

async function copyConfiguration() {
  if (!snippet.value) return
  copyAnnouncement.value = ''
  configCopyFailed.value = false
  const ok = await copyToClipboard(snippet.value, 'pool-config')
  if (ok) {
    copyAnnouncement.value = 'Configuration snippet copied to the clipboard.'
    return
  }
  configCopyFailed.value = true
  await nextTick()
  snippetPreRef.value?.focus()
}

async function openAiPreview() {
  if (!props.recommendation) return
  aiPreviewOpen.value = true
  await nextTick()
  const heading = document.querySelector(`#${CSS.escape(sectionId)} .ai-export h3`)
  if (heading instanceof HTMLElement) {
    heading.focus()
  }
}

async function closeAiPreview() {
  aiPreviewOpen.value = false
  await nextTick()
  copyAiTriggerRef.value?.focus()
}

watch(
  () => `${props.pool?.beanName ?? ''}::${props.pool?.poolName ?? ''}`,
  () => {
    aiPreviewOpen.value = false
    configCopyFailed.value = false
    copyAnnouncement.value = ''
  }
)
</script>

<template>
  <section :id="sectionId" :aria-labelledby="`${sectionId}-heading`" class="card pool-sizing-card">
    <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
      <div class="d-flex flex-wrap align-items-center gap-2">
        <h3 :id="`${sectionId}-heading`" class="mb-0">Pool sizing</h3>
        <span v-if="recommendation" :class="['badge', statusMeta.badgeClass]" data-testid="pool-sizing-status">
          {{ statusMeta.label }}
        </span>
      </div>

      <div class="d-flex flex-wrap align-items-center gap-2">
        <button
          v-if="snippet && !aiPreviewOpen"
          class="btn btn-sm btn-primary"
          data-testid="pool-sizing-copy-config"
          type="button"
          @click="copyConfiguration"
        >
          <i :class="['bi', copiedKey === 'pool-config' ? 'bi-check2' : 'bi-clipboard', 'me-1']" aria-hidden="true"></i
          >{{ copiedKey === 'pool-config' ? 'Copied' : 'Copy configuration' }}
        </button>

        <button
          v-if="recommendation && !aiPreviewOpen"
          ref="copyAiTriggerRef"
          class="btn btn-sm btn-outline-secondary"
          data-testid="pool-sizing-copy-ai"
          type="button"
          @click="openAiPreview"
        >
          <i class="bi bi-stars me-1" aria-hidden="true"></i>Copy for AI
        </button>

        <RouterLink
          v-if="evidenceRoute && !aiPreviewOpen"
          :to="evidenceRoute"
          class="btn btn-sm btn-outline-secondary"
          data-testid="pool-sizing-view-evidence"
        >
          <i class="bi bi-arrow-up-right-square me-1" aria-hidden="true"></i>View evidence
        </RouterLink>
      </div>
    </div>

    <div class="card-body">
      <p aria-live="polite" class="visually-hidden" role="status">{{ copyAnnouncement }}</p>

      <div v-if="loading && !recommendation" class="text-muted small" data-testid="pool-sizing-loading" role="status">
        Loading pool sizing guidance…
      </div>

      <div
        v-else-if="error && !recommendation"
        class="alert alert-danger d-flex flex-wrap align-items-center justify-content-between gap-2 mb-0"
        data-testid="pool-sizing-error"
        role="alert"
      >
        <span>{{ error.message || error }}</span>
        <button class="btn btn-sm btn-outline-danger" type="button" @click="emit('retry')">Retry</button>
      </div>

      <div v-else-if="!recommendation" class="text-muted small">
        Pool sizing guidance is unavailable for this datasource.
      </div>

      <AiExportPreview
        v-else-if="aiPreviewOpen && aiExport"
        :markdown="aiExport.markdown"
        :omissions="aiExport.omissions"
        heading="Copy pool sizing for AI"
        @close="closeAiPreview"
      />

      <template v-else>
        <div
          v-if="error"
          class="alert alert-warning d-flex flex-wrap align-items-center justify-content-between gap-2 small py-2 mb-3"
          role="alert"
        >
          <span>Showing last loaded guidance; refresh failed: {{ error.message || error }}</span>
          <button class="btn btn-sm btn-outline-secondary" type="button" @click="emit('retry')">Retry</button>
        </div>

        <p class="fw-semibold mb-1" data-testid="pool-sizing-headline">{{ recommendation.headline }}</p>
        <p class="text-muted mb-3" data-testid="pool-sizing-explanation">{{ recommendation.explanation }}</p>

        <dl class="row g-3 mb-3 pool-sizing-metrics">
          <div class="col-sm-4">
            <dt class="small text-muted fw-normal">Current maximum</dt>
            <dd class="mb-0">
              <code class="fs-6">{{ recommendation.currentMaximumPoolSize ?? '—' }}</code>
              <span v-if="recommendation.currentMinimumIdle != null" class="small text-muted ms-1">
                (min idle {{ recommendation.currentMinimumIdle }})
              </span>
            </dd>
          </div>
          <div class="col-sm-4">
            <dt class="small text-muted fw-normal">Candidate maximum</dt>
            <dd class="mb-0" data-testid="pool-sizing-candidate">
              <template v-if="recommendation.candidateMaximumPoolSize != null">
                <code class="fs-6">{{ recommendation.candidateMaximumPoolSize }}</code>
                <span v-if="recommendation.candidateIsLowerBound" class="badge text-bg-secondary ms-1">
                  lower bound
                </span>
                <span
                  v-if="
                    recommendation.candidateRangeMin != null &&
                    recommendation.candidateRangeMax != null &&
                    recommendation.candidateRangeMin !== recommendation.candidateRangeMax
                  "
                  class="small text-muted ms-1"
                >
                  (range {{ recommendation.candidateRangeMin }}–{{ recommendation.candidateRangeMax }})
                </span>
              </template>
              <span v-else class="text-muted">No change proposed</span>
            </dd>
          </div>
          <div class="col-sm-4">
            <dt class="small text-muted fw-normal">Acquisition timeout</dt>
            <dd class="mb-0">
              <code>{{ formatMillis(recommendation.connectionTimeoutMs) }}</code>
            </dd>
          </div>
        </dl>

        <div v-if="snippet" class="mb-3">
          <div v-if="configCopyFailed" class="alert alert-danger small py-2 mb-2" role="alert">
            The browser blocked clipboard access. Select and copy the property snippet below manually.
          </div>
          <pre
            ref="snippetPreRef"
            aria-label="Recommended pool size property snippet"
            class="pool-sizing-code-pane font-monospace mb-2"
            data-testid="pool-sizing-snippet"
            tabindex="0"
          ><code>{{ snippet }}</code></pre>
          <div class="small text-muted">
            {{ recommendation.configuration?.mappingNote }}
            {{ recommendation.configuration?.reloadRequirement }}
          </div>
        </div>

        <div
          v-else-if="recommendation.configuration"
          class="pool-sizing-note small mb-3"
          data-testid="pool-sizing-config-note"
        >
          <div
            v-if="recommendation.configuration.mappingVerified && recommendation.configuration.propertyKey"
            class="mb-1"
          >
            Verified property key: <code>{{ recommendation.configuration.propertyKey }}</code>
          </div>
          <div class="text-muted">
            {{ recommendation.configuration.mappingNote }}
            {{ recommendation.configuration.reloadRequirement }}
          </div>
        </div>

        <div v-if="recommendation.observed" class="table-responsive mb-3">
          <table class="table table-sm align-middle mb-0">
            <tbody>
              <tr>
                <th class="text-muted" scope="row" style="width: 14rem">Measured checkouts</th>
                <td data-testid="pool-sizing-measured">
                  <span v-if="!recommendation.observed.captureActive" class="text-muted">
                    JDBC checkout capture is inactive for this datasource
                  </span>
                  <template v-else>
                    {{ formatNumber(recommendation.observed.completedCheckouts) }} completed ·
                    {{ formatNumber(recommendation.observed.poolTimeoutFailures) }} pool timeouts · peak active
                    {{ formatNumber(recommendation.observed.peakActiveConnections) }} (p99
                    {{ formatNumber(recommendation.observed.p99ActiveConnections) }}) · peak waiters
                    {{ formatNumber(recommendation.observed.peakQueuedWaiters) }} · p99 wait
                    {{ formatMillis(recommendation.observed.p99QueueWaitMs) }}
                    <span v-if="recommendation.observed.nonSqlHoldPercent != null">
                      · {{ recommendation.observed.nonSqlHoldPercent }}% held outside SQL<template
                        v-if="recommendation.observed.outboundCallHoldPercent"
                      >
                        ({{ recommendation.observed.outboundCallHoldPercent }}% during outbound calls)</template
                      >
                    </span>
                    <span v-if="recommendation.observed.maxConcurrentConnectionsPerRequest > 1">
                      · up to {{ recommendation.observed.maxConcurrentConnectionsPerRequest }} concurrent/request
                    </span>
                  </template>
                </td>
              </tr>
              <tr v-if="recommendation.simulated">
                <th class="text-muted" scope="row">Simulated replay</th>
                <td data-testid="pool-sizing-simulated">
                  FIFO arrival replay:
                  <code>{{ recommendation.simulated.estimatedConnectionsForTarget }}</code> connections for p99 wait ≤
                  {{ recommendation.simulated.targetQueueWaitP99Ms }} ms ({{
                    recommendation.simulated.targetMet ? 'target met' : 'target not met within search ceiling'
                  }}{{ recommendation.simulated.lowerBound ? ', lower bound' : '' }})
                </td>
              </tr>
              <tr v-if="recommendation.fitted">
                <th class="text-muted" scope="row">Fitted scalability</th>
                <td data-testid="pool-sizing-fitted">
                  USL ({{ recommendation.fitted.steadyWindows }} steady windows, R²
                  <code>{{ recommendation.fitted.rSquared }}</code>): Little floor
                  <code>{{ recommendation.fitted.littleLawFloor }}</code> · 95% knee
                  <code>{{ recommendation.fitted.diminishingReturnsConnections }}</code> · 99% plateau
                  <code>{{ recommendation.fitted.plateau99Connections }}</code>
                  <span v-if="recommendation.fitted.estimatedPeakThroughputConnections != null">
                    · peak N* <code>{{ recommendation.fitted.estimatedPeakThroughputConnections }}</code>
                  </span>
                  <span v-if="recommendation.fitted.coLocatedHostCpuConfounded" class="text-muted">
                    (JVM and DB share host CPUs)
                  </span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <div v-if="recommendation.limitations?.length" class="small mb-2" data-testid="pool-sizing-limitations">
          <div class="fw-semibold mb-1">Evidence limitations</div>
          <ul class="text-muted mb-0 ps-3">
            <li v-for="item in recommendation.limitations" :key="item">{{ item }}</li>
          </ul>
        </div>

        <details
          v-if="recommendation.validationSteps?.length"
          :open="workflowOpenByDefault || undefined"
          class="small pool-sizing-workflow mt-2"
        >
          <summary class="fw-semibold">Authorized verification steps</summary>
          <ol class="text-muted mb-0 mt-1 ps-3">
            <li v-for="step in recommendation.validationSteps" :key="step">{{ step }}</li>
          </ol>
        </details>
      </template>
    </div>
  </section>
</template>

<style scoped>
.pool-sizing-metrics {
  background: var(--bootui-surface-alt);
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-md);
  margin-inline: 0;
  padding: 0.75rem 0.5rem;
}

.pool-sizing-code-pane {
  background: var(--bootui-code-pane-bg);
  border: 1px solid var(--bootui-code-pane-border);
  border-radius: var(--bootui-radius-md);
  color: var(--bootui-code-pane-text);
  font-size: 0.85rem;
  margin: 0;
  overflow-x: auto;
  padding: 0.75rem 1rem;
  white-space: pre;
}

.pool-sizing-code-pane code {
  color: inherit;
}

.pool-sizing-code-pane:focus-visible,
.pool-sizing-workflow summary:focus-visible {
  outline: 2px solid var(--bootui-blue);
  outline-offset: 2px;
}

.pool-sizing-note {
  background: var(--bootui-surface-alt);
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-md);
  padding: 0.65rem 0.85rem;
}

.pool-sizing-workflow summary {
  cursor: pointer;
  width: fit-content;
}
</style>
