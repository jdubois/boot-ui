<script setup>
import {computed, onBeforeUnmount, onMounted, ref} from 'vue'
import {actionBusyMessage, apiFetch, getJson, isActionBusyError} from '../api.js'
import {formatClockTime} from '../utils/format.js'
import {describeLoadError} from '../utils/loadError.js'
import {resolveBootUiApiUrl} from '../utils/bootUiPath.js'
import {hasScanResult, scanStatusBadgeClass, scanStatusLabel} from '../utils/scanStatus.js'
import {panelProps, usePanelState} from '../utils/panelState.js'
import {useConfirm} from '../utils/useConfirm.js'
import PanelHeader from './components/PanelHeader.vue'
import PanelSkeleton from './components/PanelSkeleton.vue'
import ReadinessConcernsCard from './components/ReadinessConcernsCard.vue'
import ReadinessSeverityCard from './components/ReadinessSeverityCard.vue'
import SpinnerButton from './components/SpinnerButton.vue'
import AdvisorSummary from './components/AdvisorSummary.vue'
import {alertClassForStatus} from '../utils/useReadinessFindings.js'

const props = defineProps(panelProps)
const {readOnly, readOnlyReason} = usePanelState(props)
const {confirm} = useConfirm()
const report = ref(null)
const error = ref(null)
const actionMessage = ref(null)
const loading = ref(false)
const initialLoading = ref(true)
const installing = ref(false)
const installResult = ref(null)
const installingDockerfile = ref(false)
const dockerInstallResult = ref(null)
const installingBoth = ref(false)
const bothInstallResult = ref(null)
const includeDependencies = ref(true)
const openArtifact = ref('both')
const scanProgress = ref(null)
const cancellingScan = ref(false)
let progressTimer = null

const hasScanData = computed(() => hasScanResult(report.value?.scan?.status))

const dependenciesWithMetadata = computed(() => {
  const total = report.value?.dependenciesAnalyzed || 0
  return total - (report.value?.dependenciesWithoutMetadata || 0)
})

const progressPercent = computed(() => {
  const total = scanProgress.value?.dependenciesTotal || 0
  const current = scanProgress.value?.dependenciesScanned || 0
  if (!scanProgress.value?.running || total <= 0) return 0
  return Math.min(100, Math.max(2, Math.round((current / total) * 100)))
})

const canDownloadMetadata = computed(
  () =>
    hasScanData.value &&
    (report.value?.metadata?.reflectionEntries > 0 ||
      report.value?.metadata?.serializationEntries > 0 ||
      report.value?.metadata?.resourceEntries > 0)
)

const canWriteBoth = computed(
  () => hasScanData.value && report.value?.installable && report.value?.dockerfile?.installable
)

const installResultClass = computed(() => alertClassForStatus(installResult.value?.status))
const dockerInstallResultClass = computed(() => alertClassForStatus(dockerInstallResult.value?.status))
const bothInstallResultClass = computed(() => alertClassForStatus(bothInstallResult.value?.status))

const emptyFindingsTitle = computed(() => {
  if (!hasScanData.value) return 'Run readiness checks to see native-image concerns'
  if (!report.value?.checksRun) return 'No checks were evaluated'
  return 'No native-image readiness concerns found'
})

function dependencySourceLabels(dep) {
  const sources = []
  if (dep.shipsMetadata) sources.push('Bundled metadata')
  if (dep.shipsSpringAotFactories) sources.push('Spring AOT factories')
  if (dep.repositoryMetadata) sources.push('Repository match')
  if (sources.length) return sources
  if (dep.repositoryMetadataVersion) return ['Other repository version']
  return ['None found']
}

function scanTime() {
  if (!report.value?.scan?.scannedAt) return ''
  return formatClockTime(report.value.scan.scannedAt)
}

async function loadReport() {
  try {
    report.value = await getJson('api/graalvm')
    error.value = null
  } catch (e) {
    error.value = describeLoadError(e, 'Unable to load GraalVM readiness report')
  } finally {
    initialLoading.value = false
  }
}

async function cancelScan() {
  if (readOnly.value || cancellingScan.value) return
  cancellingScan.value = true
  try {
    scanProgress.value = await getJson('api/graalvm/scan/cancel', {method: 'POST'})
  } catch (e) {
    showActionMessage(describeLoadError(e, 'Unable to cancel GraalVM readiness checks').message)
    cancellingScan.value = false
  }
}

async function pollScanProgress() {
  try {
    const res = await apiFetch('api/graalvm/scan/progress')
    if (res.ok) scanProgress.value = await res.json()
  } catch {
    // Progress is best-effort; the main scan request reports any real failure.
  }
}

function startProgressPolling() {
  stopProgressPolling()
  scanProgress.value = {
    running: true,
    phase: 'starting',
    message: 'Starting GraalVM readiness scan.',
    dependenciesScanned: 0,
    dependenciesTotal: 0
  }
  progressTimer = setInterval(pollScanProgress, 500)
}

function stopProgressPolling() {
  if (progressTimer) {
    clearInterval(progressTimer)
    progressTimer = null
  }
}

async function runScan() {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  loading.value = true
  actionMessage.value = null
  startProgressPolling()
  try {
    report.value = await getJson(`api/graalvm/scan?includeDependencies=${includeDependencies.value}`, {method: 'POST'})
    error.value = null
  } catch (e) {
    if (isActionBusyError(e)) {
      showActionMessage(actionBusyMessage(e))
      error.value = null
    } else {
      error.value = describeLoadError(e, 'Unable to run GraalVM readiness checks')
    }
  } finally {
    loading.value = false
    cancellingScan.value = false
    stopProgressPolling()
    scanProgress.value = null
  }
}

async function installMetadata() {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  const ok = await confirm({
    title: 'Write reachability metadata?',
    message:
      'Write GraalVM reachability metadata into your project source tree. Existing metadata files at the target path are overwritten.',
    confirmLabel: 'Write files',
    danger: true
  })
  if (!ok || readOnly.value) return
  installing.value = true
  try {
    installResult.value = await getJson('api/graalvm/install', {method: 'POST'})
  } catch (e) {
    installResult.value = {
      installed: false,
      status: 'ERROR',
      message: describeLoadError(e, 'Unable to install reachability metadata').message,
      path: null
    }
  } finally {
    installing.value = false
  }
}

async function installDockerfile() {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  const ok = await confirm({
    title: 'Write Dockerfile-native?',
    message:
      'Write a native-image Dockerfile into your project. An existing Dockerfile-native at the target path is overwritten.',
    confirmLabel: 'Write file',
    danger: true
  })
  if (!ok || readOnly.value) return
  installingDockerfile.value = true
  try {
    dockerInstallResult.value = await getJson('api/graalvm/dockerfile/install', {method: 'POST'})
  } catch (e) {
    dockerInstallResult.value = {
      installed: false,
      status: 'ERROR',
      message: describeLoadError(e, 'Unable to write Dockerfile-native').message,
      path: null
    }
  } finally {
    installingDockerfile.value = false
  }
}

async function installBoth() {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  const ok = await confirm({
    title: 'Write GraalVM artifacts?',
    message:
      'Write both the native-image Dockerfile and reachability metadata into your project. Existing files at the target paths are overwritten.',
    confirmLabel: 'Write files',
    danger: true
  })
  if (!ok || readOnly.value) return
  installingBoth.value = true
  try {
    bothInstallResult.value = await getJson('api/graalvm/install/all', {method: 'POST'})
  } catch (e) {
    bothInstallResult.value = {
      installed: false,
      status: 'ERROR',
      message: describeLoadError(e, 'Unable to write the GraalVM artifacts').message,
      metadata: null,
      dockerfile: null
    }
  } finally {
    installingBoth.value = false
  }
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

function toggleArtifact(name) {
  openArtifact.value = openArtifact.value === name ? null : name
}

onMounted(loadReport)
onBeforeUnmount(stopProgressPolling)
</script>

<template>
  <div>
    <PanelHeader
      icon="bi-rocket-takeoff"
      title="GraalVM"
      subtitle="Survey the host application for GraalVM native-image readiness and generate a reachability-metadata.json scaffold."
      :loading="loading"
      :error="error"
    >
      <template #actions>
        <div class="form-check form-switch d-inline-flex align-items-center me-2 mb-0">
          <input
            id="graalvm-include-dependencies"
            v-model="includeDependencies"
            :disabled="loading || readOnly"
            class="form-check-input me-2"
            type="checkbox"
          />
          <label class="form-check-label small" for="graalvm-include-dependencies">Include dependencies</label>
        </div>
        <SpinnerButton
          :loading="loading"
          :disabled="loading || readOnly"
          class="btn btn-primary"
          type="button"
          label="Run readiness checks"
          loading-label="Running..."
          @click="runScan"
        />
      </template>
    </PanelHeader>
    <div v-if="actionMessage" class="alert alert-warning" role="status" aria-live="polite">{{ actionMessage }}</div>
    <div v-if="loading && scanProgress" class="alert alert-primary">
      <div class="d-flex justify-content-between align-items-center gap-3">
        <div>
          <strong>{{ scanProgress.message || 'Running GraalVM readiness scan.' }}</strong>
          <div v-if="scanProgress.dependenciesTotal > 0" class="small">
            {{ scanProgress.dependenciesScanned }} of {{ scanProgress.dependenciesTotal }} dependency lookups checked
          </div>
        </div>
        <div class="d-flex align-items-center gap-2">
          <button
            v-if="scanProgress.phase && scanProgress.phase.startsWith('dependencies')"
            :disabled="cancellingScan || readOnly"
            :title="readOnly ? readOnlyReason : undefined"
            class="btn btn-sm btn-outline-primary"
            type="button"
            @click="cancelScan"
          >
            {{ cancellingScan ? 'Cancelling…' : 'Abort dependency check' }}
          </button>
          <span class="badge text-bg-light text-dark">{{ scanProgress.phase }}</span>
        </div>
      </div>
      <div v-if="scanProgress.dependenciesTotal > 0" class="progress mt-2" style="height: 0.5rem">
        <div
          class="progress-bar progress-bar-striped progress-bar-animated"
          role="progressbar"
          :style="{width: progressPercent + '%'}"
          :aria-valuenow="progressPercent"
          aria-valuemin="0"
          aria-valuemax="100"
        ></div>
      </div>
    </div>

    <PanelSkeleton v-if="initialLoading" />

    <template v-if="report">
      <div class="alert alert-info">
        <strong>Heuristic readiness checks.</strong>
        {{ report.disclaimer }}
        <span v-if="readOnly">Scanning is read-only. {{ readOnlyReason }}</span>
      </div>
      <div v-if="report.warnings && report.warnings.length" class="alert alert-warning">
        <strong>Scan warnings.</strong>
        <ul class="mb-0">
          <li v-for="warning in report.warnings" :key="warning">{{ warning }}</li>
        </ul>
      </div>

      <AdvisorSummary
        :score="null"
        :scan-status-label="scanStatusLabel(report.scan.status)"
        :scan-status-class="scanStatusBadgeClass(report.scan.status)"
        :scan-time="scanTime()"
        :metrics="[
          {label: 'Checks run', value: report.checksRun},
          {label: 'Concerns to review', value: report.findingsFound},
          {label: 'Classes analysed', value: report.classesAnalyzed}
        ]"
      />

      <div class="row g-3 mb-3">
        <div class="col-lg-5">
          <ReadinessSeverityCard :has-scan-data="hasScanData" :severity-counts="report.severityCounts" />
        </div>

        <div class="col-lg-7">
          <div class="accordion">
            <div class="accordion-item">
              <h2 class="accordion-header">
                <button
                  :class="['accordion-button', {collapsed: openArtifact !== 'both'}]"
                  :aria-expanded="openArtifact === 'both'"
                  type="button"
                  @click="toggleArtifact('both')"
                >
                  <span class="fw-semibold">All files</span>
                </button>
              </h2>
              <div :class="['accordion-collapse collapse', {show: openArtifact === 'both'}]">
                <div class="accordion-body">
                  <div v-if="!hasScanData" class="text-muted">
                    Run readiness checks to generate and write both GraalVM artifacts in one step.
                  </div>
                  <template v-else>
                    <p class="small text-muted mb-3">
                      Generates the <code>reachability-metadata.json</code> scaffold and a tailored
                      <code>Dockerfile-native</code>, then writes both directly into the project's source tree in a
                      single step — the metadata under <code>{{ report.metadataDirectory }}</code> and the Dockerfile at
                      the project root. Each write is fail-closed and never overwrites a file BootUI did not generate.
                    </p>
                    <div class="d-flex gap-2 mb-3">
                      <SpinnerButton
                        v-if="canWriteBoth"
                        :loading="installingBoth"
                        :disabled="installingBoth || readOnly"
                        class="btn btn-primary btn-sm"
                        type="button"
                        label="Write into project"
                        loading-label="Writing..."
                        @click="installBoth"
                      />
                    </div>
                    <div v-if="bothInstallResult" :class="bothInstallResultClass" class="alert py-2 small mb-0">
                      <div>{{ bothInstallResult.message }}</div>
                      <ul v-if="bothInstallResult.metadata || bothInstallResult.dockerfile" class="mb-0 mt-1 ps-3">
                        <li v-if="bothInstallResult.metadata">
                          <code>reachability-metadata.json</code> — {{ bothInstallResult.metadata.message }}
                        </li>
                        <li v-if="bothInstallResult.dockerfile">
                          <code>Dockerfile-native</code> — {{ bothInstallResult.dockerfile.message }}
                        </li>
                      </ul>
                    </div>
                    <div v-else-if="!canWriteBoth" class="small text-muted mb-0">
                      Direct write unavailable: writing both files requires the application to run from an exploded
                      build (for example <code>mvn spring-boot:run</code> or an IDE) rather than a packaged jar.
                    </div>
                  </template>
                </div>
              </div>
            </div>

            <div class="accordion-item">
              <h2 class="accordion-header">
                <button
                  :class="['accordion-button', {collapsed: openArtifact !== 'metadata'}]"
                  :aria-expanded="openArtifact === 'metadata'"
                  type="button"
                  @click="toggleArtifact('metadata')"
                >
                  <span class="fw-semibold">reachability-metadata.json</span>
                </button>
              </h2>
              <div :class="['accordion-collapse collapse', {show: openArtifact === 'metadata'}]">
                <div class="accordion-body">
                  <div v-if="!hasScanData" class="text-muted">
                    Run readiness checks to derive a metadata scaffold from the application's own classes.
                  </div>
                  <template v-else>
                    <div class="d-flex gap-2 mb-3">
                      <a
                        v-if="canDownloadMetadata"
                        class="btn btn-outline-primary btn-sm"
                        download="reachability-metadata.json"
                        :href="resolveBootUiApiUrl('api/graalvm/metadata')"
                      >
                        <i class="bi bi-download me-1"></i>Download
                      </a>
                      <SpinnerButton
                        v-if="canDownloadMetadata && report.installable"
                        :loading="installing"
                        :disabled="installing || readOnly"
                        :title="report.installPath"
                        class="btn btn-primary btn-sm"
                        type="button"
                        label="Write into project"
                        loading-label="Writing..."
                        @click="installMetadata"
                      />
                    </div>
                    <p class="small text-muted mb-2">
                      A heuristic scaffold seeded from the last scan. Review and complete it with the GraalVM tracing
                      agent, then place it under <code>{{ report.metadataDirectory }}</code>.
                    </p>
                    <div v-if="installResult" :class="installResultClass" class="alert py-2 small mb-2">
                      {{ installResult.message }}
                    </div>
                    <div v-else-if="report.installable && report.installPath" class="small text-muted mb-2">
                      Detected source tree: install writes to <code>{{ report.installPath }}</code>.
                    </div>
                    <div v-else-if="!report.installable && report.installPath" class="small text-muted mb-2">
                      Direct install unavailable: {{ report.installPath }}
                    </div>
                    <ul class="list-unstyled mb-0 small">
                      <li>
                        <strong>{{ report.metadata.reflectionEntries }}</strong> reflection entries
                      </li>
                      <li>
                        <strong>{{ report.metadata.serializationEntries }}</strong> serialization entries
                      </li>
                      <li>
                        <strong>{{ report.metadata.resourceEntries }}</strong> resource globs
                      </li>
                    </ul>
                  </template>
                </div>
              </div>
            </div>

            <div class="accordion-item">
              <h2 class="accordion-header">
                <button
                  :class="['accordion-button', {collapsed: openArtifact !== 'dockerfile'}]"
                  :aria-expanded="openArtifact === 'dockerfile'"
                  type="button"
                  @click="toggleArtifact('dockerfile')"
                >
                  <span class="fw-semibold">Dockerfile-native</span>
                </button>
              </h2>
              <div :class="['accordion-collapse collapse', {show: openArtifact === 'dockerfile'}]">
                <div class="accordion-body">
                  <div v-if="!hasScanData" class="text-muted">
                    Run readiness checks to generate a native-image Dockerfile tailored to this application.
                  </div>
                  <template v-else>
                    <div class="d-flex gap-2 mb-3">
                      <a
                        v-if="report.dockerfile?.content"
                        class="btn btn-outline-primary btn-sm"
                        download="Dockerfile-native"
                        :href="resolveBootUiApiUrl('api/graalvm/dockerfile')"
                      >
                        <i class="bi bi-download me-1"></i>Download
                      </a>
                      <SpinnerButton
                        v-if="hasScanData && report.dockerfile && report.dockerfile.installable"
                        :loading="installingDockerfile"
                        :disabled="installingDockerfile || readOnly"
                        :title="report.dockerfile.installPath"
                        class="btn btn-primary btn-sm"
                        type="button"
                        label="Write into project"
                        loading-label="Writing..."
                        @click="installDockerfile"
                      />
                    </div>
                    <p class="small text-muted mb-2">
                      A multi-stage native-image build that compiles the application with GraalVM and packages the
                      resulting executable into a minimal runtime image.
                    </p>
                    <div v-if="dockerInstallResult" :class="dockerInstallResultClass" class="alert py-2 small mb-2">
                      {{ dockerInstallResult.message }}
                    </div>
                    <div
                      v-else-if="report.dockerfile && report.dockerfile.installable && report.dockerfile.installPath"
                      class="small text-muted mb-2"
                    >
                      Detected source tree: write saves to <code>{{ report.dockerfile.installPath }}</code>.
                    </div>
                    <div
                      v-else-if="report.dockerfile && !report.dockerfile.installable && report.dockerfile.installPath"
                      class="small text-muted mb-2"
                    >
                      Direct write unavailable: {{ report.dockerfile.installPath }}
                    </div>
                    <pre
                      v-if="report.dockerfile && report.dockerfile.content"
                      class="bg-body-tertiary border rounded p-2 mb-0 small"
                      style="max-height: 16rem; overflow: auto"
                    ><code>{{ report.dockerfile.content }}</code></pre>
                  </template>
                </div>
              </div>
            </div>
          </div>
        </div>
      </div>

      <div v-if="report.includeDependencies" class="card mb-3">
        <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
          <span class="fw-semibold">Dependency hint sources</span>
          <span class="text-muted small">
            {{ dependenciesWithMetadata }} of {{ report.dependenciesAnalyzed }} dependencies ship bundled metadata
          </span>
        </div>
        <div class="card-body small text-muted border-bottom">
          Sources found do not prove native-image compatibility or complete hints. Spring AOT factories declare
          contributors, not verified hint coverage. None found is not itself a defect.
        </div>
        <div v-if="!report.dependencies || report.dependencies.length === 0" class="card-body text-muted">
          No third-party dependency JARs were detected on the classpath.
        </div>
        <div v-else class="list-group list-group-flush">
          <div
            v-for="dep in report.dependencies"
            :key="dep.name"
            class="list-group-item d-flex flex-column flex-sm-row align-items-start gap-2"
          >
            <div class="d-flex flex-wrap flex-sm-column flex-shrink-0 align-items-start gap-1 mt-1">
              <span v-for="source in dependencySourceLabels(dep)" :key="source" class="badge text-bg-secondary">
                {{ source }}
              </span>
            </div>
            <div class="text-break">
              <div class="font-monospace small">{{ dep.name }}</div>
              <div v-if="dep.coordinates" class="small text-muted">{{ dep.coordinates }}</div>
              <div v-if="dep.note" class="small text-muted">{{ dep.note }}</div>
              <div
                v-if="!dep.repositoryMetadata && dep.repositoryMetadataVersion"
                class="small text-warning-emphasis mt-1"
              >
                Repository metadata exists for a different version
                <span v-if="dep.repositoryTestedVersions">({{ dep.repositoryTestedVersions }})</span>.
              </div>
              <div v-if="dep.repositoryUrl || dep.repositoryMetadataUrl" class="small mt-1 d-flex flex-wrap gap-2">
                <a
                  v-if="dep.repositoryUrl"
                  :href="dep.repositoryUrl"
                  class="btn btn-outline-secondary btn-sm"
                  target="_blank"
                  rel="noopener noreferrer"
                  >Repository entry</a
                >
                <a
                  v-if="dep.repositoryMetadataUrl"
                  :href="dep.repositoryMetadataUrl"
                  class="btn btn-outline-secondary btn-sm"
                  target="_blank"
                  rel="noopener noreferrer"
                  >Metadata file</a
                >
              </div>
            </div>
          </div>
        </div>
      </div>

      <ReadinessConcernsCard
        :report="report"
        :has-scan-data="hasScanData"
        empty-icon="bi-rocket-takeoff"
        :empty-title="emptyFindingsTitle"
        empty-hint="The GraalVM tracing agent and an actual native build remain the best way to verify readiness."
      />
    </template>
  </div>
</template>
