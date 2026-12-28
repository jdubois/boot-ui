<script setup>
import {computed, onMounted, ref} from 'vue'
import {actionBusyMessage, getJson, isActionBusyError} from '../api.js'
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
import {alertClassForStatus} from '../utils/useReadinessFindings.js'

const props = defineProps(panelProps)
const {readOnly, readOnlyReason} = usePanelState(props)
const {confirm} = useConfirm()
const report = ref(null)
const error = ref(null)
const actionMessage = ref(null)
const loading = ref(false)
const initialLoading = ref(true)
const installingDockerfile = ref(false)
const dockerInstallResult = ref(null)
const installingEntrypoint = ref(false)
const entrypointInstallResult = ref(null)
const installingBoth = ref(false)
const bothInstallResult = ref(null)
const openArtifact = ref('both')

const runtime = computed(() => report.value?.runtime || null)

const hasScanData = computed(() => hasScanResult(report.value?.scan?.status))

const generatedFiles = computed(() => report.value?.generatedFiles || [])

const dockerfile = computed(() => generatedFiles.value.find((file) => file.name === 'Dockerfile-crac') || null)

const entrypoint = computed(() => generatedFiles.value.find((file) => file.name === 'checkpoint-and-run.sh') || null)

const hasGeneratedFiles = computed(() => generatedFiles.value.length > 0)

const canWriteBoth = computed(() => Boolean(dockerfile.value?.installable && entrypoint.value?.installable))

const dockerInstallResultClass = computed(() => alertClassForStatus(dockerInstallResult.value?.status))
const entrypointInstallResultClass = computed(() => alertClassForStatus(entrypointInstallResult.value?.status))
const bothInstallResultClass = computed(() => alertClassForStatus(bothInstallResult.value?.status))

const emptyFindingsTitle = computed(() => {
  if (!hasScanData.value) return 'Run readiness checks to see checkpoint/restore concerns'
  if (!report.value?.checksRun) return 'No checks were evaluated'
  return 'No checkpoint/restore readiness concerns found'
})

function statusBadgeClass(value) {
  return value ? 'text-bg-success' : 'text-bg-secondary'
}

function statusLabel(value) {
  return value ? 'Yes' : 'No'
}

function scanTime() {
  if (!report.value?.scan?.scannedAt) return ''
  return formatClockTime(report.value.scan.scannedAt)
}

async function loadReport() {
  try {
    report.value = await getJson('api/crac')
    error.value = null
  } catch (e) {
    error.value = describeLoadError(e, 'Unable to load CRaC readiness report')
  } finally {
    initialLoading.value = false
  }
}

async function runScan() {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  loading.value = true
  actionMessage.value = null
  try {
    report.value = await getJson('api/crac/scan', {method: 'POST'})
    error.value = null
  } catch (e) {
    if (isActionBusyError(e)) {
      showActionMessage(actionBusyMessage(e))
      error.value = null
    } else {
      error.value = describeLoadError(e, 'Unable to run CRaC readiness checks')
    }
  } finally {
    loading.value = false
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

async function installDockerfile() {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  const ok = await confirm({
    title: 'Write Dockerfile-crac?',
    message:
      'Write a CRaC-enabled Dockerfile into your project. An existing Dockerfile-crac at the target path is overwritten.',
    confirmLabel: 'Write file',
    danger: true
  })
  if (!ok || readOnly.value) return
  installingDockerfile.value = true
  try {
    dockerInstallResult.value = await getJson('api/crac/dockerfile/install', {method: 'POST'})
  } catch (e) {
    dockerInstallResult.value = {
      installed: false,
      status: 'ERROR',
      message: describeLoadError(e, 'Unable to write Dockerfile-crac').message,
      path: null
    }
  } finally {
    installingDockerfile.value = false
  }
}

async function installEntrypoint() {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  const ok = await confirm({
    title: 'Write entrypoint script?',
    message:
      'Write the checkpoint-and-run.sh entrypoint script into your project. An existing script at the target path is overwritten.',
    confirmLabel: 'Write file',
    danger: true
  })
  if (!ok || readOnly.value) return
  installingEntrypoint.value = true
  try {
    entrypointInstallResult.value = await getJson('api/crac/entrypoint/install', {method: 'POST'})
  } catch (e) {
    entrypointInstallResult.value = {
      installed: false,
      status: 'ERROR',
      message: describeLoadError(e, 'Unable to write checkpoint-and-run.sh').message,
      path: null
    }
  } finally {
    installingEntrypoint.value = false
  }
}

async function installBoth() {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  const ok = await confirm({
    title: 'Write CRaC artifacts?',
    message:
      'Write both the CRaC Dockerfile and the checkpoint-and-run.sh entrypoint into your project. Existing files at the target paths are overwritten.',
    confirmLabel: 'Write files',
    danger: true
  })
  if (!ok || readOnly.value) return
  installingBoth.value = true
  try {
    bothInstallResult.value = await getJson('api/crac/install/all', {method: 'POST'})
  } catch (e) {
    bothInstallResult.value = {
      installed: false,
      status: 'ERROR',
      message: describeLoadError(e, 'Unable to write the CRaC container assets').message,
      dockerfile: null,
      entrypoint: null
    }
  } finally {
    installingBoth.value = false
  }
}

function toggleArtifact(name) {
  openArtifact.value = openArtifact.value === name ? null : name
}

onMounted(loadReport)
</script>

<template>
  <div>
    <PanelHeader
      icon="bi-camera"
      title="CRaC"
      subtitle="Review the host application's Coordinated Restore at Checkpoint readiness: live runtime status plus heuristic checkpoint/restore checks."
      :loading="loading"
      :error="error"
    >
      <template #actions>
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

    <PanelSkeleton v-if="initialLoading" />

    <template v-if="report">
      <div v-if="runtime" class="card mb-3">
        <div class="card-header d-flex justify-content-between align-items-center">
          <span class="fw-semibold">Runtime status</span>
          <span class="text-muted small font-monospace" :title="`JVM: ${runtime.jvmName}`" aria-label="Running JVM">{{
            runtime.jvmName
          }}</span>
        </div>
        <div class="card-body">
          <div class="alert alert-info mb-3">{{ runtime.summary }}</div>
          <div class="row g-3">
            <div class="col-md-3 col-6">
              <div class="text-muted small">org.crac API</div>
              <span :class="statusBadgeClass(runtime.cracApiPresent)" class="badge fs-6 mt-1">
                {{ statusLabel(runtime.cracApiPresent) }}
              </span>
            </div>
            <div class="col-md-3 col-6">
              <div class="text-muted small">CRaC-capable JVM</div>
              <span :class="statusBadgeClass(runtime.cracCapableJvm)" class="badge fs-6 mt-1">
                {{ statusLabel(runtime.cracCapableJvm) }}
              </span>
            </div>
            <div class="col-md-3 col-6">
              <div class="text-muted small">Checkpoint on refresh</div>
              <span :class="statusBadgeClass(runtime.checkpointOnRefresh)" class="badge fs-6 mt-1">
                {{ statusLabel(runtime.checkpointOnRefresh) }}
              </span>
            </div>
            <div class="col-md-3 col-6">
              <div class="text-muted small">Checkpoint directory</div>
              <div class="font-monospace small mt-1">{{ runtime.checkpointTo || '—' }}</div>
            </div>
          </div>
          <div v-if="runtime.restoreFrom" class="small text-muted mt-2">
            Restoring from <code>{{ runtime.restoreFrom }}</code>
          </div>
          <div v-if="runtime.restoreCaveats && runtime.restoreCaveats.length" class="mt-3">
            <div class="small fw-semibold">Checkpoint &amp; restore caveats</div>
            <ul class="small mb-0">
              <li v-for="(caveat, index) in runtime.restoreCaveats" :key="index">{{ caveat }}</li>
            </ul>
          </div>
          <div v-if="runtime.cracJvmArgs && runtime.cracJvmArgs.length" class="mt-3">
            <div class="small fw-semibold">CRaC JVM arguments</div>
            <ul class="small mb-0 font-monospace">
              <li v-for="(arg, index) in runtime.cracJvmArgs" :key="index">{{ arg }}</li>
            </ul>
          </div>
          <div class="small text-muted mt-3">
            Learn more in the
            <a
              href="https://docs.spring.io/spring-framework/reference/integration/checkpoint-restore.html"
              rel="noopener noreferrer"
              target="_blank"
              >Spring CRaC reference</a
            >
            and the
            <a href="https://crac.org/" rel="noopener noreferrer" target="_blank">Project CRaC</a> docs.
          </div>
        </div>
      </div>

      <div v-if="hasGeneratedFiles" class="card mb-3">
        <div class="card-header">
          <h3><i class="bi bi-box-seam me-1"></i>Container assets</h3>
        </div>
        <div class="card-body">
          <p class="small text-muted mb-3">
            Generate a CRaC-enabled container for this application: a multi-stage
            <code>Dockerfile-crac</code> that builds with a plain JDK and runs on a CRaC-enabled BellSoft Liberica JDK,
            plus the <code>checkpoint-and-run.sh</code> entrypoint it relies on. Download them, or write them directly
            into the project root when running from an exploded build. Each write is fail-closed and never overwrites a
            file BootUI did not generate.
          </p>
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
                  <p class="small text-muted mb-3">
                    Writes both <code>Dockerfile-crac</code> and <code>checkpoint-and-run.sh</code> into the project
                    root in a single step.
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
                    <ul v-if="bothInstallResult.dockerfile || bothInstallResult.entrypoint" class="mb-0 mt-1 ps-3">
                      <li v-if="bothInstallResult.dockerfile">
                        <code>Dockerfile-crac</code> — {{ bothInstallResult.dockerfile.message }}
                      </li>
                      <li v-if="bothInstallResult.entrypoint">
                        <code>checkpoint-and-run.sh</code> — {{ bothInstallResult.entrypoint.message }}
                      </li>
                    </ul>
                  </div>
                  <div v-else-if="!canWriteBoth" class="small text-muted mb-0">
                    Direct write unavailable: writing both files requires the application to run from an exploded build
                    (for example <code>mvn spring-boot:run</code> or an IDE) rather than a packaged jar.
                  </div>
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
                  <span class="fw-semibold">Dockerfile-crac</span>
                </button>
              </h2>
              <div :class="['accordion-collapse collapse', {show: openArtifact === 'dockerfile'}]">
                <div class="accordion-body">
                  <div class="d-flex gap-2 mb-3">
                    <a
                      v-if="dockerfile?.content"
                      :href="resolveBootUiApiUrl('api/crac/dockerfile')"
                      class="btn btn-outline-primary btn-sm"
                      download="Dockerfile-crac"
                    >
                      <i class="bi bi-download me-1"></i>Download
                    </a>
                    <SpinnerButton
                      v-if="dockerfile && dockerfile.installable"
                      :loading="installingDockerfile"
                      :disabled="installingDockerfile || readOnly"
                      :title="dockerfile.installPath"
                      class="btn btn-primary btn-sm"
                      type="button"
                      label="Write into project"
                      loading-label="Writing..."
                      @click="installDockerfile"
                    />
                  </div>
                  <p class="small text-muted mb-2">
                    A multi-stage CRaC build: it packages the app with a plain JDK and runs it on a CRaC-enabled JDK,
                    taking a checkpoint on the first start and restoring it afterwards.
                  </p>
                  <div v-if="dockerInstallResult" :class="dockerInstallResultClass" class="alert py-2 small mb-2">
                    {{ dockerInstallResult.message }}
                  </div>
                  <div
                    v-else-if="dockerfile && dockerfile.installable && dockerfile.installPath"
                    class="small text-muted mb-2"
                  >
                    Detected source tree: write saves to <code>{{ dockerfile.installPath }}</code>.
                  </div>
                  <div
                    v-else-if="dockerfile && !dockerfile.installable && dockerfile.installPath"
                    class="small text-muted mb-2"
                  >
                    Direct write unavailable: {{ dockerfile.installPath }}
                  </div>
                  <pre
                    v-if="dockerfile && dockerfile.content"
                    class="bg-body-tertiary border rounded p-2 mb-0 small"
                    style="max-height: 16rem; overflow: auto"
                  ><code>{{ dockerfile.content }}</code></pre>
                </div>
              </div>
            </div>

            <div class="accordion-item">
              <h2 class="accordion-header">
                <button
                  :class="['accordion-button', {collapsed: openArtifact !== 'entrypoint'}]"
                  :aria-expanded="openArtifact === 'entrypoint'"
                  type="button"
                  @click="toggleArtifact('entrypoint')"
                >
                  <span class="fw-semibold">checkpoint-and-run.sh</span>
                </button>
              </h2>
              <div :class="['accordion-collapse collapse', {show: openArtifact === 'entrypoint'}]">
                <div class="accordion-body">
                  <div class="d-flex gap-2 mb-3">
                    <a
                      class="btn btn-outline-primary btn-sm"
                      download="checkpoint-and-run.sh"
                      :href="resolveBootUiApiUrl('api/crac/entrypoint')"
                    >
                      <i class="bi bi-download me-1"></i>Download
                    </a>
                    <SpinnerButton
                      v-if="entrypoint && entrypoint.installable"
                      :loading="installingEntrypoint"
                      :disabled="installingEntrypoint || readOnly"
                      :title="entrypoint.installPath"
                      class="btn btn-primary btn-sm"
                      type="button"
                      label="Write into project"
                      loading-label="Writing..."
                      @click="installEntrypoint"
                    />
                  </div>
                  <p class="small text-muted mb-2">
                    The container entrypoint referenced by <code>Dockerfile-crac</code>. It takes a CRaC checkpoint via
                    <code>spring.context.checkpoint=onRefresh</code> on the first start and restores it on later starts.
                  </p>
                  <div
                    v-if="entrypointInstallResult"
                    :class="entrypointInstallResultClass"
                    class="alert py-2 small mb-2"
                  >
                    {{ entrypointInstallResult.message }}
                  </div>
                  <div
                    v-else-if="entrypoint && entrypoint.installable && entrypoint.installPath"
                    class="small text-muted mb-2"
                  >
                    Detected source tree: write saves to <code>{{ entrypoint.installPath }}</code>.
                  </div>
                  <div
                    v-else-if="entrypoint && !entrypoint.installable && entrypoint.installPath"
                    class="small text-muted mb-2"
                  >
                    Direct write unavailable: {{ entrypoint.installPath }}
                  </div>
                  <pre
                    v-if="entrypoint && entrypoint.content"
                    class="bg-body-tertiary border rounded p-2 mb-0 small"
                    style="max-height: 16rem; overflow: auto"
                  ><code>{{ entrypoint.content }}</code></pre>
                </div>
              </div>
            </div>
          </div>
        </div>
      </div>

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

      <div class="row g-3 mb-3">
        <div class="col-md-4">
          <div class="card h-100">
            <div class="card-body">
              <div class="text-muted small">Scan status</div>
              <div class="mt-2">
                <span :class="scanStatusBadgeClass(report.scan.status)" class="badge fs-6">
                  {{ scanStatusLabel(report.scan.status) }}
                </span>
              </div>
              <div v-if="scanTime()" class="small text-muted">Scanned at {{ scanTime() }}</div>
            </div>
          </div>
        </div>
        <div class="col-md-4">
          <div class="card h-100">
            <div class="card-body">
              <div class="text-muted small">Checks run</div>
              <div class="display-6">{{ report.checksRun }}</div>
            </div>
          </div>
        </div>
        <div class="col-md-4">
          <div class="card h-100">
            <div class="card-body">
              <div class="text-muted small">Concerns to review</div>
              <div class="display-6">{{ report.findingsFound }}</div>
            </div>
          </div>
        </div>
      </div>

      <div class="mb-3">
        <ReadinessSeverityCard
          :has-scan-data="hasScanData"
          :severity-counts="report.severityCounts"
          badge-col-class="col-3 col-md-2"
        />
      </div>

      <ReadinessConcernsCard
        :report="report"
        :has-scan-data="hasScanData"
        empty-icon="bi-camera"
        :empty-title="emptyFindingsTitle"
        empty-hint="An actual checkpoint/restore run on a CRaC-enabled JDK remains the best way to verify readiness."
      />
    </template>
  </div>
</template>
