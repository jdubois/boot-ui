<script setup>
import {computed} from 'vue'
import MemoryOffloadButton from './components/MemoryOffloadButton.vue'
import PanelHeader from './components/PanelHeader.vue'
import PanelSkeleton from './components/PanelSkeleton.vue'
import StartupCheckCard from './components/StartupCheckCard.vue'
import UnavailableState from './components/UnavailableState.vue'
import {useCopyToClipboard} from '../utils/useCopyToClipboard.js'
import {confidenceBadgeClass, formatBytes, useMemoryReport} from '../utils/memoryReport.js'

const {
  data,
  error,
  lastUpdated,
  totalMemoryMb,
  threadCount,
  headRoomPercent,
  kubernetesBurstableEnabled,
  kubernetesActuatorEnabled,
  autoRefresh,
  loading,
  initialLoading,
  load
} = useMemoryReport({endpoint: 'api/jvm-tuning', tuningInputs: true})
const {copiedKey, copyToClipboard} = useCopyToClipboard(2000)

const virtualThreadsProperty = computed(() => data.value?.calculation?.virtualThreadsProperty ?? null)
const virtualThreadsActive = computed(() => data.value?.calculation?.virtualThreadsEnabled === true)
const kubernetesRecommendationAvailable = computed(() => {
  const recommendation = data.value?.kubernetes
  return Boolean(recommendation?.yaml) && recommendation.qosClass !== 'Unavailable'
})
const kubernetesRequestBelowLimit = computed(() => {
  const recommendation = data.value?.kubernetes
  return kubernetesRecommendationAvailable.value
    ? recommendation.requestMemoryBytes < recommendation.limitMemoryBytes
    : false
})
const kubernetesUnavailableMessage = computed(() =>
  data.value?.calculation?.valid
    ? 'Kubernetes recommendation is unavailable. Review the sizing notes below.'
    : 'Adjust calculator inputs until a valid heap is available.'
)

const breakdown = computed(() => {
  const c = data.value?.calculation
  if (!c) return []
  const segments = [
    {key: 'heap', label: 'Heap', bytes: c.heapBytes, color: '#198754', textColor: '#ffffff'},
    {key: 'metaspace', label: 'Metaspace', bytes: c.metaspaceBytes, color: '#0d6efd', textColor: '#ffffff'},
    {key: 'codeCache', label: 'Code cache', bytes: c.codeCacheBytes, color: '#6610f2', textColor: '#ffffff'},
    {key: 'directMemory', label: 'Direct', bytes: c.directMemoryBytes, color: '#fd7e14', textColor: '#212529'},
    {key: 'stacks', label: 'Thread stacks', bytes: c.stackBytesTotal, color: '#ffc107', textColor: '#212529'},
    {key: 'headroom', label: 'Headroom', bytes: c.headRoomBytes, color: '#6c757d', textColor: '#ffffff'}
  ]
  const total = segments.reduce((sum, s) => sum + Math.max(0, s.bytes || 0), 0)
  return segments.map((s) => ({
    ...s,
    bytes: Math.max(0, s.bytes || 0),
    percent: total > 0 ? (Math.max(0, s.bytes || 0) / total) * 100 : 0
  }))
})

function stepTotal(delta) {
  const next = Math.max(128, Math.min(65536, (totalMemoryMb.value || 0) + delta))
  totalMemoryMb.value = next
}

async function copyOptions() {
  if (data.value?.suggestedJvmOptions) {
    await copyToClipboard(data.value.suggestedJvmOptions, 'jvm-options')
  }
}

async function copyKubernetesYaml() {
  if (kubernetesRecommendationAvailable.value) {
    await copyToClipboard(data.value.kubernetes.yaml, 'kubernetes-yaml')
  }
}

function formatPercentage(value) {
  if (value == null) return '—'
  return `${Number(value)
    .toFixed(3)
    .replace(/\.?0+$/, '')}%`
}

function formatMiB(bytes) {
  return `${(bytes / (1024 * 1024)).toFixed(3).replace(/\.?0+$/, '')} MiB`
}
</script>

<template>
  <div>
    <PanelHeader
      icon="bi-sliders2-vertical"
      title="JVM Tuning"
      subtitle="Review current JVM arguments, plan bare-metal JVM options, and calculate Kubernetes memory sizing."
      :loading="loading"
      :error="error"
      :last-fetched="lastUpdated ? lastUpdated.getTime() : null"
      v-model:auto-refresh="autoRefresh"
      @refresh="load"
    >
      <template #actions>
        <MemoryOffloadButton @offloaded="load" />
      </template>
    </PanelHeader>

    <PanelSkeleton v-if="initialLoading" />

    <template v-else-if="data">
      <div v-if="data.jvmInputArguments && data.jvmInputArguments.length" class="card mb-4">
        <div class="card-header"><i class="bi bi-terminal me-2"></i>Current JVM Arguments</div>
        <div class="card-body">
          <ul class="list-unstyled mb-0">
            <li v-for="arg in data.jvmInputArguments" :key="arg" class="mb-1">
              <code class="text-secondary">{{ arg }}</code>
            </li>
          </ul>
        </div>
      </div>
      <div v-else class="card mb-4">
        <div class="card-header"><i class="bi bi-terminal me-2"></i>Current JVM Arguments</div>
        <div class="card-body text-muted small">No explicit JVM arguments were passed at startup.</div>
      </div>

      <div
        v-if="data.calculation && virtualThreadsProperty"
        :class="['alert mb-4 virtual-threads-status', virtualThreadsActive ? 'alert-info' : 'alert-warning']"
      >
        <div class="d-flex gap-2">
          <i :class="['bi', virtualThreadsActive ? 'bi-info-circle' : 'bi-exclamation-triangle', 'flex-shrink-0']"></i>
          <div>
            <div class="fw-semibold mb-1">Virtual threads {{ virtualThreadsActive ? 'enabled' : 'not enabled' }}</div>
            <template v-if="virtualThreadsActive">
              <p class="small mb-2">
                This application is running with <code>{{ virtualThreadsProperty }}=true</code>. Virtual threads
                decouple blocking-request concurrency from the platform-thread count, but the calculator keeps a
                conservative platform-thread reserve and 1 MiB stacks because carrier and JVM helper threads still use
                native stacks.
              </p>
            </template>
            <template v-else>
              <p class="small mb-2">
                <code>{{ virtualThreadsProperty }}=true</code> is not active for this application. On Java 21+, consider
                virtual threads for services dominated by blocking request or task-executor work, then verify
                throughput, pinning, and memory under representative load.
              </p>
              <p class="small mb-0">
                BootUI always uses the conservative platform-thread sizing model and never adds this application
                property to generated JVM options.
              </p>
            </template>
          </div>
        </div>
      </div>

      <div v-if="data.calculation" class="card mb-4 border-primary">
        <div class="card-header bg-primary text-white d-flex justify-content-between align-items-center">
          <span><i class="bi bi-calculator me-2"></i>Bare metal JVM calculator</span>
          <small class="text-white-50">Plan a fixed JVM process budget</small>
        </div>
        <div class="card-body">
          <p class="text-muted small mb-3">
            For a dedicated server or VM, heap is fixed after subtracting modeled metaspace, code cache, direct memory,
            platform-thread stacks, and operator-selected headroom. Metaspace uses the larger of the class-count model
            and observed committed metadata plus 25%, when available. Direct memory uses the Paketo 10 MiB fallback or
            the current observed usage, whichever is larger.
          </p>

          <div class="row g-3 mb-3">
            <div class="col-md-5">
              <label class="form-label small fw-semibold" for="jvm-target-memory">
                Target JVM process memory (MiB)
              </label>
              <div class="input-group input-group-sm">
                <button aria-label="Decrease" class="btn btn-outline-secondary" type="button" @click="stepTotal(-64)">
                  −
                </button>
                <input
                  id="jvm-target-memory"
                  v-model.number="totalMemoryMb"
                  class="form-control text-center"
                  max="65536"
                  min="128"
                  step="64"
                  type="number"
                />
                <button aria-label="Increase" class="btn btn-outline-secondary" type="button" @click="stepTotal(64)">
                  +
                </button>
                <span class="input-group-text">MiB</span>
              </div>
            </div>
            <div class="col-md-4">
              <label class="form-label small fw-semibold" for="jvm-thread-budget">
                Platform thread budget
                <span class="text-muted fw-normal"> (currently {{ data.calculation.liveThreadCount }}) </span>
              </label>
              <input
                id="jvm-thread-budget"
                v-model.number="threadCount"
                class="form-control form-control-sm"
                max="10000"
                min="1"
                step="10"
                type="number"
              />
            </div>
            <div class="col-md-3">
              <label class="form-label small fw-semibold" for="jvm-headroom">Headroom (%)</label>
              <input
                id="jvm-headroom"
                v-model.number="headRoomPercent"
                class="form-control form-control-sm"
                max="30"
                min="0"
                step="1"
                type="number"
              />
            </div>
          </div>

          <div v-if="!data.calculation.valid" class="alert alert-warning small mb-3">
            <i class="bi bi-exclamation-triangle me-1"></i>{{ data.calculation.error }}
          </div>

          <template v-else>
            <div aria-label="Memory breakdown" class="progress breakdown-bar mb-2" role="img" style="height: 24px">
              <div
                v-for="seg in breakdown"
                :key="seg.key"
                :style="{width: seg.percent + '%', backgroundColor: seg.color, color: seg.textColor}"
                :title="seg.label + ': ' + formatBytes(seg.bytes)"
                class="progress-bar"
              >
                <span v-if="seg.percent >= 8" class="small">{{ seg.label }}</span>
              </div>
            </div>
            <div class="d-flex flex-wrap gap-3 small mb-2">
              <div v-for="seg in breakdown" :key="'leg-' + seg.key" class="d-flex align-items-center">
                <span :style="{backgroundColor: seg.color}" class="legend-swatch me-1"></span>
                <span class="text-muted me-1">{{ seg.label }}:</span>
                <span class="fw-semibold">{{ formatBytes(seg.bytes) }}</span>
              </div>
            </div>
            <div class="small text-muted">
              Currently {{ data.calculation.liveLoadedClassCount.toLocaleString() }} classes loaded · class model uses
              {{ data.calculation.loadedClasses.toLocaleString() }} classes with a 25% starting allowance ·
              {{ data.calculation.stackBytesPerThread / 1024 }} KiB per platform thread
            </div>
          </template>
        </div>
      </div>

      <div class="card mb-4 border-primary">
        <div class="card-header bg-primary text-white d-flex justify-content-between align-items-center">
          <span><i class="bi bi-rocket-takeoff me-2"></i>Bare metal JVM options</span>
          <button
            :class="{'btn-success': copiedKey === 'jvm-options'}"
            :disabled="!data.calculation || !data.calculation.valid"
            class="btn btn-sm btn-light"
            @click="copyOptions"
          >
            <i :class="['bi', copiedKey === 'jvm-options' ? 'bi-check-lg' : 'bi-clipboard', 'me-1']"></i>
            {{ copiedKey === 'jvm-options' ? 'Copied!' : 'Copy' }}
          </button>
        </div>
        <div class="card-body">
          <p class="text-muted small mb-2">
            Generated as a starting point for a dedicated host. <code>-Xms == -Xmx</code> fixes the modeled heap; the
            running JVM's collector stays unchanged, and workload-specific GC, string deduplication, compact-header,
            direct-memory-cap, pre-touch, and OOM policy flags are intentionally omitted.
          </p>
          <pre
            :class="{'opacity-50': data.calculation && !data.calculation.valid}"
            class="bg-dark text-light rounded p-3 mb-0 options-box"
          ><code>{{ data.suggestedJvmOptions || '—' }}</code></pre>
          <div class="mt-2">
            <span class="badge text-bg-secondary me-1"><i class="bi bi-calculator me-1"></i>Sizing model</span>
            <span class="badge text-bg-secondary me-1"><i class="bi bi-gear me-1"></i>Collector unchanged</span>
            <span class="badge text-bg-secondary me-1"><i class="bi bi-memory me-1"></i>Fixed heap</span>
          </div>
        </div>
      </div>

      <div v-if="data.kubernetes" class="card mb-4 border-success">
        <div class="card-header bg-success text-white d-flex justify-content-between align-items-center">
          <span><i class="bi bi-box-seam me-2"></i>Kubernetes calculator</span>
          <span :class="['badge', confidenceBadgeClass(data.kubernetes.confidence)]">
            {{ data.kubernetes.confidence }} model confidence
          </span>
        </div>
        <div class="card-body">
          <p class="text-muted small mb-3">
            Uses the calculator total as the hard Kubernetes memory limit. By default, the generated manifest sets
            <code>requests.memory == limits.memory</code>; Kubernetes only assigns Guaranteed QoS when every container
            also has equal, non-zero CPU request and limit. The Burstable toggle changes only the memory request and can
            refuse an infeasible floor. The snippet requests heap sizing through
            <code>MaxRAMPercentage</code>/<code>MinRAMPercentage</code>/<code>InitialRAMPercentage</code> instead of
            fixed <code>-Xmx</code>/<code>-Xms</code>.
          </p>

          <div class="row g-3 mb-3">
            <div class="col-lg-6">
              <div class="border rounded p-3 h-100">
                <div class="d-flex justify-content-between gap-3">
                  <div>
                    <div class="fw-semibold">Burstable resources</div>
                    <div class="text-muted small">
                      Off by default. Uses the snapshot margin and a floor of modeled heap plus observed non-heap
                      committed, keeping the same limit. If the floor cannot fit, no snippet is generated. Use only when
                      your cluster intentionally overcommits memory.
                    </div>
                  </div>
                  <div class="form-check form-switch mb-0 flex-shrink-0">
                    <input
                      id="kubernetesBurstableEnabled"
                      v-model="kubernetesBurstableEnabled"
                      class="form-check-input"
                      type="checkbox"
                    />
                    <label class="form-check-label small fw-semibold" for="kubernetesBurstableEnabled">
                      {{ kubernetesBurstableEnabled ? 'On' : 'Off' }}
                    </label>
                  </div>
                </div>
              </div>
            </div>
            <div class="col-lg-6">
              <div class="border rounded p-3 h-100">
                <div class="d-flex justify-content-between gap-3">
                  <div>
                    <div class="fw-semibold">Kubernetes health probes</div>
                    <div class="text-muted small">
                      Initialized from the current health capability. The fragment uses framework-default paths and the
                      named container port <code>http</code>; verify both when application or management settings
                      differ.
                    </div>
                  </div>
                  <div class="form-check form-switch mb-0 flex-shrink-0">
                    <input
                      id="kubernetesActuatorEnabled"
                      v-model="kubernetesActuatorEnabled"
                      class="form-check-input"
                      type="checkbox"
                    />
                    <label class="form-check-label small fw-semibold" for="kubernetesActuatorEnabled">
                      {{ kubernetesActuatorEnabled ? 'On' : 'Off' }}
                    </label>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <div v-if="data.kubernetes.detectedContainerLimitMemory" class="alert alert-light border small mb-3">
            <i class="bi bi-hdd-network me-1"></i>
            Detected cgroup memory limit:
            <strong>{{ data.kubernetes.detectedContainerLimitMemory }}</strong>
          </div>

          <div class="row g-3 mb-3">
            <div class="col-md">
              <div class="border rounded p-3 h-100">
                <div class="text-muted small">Request memory</div>
                <div class="fs-5 fw-semibold">
                  {{ kubernetesRecommendationAvailable ? data.kubernetes.requestMemory : '—' }}
                </div>
                <div v-if="kubernetesRecommendationAvailable" class="text-muted small">
                  {{ kubernetesRequestBelowLimit ? 'Burstable scheduling request' : 'Memory request equals limit' }}
                </div>
                <div v-else class="text-muted small">No memory request generated</div>
              </div>
            </div>
            <div class="col-md">
              <div class="border rounded p-3 h-100">
                <div class="text-muted small">Limit memory</div>
                <div class="fs-5 fw-semibold">{{ data.kubernetes.limitMemory }}</div>
                <div class="text-muted small">Container OOM boundary</div>
              </div>
            </div>
            <div class="col-md">
              <div class="border rounded p-3 h-100">
                <div class="text-muted small">Heap percentage</div>
                <div class="fs-5 fw-semibold">
                  {{ kubernetesRecommendationAvailable ? formatPercentage(data.kubernetes.maxRamPercentage) : '—' }}
                </div>
                <template v-if="kubernetesRecommendationAvailable">
                  <div class="text-muted small">Max/Min RAM percentage</div>
                  <div class="text-muted small">
                    Initial RAM percentage: {{ formatPercentage(data.kubernetes.initialRamPercentage) }}
                  </div>
                  <div v-if="data.calculation?.valid" class="small mt-2 kubernetes-heap-model">
                    <strong>MODEL: {{ formatMiB(data.calculation.heapBytes) }} heap</strong>
                    <div>Assumes {{ formatMiB(data.kubernetes.limitMemoryBytes) }} memory limit</div>
                  </div>
                </template>
                <div v-else class="text-muted small">No heap percentage generated</div>
              </div>
            </div>
            <div class="col-md">
              <div class="border rounded p-3 h-100">
                <div class="text-muted small">Pod QoS</div>
                <div class="fs-5 fw-semibold">
                  {{ kubernetesRecommendationAvailable ? data.kubernetes.qosClass : 'Unavailable' }}
                </div>
                <div v-if="kubernetesRecommendationAvailable" class="text-muted small">
                  {{ kubernetesRequestBelowLimit ? 'Determined by memory settings' : 'CPU settings also required' }}
                </div>
                <div v-else class="text-muted small">No QoS recommendation</div>
              </div>
            </div>
            <div class="col-md">
              <div class="border rounded p-3 h-100">
                <div class="text-muted small">Observed baseline</div>
                <div class="fs-5 fw-semibold">{{ data.kubernetes.currentSnapshotMemory }}</div>
                <div class="text-muted small">cgroup total when available; JVM-pool fallback otherwise</div>
              </div>
            </div>
          </div>

          <p v-if="kubernetesRecommendationAvailable" class="small text-muted kubernetes-heap-guidance">
            Recalculate and replace the snippet whenever the memory limit changes. This MODEL is not actual JVM
            <code>-Xmx</code> or a peak-workload guarantee: JVM alignment/rounding and merged launcher flags can change
            the effective heap. Verify the final JVM settings in your target image.
          </p>

          <div class="d-flex justify-content-between align-items-center mb-2">
            <div class="small fw-semibold">Deployment snippet</div>
            <button
              :class="{'btn-success': copiedKey === 'kubernetes-yaml'}"
              :disabled="!kubernetesRecommendationAvailable"
              class="btn btn-sm btn-outline-success"
              @click="copyKubernetesYaml"
            >
              <i :class="['bi', copiedKey === 'kubernetes-yaml' ? 'bi-check-lg' : 'bi-clipboard', 'me-1']"></i>
              {{ copiedKey === 'kubernetes-yaml' ? 'Copied!' : 'Copy YAML' }}
            </button>
          </div>
          <pre
            :class="{'opacity-50': !kubernetesRecommendationAvailable}"
            class="bg-dark text-light rounded p-3 mb-3 options-box"
          ><code>{{ kubernetesRecommendationAvailable ? data.kubernetes.yaml : kubernetesUnavailableMessage }}</code></pre>

          <div v-if="data.kubernetes.warnings?.length" class="alert alert-info small mb-0">
            <div class="fw-semibold mb-1"><i class="bi bi-info-circle me-1"></i>Sizing notes</div>
            <ul class="mb-0 ps-3">
              <li v-for="warning in data.kubernetes.warnings" :key="warning">{{ warning }}</li>
            </ul>
          </div>
        </div>
      </div>

      <StartupCheckCard />
    </template>

    <UnavailableState v-else-if="!error" message="Tuning advisor data is unavailable. Retry or refresh this panel." />
  </div>
</template>

<style scoped>
.options-box {
  font-size: 0.85rem;
  white-space: pre-wrap;
  word-break: break-all;
}

.breakdown-bar .progress-bar {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-weight: 500;
}

.legend-swatch {
  display: inline-block;
  width: 12px;
  height: 12px;
  border-radius: var(--bootui-radius-xs);
}
</style>
