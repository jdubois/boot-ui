<script setup>
import {computed, getCurrentInstance, inject, ref} from 'vue'
import {buildAdvisorTitle, createPanelLookup, isPanelEnabled} from '../utils/panelNavigation.js'
import {panelProps} from '../utils/panelState.js'
import {useAdvisorPanel} from '../utils/useAdvisorPanel.js'
import AdvisorRuleResults from './components/AdvisorRuleResults.vue'
import AdvisorRuleViolations from './components/AdvisorRuleViolations.vue'
import AdvisorSummary from './components/AdvisorSummary.vue'
import BuildSnippet from './components/BuildSnippet.vue'
import BuildWorkspace from './components/BuildWorkspace.vue'
import PanelHeader from './components/PanelHeader.vue'
import PanelSkeleton from './components/PanelSkeleton.vue'
import SpinnerButton from './components/SpinnerButton.vue'

const props = defineProps(panelProps)
const globals = getCurrentInstance().appContext.config.globalProperties
const manifest = inject('panels', ref(null))
const panel = useAdvisorPanel(props, {
  apiPath: 'api/build-advisor',
  get loadErrorMessage() {
    return `Unable to load the ${title.value} report`
  },
  scanErrorMessage: 'Unable to run build checks',
  get emptyScanPrompt() {
    return `Select Run build checks to inspect local ${gradle.value ? 'Gradle files' : 'POMs'}. Terminal checks do not update this panel.`
  },
  get emptyNoFindings() {
    return `No active ${title.value} findings`
  }
})
const gradle = computed(() => {
  const tool = panel.report?.workspace?.tool
  return tool ? tool === 'GRADLE' : buildAdvisorTitle(props.panel) === 'Gradle Build'
})
const toolName = computed(() => (gradle.value ? 'Gradle' : 'Maven'))
const title = computed(() => `${toolName.value} Build`)
const buildAvailable = computed(() => !gradle.value && isPanelEnabled(createPanelLookup(manifest.value).get('build')))
const tips = computed(() => (panel.report?.rules || []).filter((rule) => rule.status === 'TIP'))
const tipIcons = {
  'BUILD-TEST-005': 'bi-arrow-repeat',
  'BUILD-TEST-006': 'bi-speedometer2',
  'BUILD-REACTOR-001': 'bi-diagram-3',
  'BUILD-SPEED-003': 'bi-stopwatch',
  'BUILD-SPEED-004': 'bi-boxes',
  'BUILD-SPEED-102': 'bi-stopwatch',
  'BUILD-CACHE-005': 'bi-layers',
  'BUILD-CACHE-007': 'bi-stopwatch',
  'BUILD-CACHE-103': 'bi-layers',
  'BUILD-SUPPLY-001': 'bi-shield-check',
  'BUILD-SUPPLY-008': 'bi-shield-check',
  'BUILD-TOOLCHAIN-002': 'bi-tools',
  'BUILD-STRUCTURE-005': 'bi-diagram-3'
}
const showVerdict = computed(() => tips.value.length > 0 && panel.score !== null)
const showFindings = computed(
  () => !showVerdict.value || panel.visibleResults.length > 0 || globals.$route?.query?.rule !== undefined
)
const metrics = computed(() => {
  const items = [{label: 'Rules evaluated', value: panel.report.rulesEvaluated}]
  if (!showVerdict.value) items.push({label: 'Advisor findings', value: panel.report.violationsFound})
  return items
})
const otherRules = computed(() =>
  (panel.report?.rules || []).filter((rule) => rule.status !== 'VIOLATION' && rule.status !== 'TIP')
)
</script>

<template>
  <div>
    <PanelHeader
      icon="bi-wrench-adjustable"
      :title="title"
      :subtitle="`Check local ${toolName} configuration offline, without running a build.`"
      :loading="panel.loading"
      :error="panel.error"
    >
      <template #actions>
        <RouterLink v-if="buildAvailable" class="btn btn-sm btn-outline-secondary" to="/build">
          Open Maven Dashboard
        </RouterLink>
        <SpinnerButton
          :loading="panel.loading"
          :disabled="panel.actionsDisabled"
          class="btn btn-primary"
          label="Run build checks"
          loading-label="Checking..."
          @click="panel.runScan"
        />
      </template>
    </PanelHeader>
    <BuildWorkspace v-if="!panel.manifestAvailable && props.panel?.enabled !== false" />
    <BuildWorkspace v-else-if="panel.report?.workspace" :workspace="panel.report.workspace" />
    <p v-if="panel.error" class="text-muted">
      Check the connection and project directory, then reload this panel. Any displayed results are from the last
      successful request.
    </p>
    <div v-if="panel.actionMessage" class="alert alert-warning" role="status">{{ panel.actionMessage }}</div>
    <PanelSkeleton v-if="panel.initialLoading" />
    <section v-if="panel.report?.scan.status === 'NOT_SCANNED' && panel.readOnly" class="card card-body">
      <h3>No cached checks are available</h3>
      <p class="mb-0">
        This panel is read-only. Run <code>bootui {{ toolName.toLowerCase() }} doctor</code> in the project directory to
        check the configuration in your terminal. This does not update the panel.
      </p>
    </section>
    <section v-else-if="panel.report?.scan.status === 'FAILED'" class="card card-body">
      <h3>{{ toolName }} checks could not finish</h3>
      <p>{{ panel.report.scan.message }}</p>
      <p class="mb-0">
        <template v-if="gradle">Check the Gradle scripts and configuration files in the selected project.</template>
        <template v-else>Check <code>pom.xml</code> and <code>.mvn</code> in the selected project.</template>
        Files must be readable, at most 1 MiB each and free of symbolic links. XML must not contain a DTD. Fix the
        inputs, then run the checks again.
      </p>
    </section>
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
        :metrics="metrics"
      >
        <template v-if="showVerdict" #verdict>
          <div class="build-verdict">
            <h3 class="mb-1">
              <template v-if="panel.report.violationsFound">
                {{ panel.report.violationsFound }} {{ panel.report.violationsFound === 1 ? 'finding' : 'findings' }} to
                review
              </template>
              <template v-else>{{ panel.emptyRuleResultsTitle }}</template>
            </h3>
            <p class="text-muted small mb-0">
              Results available · {{ tips.length }} optional {{ gradle ? 'build' : 'performance' }}
              {{ tips.length === 1 ? 'tip' : 'tips' }}
              <span v-if="panel.scanTime()"> · Scanned at {{ panel.scanTime() }}</span>
            </p>
          </div>
        </template>
        <section v-if="tips.length" class="build-tips" aria-labelledby="build-tips-title">
          <div class="build-tips-heading">
            <i class="bi bi-lightbulb" aria-hidden="true"></i>
            <h3 id="build-tips-title" class="h6 mb-0">{{ gradle ? 'Build tips' : 'Performance tips' }}</h3>
            <span class="build-tips-count" aria-hidden="true">{{ tips.length }}</span>
            <p class="small text-muted mb-0">Optional. These don’t affect your score.</p>
          </div>
          <details v-for="tip in tips" :key="tip.id" class="build-tip">
            <summary>
              <i class="bi" :class="tipIcons[tip.id] || 'bi-lightbulb'" aria-hidden="true"></i>
              <span class="build-tip-label">
                <span class="fw-semibold">
                  {{ tip.name }}
                  <span v-if="tip.heuristic" class="badge border text-muted ms-1">Heuristic</span>
                </span>
                <span v-if="tip.description" class="small text-muted">{{ tip.description }}</span>
              </span>
              <i class="bi bi-chevron-right" aria-hidden="true"></i>
            </summary>
            <div class="build-tip-body small">
              <p class="mb-0">{{ tip.recommendation }}</p>
              <BuildSnippet v-if="tip.snippet" :rule-id="tip.id" :text="tip.snippet" />
              <BuildSnippet
                v-for="(text, label) in tip.followUpSnippets"
                :key="label"
                :label="String(label)"
                :text="text"
              />
              <a
                v-if="tip.learnMoreUrl"
                :href="tip.learnMoreUrl"
                class="btn btn-sm btn-outline-secondary mt-3"
                target="_blank"
                rel="noopener noreferrer"
                :aria-label="`${toolName} documentation: ${tip.name}`"
              >
                {{ toolName }} documentation <i class="bi bi-box-arrow-up-right ms-1" aria-hidden="true"></i>
              </a>
            </div>
          </details>
        </section>
      </AdvisorSummary>
      <p v-if="panel.report.disclaimer" class="small text-muted">{{ panel.report.disclaimer }}</p>
      <p v-if="panel.report.scan.status === 'PARTIAL'" class="small text-muted">
        Review the limitations above before applying a fix.
        <template v-if="gradle">Check computed values and plugin defaults in Gradle;</template>
        <template v-else>Check inherited settings and active profiles in Maven;</template>
        skipped checks are not passes.
      </p>
      <div v-if="showFindings || panel.dismissedResults.length || otherRules.length" class="card">
        <div v-if="showFindings" class="card-header d-flex flex-wrap align-items-center gap-2">
          <h3>Findings</h3>
          <template v-for="item in panel.report.severityCounts" :key="item.severity">
            <span v-if="item.count" class="badge" :class="panel.severityClass(item.severity)">
              {{ item.severity }} {{ item.count }}
            </span>
          </template>
        </div>
        <div v-if="!showVerdict && !panel.visibleResults.length" class="card-body text-muted">
          {{ panel.emptyRuleResultsTitle }}
        </div>
        <AdvisorRuleResults v-if="panel.hasScanData && showFindings" :panel="panel" api-path="api/build-advisor">
          <template #default="{result}">
            <div class="d-flex flex-wrap align-items-center gap-2 mb-2">
              <span class="font-monospace small text-muted">{{ result.category }}</span>
              <button
                type="button"
                class="btn btn-sm btn-outline-secondary ms-auto"
                :aria-label="`Dismiss rule ${result.id}`"
                :disabled="panel.actionsDisabled"
                @click="panel.dismiss(result.id)"
              >
                Dismiss rule
              </button>
            </div>
            <p class="small">{{ result.description }}</p>
            <AdvisorRuleViolations
              api-path="api/build-advisor"
              :rule="result"
              :details="panel.report.violationDetails"
              :refresh-report="panel.loadReport"
            />
            <p class="small mb-0">
              <strong>Recommendation:</strong> {{ result.recommendation }}
              <a
                v-if="result.learnMoreUrl"
                :href="result.learnMoreUrl"
                class="btn btn-sm btn-outline-secondary ms-1"
                rel="noopener noreferrer"
                target="_blank"
                >Learn more</a
              >
            </p>
            <BuildSnippet v-if="result.snippet" :rule-id="result.id" :text="result.snippet" />
          </template>
        </AdvisorRuleResults>
        <details v-if="panel.dismissedResults.length" class="border-top p-3">
          <summary>Dismissed rules ({{ panel.dismissedResults.length }})</summary>
          <div class="list-group list-group-flush">
            <div v-for="rule in panel.dismissedResults" :key="rule.id" class="list-group-item">
              <div class="d-flex flex-wrap align-items-center gap-2">
                <span class="font-monospace">{{ rule.id }}</span> {{ rule.name }}
                <span v-if="rule.heuristic" class="badge border text-muted">Heuristic</span>
                <button
                  type="button"
                  class="btn btn-sm btn-outline-secondary ms-auto"
                  :aria-label="`Restore ${rule.id}`"
                  :disabled="panel.actionsDisabled"
                  @click="panel.restore(rule.id)"
                >
                  Restore
                </button>
              </div>
              <BuildSnippet v-if="rule.snippet" :rule-id="rule.id" :text="rule.snippet" />
            </div>
          </div>
        </details>
        <details
          v-if="otherRules.length"
          class="p-3"
          :class="{'border-top': showFindings || panel.dismissedResults.length}"
        >
          <summary>Passed and skipped rules ({{ otherRules.length }})</summary>
          <details v-for="rule in otherRules" :key="rule.id" class="border-top mt-3 pt-3 small">
            <summary>
              <span class="badge text-bg-secondary me-2">{{ rule.status }}</span>
              <span class="font-monospace">{{ rule.id }}</span> {{ rule.name }}
              <span v-if="rule.heuristic" class="badge border text-muted ms-1">Heuristic</span>
            </summary>
            <p class="mt-2">{{ rule.description }}</p>
            <p v-for="sample in rule.sampleViolations" :key="sample" class="font-monospace">{{ sample }}</p>
            <p v-if="rule.recommendation">{{ rule.recommendation }}</p>
            <BuildSnippet v-if="rule.snippet" :rule-id="rule.id" :text="rule.snippet" />
          </details>
        </details>
      </div>
    </template>
  </div>
</template>

<style scoped>
.build-verdict {
  flex: 1 1 16rem;
}
.build-verdict h3 {
  font-size: 1.15rem;
  font-weight: 700;
}
.build-tips {
  container-type: inline-size;
  padding: 1rem 1.25rem 0.5rem;
  background: linear-gradient(100deg, color-mix(in srgb, var(--bootui-green) 5%, transparent), transparent);
  border-top: 1px solid var(--bootui-border-alt);
  border-radius: 0 0 var(--bootui-radius-lg) var(--bootui-radius-lg);
  overflow-wrap: anywhere;
}
.build-tips-heading,
.build-tip summary,
.build-tip-label {
  display: flex;
  align-items: center;
  gap: 0.5rem;
}
.build-tips-heading {
  flex-wrap: wrap;
  margin-bottom: 0.5rem;
}
.build-tips-heading p {
  margin-inline-start: auto;
}
.build-tips-count {
  padding: 0.125rem 0.5rem;
  border-radius: var(--bootui-radius-sm);
  background: var(--bootui-nav-hover-bg);
  color: var(--bootui-nav-hover-color);
  font-size: 0.85rem;
  font-weight: 700;
}
.build-tips-heading i,
.build-tip summary > i:first-child {
  font-size: 1.15rem;
  color: var(--bootui-green-dark);
}
.build-tip + .build-tip {
  border-top: 1px solid var(--bootui-border-alt);
}
.build-tip summary {
  list-style: none;
  min-height: 3.25rem;
  padding-block: 0.75rem;
  gap: 0.75rem;
  cursor: pointer;
  border-radius: var(--bootui-radius-xs);
}
.build-tip summary::-webkit-details-marker {
  display: none;
}
.build-tip-label {
  flex-wrap: wrap;
  align-items: baseline;
  gap: 0.125rem 1rem;
}
.build-tip summary:hover,
.build-tip[open] summary {
  color: var(--bootui-nav-hover-color);
}
.build-tip .bi-chevron-right {
  margin-inline-start: auto;
  color: var(--bootui-text-muted);
  font-size: 0.85rem;
}
.build-tip[open] .bi-chevron-right {
  transform: rotate(90deg);
}
.build-tip-body {
  padding: 0.5rem 0 1.25rem 1.9rem;
}
.build-tip-body p {
  max-width: 75ch;
}
@media (prefers-reduced-motion: no-preference) {
  .build-tip .bi-chevron-right {
    transition: transform 160ms ease-out;
  }
}
@container (max-width: 40rem) {
  .build-tips-heading p {
    flex-basis: 100%;
  }
  .build-tip-label {
    display: grid;
  }
  .build-tip-body {
    padding-inline-start: 0;
  }
}
summary:focus-visible {
  outline: 2px solid var(--bootui-blue);
  outline-offset: 2px;
}
</style>
