<script setup>
import {computed, inject, ref} from 'vue'
import {formatNumber} from '../../utils/format.js'
import {panelDisabledReason} from '../../utils/panelNavigation.js'
import {isMachineColumn} from '../../utils/runtimeInsights.js'
import AiExportPreview from './AiExportPreview.vue'
import InsightText from './InsightText.vue'

// The open observation of Runtime Insights: its sentence, what to check, exemplar requests, evidence, and limits. The
// panel owns the state and provides it; its sentence names the region that holds this body.
const ctx = inject('runtimeInsights')
const panels = inject('panels', ref(null))
const codePathsPanel = computed(() => panels.value?.panels?.find((panel) => panel.id === 'code-paths'))
const codePathsUnavailableReason = computed(() => {
  if (!Array.isArray(panels.value?.panels)) return 'Code Paths availability is not known yet.'
  const panel = codePathsPanel.value
  if (!panel) return 'Code Paths is not available in this runtime.'
  if (panel.enabled === false) return panelDisabledReason(panel)
  if (panel.available === false) return panel.unavailableReason || 'Code Paths is unavailable in this runtime.'
  return null
})
const agentTip = computed(() =>
  codePathsUnavailableReason.value?.startsWith("Requires the BootUI agent's code-paths sensor")
)
const agentSetupAvailable = computed(() => {
  const panel = panels.value?.panels?.find((panel) => panel.id === 'java-agent')
  return !!panel && panel.enabled !== false && panel.available !== false
})

const ACCESS_OBSERVATION_KINDS = new Set(['anonymous-data-reach', 'anonymous-success-on-restricted-route'])
const isAccessObservation = computed(() => ACCESS_OBSERVATION_KINDS.has(ctx.selected?.kind))
const pentestingPanel = computed(() => panels.value?.panels?.find((panel) => panel.id === 'pentesting'))
const pentestingUnavailableReason = computed(() => {
  if (!Array.isArray(panels.value?.panels)) return 'Pentesting availability is not known yet.'
  const panel = pentestingPanel.value
  if (!panel) return 'Pentesting is not available in this runtime.'
  if (panel.enabled === false) return panelDisabledReason(panel)
  if (panel.available === false) return panel.unavailableReason || 'Pentesting is unavailable in this runtime.'
  return null
})

function exemplarQuery(requestId) {
  const q = {request: requestId}
  if (ctx.selected?.id) q.fromInsight = ctx.selected.id
  if (ctx.query?.trim()) q.fromQuery = ctx.query.trim()
  if (ctx.theme) q.fromTheme = ctx.theme
  if (ctx.groupBy === 'subject') q.fromGroupBy = 'subject'
  return q
}

function exemplarMeta(requestId) {
  return typeof ctx.exemplarSummary === 'function' ? ctx.exemplarSummary(requestId) : ''
}
</script>

<template>
  <AiExportPreview
    v-if="ctx.aiExport"
    class="mb-3"
    heading="Copy observation for AI"
    :markdown="ctx.aiExport.markdown"
    :omissions="ctx.aiExport.omissions"
    @close="ctx.aiExport = null"
  />
  <div class="row g-3 align-items-start insight-cockpit">
    <div class="col-lg-5 insight-cockpit__narrative">
      <div class="insight-sentence-card mb-3">
        <div class="d-flex flex-wrap justify-content-between align-items-start gap-2">
          <p id="insight-sentence" class="insight-sentence mb-2"><InsightText :text="ctx.selected.sentence" /></p>
          <button
            v-if="!ctx.aiExport"
            type="button"
            class="btn btn-sm btn-outline-secondary text-nowrap insight-copy-ai"
            :disabled="!ctx.detail || ctx.detail.observation?.id !== ctx.selected.id || ctx.detailStale"
            @click="ctx.openAiExport"
          >
            <i class="bi bi-robot me-1" aria-hidden="true"></i>Copy for AI
          </button>
        </div>
        <p class="small text-muted mb-0">
          <template v-if="ctx.selected.eligible > 0">
            {{ formatNumber(ctx.selected.affected) }} of {{ formatNumber(ctx.selected.eligible) }} requests · linked by
            {{ ctx.tierLabel(ctx.selected.minimumTier) }} ·
          </template>
          {{ ctx.statusLabel(ctx.selected.status) }}
        </p>
      </div>

      <h3 class="h6">What to check</h3>
      <ol class="small mb-3 insight-checks">
        <li v-for="check in ctx.selected.whatToCheck" :key="check"><InsightText :text="check" /></li>
      </ol>

      <section
        v-if="ctx.selected.kind === 'route-time-breakdown'"
        class="mb-3 insight-performance-deep-dives"
        aria-labelledby="insight-performance-deep-dives-heading"
      >
        <h3 id="insight-performance-deep-dives-heading" class="h6">Performance deep dives</h3>
        <ul class="list-unstyled small mb-0">
          <li class="mb-3">
            <button
              type="button"
              class="btn btn-outline-secondary btn-sm"
              @click="ctx.showTab('profile', 'insights-tab-profile')"
            >
              <i class="bi bi-cpu me-1" aria-hidden="true"></i>
              Open the JFR profile tab
            </button>
            <p class="text-muted mt-1 mb-0">
              Inspect CPU and allocation samples. Opens the tab only; recording starts only when you choose Profile
              resources.
            </p>
          </li>
          <li>
            <template v-if="codePathsUnavailableReason">
              <p v-if="agentTip" class="mb-1 insight-agent-tip">
                Tip: Use the Java agent's code-paths sensor for method-level timing and deeper route insights.
              </p>
              <p class="text-muted mb-0">Code Paths unavailable: {{ codePathsUnavailableReason }}</p>
              <router-link
                v-if="agentTip && agentSetupAvailable"
                to="/java-agent"
                class="btn btn-outline-secondary btn-sm mt-1"
              >
                Set up the Java agent
              </router-link>
            </template>
            <template v-else-if="ctx.selected.subject">
              <router-link
                :to="{path: '/code-paths', query: {route: ctx.selected.subject}}"
                class="btn btn-outline-secondary btn-sm bootui-break-anywhere"
              >
                <i class="bi bi-diagram-3 me-1" aria-hidden="true"></i>
                Open <code>{{ ctx.selected.subject }}</code> in Code Paths
              </router-link>
              <p class="text-muted mt-1 mb-0">
                See this route's retained method timings and calls, not an exact request replay. If no tree was
                retained, Code Paths has no route evidence to show.
              </p>
            </template>
            <p v-else class="text-muted mb-0">This observation has no known route for the Code Paths view.</p>
          </li>
        </ul>
      </section>

      <section
        v-if="isAccessObservation"
        class="mb-3 insight-authz-deep-dives"
        aria-labelledby="insight-authz-deep-dives-heading"
      >
        <h3 id="insight-authz-deep-dives-heading" class="h6">Authorization deep dive</h3>
        <template v-if="pentestingUnavailableReason">
          <p class="small text-muted mb-0">Pentesting unavailable: {{ pentestingUnavailableReason }}</p>
        </template>
        <template v-else-if="ctx.selected.subject">
          <router-link
            :to="{path: '/pentesting', query: {tab: 'matrix', route: ctx.selected.subject}}"
            class="btn btn-outline-secondary btn-sm bootui-break-anywhere"
          >
            <i class="bi bi-shield-lock me-1" aria-hidden="true"></i>
            Open <code>{{ ctx.selected.subject }}</code> in Authorization Matrix
          </router-link>
          <p class="small text-muted mt-1 mb-0">
            Opens the Authorization Matrix tab passively without sending probes; persona replay runs only when you start
            a check and covers safe GET routes.
          </p>
        </template>
        <p v-else class="small text-muted mb-0">
          This observation has no known route for the Authorization Matrix view.
        </p>
      </section>

      <template v-if="ctx.selected.exemplarRequestIds.length">
        <h3 class="h6">Open a request</h3>
        <ul class="list-inline small mb-3">
          <li v-for="requestId in ctx.selected.exemplarRequestIds" :key="requestId" class="list-inline-item">
            <router-link
              :to="{path: '/activity', query: exemplarQuery(requestId)}"
              class="btn btn-outline-secondary btn-sm"
            >
              <i class="bi bi-activity me-1" aria-hidden="true"></i>
              <code>{{ requestId }}</code>
              <span v-if="exemplarMeta(requestId)" class="insight-exemplar-meta ms-1"
                >· {{ exemplarMeta(requestId) }}</span
              >
            </router-link>
          </li>
        </ul>
      </template>
    </div>

    <div class="col-lg-7 insight-cockpit__evidence">
      <div class="insight-evidence-card">
        <h3 class="h6">Evidence</h3>
        <div v-if="ctx.detailStale" class="alert alert-warning small py-2 insight-evidence-stale" role="alert">
          <span class="d-block">{{ ctx.detailError }}</span>
          The evidence below is from an earlier refresh and may not match the sentence and counts above. Copy for AI is
          off until it refreshes.
        </div>
        <div v-if="ctx.detailLoading" class="small text-muted mb-3" role="status">Loading evidence…</div>
        <div v-else-if="ctx.detailError && !ctx.detailStale" class="alert alert-warning small py-2">
          {{ ctx.detailError }}
        </div>
        <div v-else-if="ctx.detail && !ctx.detail.available" class="small text-muted mb-3">
          {{ ctx.detail.unavailableReason }}
        </div>
        <template v-else-if="ctx.detail">
          <p v-if="ctx.detail.columns.length > 3" class="small text-muted d-sm-none mb-1">
            Scroll sideways to see all evidence columns.
          </p>
          <div
            class="table-responsive mb-2"
            role="region"
            aria-label="Recorded evidence"
            :tabindex="ctx.detail.columns.length > 3 ? 0 : null"
          >
            <table
              class="table table-sm align-middle insight-evidence mb-0"
              :class="{'insight-evidence-shares': ctx.shares, 'insight-evidence-wide': ctx.detail.columns.length > 3}"
            >
              <thead>
                <tr>
                  <th
                    v-for="(column, index) in ctx.detail.columns"
                    :key="column"
                    scope="col"
                    :class="{'insight-number': ctx.numeric.has(index)}"
                  >
                    {{ column }}
                  </th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="(row, index) in ctx.detail.rows"
                  :key="index"
                  :class="{'insight-evidence-top': ctx.shares && ctx.shares.top === index}"
                >
                  <td
                    v-for="(cell, column) in row.cells"
                    :key="column"
                    :class="{
                      'insight-share-cell': ctx.shares && ctx.shares.column === column,
                      'insight-number': ctx.numeric.has(column)
                    }"
                  >
                    <span
                      v-if="ctx.shares && ctx.shares.column === column && ctx.shares.shares[index] != null"
                      class="insight-share"
                    >
                      <span class="insight-share-track" aria-hidden="true">
                        <span
                          class="insight-share-bar"
                          :class="{'insight-share-bar-top': ctx.shares.top === index}"
                          :style="{width: `${ctx.shares.shares[index]}%`}"
                        ></span>
                      </span>
                      <span class="insight-share-value">{{ cell }}</span>
                    </span>
                    <code v-else-if="isMachineColumn(ctx.detail.columns[column])" class="bootui-break-anywhere">{{
                      cell
                    }}</code>
                    <InsightText v-else :text="cell" />
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <p v-if="ctx.detail.truncated > 0" class="small text-muted mb-3">
            {{ formatNumber(ctx.detail.truncated) }} more rows not shown.
          </p>
        </template>

        <template v-if="ctx.selected.limitations.length">
          <h3 class="h6 mt-2">Limits</h3>
          <ul class="small text-muted mb-0">
            <li v-for="limitation in ctx.selected.limitations" :key="limitation">
              <InsightText :text="limitation" />
            </li>
          </ul>
        </template>
      </div>
    </div>
  </div>
</template>

<style scoped>
.insight-sentence-card {
  background: var(--bootui-surface-alt);
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-md);
  padding: 0.75rem 0.9rem;
}

.insight-evidence-card {
  background: var(--bootui-surface-alt);
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-md);
  padding: 0.75rem 0.9rem;
}

.insight-sentence {
  flex: 1 1 16rem;
  font-size: 1rem;
  font-weight: 400;
  max-width: 75ch;
}

.insight-evidence-wide {
  min-width: 640px;
}

.insight-share-cell {
  min-width: 11rem;
  width: 40%;
}

.insight-share {
  display: flex;
  align-items: center;
  gap: 0.6rem;
}

.insight-share-track {
  position: relative;
  flex: 1 1 auto;
  height: 0.6rem;
  background: var(--bs-secondary-bg);
  border-radius: var(--bootui-radius-xs);
  overflow: hidden;
}

.insight-share-bar {
  position: absolute;
  inset: 0 auto 0 0;
  min-width: 2px;
  background: var(--bootui-text-muted);
  border-radius: var(--bootui-radius-xs);
}

.insight-share-bar-top {
  background: var(--bootui-green-dark);
}

.insight-share-value {
  flex: 0 0 3.25rem;
  text-align: end;
  font-variant-numeric: tabular-nums;
}

.insight-evidence-shares td:first-child {
  white-space: nowrap;
}

@media (max-width: 575.98px) {
  .insight-evidence-shares td:first-child {
    white-space: normal;
  }

  .insight-share-cell {
    min-width: 7rem;
  }

  .insight-share-value {
    flex-basis: 2.75rem;
  }
}

.insight-number {
  text-align: end;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.insight-evidence-top td:first-child,
.insight-evidence-top .insight-share-value {
  font-weight: 700;
}

.insight-checks {
  max-width: 75ch;
  padding-left: 1.25rem;
}

.insight-unlisted-reason {
  color: var(--bs-secondary-color);
  font-style: italic;
}
</style>
