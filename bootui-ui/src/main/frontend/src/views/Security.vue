<script setup>
import {computed, inject, ref} from 'vue'
import {createPanelLookup} from '../utils/panelNavigation.js'
import {useAdvisorPanel} from '../utils/useAdvisorPanel.js'
import {panelProps} from '../utils/panelState.js'
import AdvisorSummary from './components/AdvisorSummary.vue'
import AdvisorRuleViolations from './components/AdvisorRuleViolations.vue'
import AdvisorRuleResults from './components/AdvisorRuleResults.vue'
import PanelHeader from './components/PanelHeader.vue'
import PanelSkeleton from './components/PanelSkeleton.vue'
import SpinnerButton from './components/SpinnerButton.vue'
import UnavailableState from './components/UnavailableState.vue'

const props = defineProps(panelProps)
const panels = inject('panels', ref(null))
const isQuarkus = computed(() => panels.value?.platform === 'quarkus')
const pentestingAvailable = computed(() => {
  const panelInfo = createPanelLookup(panels.value).get('pentesting')
  return Boolean(panelInfo && panelInfo.available !== false && panelInfo.enabled !== false)
})
const staticOnlyReport = computed(() => panel.report?.scan?.analyzer === 'BootUI Static Security Advisor')
const fwName = computed(() => (isQuarkus.value ? 'Quarkus' : 'Spring Security'))
const policyNoun = computed(() => (isQuarkus.value ? 'Permission policies' : 'Filter chains'))
const policyMetricLabel = computed(() => (isQuarkus.value ? 'Permission policies' : 'Filter chains analysed'))
const panel = useAdvisorPanel(props, {
  apiPath: 'api/security',
  loadErrorMessage: 'Unable to load Security Advisor report',
  scanErrorMessage: 'Unable to run security checks',
  emptyScanPrompt: 'Run security checks to see advisor findings',
  emptyNoFindings: 'No Security Advisor findings',
  countNoun: 'finding'
})
</script>

<template>
  <div>
    <PanelHeader
      icon="bi-shield-check"
      title="Security"
      subtitle="Review security configuration, HTTP & cookie protections, and local static-analysis setup with bounded checks."
      :loading="panel.loading"
      :error="panel.error"
    >
      <template #actions>
        <SpinnerButton
          :loading="panel.loading"
          :disabled="panel.actionsDisabled"
          class="btn btn-primary"
          type="button"
          label="Run security checks"
          loading-label="Running..."
          @click="panel.runScan"
        />
      </template>
    </PanelHeader>
    <div v-if="panel.actionMessage" class="alert alert-warning" role="status" aria-live="polite">
      {{ panel.actionMessage }}
    </div>

    <UnavailableState
      v-if="!panel.manifestAvailable"
      icon="bi-shield-check"
      :message="panel.manifestUnavailableReason"
    />

    <PanelSkeleton v-else-if="panel.initialLoading" />

    <template v-else-if="panel.report">
      <AdvisorSummary
        :score="panel.score"
        :score-label="panel.assessment.label"
        :score-reason="panel.assessment.reason"
        :incomplete="panel.assessment.incomplete"
        :dismissed-count="panel.dismissedResults.length"
        :scan-status-label="panel.scanStatusLabel(panel.report.scan.status)"
        :scan-status-class="panel.scanStatusBadgeClass(panel.report.scan.status)"
        :scan-time="panel.scanTime()"
        :metrics="[
          {label: 'Rules evaluated', value: panel.report.rulesEvaluated},
          {label: 'Advisor findings', value: panel.report.violationsFound},
          {label: policyMetricLabel, value: panel.report.filterChainsAnalyzed}
        ]"
        :scanned="panel.hasScanData"
      />
      <div class="alert alert-info d-flex flex-wrap align-items-center justify-content-between gap-3">
        <div class="security-info-copy">
          <strong v-if="staticOnlyReport">Limited security declaration checks.</strong>
          <strong v-else>Heuristic {{ fwName }} rules.</strong>
          {{ panel.report.disclaimer }}
          <span v-if="staticOnlyReport"> {{ panel.report.scan.message }}</span>
          <span v-if="pentestingAvailable">
            For live route discovery, multi-persona authorization (BOLA/BFLA) replays, and active exploit verification
            on <code class="font-monospace">127.0.0.1</code>, use Pentesting.
          </span>
          <span v-if="panel.readOnly"> Scanning is read-only. {{ panel.readOnlyReason }}</span>
        </div>
        <RouterLink
          v-if="pentestingAvailable"
          to="/pentesting"
          class="btn btn-sm btn-outline-secondary security-pentest-cta flex-shrink-0 ms-auto"
        >
          <i class="bi bi-shield-exclamation me-1" aria-hidden="true"></i>Open Pentesting
        </RouterLink>
      </div>

      <div class="row g-3 mb-3">
        <div class="col-lg-5">
          <div class="card h-100">
            <div class="card-header"><h3>Findings by severity</h3></div>
            <div class="card-body">
              <div v-if="!panel.hasScanData" class="text-center text-muted py-4">
                <i class="bi bi-search fs-2 d-block mb-2"></i>
                <div class="fw-semibold text-body">No Security Advisor data yet</div>
                <div>Run security checks to populate advisor findings.</div>
              </div>
              <div
                v-for="item in panel.report.severityCounts"
                v-else
                :key="item.severity"
                class="row align-items-center g-2 mb-2"
              >
                <div class="col-3">
                  <span :class="panel.severityClass(item.severity)" class="badge">{{ item.severity }}</span>
                </div>
                <div class="col">
                  <div :aria-label="`${item.severity} findings: ${item.count}`" class="progress" role="img">
                    <div
                      :class="panel.severityClass(item.severity)"
                      :style="{width: panel.severityWidth(item.count)}"
                      class="progress-bar"
                    ></div>
                  </div>
                </div>
                <div class="col-auto small text-muted">{{ item.count }}</div>
              </div>
            </div>
          </div>
        </div>

        <div class="col-lg-7">
          <div class="card h-100">
            <div class="card-header">
              <h3>{{ policyNoun }}</h3>
            </div>
            <div class="card-body">
              <div v-if="!panel.report.filterChains || panel.report.filterChains.length === 0" class="text-muted">
                No {{ isQuarkus ? 'HTTP permission policy was' : 'Spring Security filter chain was' }} detected.
              </div>
              <ul v-else class="list-unstyled mb-0">
                <li v-for="(chain, index) in panel.report.filterChains" :key="index" class="font-monospace small">
                  <i class="bi bi-link-45deg me-1"></i>{{ chain }}
                </li>
              </ul>
            </div>
          </div>
        </div>
      </div>

      <div class="card">
        <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
          <div>
            <h3 class="fs-6 fw-semibold mb-0">Rule results</h3>
            <div class="text-muted small">
              <template v-if="panel.hasScanData && panel.visibleResults.length > 0">
                {{ panel.visibleResults.length }} {{ panel.pluralize(panel.visibleResults.length, 'violating rule') }},
                sorted by importance
              </template>
              <template v-else>{{ panel.visibleResults.length }} advisor finding(s)</template>
            </div>
          </div>
          <span
            v-if="panel.score !== null && panel.visibleResults.length === 0 && panel.dismissedResults.length === 0"
            class="badge text-bg-secondary"
            >{{ panel.noFindingsLabel }}</span
          >
        </div>
        <div v-if="panel.visibleResults.length === 0" class="card-body text-center text-muted py-5">
          <i class="bi bi-shield-lock fs-2 d-block mb-2"></i>
          <div class="fw-semibold text-body">{{ panel.emptyRuleResultsTitle }}</div>
          <div>Project-specific threat modelling and penetration testing remain the source of truth.</div>
        </div>
        <AdvisorRuleResults :panel="panel" api-path="api/security">
          <template #default="{result}">
            <div>
              <div class="d-flex flex-wrap align-items-center gap-2 mb-2">
                <span :class="panel.statusClass(result.status)" class="badge">{{ result.status }}</span>
                <span :class="panel.severityClass(result.severity)" class="badge">{{ result.severity }}</span>
                <span class="badge text-bg-light border font-monospace">{{ result.category }}</span>
                <button
                  class="btn btn-sm btn-outline-secondary ms-auto"
                  type="button"
                  :disabled="panel.actionsDisabled"
                  :aria-label="`Dismiss rule ${result.id}`"
                  @click="panel.dismiss(result.id)"
                  title="Dismiss this whole rule: none of its findings count towards the score"
                >
                  <i class="bi bi-eye-slash me-1"></i>Dismiss rule
                </button>
              </div>
              <div class="small text-muted mb-2">{{ result.description }}</div>
              <div class="small mb-2">
                <strong>What happened:</strong>
                {{ panel.violationCountLabel(result.violationCount) }} for this rule.
              </div>
              <AdvisorRuleViolations
                api-path="api/security"
                :rule="result"
                :details="panel.report.violationDetails"
                :refresh-report="panel.loadReport"
              />
              <div class="small">
                <strong>Recommendation:</strong>
                {{ result.recommendation }}
                <a
                  v-if="result.learnMoreUrl"
                  :href="result.learnMoreUrl"
                  class="btn btn-outline-secondary btn-sm ms-1"
                  rel="noopener noreferrer"
                  target="_blank"
                >
                  Learn more
                </a>
              </div>
            </div>
          </template>
        </AdvisorRuleResults>
        <template v-if="panel.report.analysisErrors && panel.report.analysisErrors.length > 0">
          <div class="card-header text-muted small">
            <i class="bi bi-exclamation-triangle me-1"></i>Analysis errors ({{ panel.report.analysisErrors.length }}) —
            rules that could not be evaluated and were excluded from the findings above
          </div>
          <div class="list-group list-group-flush">
            <div v-for="result in panel.report.analysisErrors" :key="result.id" class="list-group-item">
              <div class="d-flex flex-wrap align-items-center gap-2 mb-1">
                <span class="badge text-bg-secondary">{{ result.status }}</span>
                <span class="badge text-bg-light border font-monospace">{{ result.category }}</span>
                <span class="text-muted small font-monospace">{{ result.id }}</span>
              </div>
              <div class="small fw-semibold">{{ result.name }}</div>
              <ul v-if="result.sampleViolations && result.sampleViolations.length" class="small mb-0 mt-1">
                <li v-for="(sample, index) in result.sampleViolations" :key="index">{{ sample }}</li>
              </ul>
            </div>
          </div>
        </template>
        <template v-if="panel.dismissedResults.length > 0">
          <div class="card-header text-muted small">
            <i class="bi bi-eye-slash me-1"></i>Dismissed rules ({{ panel.dismissedResults.length }}) — not counted in
            score
          </div>
          <div class="list-group list-group-flush">
            <div v-for="result in panel.dismissedResults" :key="result.id" class="list-group-item opacity-50">
              <div class="d-flex flex-wrap align-items-center gap-2 mb-1">
                <span :class="panel.statusClass(result.status)" class="badge">{{ result.status }}</span>
                <span :class="panel.severityClass(result.severity)" class="badge">{{ result.severity }}</span>
                <span class="badge text-bg-light border font-monospace">{{ result.category }}</span>
                <span class="text-muted small font-monospace">{{ result.id }}</span>
                <button
                  class="btn btn-sm btn-outline-secondary ms-auto"
                  type="button"
                  :disabled="panel.actionsDisabled"
                  @click="panel.restore(result.id)"
                  title="Restore this rule"
                >
                  <i class="bi bi-eye me-1"></i>Restore
                </button>
              </div>
              <div class="small fw-semibold">{{ result.name }}</div>
            </div>
          </div>
        </template>
      </div>
    </template>
  </div>
</template>

<style scoped>
.security-info-copy {
  flex: 1 1 24rem;
  min-width: 0;
}

.security-pentest-cta {
  background: var(--bootui-surface-solid);
  border-color: var(--bootui-border);
  color: var(--bootui-text);
}

.security-pentest-cta:hover,
.security-pentest-cta:focus-visible {
  background: var(--bootui-nav-hover-bg);
  border-color: var(--bootui-border);
  color: var(--bootui-text);
}
</style>
