<script setup>
import {actionBusyMessage, getJson, isActionBusyError} from '../api.js'
import {computed, nextTick, onBeforeUnmount, onMounted, ref} from 'vue'
import {formatClockTime, formatNumber} from '../utils/format.js'
import {resolveBootUiApiUrl} from '../utils/bootUiPath.js'
import {describeLoadError} from '../utils/loadError.js'
import {panelProps, usePanelState} from '../utils/panelState.js'
import {useConfirm} from '../utils/useConfirm.js'
import MemoryOffloadButton from './components/MemoryOffloadButton.vue'
import PanelHeader from './components/PanelHeader.vue'
import PanelSkeleton from './components/PanelSkeleton.vue'
import PanelTabs from './components/PanelTabs.vue'
import SpinnerButton from './components/SpinnerButton.vue'

const props = defineProps(panelProps)
const {readOnly, readOnlyReason} = usePanelState(props)
const {confirm} = useConfirm()

const report = ref(null)
const error = ref(null)
const actionMessage = ref(null)
const pendingAction = ref('')
const loading = computed(() => !!pendingAction.value)
const initialLoading = ref(true)
const tabs = [
  {id: 'live', label: 'Live heap', icon: 'bi-activity'},
  {id: 'files', label: 'Captured dumps', icon: 'bi-archive'}
]
const activeTab = ref('live')
const settingsOpen = ref(false)
const live = ref(true)
const filter = ref('')
const smartFilter = ref('')
const selectedDump = ref('')
const latestDump = computed(() => report.value?.dumps[0])
const filePanel = ref(null)
let filterTimer = null
let reportRequestId = 0

const hasVisibleClasses = computed(() => (report.value?.topClasses?.length ?? 0) > 0)
const hasHistogram = computed(() => {
  const current = report.value
  return (
    hasVisibleClasses.value || (current?.histogramTotalInstances ?? 0) > 0 || (current?.histogramTotalBytes ?? 0) > 0
  )
})

function barValue(entry) {
  if (smartFilter.value === 'big-objects' && entry.instances > 0) {
    return entry.bytes / entry.instances
  }
  return entry.bytes
}

const maxBarValue = computed(() => {
  if (!hasVisibleClasses.value) return 1
  return Math.max(1, ...report.value.topClasses.map(barValue))
})

const histogramTitle = computed(() => {
  if (smartFilter.value === 'big-objects') return 'Top classes by bytes per object'
  if (smartFilter.value === 'collection-bloat') return 'Live collections by shallow size'
  return 'Live classes by shallow size'
})

function classWidth(entry) {
  const v = barValue(entry)
  if (!v) return '0%'
  return `${Math.max(3, (v / maxBarValue.value) * 100)}%`
}

function barLabel(entry) {
  if (smartFilter.value === 'big-objects' && entry.instances > 0) {
    return `${formatBytes(Math.round(entry.bytes / entry.instances))}/obj`
  }
  return formatBytes(entry.bytes)
}

function formatBytes(bytes) {
  if (bytes === null || bytes === undefined) return '—'
  if (bytes < 0) return 'unknown'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  let value = bytes
  let unit = 0
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024
    unit += 1
  }
  return `${value.toFixed(value >= 10 || unit === 0 ? 0 : 1)} ${units[unit]}`
}

function formatTime(epochMs) {
  if (!epochMs) return ''
  return formatClockTime(epochMs)
}

async function revealDump(name) {
  activeTab.value = 'files'
  settingsOpen.value = false
  selectedDump.value = name
  await nextTick()
  filePanel.value?.querySelector('[aria-current="true"]')?.focus()
}

async function loadReport(options = {}) {
  const requestId = options.requestId || ++reportRequestId
  try {
    const params = new URLSearchParams()
    if (filter.value.trim()) params.set('filter', filter.value.trim())
    if (smartFilter.value) params.set('smartFilter', smartFilter.value)
    const qs = params.toString()
    const url = qs ? `api/heap-dump?${qs}` : 'api/heap-dump'
    const next = await getJson(url)
    if (requestId !== reportRequestId) return
    report.value = next
    if (selectedDump.value && !next.dumps.some((dump) => dump.name === selectedDump.value)) {
      selectedDump.value = ''
    }
    error.value = null
  } catch (e) {
    if (requestId === reportRequestId) error.value = describeLoadError(e, 'Unable to load heap dump report')
  } finally {
    initialLoading.value = false
  }
}

async function runAction(path, body, contentType = 'application/x-www-form-urlencoded') {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  pendingAction.value = path
  actionMessage.value = null
  try {
    const init = {method: 'POST'}
    if (body) {
      init.headers = {'Content-Type': contentType}
      init.body = body
    }
    const result = await getJson(path, init)
    await loadReport()
    return result
  } catch (e) {
    if (isActionBusyError(e)) {
      showActionMessage(actionBusyMessage(e))
      error.value = null
    } else {
      error.value = describeLoadError(e, 'Unable to run heap dump action')
    }
  } finally {
    pendingAction.value = ''
  }
}

async function captureDump() {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  const ok = await confirm({
    title: 'Capture heap dump?',
    message: `Capturing ${live.value ? 'live objects only (after GC)' : 'all objects'} briefly pauses the JVM and writes a large .hprof file containing unmasked data to disk.`,
    confirmLabel: 'Capture',
    danger: true
  })
  if (!ok) return
  const result = await runAction(
    `api/heap-dump/capture?live=${live.value ? 'true' : 'false'}`,
    JSON.stringify({confirm: true}),
    'application/json'
  )
  const capture = result?.capture
  if (capture?.status === 'CAPTURED' && report.value?.dumps.some((dump) => dump.name === capture.message)) {
    await revealDump(capture.message)
  }
}

function analyzeHeap() {
  runAction('api/heap-dump/analyze')
}

async function deleteDump(name) {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  const ok = await confirm({
    title: 'Delete heap dump?',
    message: 'Permanently delete this heap dump file from disk.',
    resource: name,
    confirmLabel: 'Delete',
    danger: true,
    irreversible: true
  })
  if (!ok) return
  runAction('api/heap-dump/delete', `name=${encodeURIComponent(name)}`)
}

function downloadUrl(name) {
  return resolveBootUiApiUrl(`api/heap-dump/download?name=${encodeURIComponent(name)}`)
}

function showReadOnlyMessage() {
  showActionMessage(readOnlyReason.value)
}

function showActionMessage(message) {
  actionMessage.value = message
  setTimeout(() => {
    actionMessage.value = null
  }, 6000)
}

function scheduleFilterReload() {
  reportRequestId += 1
  const requestId = reportRequestId
  clearTimeout(filterTimer)
  filterTimer = setTimeout(() => loadReport({requestId}), 250)
}

function toggleSmartFilter(name) {
  smartFilter.value = smartFilter.value === name ? '' : name
  loadReport()
}

onMounted(loadReport)

onBeforeUnmount(() => {
  clearTimeout(filterTimer)
  reportRequestId += 1
})
</script>

<template>
  <div>
    <PanelHeader
      icon="bi-file-earmark-binary"
      title="Heap Dump"
      subtitle="Inspect live memory by class or capture a heap dump for offline analysis."
      :loading="loading"
      :error="error"
    >
      <template #actions>
        <button
          v-if="report"
          type="button"
          class="btn btn-outline-secondary"
          aria-label="Capture settings"
          title="Capture settings"
          aria-controls="heap-capture-settings"
          :aria-expanded="settingsOpen"
          @click="settingsOpen = !settingsOpen"
        >
          <i class="bi bi-sliders" aria-hidden="true"></i>
        </button>
        <SpinnerButton
          :loading="pendingAction.startsWith('api/heap-dump/capture')"
          :disabled="loading || readOnly || !report?.captureEnabled || !report?.hotspotAvailable"
          class="btn btn-primary"
          type="button"
          icon="bi-camera"
          label="Capture heap dump"
          loading-label="Capturing…"
          @click="captureDump"
        />
        <MemoryOffloadButton
          follow-up="Analyze the live heap or capture a new dump to see the application without BootUI's buffers."
          @offloaded="loadReport()"
        />
      </template>
    </PanelHeader>
    <div v-if="actionMessage" class="alert alert-warning" role="status" aria-live="polite">{{ actionMessage }}</div>

    <PanelSkeleton v-if="initialLoading" />

    <template v-if="report">
      <div v-show="settingsOpen" id="heap-capture-settings" class="card card-body mb-3">
        <div class="form-check form-switch mb-2">
          <input
            id="heapDumpLive"
            v-model="live"
            :disabled="readOnly || loading || !report.captureEnabled"
            class="form-check-input"
            type="checkbox"
          />
          <label class="form-check-label" for="heapDumpLive">Live objects only (run GC first)</label>
        </div>
        <div class="small text-muted">
          Output directory: <span class="font-monospace text-break">{{ report.outputDirectory }}</span> ·
          {{ formatBytes(report.freeDiskBytes) }} free · Keep up to {{ report.maxDumps }} dumps, oldest removed first.
        </div>
      </div>

      <div class="d-flex align-items-center justify-content-between flex-wrap gap-2 mb-2">
        <PanelTabs :tabs="tabs" :selected="activeTab" label="Heap source" id-prefix="heap" @select="activeTab = $event">
          <template #tab="{tab}">
            <i class="bi d-none d-sm-inline" :class="tab.icon" aria-hidden="true"></i>
            <span>{{ tab.label }}</span>
            <span v-if="tab.id === 'files'" class="bootui-tabs__count">{{ report.dumpCount }}</span>
          </template>
        </PanelTabs>
        <button
          v-if="latestDump && activeTab === 'live'"
          type="button"
          class="btn btn-sm btn-outline-primary"
          :disabled="loading"
          :title="latestDump.name"
          @click="revealDump(latestDump.name)"
        >
          <i class="bi bi-clock-history me-1" aria-hidden="true"></i>Latest dump
          <span v-if="latestDump.createdAtEpochMs"> · {{ formatTime(latestDump.createdAtEpochMs) }}</span>
          <i class="bi bi-arrow-right ms-1" aria-hidden="true"></i>
        </button>
      </div>
      <p class="small mb-3" :class="report.rawDownloadEnabled ? 'alert alert-warning' : 'text-muted'">
        <i class="bi bi-shield-lock me-1" aria-hidden="true"></i>
        Local heap dumps can contain unmasked secrets. Raw download is
        {{ report.rawDownloadEnabled ? 'enabled' : 'off' }}.
        <span v-if="!report.captureEnabled">Capture is disabled.</span>
        <span v-if="readOnly">{{ readOnlyReason }}</span>
      </p>
      <div v-if="!report.hotspotAvailable" class="alert alert-secondary">
        Heap dumps are not supported on this JVM (the HotSpot diagnostic MXBean is unavailable).
      </div>

      <div v-if="report.capture?.status === 'ERROR'" class="alert alert-danger">
        {{ report.capture.message }}
      </div>

      <div
        v-show="activeTab === 'live'"
        id="heap-panel-live"
        role="tabpanel"
        aria-labelledby="heap-tab-live"
        class="card"
      >
        <div class="card-header">
          <div class="d-flex flex-wrap justify-content-between align-items-center gap-2">
            <div>
              <h3 class="h6 mb-0 fw-semibold">{{ histogramTitle }}</h3>
              <div class="small text-muted mt-1">
                {{ formatBytes(report.liveHeapUsedBytes) }} heap used
                <span v-if="hasHistogram">
                  · {{ formatNumber(report.histogramTotalInstances) }} objects ·
                  {{ formatBytes(report.histogramTotalBytes) }} shallow</span
                >
                <span v-if="report.capture?.status === 'ANALYZED'" class="ms-1"
                  >· Analyzed {{ formatTime(report.capture.capturedAtEpochMs) }}</span
                >
                <span v-else-if="report.capture?.status === 'CAPTURED'" class="ms-1"
                  >· Refreshed after capture {{ formatTime(report.capture.capturedAtEpochMs) }}</span
                >
              </div>
            </div>
            <SpinnerButton
              :loading="pendingAction === 'api/heap-dump/analyze'"
              :disabled="loading || readOnly || !report.hotspotAvailable"
              class="btn btn-outline-primary"
              icon="bi-activity"
              label="Analyze live heap"
              loading-label="Analyzing…"
              @click="analyzeHeap"
            />
          </div>
          <div v-if="hasHistogram" class="d-flex flex-wrap align-items-center gap-2 mt-3">
            <label class="heap-search position-relative">
              <i
                class="bi bi-search position-absolute top-50 translate-middle-y ms-3 text-muted"
                aria-hidden="true"
              ></i>
              <input
                v-model="filter"
                aria-label="Filter heap histogram classes"
                class="form-control"
                type="text"
                placeholder="Filter by class prefix…"
                @input="scheduleFilterReload"
              />
            </label>
            <button
              class="btn"
              :class="smartFilter === 'big-objects' ? 'btn-primary' : 'btn-outline-secondary'"
              :aria-pressed="smartFilter === 'big-objects'"
              type="button"
              title="Sort by bytes per object — surfaces classes with unusually large individual instances"
              @click="toggleSmartFilter('big-objects')"
            >
              Big objects
            </button>
            <button
              class="btn"
              :class="smartFilter === 'collection-bloat' ? 'btn-primary' : 'btn-outline-secondary'"
              :aria-pressed="smartFilter === 'collection-bloat'"
              type="button"
              title="Show only Java collection classes — detects unbounded caches or excessive data loads"
              @click="toggleSmartFilter('collection-bloat')"
            >
              Collections
            </button>
          </div>
        </div>
        <div class="card-body p-0">
          <div v-if="!hasHistogram" class="text-center text-muted py-4">
            <i class="bi bi-bar-chart fs-2 d-block mb-2"></i>
            <div class="fw-semibold text-body">No heap analysis yet</div>
            <div>Use "Analyze live heap" or "Capture heap dump" to compute a class histogram.</div>
          </div>
          <div v-else-if="!hasVisibleClasses" class="text-center text-muted py-4">
            <i class="bi bi-search fs-2 d-block mb-2"></i>
            <div class="fw-semibold text-body">No classes match the current filter</div>
            <div>Clear the class prefix filter or turn off the smart filter to show matching classes.</div>
          </div>
          <div v-else class="table-responsive bootui-table-scroll">
            <table class="table align-middle mb-0 heap-histogram-table" aria-label="Live class histogram">
              <thead>
                <tr>
                  <th scope="col" class="text-end d-none d-sm-table-cell">#</th>
                  <th scope="col">Class ({{ report.topClasses.length }})</th>
                  <th scope="col" class="text-end">Instances</th>
                  <th scope="col" class="w-25 text-end" aria-sort="descending">
                    {{ smartFilter === 'big-objects' ? 'Per object' : 'Shallow size' }}
                    <i class="bi bi-arrow-down" aria-hidden="true"></i>
                  </th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="entry in report.topClasses" :key="entry.rank">
                  <td class="text-end text-muted d-none d-sm-table-cell">{{ entry.rank }}</td>
                  <td class="font-monospace text-break">{{ entry.className }}</td>
                  <td class="text-end">{{ formatNumber(entry.instances) }}</td>
                  <td>
                    <div class="d-flex align-items-center justify-content-end gap-2">
                      <div
                        class="progress flex-grow-1 d-none d-sm-flex"
                        role="img"
                        :aria-label="`${entry.className}: ${barLabel(entry)}`"
                      >
                        <div class="progress-bar text-bg-primary" :style="{width: classWidth(entry)}"></div>
                      </div>
                      <span class="small text-end text-nowrap heap-size">{{ barLabel(entry) }}</span>
                    </div>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </div>

      <div
        v-show="activeTab === 'files'"
        id="heap-panel-files"
        ref="filePanel"
        role="tabpanel"
        aria-labelledby="heap-tab-files"
        class="card"
      >
        <div class="card-header d-flex flex-wrap align-items-center justify-content-between gap-2">
          <h3>
            <i class="bi bi-archive me-2" aria-hidden="true"></i>Captured dumps
            <span class="small text-muted">{{ report.dumpCount }} / {{ report.maxDumps }}</span>
          </h3>
          <span class="small text-muted">{{ formatBytes(report.freeDiskBytes) }} free</span>
        </div>
        <div v-if="report.dumps.length === 0" class="card-body text-center text-muted py-5">
          <i class="bi bi-folder2-open fs-2 d-block mb-2"></i>
          <div class="fw-semibold text-body">No heap dumps on disk</div>
          <div v-if="report.captureEnabled && !readOnly" class="text-break">
            Capture a heap dump to write a snapshot to {{ report.outputDirectory }}.
          </div>
        </div>
        <div v-else class="table-responsive">
          <p class="m-3 text-break">
            Open a file from <span class="font-monospace">{{ report.outputDirectory }}</span> in
            <strong>Eclipse Memory Analyzer</strong> to investigate leaks or <strong>VisualVM</strong> to browse
            objects. Keep the dump local.
          </p>
          <table class="table align-middle mb-0 heap-files" aria-label="Heap dump files">
            <thead class="visually-hidden">
              <tr>
                <th scope="col">File and capture details</th>
                <th scope="col">Actions</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="dump in report.dumps"
                :key="dump.name"
                tabindex="-1"
                :aria-current="selectedDump === dump.name ? 'true' : undefined"
              >
                <td>
                  <div class="d-flex flex-wrap align-items-center gap-2">
                    <strong v-if="dump.createdAtEpochMs"
                      >{{ new Date(dump.createdAtEpochMs).toLocaleDateString() }} ·
                      {{ formatTime(dump.createdAtEpochMs) }}</strong
                    >
                    <span class="small text-muted"
                      >{{ formatBytes(dump.sizeBytes) }} · {{ dump.live ? 'Live objects' : 'All objects' }}</span
                    >
                    <span
                      v-if="report.capture?.status === 'CAPTURED' && report.capture.message === dump.name"
                      class="badge text-bg-success"
                      >Captured</span
                    >
                  </div>
                  <div class="font-monospace small text-muted text-break mt-1">{{ dump.name }}</div>
                </td>
                <td>
                  <div class="d-flex flex-wrap align-items-center gap-2 justify-content-md-end">
                    <a
                      v-if="report.rawDownloadEnabled"
                      :href="downloadUrl(dump.name)"
                      class="btn btn-sm btn-outline-secondary"
                      download
                    >
                      Download
                    </a>
                    <button
                      :disabled="loading || readOnly"
                      class="btn btn-sm btn-outline-danger"
                      type="button"
                      :aria-label="`Delete ${dump.name}`"
                      title="Delete heap dump"
                      @click="deleteDump(dump.name)"
                    >
                      <i class="bi bi-trash3" aria-hidden="true"></i>
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.heap-search {
  flex: 1 1 16rem;
  min-width: 0;
}

.heap-search input {
  padding-inline-start: 2.5rem;
}

.heap-search i {
  pointer-events: none;
}

.heap-histogram-table :is(td, th),
.heap-files td {
  padding: 0.75rem 1rem;
}

.heap-histogram-table .progress {
  height: 0.5rem;
}

.heap-histogram-table .progress-bar {
  transition: none;
}

.heap-files td:first-child {
  overflow-wrap: anywhere;
}

.heap-size {
  min-width: 4.5rem;
}

.heap-files tr[aria-current] td {
  background: var(--bootui-nav-hover-bg);
}

.heap-files tr:focus-visible {
  outline: 2px solid var(--bootui-blue);
  outline-offset: -2px;
}

@media (max-width: 767.98px) {
  .heap-files td {
    display: block;
  }
  .heap-files td:first-child {
    border-bottom: 0;
    padding-bottom: 0;
  }
  .heap-files .btn {
    min-height: 2.75rem;
    min-width: 2.75rem;
  }
  .heap-histogram-table :is(td, th) {
    padding-inline: 0.5rem;
    font-size: 0.875rem;
  }
  .heap-size {
    min-width: 0;
  }
}
</style>
