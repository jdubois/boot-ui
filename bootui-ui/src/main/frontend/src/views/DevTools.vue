<script setup>
import {ApiError, apiFetch, getJson} from '../api.js'
import {computed, onUnmounted, ref} from 'vue'
import {describeLoadError, formatLoadError} from '../utils/loadError.js'
import {
  diagnosticActionError,
  getDiagnosticAcknowledgement,
  isDevToolsAcknowledgement,
  isDevToolsStatus
} from '../utils/diagnosticAcknowledgement.js'
import {panelProps, usePanelState} from '../utils/panelState.js'
import {useConfirm} from '../utils/useConfirm.js'
import {useAutoRefresh} from '../utils/useAutoRefresh.js'
import {useFlashMessage} from '../utils/useFlashMessage.js'
import FlashBanner from './components/FlashBanner.vue'
import PanelHeader from './components/PanelHeader.vue'
import PanelSkeleton from './components/PanelSkeleton.vue'
import ReadOnlyNotice from './components/ReadOnlyNotice.vue'
import SpinnerButton from './components/SpinnerButton.vue'
import UnavailableState from './components/UnavailableState.vue'

const props = defineProps(panelProps)
const {readOnly, readOnlyReason, manifestAvailable, manifestUnavailableReason} = usePanelState(props)
const {confirm} = useConfirm()
const status = ref(null)
const error = ref(null)
const actionLoading = ref(null)
const propertyFilter = ref('')
const {message: banner, flash, clear} = useFlashMessage(8000)
const restarting = ref(false)
const lastFetched = ref(null)
let reconnectTimer = null
let statusVersion = 0
let disposed = false

const restartReady = computed(() => Boolean(status.value?.restartAvailable && !status.value?.restartPending))
const autoRefreshEnabled = computed(() => manifestAvailable.value && !restarting.value)

const restartStatusBadge = computed(() => {
  if (!status.value) return {label: 'Unavailable', className: 'text-bg-secondary'}
  if (status.value.restartPending) return {label: 'Pending', className: 'text-bg-warning'}
  if (status.value.restartAvailable) return {label: 'Available', className: 'text-bg-success'}
  return {label: 'Unavailable', className: 'text-bg-secondary'}
})

const restartHeading = computed(() => {
  if (!status.value) return 'Restart application'
  if (status.value.restartPending) return 'Application restart pending'
  if (status.value.restartAvailable) return 'Spring Boot DevTools is active'
  if (status.value.devToolsPresent) return 'Spring Boot DevTools is on the classpath'
  return 'Spring Boot DevTools is not detected'
})

const restartSummary = computed(() => {
  if (!status.value) return ''
  if (status.value.restartAvailable) {
    return 'Schedules an in-process Spring Boot context restart after the HTTP response is sent. In-memory state is cleared and in-flight requests are interrupted.'
  }
  return status.value.restartUnavailableReason || 'Spring Boot DevTools restart is not available in this process.'
})

const filteredPropertyDefaults = computed(() => {
  const entries = status.value?.propertyDefaults ?? []
  const query = propertyFilter.value.trim().toLowerCase()
  if (!query) return entries
  return entries.filter(
    (entry) =>
      entry.name.toLowerCase().includes(query) ||
      (!status.value?.valuesOmitted && typeof entry.value === 'string' && entry.value.toLowerCase().includes(query))
  )
})

function formatMillis(value, fallbackWhenPresent) {
  if (typeof value === 'number' && Number.isFinite(value)) {
    return `${value.toLocaleString('en-US')} ms`
  }
  return status.value?.devToolsPresent ? fallbackWhenPresent : '—'
}

function formatConditionDelta(value) {
  if (typeof value === 'boolean') {
    return value ? 'Logged on restart' : 'Suppressed'
  }
  return status.value?.devToolsPresent ? 'Logged on restart (default)' : '—'
}

async function fetchStatus({preserveActionMessage = false} = {}) {
  if (!manifestAvailable.value) return
  const version = statusVersion
  error.value = null
  try {
    const loaded = await getJson('api/devtools')
    if (!isDevToolsStatus(loaded)) throw new Error('Invalid Spring DevTools status response')
    if (version !== statusVersion) return
    status.value = loaded
    lastFetched.value = Date.now()
  } catch (e) {
    if (version !== statusVersion) return
    error.value = describeLoadError(e, 'Could not load Spring DevTools status')
    if (!preserveActionMessage) flash(formatLoadError(e, 'Could not load Spring DevTools status'), 'danger')
  }
}

async function restart() {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  if (
    !(await confirm({
      title: 'Restart application?',
      message:
        'Restart this Spring Boot application now? In-memory state is lost and in-flight requests are interrupted.',
      confirmLabel: 'Restart',
      danger: true
    }))
  )
    return

  if (readOnly.value || actionLoading.value) return
  actionLoading.value = 'restart'
  try {
    const result = await getDiagnosticAcknowledgement(
      'api/devtools/restart',
      {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({confirm: true})
      },
      (body) => isDevToolsAcknowledgement(body, 'restart')
    )
    statusVersion++
    restarting.value = true
    flash(result.message, 'success')
    pollUntilOnline()
  } catch (e) {
    statusVersion++
    flash(diagnosticActionError(e, 'Could not schedule restart'), e instanceof ApiError ? 'warning' : 'danger')
    await loadAfterCurrent({preserveActionMessage: true})
  } finally {
    actionLoading.value = null
  }
}

function pollUntilOnline() {
  if (disposed) return
  clearReconnectTimer()
  reconnectTimer = setTimeout(async () => {
    try {
      const res = await apiFetch('api/devtools', {cache: 'no-store'})
      if (res.ok) {
        const loaded = await res.json()
        if (!isDevToolsStatus(loaded)) throw new Error('Invalid Spring DevTools status response')
        if (disposed) return
        statusVersion++
        status.value = loaded
        error.value = null
        lastFetched.value = Date.now()
        restarting.value = false
        flash('Application is available again.', 'success')
        return
      }
    } catch (e) {
      if (!disposed) error.value = describeLoadError(e, 'Waiting for the application to restart')
    }
    pollUntilOnline()
  }, 1500)
}

function clearReconnectTimer() {
  if (reconnectTimer) {
    clearTimeout(reconnectTimer)
    reconnectTimer = null
  }
}

function showReadOnlyMessage() {
  flash(readOnlyReason.value, 'warning')
}

const {autoRefresh, loading, load, loadAfterCurrent} = useAutoRefresh(fetchStatus, {enabled: autoRefreshEnabled})

onUnmounted(() => {
  disposed = true
  statusVersion++
  clearReconnectTimer()
})
</script>

<template>
  <div>
    <PanelHeader
      icon="bi-lightning-charge"
      title="Spring DevTools"
      subtitle="Inspect Spring Boot DevTools automatic restart, classpath watcher settings, and development property defaults."
      :loading="loading || restarting"
      :error="error"
      :last-fetched="lastFetched"
      v-model:auto-refresh="autoRefresh"
      @refresh="load"
    />

    <FlashBanner :message="banner" with-icon @dismiss="clear" />

    <ReadOnlyNotice v-if="readOnly" :reason="readOnlyReason">Spring DevTools actions are read-only.</ReadOnlyNotice>

    <UnavailableState v-if="!manifestAvailable" icon="bi-lightning-charge" :message="manifestUnavailableReason" />

    <template v-else>
      <div v-if="restarting" class="alert alert-primary d-flex align-items-start gap-3">
        <div class="spinner-border spinner-border-sm mt-1" role="status" aria-hidden="true"></div>
        <div>
          <strong>Restarting application…</strong>
          <div class="small">BootUI is polling until the local server responds again.</div>
        </div>
      </div>

      <PanelSkeleton v-if="loading && !status" />

      <template v-else-if="status">
        <section
          class="card mb-4 devtools-control-bar"
          :class="restartReady ? 'border-success-subtle' : 'border-secondary-subtle'"
          aria-labelledby="devtools-restart-heading"
        >
          <div class="card-body p-4 d-flex flex-wrap align-items-center justify-content-between gap-3">
            <div class="d-flex align-items-start gap-3 devtools-summary">
              <div
                class="action-icon flex-shrink-0"
                :class="restartReady ? 'bg-success-subtle text-success' : 'bg-secondary-subtle text-secondary'"
              >
                <i
                  aria-hidden="true"
                  class="bi"
                  :class="restartReady ? 'bi-lightning-charge-fill' : 'bi-lightning-charge'"
                ></i>
              </div>
              <div>
                <div class="d-flex flex-wrap align-items-center gap-2 mb-1">
                  <h2 id="devtools-restart-heading" class="h5 fw-bold mb-0">{{ restartHeading }}</h2>
                  <span :class="restartStatusBadge.className" class="badge">{{ restartStatusBadge.label }}</span>
                </div>
                <p class="text-muted small mb-0 devtools-prose">{{ restartSummary }}</p>
                <p v-if="!status.devToolsPresent" class="text-muted small mt-2 mb-0 devtools-prose">
                  Add <code>org.springframework.boot:spring-boot-devtools</code> (optional in Maven or
                  <code>developmentOnly</code> in Gradle) and start the application from your IDE or
                  <code>spring-boot:run</code>.
                </p>
              </div>
            </div>

            <SpinnerButton
              :loading="actionLoading === 'restart'"
              :disabled="readOnly || !restartReady || Boolean(actionLoading) || restarting"
              class="btn btn-warning flex-shrink-0"
              icon="bi-arrow-clockwise"
              label="Restart app"
              spinner-class="me-2"
              @click="restart"
            />
          </div>
        </section>

        <div class="row g-4">
          <div class="col-lg-5">
            <section class="card h-100" aria-labelledby="devtools-watcher-heading">
              <div class="card-body p-4">
                <div class="d-flex align-items-center justify-content-between gap-2 mb-3">
                  <h3 id="devtools-watcher-heading" class="h6 fw-bold mb-0">
                    <i class="bi bi-eye me-2" aria-hidden="true"></i>Classpath file watcher
                  </h3>
                  <span :class="status.automaticRestartEnabled ? 'text-bg-success' : 'text-bg-secondary'" class="badge">
                    {{ status.automaticRestartEnabled ? 'Watching' : 'Inactive' }}
                  </span>
                </div>

                <dl class="row small mb-0 devtools-dl">
                  <dt class="col-6 text-muted fw-normal">Automatic restart</dt>
                  <dd class="col-6">{{ status.automaticRestartEnabled ? 'Enabled' : 'Disabled' }}</dd>

                  <dt class="col-6 text-muted fw-normal">Watched entries</dt>
                  <dd class="col-6 devtools-num">{{ status.watchedClasspathEntries }}</dd>

                  <dt class="col-6 text-muted fw-normal">Poll interval</dt>
                  <dd class="col-6 devtools-num">
                    {{ formatMillis(status.pollIntervalMillis, '1,000 ms (default)') }}
                  </dd>

                  <dt class="col-6 text-muted fw-normal">Quiet period</dt>
                  <dd class="col-6 devtools-num">{{ formatMillis(status.quietPeriodMillis, '400 ms (default)') }}</dd>

                  <dt class="col-6 text-muted fw-normal">Trigger file</dt>
                  <dd class="col-6 text-break">
                    <span v-if="status.triggerFileOmitted" class="badge text-bg-secondary">Omitted</span>
                    <code v-else-if="status.triggerFile">{{ status.triggerFile }}</code>
                    <span v-else class="text-muted">{{ status.devToolsPresent ? 'Any classpath change' : '—' }}</span>
                  </dd>

                  <dt class="col-6 text-muted fw-normal">Condition delta</dt>
                  <dd class="col-6">{{ formatConditionDelta(status.logConditionEvaluationDelta) }}</dd>
                </dl>

                <p
                  v-if="!status.automaticRestartEnabled && status.automaticRestartReason"
                  class="text-muted small mt-3 mb-0 devtools-prose"
                >
                  {{ status.automaticRestartReason }}
                </p>
              </div>
            </section>
          </div>

          <div class="col-lg-7">
            <section class="card h-100" aria-labelledby="devtools-defaults-heading">
              <div class="card-body p-4">
                <div class="d-flex flex-wrap align-items-center justify-content-between gap-2 mb-2">
                  <h3 id="devtools-defaults-heading" class="h6 fw-bold mb-0">
                    <i class="bi bi-sliders me-2" aria-hidden="true"></i>Development property defaults
                  </h3>
                  <span
                    :class="status.propertyDefaultsActive ? 'text-bg-success' : 'text-bg-secondary'"
                    class="badge devtools-num"
                  >
                    {{ status.propertyDefaultsActive ? `${status.propertyDefaults.length} active` : 'Inactive' }}
                  </span>
                </div>

                <p class="text-muted small mb-3 devtools-prose">
                  Development-time defaults contributed by the <code>devtools</code> property source
                  (<code>spring.devtools.add-properties</code>), such as disabling template caches and enabling web
                  debug diagnostics.
                </p>

                <div
                  v-if="status.valuesOmitted && status.propertyDefaults.length > 0"
                  class="alert alert-secondary small py-2 px-3 mb-3"
                  role="note"
                >
                  Property values are omitted under <code>bootui.expose-values=METADATA_ONLY</code>; property names and
                  override status remain visible.
                </div>

                <div
                  v-if="!status.propertyDefaultsActive || status.propertyDefaults.length === 0"
                  class="text-muted small mb-0 devtools-prose"
                >
                  {{
                    status.propertyDefaultsReason ||
                    'No development property defaults are active in the current Spring Environment.'
                  }}
                </div>

                <template v-else>
                  <div v-if="status.propertyDefaults.length > 5" class="mb-3">
                    <input
                      v-model="propertyFilter"
                      type="search"
                      class="form-control form-control-sm"
                      aria-label="Filter development property defaults"
                      placeholder="Filter property defaults…"
                    />
                  </div>

                  <p v-if="filteredPropertyDefaults.length === 0" class="text-muted small mb-0">
                    No development property defaults match <code>{{ propertyFilter.trim() }}</code>.
                  </p>

                  <div v-else class="table-responsive devtools-table-wrap">
                    <table class="table table-sm table-hover align-middle mb-0">
                      <thead>
                        <tr>
                          <th scope="col">Property</th>
                          <th scope="col">DevTools default</th>
                          <th scope="col" class="text-end">Status</th>
                        </tr>
                      </thead>
                      <tbody>
                        <tr v-for="entry in filteredPropertyDefaults" :key="entry.name">
                          <td class="text-break">
                            <code>{{ entry.name }}</code>
                          </td>
                          <td class="text-break">
                            <span v-if="status.valuesOmitted" class="badge text-bg-secondary">Omitted</span>
                            <template v-else>
                              <code>{{ entry.value ?? '' }}</code>
                              <span v-if="entry.masked" class="badge text-bg-secondary ms-2">Masked</span>
                            </template>
                          </td>
                          <td class="text-end">
                            <span
                              :class="entry.effective ? 'text-bg-success' : 'text-bg-secondary'"
                              class="badge"
                              :title="
                                entry.effective
                                  ? 'This DevTools default is the effective value in the Spring Environment.'
                                  : 'A higher-precedence property source overrides this DevTools default.'
                              "
                            >
                              {{ entry.effective ? 'Effective' : 'Overridden' }}
                            </span>
                          </td>
                        </tr>
                      </tbody>
                    </table>
                  </div>
                </template>
              </div>
            </section>
          </div>
        </div>
      </template>

      <UnavailableState
        v-else
        message="Spring DevTools status is unavailable. The app may be restarting or unreachable — retry or refresh this panel."
      />
    </template>
  </div>
</template>

<style scoped>
.action-icon {
  align-items: center;
  border-radius: var(--bootui-radius-lg);
  display: inline-flex;
  font-size: var(--bootui-icon-size);
  height: 3rem;
  justify-content: center;
  width: 3rem;
}

.devtools-summary {
  max-width: 52rem;
}

.devtools-prose {
  max-width: 72ch;
}

.devtools-dl dt,
.devtools-dl dd {
  margin-bottom: 0.45rem;
}

.devtools-dl dd:last-of-type,
.devtools-dl dt:nth-last-of-type(1) {
  margin-bottom: 0;
}

.devtools-num {
  font-variant-numeric: tabular-nums;
}

.devtools-table-wrap {
  max-height: 22rem;
}
</style>
