<script setup>
import {computed, onBeforeUnmount, onMounted, ref} from 'vue'
import {ApiError, getJson} from '../../api.js'
import {formatBytes, formatDuration, formatNumber} from '../../utils/format.js'
import {diagnosticActionError} from '../../utils/diagnosticAcknowledgement.js'
import {formatLoadError} from '../../utils/loadError.js'
import {
  durationLabel,
  elapsedPercent,
  formatSignedBytes,
  formatSignedCount,
  formatSignedMicros,
  formatSignedPoints,
  frameLabel,
  isResourceProfile,
  jfrDiffBadge,
  pinningSummary,
  profileRows,
  remainingSeconds,
  requestShare,
  samplerLabel
} from '../../utils/resourceProfile.js'

const props = defineProps({
  readOnly: {type: Boolean, default: false},
  readOnlyReason: {type: String, default: 'This panel is read-only.'}
})

const PATH = 'api/runtime-insights/resource-profile'
const POLL_MILLIS = 2000

const profile = ref(null)
const error = ref(null)
const busy = ref(false)
const showComparison = ref(true)
const now = ref(Date.now())
let poll = null
let tick = null
let disposed = false
let actionEpoch = 0
let readEpoch = 0

const state = computed(() => profile.value?.state ?? null)
const running = computed(() => state.value === 'RUNNING')
const rows = computed(() => profileRows(profile.value))
const share = computed(() => requestShare(profile.value))
const sampler = computed(() => samplerLabel(profile.value?.sampler))
const length = computed(() => durationLabel(profile.value?.maxDurationSeconds ?? 30))
const remaining = computed(() => remainingSeconds(profile.value, now.value))
const progress = computed(() => elapsedPercent(profile.value, now.value))
const routesHidden = computed(() =>
  profile.value?.limitations.some((limitation) =>
    limitation.startsWith('The http-exchanges panel is disabled, so the samples are not listed by route;')
  )
)
const summary = computed(() => {
  const p = profile.value
  if (!p) return ''
  const parts = [`${formatNumber(p.cpuSamples)} CPU samples`]
  if (share.value != null) parts.push(`${share.value} % of them while a request ran`)
  let text = `${parts.join(', ')}, joined to ${formatNumber(p.requests)} ${p.requests === 1 ? 'request' : 'requests'}`
  if (sampler.value) text += ` by the ${sampler.value}`
  if (finished.value) text += ` · ended ${finished.value}`
  return `${text}.`
})
const finished = computed(() =>
  profile.value?.finishedAt ? new Date(profile.value.finishedAt).toLocaleTimeString() : null
)
const pinning = computed(() => pinningSummary(profile.value))
const baselinePinned = computed(() => profile.value?.baselinePinned === true)
const hasBaseline = computed(() => baselinePinned.value || profile.value?.baselineFinishedAt != null)
const baselineEnded = computed(() =>
  profile.value?.baselineFinishedAt ? new Date(profile.value.baselineFinishedAt).toLocaleTimeString() : null
)
const comparison = computed(() => profile.value?.comparison ?? null)
const comparisonEnded = computed(() =>
  comparison.value?.baselineFinishedAt ? new Date(comparison.value.baselineFinishedAt).toLocaleTimeString() : null
)

function validComparison(cmp) {
  if (cmp === undefined || cmp === null) return true
  return (
    typeof cmp === 'object' &&
    ['PINNED', 'PREVIOUS_RECORDING'].includes(cmp.baselineSource) &&
    Array.isArray(cmp.routes) &&
    cmp.routes.every(
      (route) =>
        typeof route?.route === 'string' &&
        typeof route.status === 'string' &&
        Array.isArray(route.frameChanges) &&
        route.frameChanges.every((frame) => typeof frame?.frame === 'string' && typeof frame.status === 'string')
    )
  )
}

function show(result) {
  if (
    !isResourceProfile(result) ||
    !['IDLE', 'RUNNING', 'COMPLETED', 'FAILED', 'UNAVAILABLE'].includes(result.state) ||
    !['reason', 'sampler'].every((field) => result[field] === null || typeof result[field] === 'string') ||
    !['startedAt', 'endsAt', 'finishedAt'].every((field) => result[field] === null || Number.isFinite(result[field])) ||
    (result.baselinePinned !== undefined && typeof result.baselinePinned !== 'boolean') ||
    !['baselineStartedAt', 'baselineFinishedAt'].every(
      (field) => result[field] === undefined || result[field] === null || Number.isFinite(result[field])
    ) ||
    !validComparison(result.comparison) ||
    typeof result.virtualThreadPinningSupported !== 'boolean' ||
    !Array.isArray(result.limitations) ||
    !result.limitations.every((limitation) => typeof limitation === 'string') ||
    ![
      'maxDurationSeconds',
      'cpuSamples',
      'outsideSamples',
      'requests',
      'pinnedEvents',
      'outsidePinnedEvents',
      'pinnedDurationMicros',
      'routesOmitted'
    ].every((field) => Number.isFinite(result[field]) && result[field] >= 0) ||
    !result.routes.every(
      (route) =>
        typeof route?.route === 'string' &&
        ['requests', 'cpuSamples', 'allocatedBytes', 'pinnedEvents', 'pinnedDurationMicros'].every(
          (field) => Number.isFinite(route[field]) && route[field] >= 0
        ) &&
        typeof route.virtualThreads === 'boolean' &&
        Array.isArray(route.hotFrames) &&
        route.hotFrames.every(
          (frame) => typeof frame?.frame === 'string' && Number.isFinite(frame.samples) && frame.samples >= 0
        ) &&
        Array.isArray(route.pinnedFrames) &&
        route.pinnedFrames.every(
          (frame) => typeof frame?.frame === 'string' && Number.isFinite(frame.samples) && frame.samples >= 0
        )
    )
  )
    throw new Error('Invalid resource profile response.')
  if (!disposed) profile.value = result
}

function cancelSchedule() {
  clearTimeout(poll)
  clearInterval(tick)
  poll = null
  tick = null
}

function schedule() {
  cancelSchedule()
  if (disposed || busy.value || !running.value) return
  // While a session records, the countdown moves every second and the state is read every two.
  now.value = Date.now()
  tick = setInterval(() => {
    if (!disposed && !busy.value) now.value = Date.now()
  }, 1000)
  poll = setTimeout(load, POLL_MILLIS)
}

async function load({preserveError = false} = {}) {
  if (disposed || (busy.value && !preserveError)) return
  const action = actionEpoch
  const read = ++readEpoch
  const current = () => !disposed && action === actionEpoch && read === readEpoch
  try {
    const result = await getJson(PATH)
    if (!current()) return
    show(result)
    if (!preserveError) error.value = null
  } catch (e) {
    if (!current()) return
    const failure = formatLoadError(e, 'Unable to read the resource profile')
    error.value = preserveError && error.value ? `${error.value} ${failure}` : failure
  } finally {
    if (current()) schedule()
  }
}

async function act(path, message, method = 'POST') {
  if (disposed || busy.value || props.readOnly) return
  const action = ++actionEpoch
  ++readEpoch
  cancelSchedule()
  busy.value = true
  error.value = null
  try {
    const result = await getJson(path, {method})
    if (disposed || action !== actionEpoch) return
    show(result)
  } catch (e) {
    if (disposed || action !== actionEpoch) return
    error.value = diagnosticActionError(e, message)
    if (!(e instanceof ApiError) || e.status >= 500) {
      error.value += ' The action outcome is unknown; reading the current profile without retrying the action.'
      await load({preserveError: true})
    }
  } finally {
    if (!disposed && action === actionEpoch) {
      busy.value = false
      schedule()
    }
  }
}

const start = () => act(PATH, 'Unable to start the resource profile')
const stop = () => act(`${PATH}/stop`, 'Unable to stop the resource profile')
const pinBaseline = () => act(`${PATH}/baseline`, 'Unable to pin the baseline recording', 'POST')
const clearBaseline = () => act(`${PATH}/baseline`, 'Unable to clear the baseline recording', 'DELETE')

function formatShare(value) {
  const n = Number(value) || 0
  return Number.isInteger(n) ? `${n} %` : `${n.toFixed(1)} %`
}

onMounted(load)
onBeforeUnmount(() => {
  disposed = true
  ++actionEpoch
  ++readEpoch
  cancelSchedule()
})
</script>

<template>
  <section class="card insight-profile" aria-labelledby="insight-profile-title" :aria-busy="busy">
    <div class="card-body">
      <div class="d-flex flex-wrap justify-content-between align-items-start gap-2">
        <div class="insight-profile-intro">
          <h2 id="insight-profile-title" class="h6 mb-1">Profile resources</h2>
          <p class="small text-muted mb-2">
            Records CPU and allocation samples with JDK Flight Recorder for {{ length }}, then splits them by route,
            virtual threads included. Nothing records until you start it; starting JFR takes about a third of a second
            and some 40 MB.
          </p>
          <ol class="insight-profile-steps small text-muted mb-0" :class="`insight-profile-steps-${state ?? 'idle'}`">
            <li :class="{'insight-profile-step-done': running || state === 'COMPLETED'}">Start the session</li>
            <li :class="{'insight-profile-step-active': running, 'insight-profile-step-done': state === 'COMPLETED'}">
              Use the app for {{ length }} — only requests you make now are sampled
            </li>
            <li :class="{'insight-profile-step-active': state === 'COMPLETED'}">See which routes took the most CPU</li>
          </ol>
        </div>
        <div class="d-flex flex-wrap align-items-center gap-2">
          <button
            v-if="state === 'COMPLETED'"
            type="button"
            class="btn btn-sm btn-outline-secondary insight-profile-pin-baseline"
            :disabled="busy || props.readOnly"
            :title="
              props.readOnly
                ? props.readOnlyReason
                : 'Pin this completed JFR recording as the baseline for subsequent recordings'
            "
            @click="pinBaseline"
          >
            <i
              class="bi me-1"
              :class="baselinePinned && !comparison ? 'bi-pin-angle-fill' : 'bi-pin-angle'"
              aria-hidden="true"
            ></i
            >{{ baselinePinned && !comparison ? 'Pinned as baseline' : 'Pin as baseline' }}
          </button>
          <button
            v-if="!running && hasBaseline"
            type="button"
            class="btn btn-sm btn-outline-secondary insight-profile-clear-baseline"
            :disabled="busy || props.readOnly"
            :title="props.readOnly ? props.readOnlyReason : 'Clear the retained baseline recording'"
            @click="clearBaseline"
          >
            <i class="bi bi-x-lg me-1" aria-hidden="true"></i>Clear baseline
          </button>
          <button
            v-if="running"
            type="button"
            class="btn btn-sm btn-outline-secondary insight-profile-stop"
            :disabled="busy || props.readOnly"
            :title="props.readOnly ? props.readOnlyReason : null"
            @click="stop"
          >
            Stop now
          </button>
          <button
            v-else
            type="button"
            class="btn btn-sm btn-primary insight-profile-start"
            :disabled="busy || props.readOnly || state === 'UNAVAILABLE' || !profile"
            :title="props.readOnly ? props.readOnlyReason : null"
            @click="start"
          >
            {{ state === 'COMPLETED' ? 'Profile again' : 'Profile resources' }}
          </button>
        </div>
      </div>

      <div aria-live="polite">
        <div v-if="error" class="alert alert-warning small mt-3 mb-0" role="alert">{{ error }}</div>
        <p v-if="props.readOnly" class="small text-muted mt-2 mb-0">{{ props.readOnlyReason }}</p>
        <p v-if="state === 'UNAVAILABLE'" class="small text-muted mt-3 mb-0 insight-profile-reason">
          {{ profile.reason }}
        </p>
        <div v-else-if="state === 'FAILED'" class="alert alert-warning small mt-3 mb-0" role="alert">
          {{ profile.reason }}
        </div>
        <div v-else-if="running" class="mt-3 insight-profile-running">
          <div
            class="progress insight-profile-progress"
            role="progressbar"
            aria-label="Profile resources session"
            :aria-valuenow="progress"
            aria-valuemin="0"
            aria-valuemax="100"
          >
            <div class="progress-bar" :style="{width: `${progress}%`}"></div>
          </div>
          <p class="small mt-2 mb-0">
            Recording · {{ remaining }} s left. Use the application now: only requests that run during the session are
            sampled.
          </p>
        </div>
        <template v-else-if="state === 'COMPLETED'">
          <p class="small mt-3 mb-1 insight-profile-summary">{{ summary }}</p>
          <p v-if="pinning" class="small text-muted mb-2 insight-profile-pinning">{{ pinning }}</p>
          <p v-if="!rows.length && !routesHidden" class="small text-muted mb-0">
            No request samples were attributed to listed routes during the session. Click "Profile again" and use the
            application — click through the pages you want measured — while it records.
          </p>
          <div v-if="rows.length" class="table-responsive">
            <table class="table table-sm align-middle mb-0 insight-profile-table">
              <thead>
                <tr>
                  <th scope="col">Route</th>
                  <th scope="col" class="text-end">Requests</th>
                  <th scope="col">CPU samples</th>
                  <th scope="col" class="text-end">Allocated</th>
                  <th v-if="profile.virtualThreadPinningSupported" scope="col">Virtual-thread pinning</th>
                  <th scope="col">Hottest sampled frame</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="row in rows" :key="row.route" :class="{'insight-profile-top': row.top}">
                  <td>
                    <code class="insight-profile-route">{{ row.route }}</code>
                    <span
                      v-if="row.virtualThreads"
                      class="badge text-bg-light border fw-normal ms-1"
                      title="Sampled on a virtual thread, whose CPU scope readings cannot measure"
                      >virtual threads</span
                    >
                  </td>
                  <td class="text-end insight-profile-number">{{ formatNumber(row.requests) }}</td>
                  <td class="insight-profile-cpu">
                    <span class="insight-share">
                      <span class="insight-share-track" aria-hidden="true">
                        <span
                          class="insight-share-bar"
                          :class="{'insight-share-bar-top': row.top}"
                          :style="{width: `${row.share}%`}"
                        ></span>
                      </span>
                      <span class="insight-profile-number insight-profile-samples"
                        >{{ formatNumber(row.cpuSamples) }} · {{ row.shareLabel }}</span
                      >
                    </span>
                  </td>
                  <td class="text-end insight-profile-number">{{ formatBytes(row.allocatedBytes) }}</td>
                  <td v-if="profile.virtualThreadPinningSupported" class="insight-profile-pinned">
                    <template v-if="row.pinnedEvents > 0">
                      <span class="insight-profile-number"
                        >{{ formatNumber(row.pinnedEvents) }} {{ row.pinnedEvents === 1 ? 'pin' : 'pins' }} ·
                        {{ formatDuration(row.pinnedDurationMicros * 1000) }}</span
                      >
                      <div v-if="row.pinnedFrames.length" class="small mt-1 insight-profile-pinned-frames">
                        <code :title="row.pinnedFrames[0].frame">{{ frameLabel(row.pinnedFrames[0].frame) }}</code>
                        <details v-if="row.pinnedFrames.length > 1">
                          <summary class="text-muted">{{ row.pinnedFrames.length - 1 }} more</summary>
                          <ol class="list-unstyled mb-0">
                            <li v-for="frame in row.pinnedFrames.slice(1)" :key="frame.frame">
                              <code :title="frame.frame">{{ frameLabel(frame.frame) }}</code>
                              <span class="text-muted"> · {{ formatNumber(frame.samples) }}</span>
                            </li>
                          </ol>
                        </details>
                      </div>
                    </template>
                    <span v-else class="text-muted small">None</span>
                  </td>
                  <td class="insight-profile-frame">
                    <template v-if="row.hotFrames.length">
                      <code :title="row.hotFrames[0].frame">{{ frameLabel(row.hotFrames[0].frame) }}</code>
                      <details v-if="row.hotFrames.length > 1" class="small">
                        <summary class="text-muted">{{ row.hotFrames.length - 1 }} more</summary>
                        <ol class="list-unstyled mb-0">
                          <li v-for="frame in row.hotFrames.slice(1)" :key="frame.frame">
                            <code :title="frame.frame">{{ frameLabel(frame.frame) }}</code>
                            <span class="text-muted"> · {{ formatNumber(frame.samples) }}</span>
                          </li>
                        </ol>
                      </details>
                    </template>
                    <span v-else class="text-muted small">No frame sampled</span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <p v-if="profile.routesOmitted" class="small text-muted mt-2 mb-0">
            {{ formatNumber(profile.routesOmitted) }} more routes not listed.
          </p>

          <p
            v-if="baselinePinned && !comparison"
            class="small mt-3 mb-0 insight-profile-baseline-note"
            data-testid="jfr-baseline-pinned-note"
          >
            <i class="bi bi-pin-angle-fill me-1" aria-hidden="true"></i>
            <strong>Pinned as baseline recording</strong
            ><template v-if="baselineEnded"> (ended {{ baselineEnded }})</template>. Click "Profile again" and exercise
            the application to compare against this recording.
          </p>

          <section
            v-if="comparison"
            class="insight-profile-diff mt-4 pt-3"
            aria-labelledby="insight-profile-diff-title"
            data-testid="jfr-comparison"
          >
            <div class="insight-profile-diff-head">
              <div class="d-flex flex-wrap align-items-center gap-2">
                <h3 id="insight-profile-diff-title" class="h6 mb-0">Compared with baseline recording</h3>
                <span class="insight-profile-baseline-chip">
                  <i
                    class="bi"
                    :class="comparison.baselineSource === 'PINNED' ? 'bi-pin-angle-fill' : 'bi-clock-history'"
                    aria-hidden="true"
                  ></i>
                  {{ comparison.baselineSource === 'PINNED' ? 'Pinned baseline' : 'Previous recording' }}
                  <template v-if="comparisonEnded"> · ended {{ comparisonEnded }}</template>
                </span>
              </div>
              <div class="form-check form-switch mb-0 insight-profile-diff-switch">
                <input
                  id="insight-profile-diff-toggle"
                  v-model="showComparison"
                  class="form-check-input"
                  role="switch"
                  type="checkbox"
                />
                <label class="form-check-label small" for="insight-profile-diff-toggle">Show comparison</label>
              </div>
            </div>

            <template v-if="showComparison">
              <p class="small text-muted mt-2 mb-2 insight-profile-diff-summary">
                CPU samples:
                <strong class="text-body"
                  >{{ formatNumber(comparison.baselineCpuSamples) }} → {{ formatNumber(profile.cpuSamples) }}</strong
                >
                ({{ formatSignedCount(comparison.deltaCpuSamples) }}) · Joined requests:
                <strong class="text-body"
                  >{{ formatNumber(comparison.baselineRequests) }} → {{ formatNumber(profile.requests) }}</strong
                >
                ({{ formatSignedCount(comparison.deltaRequests) }})<template
                  v-if="profile.virtualThreadPinningSupported"
                >
                  · Virtual-thread pins:
                  <strong class="text-body"
                    >{{ formatNumber(comparison.baselinePinnedEvents) }} →
                    {{ formatNumber(profile.pinnedEvents) }}</strong
                  >
                  ({{ formatSignedCount(comparison.deltaPinnedEvents) }},
                  {{ formatSignedMicros(comparison.deltaPinnedDurationMicros) }})</template
                >.
              </p>

              <p v-if="!comparison.routes.length && !routesHidden" class="small text-muted mb-0">
                Neither recording attributed samples to a listed route.
              </p>
              <div v-else-if="comparison.routes.length" class="table-responsive">
                <table class="table table-sm align-middle mb-0 insight-profile-diff-table">
                  <thead>
                    <tr>
                      <th scope="col">Route</th>
                      <th scope="col" class="text-end">CPU share</th>
                      <th scope="col" class="text-end">Allocated</th>
                      <th v-if="profile.virtualThreadPinningSupported" scope="col" class="text-end">
                        Virtual-thread pinning
                      </th>
                      <th scope="col">Hot application frame changes</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="diffRow in comparison.routes" :key="diffRow.route">
                      <td>
                        <div class="d-flex flex-wrap align-items-center gap-2">
                          <code class="insight-profile-route">{{ diffRow.route }}</code>
                          <span
                            v-if="jfrDiffBadge(diffRow.status)"
                            class="insight-jfr-badge"
                            :class="`insight-jfr-badge--${jfrDiffBadge(diffRow.status).tone}`"
                          >
                            <i class="bi" :class="jfrDiffBadge(diffRow.status).icon" aria-hidden="true"></i>
                            <span>{{ jfrDiffBadge(diffRow.status).label }}</span>
                          </span>
                        </div>
                      </td>
                      <td class="text-end insight-profile-number">
                        <div class="insight-diff-pair">
                          <span
                            >{{ formatShare(diffRow.baselineCpuShare) }} →
                            {{ formatShare(diffRow.currentCpuShare) }}</span
                          >
                          <span
                            class="insight-diff-sub"
                            :class="{
                              'insight-diff-sub--grew': diffRow.deltaCpuShare > 0 && diffRow.status === 'GREW',
                              'insight-diff-sub--shrank': diffRow.deltaCpuShare < 0 && diffRow.status === 'SHRANK'
                            }"
                          >
                            {{ formatSignedPoints(diffRow.deltaCpuShare) }} ·
                            {{ formatSignedCount(diffRow.deltaCpuSamples) }} samples
                          </span>
                        </div>
                      </td>
                      <td class="text-end insight-profile-number">
                        <div class="insight-diff-pair">
                          <span
                            >{{ formatBytes(diffRow.baselineAllocatedBytes) }} →
                            {{ formatBytes(diffRow.currentAllocatedBytes) }}</span
                          >
                          <span
                            class="insight-diff-sub"
                            :class="{
                              'insight-diff-sub--grew': diffRow.deltaAllocatedBytes > 0 && diffRow.status === 'GREW',
                              'insight-diff-sub--shrank': diffRow.deltaAllocatedBytes < 0 && diffRow.status === 'SHRANK'
                            }"
                          >
                            {{ formatSignedBytes(diffRow.deltaAllocatedBytes) }}
                          </span>
                        </div>
                      </td>
                      <td v-if="profile.virtualThreadPinningSupported" class="text-end insight-profile-number">
                        <template v-if="diffRow.baselinePinnedEvents > 0 || diffRow.currentPinnedEvents > 0">
                          <div class="insight-diff-pair">
                            <span
                              >{{ formatNumber(diffRow.baselinePinnedEvents) }} →
                              {{ formatNumber(diffRow.currentPinnedEvents) }} pins</span
                            >
                            <span
                              class="insight-diff-sub"
                              :class="{
                                'insight-diff-sub--grew':
                                  diffRow.deltaPinnedEvents > 0 || diffRow.deltaPinnedDurationMicros > 0,
                                'insight-diff-sub--shrank':
                                  diffRow.deltaPinnedEvents < 0 && diffRow.deltaPinnedDurationMicros <= 0
                              }"
                            >
                              {{ formatSignedCount(diffRow.deltaPinnedEvents) }} ·
                              {{ formatSignedMicros(diffRow.deltaPinnedDurationMicros) }}
                            </span>
                          </div>
                        </template>
                        <span v-else class="text-muted small">None</span>
                      </td>
                      <td class="insight-profile-frame">
                        <ul v-if="diffRow.frameChanges.length" class="list-unstyled mb-0 insight-frame-changes">
                          <li v-for="fc in diffRow.frameChanges" :key="fc.frame" class="insight-frame-change">
                            <span
                              v-if="jfrDiffBadge(fc.status)"
                              class="insight-jfr-badge"
                              :class="`insight-jfr-badge--${jfrDiffBadge(fc.status).tone}`"
                            >
                              <i class="bi" :class="jfrDiffBadge(fc.status).icon" aria-hidden="true"></i>
                              <span>{{ jfrDiffBadge(fc.status).shortLabel }}</span>
                            </span>
                            <code :title="fc.frame">{{ frameLabel(fc.frame) }}</code>
                            <span class="text-muted insight-profile-number">
                              {{ formatNumber(fc.baselineSamples) }} → {{ formatNumber(fc.currentSamples) }} ({{
                                formatSignedCount(fc.deltaSamples)
                              }})
                            </span>
                          </li>
                        </ul>
                        <span v-else class="text-muted small">No hot frame change</span>
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
              <p v-if="comparison.routesOmitted" class="small text-muted mt-2 mb-0">
                {{ formatNumber(comparison.routesOmitted) }} more routes not listed in comparison.
              </p>
            </template>
          </section>

          <ul v-if="profile.limitations.length" class="small text-muted mt-2 mb-0 insight-profile-limitations">
            <li v-for="limitation in profile.limitations" :key="limitation">{{ limitation }}</li>
          </ul>
        </template>
      </div>
    </div>
  </section>
</template>

<style scoped>
.insight-profile-intro,
.insight-profile-limitations,
.insight-profile-reason {
  max-width: 80ch;
}

.insight-profile-steps {
  display: flex;
  flex-wrap: wrap;
  gap: 0.25rem 1rem;
  padding-left: 0;
  list-style: none;
  counter-reset: insight-profile-step;
}

.insight-profile-steps li {
  counter-increment: insight-profile-step;
}

.insight-profile-steps li::before {
  content: counter(insight-profile-step) '. ';
  font-weight: 600;
}

.insight-profile-step-active {
  color: var(--bs-body-color);
  font-weight: 600;
}

.insight-profile-step-done {
  text-decoration: line-through;
}

.insight-profile-progress {
  height: 0.5rem;
  max-width: 32rem;
}

.insight-profile-number {
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.insight-profile-cpu {
  min-width: 12rem;
  width: 30%;
}

.insight-profile-frame,
.insight-profile-pinned {
  min-width: 12rem;
}

.insight-profile-route {
  white-space: nowrap;
}

.insight-profile-top td:first-child code,
.insight-profile-top .insight-profile-samples {
  font-weight: 700;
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

.insight-profile-samples {
  flex: 0 0 auto;
  min-width: 5.5rem;
  text-align: end;
}

.insight-profile-limitations {
  padding-left: 1.1rem;
}

.insight-profile-baseline-note {
  padding: 0.5rem 0.75rem;
  background: var(--bootui-surface-alt);
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-md);
}

.insight-profile-diff {
  border-top: 1px solid var(--bootui-border);
}

.insight-profile-diff-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 0.5rem 1rem;
}

.insight-profile-baseline-chip {
  display: inline-flex;
  align-items: center;
  gap: 0.3rem;
  padding: 0.1rem 0.55rem;
  background: var(--bootui-surface-alt);
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-pill);
  color: var(--bootui-text-muted);
  font-size: 0.85rem;
  font-weight: 600;
}

.insight-profile-diff-switch {
  display: inline-flex;
  align-items: center;
  gap: 0.4rem;
}

.insight-profile-diff-switch .form-check-input {
  margin-top: 0;
}

.insight-jfr-badge {
  display: inline-flex;
  align-items: center;
  gap: 0.22rem;
  padding: 0.05rem 0.42rem;
  border-radius: var(--bootui-radius-pill);
  background: var(--bootui-surface-alt);
  border: 1px solid var(--bootui-border-alt);
  font-family: var(--bootui-font-sans);
  font-size: 0.72rem;
  font-weight: 600;
  line-height: 1.3;
  white-space: nowrap;
}

.insight-jfr-badge--grew {
  color: var(--bootui-diff-slower);
  border-color: color-mix(in srgb, var(--bootui-diff-slower) 35%, transparent);
}

.insight-jfr-badge--shrank {
  color: var(--bootui-diff-faster);
  border-color: color-mix(in srgb, var(--bootui-diff-faster) 35%, transparent);
}

.insight-jfr-badge--new {
  color: var(--bootui-diff-new);
  border-color: color-mix(in srgb, var(--bootui-diff-new) 35%, transparent);
}

.insight-jfr-badge--gone {
  color: var(--bootui-diff-removed);
  border-color: var(--bootui-border-alt);
}

.insight-diff-pair {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  line-height: 1.25;
}

.insight-diff-sub {
  font-size: 0.72rem;
  font-weight: 600;
  color: var(--bootui-text-muted);
  white-space: nowrap;
}

.insight-diff-sub--grew {
  color: var(--bootui-diff-slower);
}

.insight-diff-sub--shrank {
  color: var(--bootui-diff-faster);
}

.insight-frame-changes {
  display: flex;
  flex-direction: column;
  gap: 0.25rem;
}

.insight-frame-change {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 0.35rem;
  font-size: 0.85rem;
}
</style>
