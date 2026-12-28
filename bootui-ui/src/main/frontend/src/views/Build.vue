<script setup>
import {computed, inject, nextTick, ref, useId, watch} from 'vue'
import {getJson} from '../api.js'
import {compareGoals, comparisonGroups, comparisonIssue, goalKey, hasRecordingLimit} from '../utils/buildComparison.js'
import {formatBytes, formatClockTime, formatMillis} from '../utils/format.js'
import {describeLoadError} from '../utils/loadError.js'
import {buildAdvisorTitle, createPanelLookup, isPanelEnabled} from '../utils/panelNavigation.js'
import {panelProps, usePanelState} from '../utils/panelState.js'
import {useAutoRefresh} from '../utils/useAutoRefresh.js'
import BuildSnippet from './components/BuildSnippet.vue'
import BuildWorkspace from './components/BuildWorkspace.vue'
import PanelHeader from './components/PanelHeader.vue'
import PanelSkeleton from './components/PanelSkeleton.vue'
import PanelTabs from './components/PanelTabs.vue'

const props = defineProps(panelProps)
const {manifestAvailable} = usePanelState(props)
const manifest = inject('panels', ref(null))
const advisor = computed(() => createPanelLookup(manifest.value).get('build-advisor'))
const report = ref(null)
const recordCommand = computed(() => `bootui maven observe -- ${report.value?.workspace?.command ?? './mvnw'} verify`)
const error = ref(null)
const lastFetched = ref(null)
const builds = computed(() => report.value?.builds ?? [])
const running = computed(() => builds.value.some((build) => build.status === 'RUNNING'))
const selectedId = ref(null)
const baselineId = ref(null)
const baselineSelect = ref(null)
const selected = computed(() => builds.value.find((build) => build.id === selectedId.value) ?? builds.value[0])
const selectedRunning = computed(() => selected.value?.status === 'RUNNING')
const limitations = computed(() => {
  const build = selected.value
  if (!selectedRunning.value) return build.limitations
  return build.limitations.filter((note) => !note.startsWith('No cache decisions were reported.'))
})
const parallelism = computed(() => selected.value?.parallelism)
const groups = computed(() => comparisonGroups(builds.value))
const shortcuts = computed(() =>
  groups.value.filter(([current, previous]) => selected.value !== current || baseline.value !== previous)
)
const candidates = computed(() => {
  const group = groups.value.find((runs) => runs.includes(selected.value))
  return group?.filter((build) => build !== selected.value) ?? []
})
const baseline = computed(() => {
  if (baselineId.value === '') return null
  return (
    candidates.value.find((build) => build.id === baselineId.value) ??
    candidates.value.find((build) => build.startedAt < selected.value.startedAt)
  )
})
const comparisonId = computed({
  get: () => baseline.value?.id ?? '',
  set: (id) => (baselineId.value = id)
})
const comparisonHint = computed(
  () =>
    comparisonIssue(selected.value) ?? 'No match for these goals and modules. Record the same command again to compare.'
)
const goalComparison = computed(() => (baseline.value ? compareGoals(selected.value, baseline.value) : null))
const largestChange = computed(() => goalComparison.value?.ranked[0])
function downloadStats(build) {
  if (build.downloadSummary) return build.downloadSummary
  const capped = build.limitations.some((note) => note.endsWith('dependency downloads are shown.'))
  const failed = build.downloads.filter(({status}) => status === 'FAILED').length
  return {capped, failed, attempts: build.downloads.length}
}

function downloadLabel(build) {
  const {capped, attempts, failed, rateLimited} = downloadStats(build)
  const total = build.downloads.reduce((sum, item) => sum + item.durationMs, 0)
  const timing =
    attempts > build.downloads.length ? `${duration(total)} for first ${build.downloads.length}` : duration(total)
  const details = [timing]
  if (failed) details.push(`${failed} failed`)
  if (rateLimited) details.push(`${rateLimited} rate limited`)
  return `${attempts}${capped ? '+' : ''} (${details.join(', ')})`
}

function downloadFailure(reason) {
  if (reason === 'HTTP_429') return 'Rate limited (HTTP 429)'
  if (reason === 'NOT_FOUND') return 'Artifact not found'
  return 'Cause unknown'
}

const differences = computed(() => {
  const before = baseline.value
  const after = selected.value
  if (!before) return []
  const notes = []
  if (before.mavenVersion !== after.mavenVersion)
    notes.push(`Maven ${before.mavenVersion || 'unknown'} → ${after.mavenVersion || 'unknown'}`)
  if (before.javaVersion !== after.javaVersion)
    notes.push(`Java ${before.javaVersion || 'unknown'} → ${after.javaVersion || 'unknown'}`)
  if (before.tests?.run !== after.tests?.run)
    notes.push(`Tests ${before.tests?.run ?? 'unknown'} → ${after.tests?.run ?? 'unknown'}`)
  if (before.tests && after.tests && before.tests.skipped !== after.tests.skipped)
    notes.push(`Skipped tests ${before.tests.skipped} → ${after.tests.skipped}`)
  const previousDownloads = downloadLabel(before)
  const currentDownloads = downloadLabel(after)
  if (previousDownloads !== currentDownloads)
    notes.push(`Recorded downloads ${previousDownloads} → ${currentDownloads}. Transfers can overlap.`)
  if (hasRecordingLimit(before) || hasRecordingLimit(after))
    notes.push('Some test, cache or download data may be incomplete.')
  return notes
})
const differentWork = computed(() => goalComparison.value.work.length > 0 || differences.value.length > 0)
const previousModules = computed(() => new Map(baseline.value?.modules.map((item) => [item.name, item])))

function timelineItem(item) {
  if (!selectedRunning.value || item.status !== 'RUNNING') return item
  return {...item, durationMs: Math.max(0, selected.value.durationMs - item.startMs)}
}

const modules = computed(() => selected.value.modules.map(timelineItem).sort((a, b) => a.startMs - b.startMs))
const timedExecutions = computed(() => selected.value.executions.map(timelineItem))
const goals = computed(() => [...timedExecutions.value].sort((a, b) => b.durationMs - a.durationMs))
const timelineId = useId()
const expanded = ref(new Set())
const moduleGroups = computed(() => {
  const byModule = new Map()
  for (const goal of timedExecutions.value) {
    if (!byModule.has(goal.module)) byModule.set(goal.module, [])
    byModule.get(goal.module).push(goal)
  }
  return modules.value.map((module, index) => ({
    module,
    id: `${timelineId}-goals-${index}`,
    goals: (byModule.get(module.name) ?? []).sort((a, b) => a.startMs - b.startMs)
  }))
})
const expandable = computed(() => moduleGroups.value.filter((group) => group.goals.length))
const allExpanded = computed(() => expandable.value.every(({module}) => expanded.value.has(module.name)))
watch(
  () => selected.value?.id,
  () => {
    expanded.value.clear()
    baselineId.value = null
  }
)

function toggleModule(name) {
  if (expanded.value.has(name)) expanded.value.delete(name)
  else expanded.value.add(name)
}

function toggleAll() {
  expanded.value = new Set(allExpanded.value ? [] : expandable.value.map(({module}) => module.name))
}

const downloads = computed(() => [...selected.value.downloads].sort((a, b) => b.durationMs - a.durationMs))
const downloadSummary = computed(() => downloadStats(selected.value))
const downloadFailureSummary = computed(() => {
  const {capped, attempts, failed, rateLimited} = downloadSummary.value
  const message =
    attempts === 1
      ? 'The only recorded download attempt failed.'
      : `${failed} of ${capped ? 'the first ' : ''}${attempts} recorded download attempts failed.`
  return rateLimited ? `${message} Rate limited (HTTP 429): ${rateLimited}.` : message
})
const failedGoals = computed(() => goals.value.filter((item) => item.status === 'FAILED'))
const timelineMs = computed(() =>
  [...modules.value, ...timedExecutions.value].reduce(
    (max, item) => Math.max(max, item.startMs + item.durationMs),
    Math.max(1, selected.value.durationMs)
  )
)
const tab = ref('modules')
const timelineGroups = computed(() =>
  tab.value === 'modules' ? moduleGroups.value : [{module: null, id: `${timelineId}-ranked`, goals: goals.value}]
)
const tabs = [
  {id: 'modules', label: 'Module timeline'},
  {id: 'goals', label: 'Slowest goals'},
  {id: 'cache', label: 'Build cache'},
  {id: 'downloads', label: 'Downloads'}
]

async function loadHistory() {
  try {
    report.value = await getJson('api/build')
    lastFetched.value = Date.now()
    error.value = null
    if (!builds.value.slice(1).some((build) => build.id === selectedId.value)) selectedId.value = null
    if (baselineId.value && !candidates.value.some((build) => build.id === baselineId.value)) baselineId.value = null
  } catch (e) {
    error.value = describeLoadError(e, 'Unable to load build history')
  }
}

const {initialLoading, loading, refresh, autoRefresh} = useAutoRefresh(loadHistory, {
  enabled: manifestAvailable,
  defaultEnabled: false
})
watch(running, (value) => (autoRefresh.value = value))

function duration(ms) {
  if (!Number.isFinite(ms) || ms < 0) return '—'
  return ms < 1000 ? `${formatMillis(ms)} ms` : `${(ms / 1000).toLocaleString()} s`
}

function runTime(run) {
  const date = new Date(run.startedAt).toLocaleDateString(undefined, {month: 'short', day: 'numeric'})
  return `${date}, ${formatClockTime(run.startedAt)}`
}

function runLabel(run) {
  return `${run.goals.join(' ') || 'Maven'} · ${workerLabel(run)} · ${runTime(run)} · ${run.status} · ${duration(run.durationMs)}`
}

function workerLabel(run) {
  const count = run.requestedWorkers
  return count == null ? 'Workers unknown' : `${count} ${count === 1 ? 'worker' : 'workers'}`
}

function shortcutLabel(build) {
  const count = build.modules.length
  if (count === 1) return build.modules[0].name
  const ambiguous = groups.value.some(
    ([other]) => other !== build && other.modules.length === count && other.goals.join(' ') === build.goals.join(' ')
  )
  return ambiguous ? `${count} modules · ${runTime(build)}` : `${count} modules`
}

async function compareRecent(group) {
  selectedId.value = group[0] === builds.value[0] ? null : group[0].id
  tab.value = 'modules'
  await nextTick()
  baselineId.value = group[1].id
  baselineSelect.value?.focus()
}

function changeText(delta, elapsedOnly = false) {
  if (delta === 0) return 'Unchanged'
  const direction = elapsedOnly ? (delta < 0 ? 'shorter' : 'longer') : delta < 0 ? 'faster' : 'slower'
  return `${duration(Math.abs(delta))} ${direction}`
}

function workLabel(value) {
  if (typeof value === 'string') return value
  if (!value) return 'not recorded'
  if (!value.count) return value.skipped === 1 ? 'skipped' : `${value.skipped} skipped`
  const skipped = value.skipped ? `, ${value.skipped} skipped` : ''
  return `${value.count} ${value.count === 1 ? 'run' : 'runs'}${skipped} (${duration(value.durationMs)})`
}

function workChange({label, before, after}) {
  return `${label}: ${workLabel(before)} → ${workLabel(after)}`
}

function moduleChange(item) {
  const previous = previousModules.value.get(item.name)
  if (previous?.status !== 'SUCCESS' || item.status !== 'SUCCESS') return '—'
  return changeText(item.durationMs - previous.durationMs, differentWork.value)
}

function goalChange(goal) {
  const change = goalComparison.value?.changes.get(goalKey(goal))
  if (!change || change.before.count !== 1 || change.after.count !== 1) return '—'
  return changeText(change.delta)
}

function percentChange(current, reference) {
  if (!reference || current === reference) return ''
  const percent = Math.abs(current - reference) / reference
  const amount =
    percent < 0.001 ? '<0.1%' : percent.toLocaleString(undefined, {style: 'percent', maximumFractionDigits: 1})
  return `${amount} ${current < reference ? 'less' : 'more'} time`
}

function statusClass(status) {
  return (
    {
      SUCCESS: 'text-bg-success',
      FAILED: 'text-bg-danger',
      INTERRUPTED: 'text-bg-warning',
      RUNNING: 'text-bg-info'
    }[status] ?? 'text-bg-secondary'
  )
}

function intervalStyle(item) {
  const scale = timelineMs.value
  return {left: `${(100 * item.startMs) / scale}%`, width: `${(100 * item.durationMs) / scale}%`}
}
</script>

<template>
  <div class="build">
    <PanelHeader
      title="Maven Dashboard"
      icon="bi-hammer"
      subtitle="Compare local Maven runs and trace time spent in modules, goals and downloads."
      :loading="loading"
      :error="error"
      :last-fetched="lastFetched"
      :refreshable="manifestAvailable"
      :auto-refresh="running ? autoRefresh : null"
      @update:auto-refresh="autoRefresh = $event"
      @refresh="refresh"
    >
      <template #actions>
        <RouterLink v-if="isPanelEnabled(advisor)" class="btn btn-sm btn-outline-secondary" to="/build-advisor">
          Open {{ buildAdvisorTitle(advisor) }}
        </RouterLink>
      </template>
    </PanelHeader>

    <BuildWorkspace v-if="!manifestAvailable && props.panel?.enabled !== false" history />
    <BuildWorkspace v-else-if="report?.workspace" :workspace="report.workspace" history />
    <PanelSkeleton v-if="manifestAvailable && initialLoading" />
    <p v-if="error && report" class="text-muted">Showing the last build history loaded successfully.</p>
    <p v-if="error && !report" class="text-muted">
      Check that the app is running and the project is still mounted, then refresh.
    </p>
    <section v-if="report?.available === false" class="card card-body">
      <h3>Build history unavailable</h3>
      <p>{{ report.message }}</p>
      <p v-if="report.workspace" class="mb-0">
        Check that the application can read the checkout and the <code>builds</code> folder under
        <code>BOOTUI_HOME</code> (default <code>~/.bootui</code>). Use regular directories, not symbolic links. Refresh
        after correcting permissions or restart after changing the environment.
      </p>
    </section>
    <p v-else-if="report?.message" class="small text-muted">{{ report.message }}</p>
    <section v-if="selected" class="card">
      <div class="card-body">
        <div class="row g-3">
          <div class="col-md-6">
            <label for="build-run" class="form-label fw-semibold">Build history</label>
            <select id="build-run" v-model="selectedId" class="form-select">
              <option :value="null">Latest · {{ runLabel(builds[0]) }}</option>
              <option v-for="build in builds.slice(1)" :key="build.id" :value="build.id">
                {{ runLabel(build) }}
              </option>
            </select>
          </div>
          <div v-if="candidates.length" class="col-md-6">
            <label for="build-baseline" class="form-label fw-semibold">Compare with</label>
            <select
              id="build-baseline"
              ref="baselineSelect"
              v-model="comparisonId"
              class="form-select"
              aria-describedby="build-comparison-help"
            >
              <option value="">No comparison</option>
              <option v-for="build in candidates" :key="build.id" :value="build.id">
                {{ workerLabel(build) }} · {{ runTime(build) }} · {{ duration(build.durationMs) }}
              </option>
            </select>
            <div id="build-comparison-help" class="form-text">
              Successful runs with the same recorded goals and modules.
            </div>
          </div>
          <div v-else class="col-md-6">
            <div class="form-label fw-semibold">Compare recent builds</div>
            <p class="form-text mb-0">{{ comparisonHint }}</p>
            <p v-if="!groups.length" class="form-text mb-0">
              Run <code>{{ recordCommand }}</code> twice from the same trusted project directory, then refresh.
            </p>
          </div>
        </div>
        <div v-if="shortcuts.length" class="comparison-shortcuts d-flex flex-wrap gap-2 mt-2">
          <button
            v-for="group in shortcuts"
            :key="group[0].id"
            type="button"
            class="btn btn-sm btn-outline-secondary"
            @click="compareRecent(group)"
          >
            Compare last two <code class="text-reset mx-1">{{ group[0].goals.join(' ') }}</code> ·
            {{ shortcutLabel(group[0]) }}
          </button>
        </div>
        <h3 class="d-flex flex-wrap gap-2 align-items-center mt-4">
          <span class="font-monospace">{{ selected.goals.join(' ') || 'Maven build' }}</span>
          <span class="badge" :class="statusClass(selected.status)">{{ selected.status }}</span>
          <span>{{ duration(selected.durationMs) }}</span>
        </h3>
        <section v-if="baseline" class="comparison mb-3" aria-label="Build comparison">
          <p class="mb-1" role="status">
            <strong v-if="selected.durationMs === baseline.durationMs">Same duration as</strong>
            <strong v-else>{{ changeText(selected.durationMs - baseline.durationMs, differentWork) }} than</strong>
            the reference build ({{ duration(baseline.durationMs) }})<template
              v-if="baseline.durationMs && selected.durationMs !== baseline.durationMs"
            >
              · {{ percentChange(selected.durationMs, baseline.durationMs) }}</template
            >.
            <span v-if="baseline.requestedWorkers !== selected.requestedWorkers" class="small">
              Requested workers: {{ baseline.requestedWorkers ?? 'unknown' }} →
              {{ selected.requestedWorkers ?? 'unknown' }}.
            </span>
          </p>
          <p v-if="differences.length" class="small mb-1">{{ differences.join(' · ') }}</p>
          <p v-if="goalComparison.work.length === 1" class="small mb-1">
            Recorded work differs: {{ workChange(goalComparison.work[0]) }}
          </p>
          <details
            v-else-if="goalComparison.work.length"
            :key="`work:${selected.id}:${baseline.id}`"
            class="small mb-1"
          >
            <summary>Recorded work differs ({{ goalComparison.work.length }} changes, reference → selected)</summary>
            <ul class="mb-1">
              <li v-for="item in goalComparison.work" :key="item.label">{{ workChange(item) }}</li>
            </ul>
          </details>
          <details v-if="largestChange" :key="`${selected.id}:${baseline.id}`" class="small">
            <summary>
              {{ goalComparison.work.length ? 'Largest change among matching goals' : 'Largest goal change' }}:
              <code
                >{{ largestChange.after.goal.module }} / {{ largestChange.after.goal.plugin }}:{{
                  largestChange.after.goal.goal
                }}</code
              >
              <strong>{{ changeText(largestChange.delta) }}</strong>
            </summary>
            <p class="text-muted mt-2 mb-1">
              Reference → selected. Repeated goals are totaled per module. Parallel work can overlap.
            </p>
            <ul class="list-unstyled mb-0">
              <li
                v-for="{before, after, delta} in goalComparison.ranked"
                :key="goalKey(after.goal)"
                class="goal-difference py-2 border-top"
              >
                <code>{{ after.goal.module }} / {{ after.goal.plugin }}:{{ after.goal.goal }}</code>
                <span class="text-muted"
                  >{{ duration(before.durationMs)
                  }}<template v-if="before.count > 1"> ({{ before.count }} runs)</template> →
                  {{ duration(after.durationMs)
                  }}<template v-if="after.count > 1"> ({{ after.count }} runs)</template></span
                >
                <strong>{{ changeText(delta) }}</strong>
              </li>
            </ul>
          </details>
          <p v-else class="small mb-0">
            {{
              goalComparison.changes.size ? 'Matching goal times are unchanged.' : 'No matching goal timings recorded.'
            }}
          </p>
        </section>
        <p class="text-muted small mb-2">
          Maven <code>{{ selected.mavenVersion || 'unknown' }}</code> · Java
          <code>{{ selected.javaVersion || 'unknown' }}</code> · Requested workers
          <code>{{ selected.requestedWorkers ?? 'unknown' }}</code> · Run <code>{{ selected.id }}</code>
        </p>
        <p v-if="failedGoals.length" class="text-danger-emphasis">
          <strong class="me-1">Failed goals:</strong>
          <span class="font-monospace">{{
            failedGoals.map((goal) => `${goal.module} / ${goal.plugin}:${goal.goal}`).join(', ')
          }}</span>
        </p>
        <p class="small mb-2">
          <strong class="me-1">Tests:</strong>
          <template v-if="selected.tests">
            {{ selected.tests.run }} run, {{ selected.tests.failed }} failed, {{ selected.tests.errors }} errors,
            {{ selected.tests.skipped }} skipped.
          </template>
          <template v-else>No test results recorded.</template>
          A cache hit does not show that tests ran.
        </p>
        <ul v-if="limitations.length" class="small text-muted ps-3 mb-2">
          <li v-for="note in limitations" :key="note">{{ note }}</li>
        </ul>

        <PanelTabs
          class="my-3"
          :tabs="tabs"
          :selected="tab"
          label="Build details"
          id-prefix="build"
          @select="tab = $event"
        />
        <section
          v-for="entry in tabs"
          v-show="entry.id === tab"
          :id="`build-panel-${entry.id}`"
          :key="entry.id"
          role="tabpanel"
          tabindex="0"
          :aria-labelledby="`build-tab-${entry.id}`"
        >
          <template v-if="entry.id === tab">
            <template v-if="tab === 'modules' || tab === 'goals'">
              <section v-if="tab === 'modules' && parallelism" class="small mb-2" aria-label="Reactor parallelism">
                <p class="mb-1">
                  <strong
                    >Worker utilization:
                    {{ parallelism.utilizationPercent.toLocaleString(undefined, {maximumFractionDigits: 1}) }}%</strong
                  >
                  of {{ parallelism.workerCapacity }} available
                  {{ parallelism.workerCapacity === 1 ? 'slot' : 'slots' }} · Concurrent modules:
                  {{ parallelism.peakModules }} peak,
                  {{ parallelism.averageModules.toLocaleString(undefined, {maximumFractionDigits: 2}) }} average
                </p>
                <p class="mb-1">
                  <span v-if="parallelism.readyWhileFullMs"
                    >Independent work was ready while all slots were busy for
                    {{ duration(parallelism.readyWhileFullMs) }}.</span
                  >
                  {{ parallelism.guidance }}
                </p>
                <p class="text-muted mb-0">Measured from the first module start to the last finish, not CPU usage.</p>
              </section>
              <div v-if="tab === 'modules'" class="d-flex flex-wrap align-items-center gap-2 mb-2">
                <p class="small mb-0 me-auto">
                  <strong class="me-1">Critical path:</strong>
                  <span v-if="selected.criticalPath.length" class="font-monospace">{{
                    selected.criticalPath.join(' → ')
                  }}</span>
                  <span v-else>Not recorded.</span>
                </p>
                <button
                  v-if="expandable.length > 1"
                  type="button"
                  class="btn btn-sm btn-outline-secondary"
                  @click="toggleAll"
                >
                  {{ allExpanded ? 'Collapse all modules' : 'Expand all modules' }}
                </button>
              </div>
              <p v-if="!(tab === 'modules' ? modules : goals).length" class="small text-muted mb-0">
                No {{ tab === 'modules' ? 'module' : 'goal' }} timings recorded.
              </p>
              <div v-else class="table-responsive build-timings">
                <table class="table table-sm align-middle small mb-0">
                  <caption class="caption-top">
                    <template v-if="tab === 'modules' && expandable.length">Expand a module to see its goals.</template>
                    Times are relative to the build start.
                    <template v-if="selectedRunning">Running tasks show elapsed time at the last refresh.</template>
                  </caption>
                  <thead>
                    <tr>
                      <th scope="col">{{ tab === 'modules' ? 'Module' : 'Plugin goal' }}</th>
                      <th scope="col" class="timeline">
                        <span class="visually-hidden">Timeline</span>
                        <div class="ruler" aria-hidden="true">
                          <span>0 s</span>
                          <span>{{ duration(timelineMs / 2) }}</span>
                          <span>{{ duration(timelineMs) }}</span>
                        </div>
                      </th>
                      <th scope="col" class="text-end">Start</th>
                      <th scope="col" class="text-end">Duration</th>
                      <th v-if="baseline" scope="col" class="text-end">Change</th>
                      <th scope="col" class="text-end">Status</th>
                    </tr>
                  </thead>
                  <tbody v-if="tab === 'modules' && parallelism?.underfilledMs" class="unused-capacity">
                    <tr>
                      <th scope="row">
                        <details :key="selected.id">
                          <summary>
                            Unused worker capacity
                            <span
                              v-if="parallelism.underfilledCount > parallelism.underfilledPeriods.length"
                              class="fw-normal"
                            >
                              (longest {{ parallelism.underfilledPeriods.length }} of
                              {{ parallelism.underfilledCount }} periods)
                            </span>
                          </summary>
                          <ul class="mb-0 ps-3 fw-normal">
                            <li v-for="period in parallelism.underfilledPeriods" :key="period.startMs">
                              {{ duration(period.startMs) }} – {{ duration(period.startMs + period.durationMs) }}
                            </li>
                          </ul>
                        </details>
                      </th>
                      <td class="timeline">
                        <div class="track" aria-hidden="true">
                          <span
                            v-for="period in parallelism.underfilledPeriods"
                            :key="period.startMs"
                            :style="intervalStyle(period)"
                          ></span>
                        </div>
                      </td>
                      <td :colspan="baseline ? 4 : 3" class="text-end">
                        {{ duration(parallelism.underfilledMs) }} with spare slots
                      </td>
                    </tr>
                  </tbody>
                  <template v-for="{module, id, goals: executions} in timelineGroups" :key="module?.name ?? id">
                    <tbody v-if="module" class="module-row" :class="{'is-open': expanded.has(module.name)}">
                      <tr>
                        <th scope="row" class="fw-normal">
                          <button
                            v-if="executions.length"
                            type="button"
                            class="module-toggle"
                            :aria-expanded="expanded.has(module.name)"
                            :aria-controls="id"
                            @click="toggleModule(module.name)"
                          >
                            <i class="bi bi-chevron-right" aria-hidden="true"></i>
                            <span class="font-monospace fw-semibold">{{ module.name }}</span>
                            <span class="goal-count"
                              >{{ executions.length }} {{ executions.length === 1 ? 'goal' : 'goals' }}</span
                            >
                          </button>
                          <div v-else class="module-label">
                            <span class="font-monospace fw-semibold">{{ module.name }}</span>
                            <span class="goal-count">No goals recorded</span>
                          </div>
                          <div v-if="module.dependencies.length" class="module-dependencies text-muted">
                            Depends on <span class="font-monospace">{{ module.dependencies.join(', ') }}</span>
                          </div>
                        </th>
                        <td class="timeline">
                          <div class="track" aria-hidden="true">
                            <span
                              v-if="module.durationMs > 0"
                              :class="{'is-failed': module.status === 'FAILED'}"
                              :style="intervalStyle(module)"
                            ></span>
                          </div>
                        </td>
                        <td class="timing" data-label="Start">{{ duration(module.startMs) }}</td>
                        <td class="timing fw-semibold" data-label="Duration">{{ duration(module.durationMs) }}</td>
                        <td v-if="baseline" class="timing change">{{ moduleChange(module) }}</td>
                        <td class="state">
                          <span class="badge" :class="statusClass(module.status)">{{ module.status }}</span>
                        </td>
                      </tr>
                    </tbody>
                    <tbody
                      v-if="executions.length"
                      v-show="!module || expanded.has(module.name)"
                      :id="id"
                      :class="{'module-goals': module}"
                      :aria-label="module ? `Goals for ${module.name}` : undefined"
                    >
                      <template v-if="!module || expanded.has(module.name)">
                        <tr v-for="(goal, index) in executions" :key="index">
                          <th scope="row" class="fw-normal">
                            <code class="goal-name"
                              ><span>{{ goal.plugin }}:</span>{{ goal.goal }}</code
                            >
                            <div v-if="!module" class="font-monospace text-muted">{{ goal.module }}</div>
                          </th>
                          <td class="timeline">
                            <div class="track" aria-hidden="true">
                              <span
                                v-if="module && module.durationMs > 0"
                                class="module-window"
                                :style="intervalStyle(module)"
                              ></span>
                              <span
                                v-if="goal.durationMs > 0"
                                class="goal-bar"
                                :class="{'is-failed': goal.status === 'FAILED'}"
                                :style="intervalStyle(goal)"
                              ></span>
                            </div>
                          </td>
                          <td class="timing" data-label="Start">{{ duration(goal.startMs) }}</td>
                          <td class="timing fw-semibold" data-label="Duration">{{ duration(goal.durationMs) }}</td>
                          <td v-if="baseline" class="timing change">{{ goalChange(goal) }}</td>
                          <td class="state">
                            <span class="badge" :class="statusClass(goal.status)">{{ goal.status }}</span>
                          </td>
                        </tr>
                      </template>
                    </tbody>
                  </template>
                </table>
              </div>
            </template>
            <template v-else-if="tab === 'cache'">
              <p v-if="!selected.cache.length" class="small text-muted mb-0">
                <template v-if="selectedRunning">
                  <strong>No cache results yet.</strong> Maven may report hits and misses only when the build finishes.
                  <template v-if="!autoRefresh">Auto-refresh is off. Refresh this panel to check again.</template>
                </template>
                <template v-else-if="selected.status === 'INTERRUPTED'">
                  No cache results recorded. The build may have stopped before Maven wrote its final cache report.
                </template>
                <template v-else>Cache outcome unknown. No cache events recorded.</template>
              </p>
              <div v-else class="table-responsive">
                <table class="table table-sm small mb-0">
                  <caption class="caption-top">
                    <template v-if="selectedRunning">More cache results may appear when the build finishes.</template>
                    <template v-else-if="selected.status === 'INTERRUPTED'">
                      The recording stopped early. Cache results may be incomplete.
                    </template>
                    <template v-else>Only reported cache outcomes are shown.</template>
                  </caption>
                  <thead>
                    <tr>
                      <th scope="col">Module</th>
                      <th scope="col">Outcome</th>
                      <th scope="col">Reason</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="(event, index) in selected.cache" :key="index">
                      <th scope="row">
                        <code>{{ event.module }}</code>
                      </th>
                      <td class="font-monospace">{{ event.status || 'UNKNOWN' }}</td>
                      <td class="font-monospace">{{ event.reason || 'Not reported' }}</td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </template>
            <template v-else>
              <p v-if="!downloads.length" class="small text-muted mb-0">
                No downloads recorded.
                <template v-if="selected.status === 'FAILED' && !selected.mavenVersion">
                  Check Maven’s startup output. The build may have stopped before recording began.
                </template>
              </p>
              <p v-if="downloadSummary.mirrored" class="small mb-2">
                <template v-if="downloadSummary.attempts === 1"
                  >Maven mirror observed on the recorded download attempt.</template
                >
                <template v-else>
                  Maven mirror observed on {{ downloadSummary.mirrored }} of {{ downloadSummary.attempts }} recorded
                  download attempts.
                </template>
              </p>
              <details v-if="downloadSummary.failed" :key="selected.id" class="small mb-2">
                <summary>{{ downloadFailureSummary }}</summary>
                <p class="mt-2 mb-0">
                  Maven can try another repository and still finish successfully.
                  <template v-if="downloadSummary.rateLimited">
                    Reduce repeated downloads. Check whether CI restores the dependency cache or uses a caching
                    repository manager.
                  </template>
                  <template v-else>Check Maven’s output for details.</template>
                </p>
              </details>
              <div v-if="downloads.length" class="table-responsive">
                <table class="table table-sm small mb-0">
                  <caption class="caption-top">
                    Downloads by duration, longest first
                  </caption>
                  <thead>
                    <tr>
                      <th scope="col">Artifact</th>
                      <th scope="col">Maven mirror</th>
                      <th scope="col">Size</th>
                      <th scope="col">Duration</th>
                      <th scope="col">Status</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="(event, index) in downloads" :key="index">
                      <th scope="row">
                        <code>{{ event.artifact }}</code>
                      </th>
                      <td>
                        {{
                          event.mirrorObserved == null ? 'Unknown' : event.mirrorObserved ? 'Observed' : 'Not reported'
                        }}
                      </td>
                      <td class="text-nowrap">{{ formatBytes(event.bytes) }}</td>
                      <td class="text-nowrap">{{ duration(event.durationMs) }}</td>
                      <td>
                        <span class="badge" :class="statusClass(event.status)">{{ event.status }}</span>
                        <span v-if="event.status === 'FAILED'" class="ms-2">{{
                          downloadFailure(event.failureReason)
                        }}</span>
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </template>
          </template>
        </section>
      </div>
    </section>
    <section v-else-if="report?.available" class="card">
      <div class="card-body">
        <h3>{{ report.message ? 'No readable Maven builds' : 'No recorded Maven builds' }}</h3>
        <p>
          Plain Maven and IDE builds don’t record timings. The Java agent monitors your application, not Maven.
          <code>bootui run</code> records a Maven launch, but its duration includes application uptime.
        </p>
        <p class="mb-0">
          Run this command twice from the selected POM’s directory, then refresh to compare successful builds. Only run
          trusted projects. If you set <code>BOOTUI_MAVEN_ROOT</code> for the app, use it in the terminal too. In an
          IDE, use <code>bootui</code> as an external tool with the same arguments and working directory.
        </p>
        <BuildSnippet label="Record a build" :text="recordCommand" />
        <h4 class="h6 mt-4">Already recorded a build?</h4>
        <p class="mb-0">
          <template v-if="report.workspace"
            >Compare the checkout and history IDs above with the recorder output.</template
          >
          <template v-else
            >Check the project with <code>bootui maven doctor</code> and use the same <code>BOOTUI_HOME</code> as the
            app.</template
          >
          Check the terminal for an existing
          <code>maven.ext.class.path</code> that prevented recording. Only the ten latest runs are shown. Inactive
          recordings older than 30 days are removed when a recording starts.
        </p>
      </div>
    </section>
  </div>
</template>

<style scoped>
.build {
  overflow-wrap: anywhere;
}
.build th:first-child {
  min-width: 8rem;
}
.comparison {
  container-type: inline-size;
  padding: 0.75rem 1rem;
  background: var(--bootui-surface-alt);
  border-radius: var(--bootui-radius-sm);
  font-variant-numeric: tabular-nums;
}
.goal-difference {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto minmax(8rem, max-content);
  align-items: baseline;
  gap: 0.25rem 1rem;
}
.goal-difference strong {
  text-align: end;
}
@container (max-width: 48rem) {
  .goal-difference {
    grid-template-columns: 1fr auto;
  }
  .goal-difference code {
    grid-column: 1 / -1;
  }
}
.comparison code {
  color: var(--bootui-text);
}
.comparison summary strong {
  margin-inline-start: 0.5rem;
}
.build summary:focus-visible {
  outline: 2px solid var(--bootui-blue);
  outline-offset: 2px;
}
.build-timings {
  container-type: inline-size;
  font-variant-numeric: tabular-nums;
}
.build-timings :is(th, td) {
  padding: 0.5rem 0.625rem;
}
.build-timings .timing,
.build-timings .state {
  text-align: right;
  white-space: nowrap;
}
.build-timings .timing {
  width: 1%;
}
.module-toggle,
.module-label {
  display: flex;
  flex-wrap: wrap;
  position: relative;
  align-items: center;
  gap: 0 0.5rem;
  width: 100%;
  min-height: 2rem;
  padding: 0.125rem 0 0.125rem 1.5rem;
  text-align: start;
  color: var(--bootui-text);
}
.module-toggle {
  background: none;
  border: 0;
  border-radius: var(--bootui-radius-xs);
}
.module-toggle i {
  position: absolute;
  inset-inline-start: 0.125rem;
  color: var(--bootui-text-muted);
  transition: transform 160ms ease-out;
}
.module-toggle[aria-expanded='true'] i {
  transform: rotate(90deg);
}
.module-toggle:hover,
.module-toggle[aria-expanded='true'] {
  color: var(--bs-primary-text-emphasis);
}
.module-toggle:hover {
  background: var(--bootui-nav-hover-bg);
}
.goal-count,
.module-dependencies {
  font-size: 0.85rem;
  color: var(--bootui-text-muted);
}
.goal-count {
  white-space: nowrap;
}
.module-toggle .font-monospace,
.module-label .font-monospace {
  min-width: 0;
}
.module-dependencies {
  padding-inline-start: 1.5rem;
}
.module-row.is-open {
  --bs-table-bg: var(--bootui-surface-alt);
}
.module-goals th {
  position: relative;
  padding-inline-start: 2.875rem;
}
.module-goals th::before,
.module-goals th::after {
  content: '';
  position: absolute;
  inset-inline-start: 1.125rem;
  border-inline-start: 1px solid var(--bootui-border-alt);
}
.module-goals th::before {
  top: 0;
  height: 50%;
  width: 1.125rem;
  border-bottom: 1px solid var(--bootui-border-alt);
  border-end-start-radius: var(--bootui-radius-xs);
}
.module-goals tr:not(:last-child) th::after {
  top: 50%;
  bottom: 0;
}
.goal-name {
  color: var(--bootui-text);
  font-weight: 600;
}
.goal-name span {
  color: var(--bootui-text-muted);
  font-weight: 400;
}
.timeline {
  width: 36%;
  min-width: 12rem;
}
.ruler {
  display: flex;
  justify-content: space-between;
  position: relative;
  color: var(--bootui-text-muted);
  font-size: 0.75rem;
  font-weight: 500;
}
.ruler span:nth-child(2) {
  position: absolute;
  left: 50%;
  transform: translateX(-50%);
}
.track {
  position: relative;
  height: 0.625rem;
  background: color-mix(in srgb, var(--bootui-chart-grid) 55%, transparent);
  border-radius: var(--bootui-radius-xs);
  overflow: hidden;
}
.track::before {
  content: '';
  position: absolute;
  inset: 0 25%;
  border-inline: 1px solid var(--bootui-border-alt);
  background: linear-gradient(var(--bootui-border-alt) 0 0) center / 1px 100% no-repeat;
}
.track span {
  position: absolute;
  height: 100%;
  min-width: 1px;
  background: var(--bootui-chart-input);
  border-radius: inherit;
}
.module-goals .track {
  height: 0.375rem;
}
.track .module-window {
  opacity: 0.18;
}
.track .goal-bar {
  background: var(--bootui-chart-output);
}
.track .is-failed {
  background: var(--bootui-danger);
}
.unused-capacity .track span {
  background: repeating-linear-gradient(120deg, var(--bootui-text-muted) 0 2px, transparent 2px 4px);
}
.build :is([role='tabpanel'], select, .module-toggle):focus-visible {
  outline: 2px solid var(--bootui-blue);
  outline-offset: 2px;
}
@media (prefers-reduced-motion: reduce) {
  .module-toggle i {
    transition: none;
  }
}
@container (min-width: 48rem) and (max-width: 64rem) {
  .build-timings :is(th, td) {
    padding-inline: 0.375rem;
  }
  .build-timings .module-goals th {
    padding-inline-start: 2.5rem;
  }
  .timeline {
    width: 28%;
    min-width: 10rem;
  }
}
@container (max-width: 48rem) {
  .build-timings :is(table, caption, tbody) {
    display: block;
  }
  .build-timings thead {
    position: absolute;
    clip-path: inset(50%);
    height: 1px;
    width: 1px;
    overflow: hidden;
  }
  .build-timings tr {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    padding: 0.625rem 0.375rem;
    gap: 0.375rem 0.75rem;
    border-bottom: 1px solid var(--bootui-border-alt);
  }
  .build-timings :is(th, td) {
    padding: 0;
    border: 0;
  }
  .build-timings th:first-child {
    flex: 1 1 55%;
    min-width: 0;
  }
  .module-row.is-open {
    background: var(--bootui-surface-alt);
    --bs-table-bg: transparent;
  }
  .module-goals th {
    padding-inline-start: 1.25rem;
  }
  .module-goals th::before {
    inset-inline-start: 0.25rem;
    width: 0.625rem;
  }
  .module-goals th::after {
    display: none;
  }
  .build-timings .state {
    order: 1;
  }
  .build-timings .timeline {
    order: 2;
    width: 100%;
    min-width: 0;
  }
  .build-timings .timing {
    order: 3;
    width: auto;
    font-size: 0.85rem;
  }
  .timing[data-label]::before {
    content: attr(data-label) ' ';
    font-weight: 400;
    color: var(--bootui-text-muted);
  }
  .build-timings .change {
    color: var(--bootui-text-muted);
  }
}
</style>
