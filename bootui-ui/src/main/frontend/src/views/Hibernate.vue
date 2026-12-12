<script setup>
import {computed} from 'vue'
import {useAdvisorPanel} from '../utils/useAdvisorPanel.js'
import {panelProps} from '../utils/panelState.js'
import AdvisorDiagnostics from './components/AdvisorDiagnostics.vue'
import AdvisorSummary from './components/AdvisorSummary.vue'
import AdvisorDismissedFindings from './components/AdvisorDismissedFindings.vue'
import AdvisorRuleViolations from './components/AdvisorRuleViolations.vue'
import AdvisorRuleResults from './components/AdvisorRuleResults.vue'
import AdvisorSuppressedRules from './components/AdvisorSuppressedRules.vue'
import OptimizerFindings from './components/OptimizerFindings.vue'
import SourceLocationPreference from './components/SourceLocationPreference.vue'
import PanelHeader from './components/PanelHeader.vue'
import PanelSkeleton from './components/PanelSkeleton.vue'
import SpinnerButton from './components/SpinnerButton.vue'

const props = defineProps(panelProps)
const panel = useAdvisorPanel(props, {
  apiPath: 'api/hibernate',
  loadErrorMessage: 'Unable to load Hibernate Advisor report',
  scanErrorMessage: 'Unable to run Hibernate checks',
  emptyScanPrompt: 'Run Hibernate checks to see advisor findings',
  emptyNoFindings: 'No Hibernate Advisor findings',
  countNoun: 'finding',
  findingDismissal: true
})
const diagnostics = computed(() => panel.report?.diagnostics || [])
</script>

<template>
  <div>
    <PanelHeader
      icon="bi-database-gear"
      title="Hibernate"
      subtitle="Review mapped JPA entities with bounded Hibernate performance checks."
      :loading="panel.loading"
      :error="panel.error"
    >
      <template #actions>
        <SpinnerButton
          :loading="panel.loading"
          :disabled="panel.actionsDisabled"
          class="btn btn-primary"
          type="button"
          label="Run Hibernate checks"
          loading-label="Running..."
          @click="panel.runScan"
        />
      </template>
    </PanelHeader>
    <div v-if="panel.actionMessage" class="alert alert-warning" role="status" aria-live="polite">
      {{ panel.actionMessage }}
    </div>

    <PanelSkeleton v-if="panel.initialLoading" />

    <template v-if="panel.report">
      <AdvisorSummary
        :score="panel.score"
        :score-label="panel.assessment.label"
        :score-reason="panel.assessment.reason"
        :incomplete="panel.assessment.incomplete"
        :dismissed-count="panel.dismissedResults.length"
        :suppressed-finding-count="panel.suppressedFindingCount"
        :scan-status-label="panel.scanStatusLabel(panel.report.scan.status)"
        :scan-status-class="panel.scanStatusBadgeClass(panel.report.scan.status)"
        :scan-time="panel.scanTime()"
        :metrics="[
          {label: 'Rules evaluated', value: panel.report.rulesEvaluated},
          {label: 'Advisor findings', value: panel.report.violationsFound},
          {label: 'Entities analysed', value: panel.report.entitiesAnalyzed}
        ]"
        :changes="panel.report.violationDetails?.changes"
        changes-enabled
        :scanned="panel.hasScanData"
      />
      <div class="alert alert-info">
        <strong>Heuristic Hibernate rules.</strong>
        {{ panel.report.disclaimer }}
        <span v-if="panel.readOnly">Scanning is read-only. {{ panel.readOnlyReason }}</span>
        <span class="d-block mt-2">
          Many of those rules are best practices from Vlad Mihalcea, who reviewed the code himself - join him at
          <a href="https://vladmihalcea.com" rel="noopener noreferrer" target="_blank">https://vladmihalcea.com</a>
        </span>
      </div>

      <OptimizerFindings
        v-if="panel.report.optimizer"
        :optimizer="panel.report.optimizer"
        :severity-class="panel.severityClass"
      />

      <div class="row g-3 mb-3">
        <div class="col-lg-5">
          <div class="card h-100">
            <div class="card-header"><h3>Findings by severity</h3></div>
            <div class="card-body">
              <div v-if="!panel.hasScanData" class="text-center text-muted py-4">
                <i class="bi bi-search fs-2 d-block mb-2"></i>
                <div class="fw-semibold text-body">No Hibernate Advisor data yet</div>
                <div>Run Hibernate checks to populate advisor findings.</div>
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
            <div class="card-header"><h3>Entity packages</h3></div>
            <div class="card-body">
              <div v-if="!panel.report.entityPackages || panel.report.entityPackages.length === 0" class="text-muted">
                No mapped entity package was detected.
              </div>
              <ul v-else class="list-unstyled mb-0">
                <li v-for="pkg in panel.report.entityPackages" :key="pkg" class="font-monospace small">
                  <i class="bi bi-box me-1"></i>{{ pkg }}
                </li>
              </ul>
            </div>
          </div>
        </div>
      </div>

      <AdvisorDiagnostics :diagnostics="diagnostics" />

      <div class="card">
        <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
          <div>
            <h3 id="advisor-rule-results-heading" tabindex="-1" class="fs-6 fw-semibold mb-0">Rule results</h3>
            <div class="text-muted small">
              <template v-if="panel.hasScanData && panel.visibleResults.length > 0">
                {{ panel.visibleResults.length }}
                {{ panel.pluralize(panel.visibleResults.length, 'violating rule') }}, sorted by importance
              </template>
              <template v-else>{{ panel.visibleResults.length }} advisor finding(s)</template>
            </div>
          </div>
          <span
            v-if="
              panel.score !== null &&
              panel.visibleResults.length === 0 &&
              panel.dismissedResults.length === 0 &&
              panel.suppressedResults.length === 0
            "
            class="badge text-bg-secondary"
            >{{ panel.noFindingsLabel }}</span
          >
          <SourceLocationPreference
            v-if="panel.visibleResults.length > 0 || panel.suppressedResults.length > 0"
            :notes="panel.report.violationDetails?.locationNotes"
          />
        </div>
        <div v-if="panel.visibleResults.length === 0" class="card-body text-center text-muted py-5">
          <i class="bi bi-database-gear fs-2 d-block mb-2"></i>
          <div class="fw-semibold text-body">{{ panel.emptyRuleResultsTitle }}</div>
          <div>Project-specific performance tests and query reviews remain the source of truth.</div>
        </div>
        <AdvisorRuleResults :panel="panel" api-path="api/hibernate">
          <template #default="{result, active}">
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
                <span v-if="result.suppressedCount > 0" class="text-muted">
                  {{ result.suppressedCount }} more dismissed one by one.
                </span>
              </div>
              <div v-if="result.coverageNote" class="small mb-2">
                <i class="bi bi-exclamation-triangle me-1" aria-hidden="true"></i>
                <strong>Coverage:</strong>
                {{ result.coverageNote }}
              </div>
              <AdvisorRuleViolations
                api-path="api/hibernate"
                :active="active"
                :rule="result"
                :details="panel.report.violationDetails"
                :refresh-report="panel.loadReport"
                suppressible
                :disabled="panel.actionsDisabled"
                :revision="panel.dismissalRevision"
                :note-required="panel.noteRequired"
                :dismiss-finding="panel.dismissFinding"
                :restore-finding="panel.restoreFinding"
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
          <template #suppressed>
            <AdvisorSuppressedRules
              :results="panel.suppressedResults"
              api-path="api/hibernate"
              :details="panel.report.violationDetails"
              :refresh-report="panel.loadReport"
              :disabled="panel.actionsDisabled"
              :revision="panel.dismissalRevision"
              :note-required="panel.noteRequired"
              :dismiss-finding="panel.dismissFinding"
              :restore-finding="panel.restoreFinding"
              :status-class="panel.statusClass"
              :severity-class="panel.severityClass"
            />
          </template>
        </AdvisorRuleResults>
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
        <AdvisorDismissedFindings
          :suppression="panel.suppression"
          :disabled="panel.actionsDisabled"
          :revision="panel.dismissalRevision"
          :list-findings="panel.listDismissedFindings"
          :remove-finding="panel.removeListedFinding"
          :save-note="panel.saveFindingNote"
        />
        <div class="visually-hidden" role="status" aria-live="polite" aria-atomic="true">{{ panel.announcement }}</div>
      </div>
    </template>
  </div>
</template>
