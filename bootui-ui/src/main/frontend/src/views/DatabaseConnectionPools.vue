<script setup>
import {apiFetch, getJson} from '../api.js'
import {computed, inject, ref, watch} from 'vue'
import {formatNumber, shortName} from '../utils/format.js'
import {insightsUsable} from '../utils/insightsPanel.js'
import {describeLoadError} from '../utils/loadError.js'
import PanelHeader from './components/PanelHeader.vue'
import FoldedInsightsLink from './components/FoldedInsightsLink.vue'
import LowFootprintBanner from './components/LowFootprintBanner.vue'
import PanelSkeleton from './components/PanelSkeleton.vue'
import PoolSizingGuidance from './components/PoolSizingGuidance.vue'
import {useAutoRefresh} from '../utils/useAutoRefresh.js'

const props = defineProps({
  panel: {type: Object, default: null}
})

const panels = inject('panels', ref(null))
const runtimeInsightsAvailable = computed(() => insightsUsable(panels.value))

const report = ref(null)
const error = ref(null)
const sizingReport = ref(null)
const sizingLoading = ref(false)
const sizingError = ref(null)
const selectedName = ref('')
const history = ref([])
const lastUpdated = ref(null)
let sizingRequestSeq = 0

const SERIES = [
  // Categorical chart series read from the theme tokens so both shells stay legible.
  {key: 'active', label: 'Active', color: 'var(--bootui-danger)'},
  {key: 'idle', label: 'Idle', color: 'var(--bootui-chart-calls)'},
  {key: 'total', label: 'Total', color: 'var(--bootui-chart-input)'},
  {key: 'pending', label: 'Pending', color: 'var(--bootui-chart-vector)'}
]

const pools = computed(() => report.value?.pools ?? [])

const selectedPool = computed(() => pools.value.find((pool) => poolKey(pool) === selectedName.value) || null)

const selectedSizing = computed(() => {
  const pool = selectedPool.value
  const candidates = sizingReport.value?.pools ?? []
  if (!pool || !candidates.length) return null
  return (
    candidates.find((item) => item.beanName && item.beanName === pool.beanName) ||
    candidates.find((item) => item.poolName && item.poolName === pool.poolName) ||
    null
  )
})

const panelStatusKnown = computed(() => props.panel !== null)
const panelUnavailable = computed(() => props.panel?.enabled === false || props.panel?.available === false)
const endpointAvailable = computed(() => panelStatusKnown.value && !panelUnavailable.value)
const unavailableReason = computed(() => {
  if (props.panel?.enabled === false) {
    return 'Panel is disabled via bootui.panels.database-connection-pools.enabled=false'
  }
  return props.panel?.unavailableReason || 'No supported JDBC connection pool is available for this application.'
})
const headerSubtitle = computed(() => {
  if (report.value) {
    return `${pools.value.length} database pool${pools.value.length === 1 ? '' : 's'} · read-only`
  }
  if (panelUnavailable.value) {
    return 'Database pool metrics unavailable for this application'
  }
  return 'Read-only JDBC pool metrics'
})

const chartMax = computed(() => {
  let max = 1
  for (const point of history.value) {
    for (const series of SERIES) {
      max = Math.max(max, point[series.key] ?? 0)
    }
  }
  return max
})

function chartPath(key) {
  const points = history.value
  if (points.length < 2) return ''
  const max = chartMax.value
  return points
    .map((point, index) => {
      const x = (index / (points.length - 1)) * 100
      const y = 44 - ((point[key] ?? 0) / max) * 40
      return `${index === 0 ? 'M' : 'L'} ${x.toFixed(2)} ${y.toFixed(2)}`
    })
    .join(' ')
}

function poolKey(pool) {
  return pool.poolName || pool.beanName
}

async function fetchSizing() {
  if (!endpointAvailable.value) return
  const seq = ++sizingRequestSeq
  sizingLoading.value = true
  sizingError.value = null
  try {
    const next = await getJson('api/database-connection-pools/sizing')
    if (seq !== sizingRequestSeq) return
    sizingReport.value = next
  } catch (e) {
    if (seq !== sizingRequestSeq) return
    sizingError.value = describeLoadError(e, 'Unable to load pool sizing guidance')
  } finally {
    if (seq === sizingRequestSeq) {
      sizingLoading.value = false
    }
  }
}

async function fetchPools() {
  if (!endpointAvailable.value) return
  error.value = null
  try {
    report.value = await getJson('api/database-connection-pools/pools')
    lastUpdated.value = Date.now()
    if (!pools.value.length) {
      selectedName.value = ''
      history.value = []
      sizingReport.value = null
      sizingError.value = null
      return
    }
    if (!selectedPool.value) {
      resetSelectedPool(poolKey(pools.value[0]))
    }
    await Promise.all([loadSnapshot(), fetchSizing()])
  } catch (e) {
    error.value = describeLoadError(e, 'Unable to load database connection pools')
  }
}

function resetSelectedPool(name) {
  selectedName.value = name
  history.value = []
}

function selectPool(name) {
  if (selectedName.value === name) return
  resetSelectedPool(name)
  loadSnapshot()
}

async function loadSnapshot() {
  const pool = selectedPool.value
  if (!endpointAvailable.value || !pool || !pool.available || !pool.poolName) return
  try {
    const res = await apiFetch(`api/database-connection-pools/pools/${encodeURIComponent(pool.poolName)}/snapshot`)
    if (!res.ok) return
    const snapshot = await res.json()
    history.value = [
      ...history.value,
      {
        active: snapshot.active,
        idle: snapshot.idle,
        total: snapshot.total,
        pending: snapshot.pending
      }
    ].slice(-60)
    lastUpdated.value = Date.now()
  } catch {
    // Transient polling failures are ignored; the next tick retries.
  }
}

function poolSubtitle(pool) {
  const parts = [pool.implementation, pool.driverClassName ? shortName(pool.driverClassName) : null].filter(Boolean)
  return parts.length ? parts.join(' · ') : shortName(pool.driverClassName)
}

function formatFlag(value) {
  if (value === null || value === undefined) return '—'
  return value ? 'yes' : 'no'
}

function formatMillis(value) {
  if (value === null || value === undefined || value < 0) return '—'
  if (value === 0) return 'disabled'
  if (value >= 1000) return `${(value / 1000).toLocaleString(undefined, {maximumFractionDigits: 1})} s`
  return `${value} ms`
}

const currentSnapshot = computed(() => history.value[history.value.length - 1] || null)

const {autoRefresh, loading, initialLoading, load, stopAutoRefresh} = useAutoRefresh(fetchPools, {
  enabled: endpointAvailable,
  initialLoading: false
})

watch(
  endpointAvailable,
  (available) => {
    if (available) {
      return
    }
    stopAutoRefresh()
    sizingRequestSeq++
    error.value = null
    report.value = null
    sizingReport.value = null
    sizingLoading.value = false
    sizingError.value = null
    selectedName.value = ''
    history.value = []
    lastUpdated.value = null
  },
  {immediate: true}
)
</script>

<template>
  <div>
    <PanelHeader
      icon="bi-hdd-network"
      title="Database Connection Pools"
      :subtitle="headerSubtitle"
      :loading="endpointAvailable && loading"
      :error="endpointAvailable ? error : null"
      :last-fetched="lastUpdated"
      :refreshable="endpointAvailable"
      :auto-refreshable="endpointAvailable"
      v-model:auto-refresh="autoRefresh"
      @refresh="load"
    />

    <PanelSkeleton v-if="!panelStatusKnown || initialLoading" />

    <div v-else-if="panelUnavailable" class="card border-warning-subtle mb-3">
      <div class="card-body d-flex align-items-start gap-3">
        <span class="text-warning fs-3"><i class="bi bi-info-circle"></i></span>
        <div>
          <h3 class="h5 mb-1">Database connection pool metrics are unavailable</h3>
          <p class="text-muted mb-2">
            BootUI can inspect active, idle, total, and pending connection counts when the application exposes a
            supported JDBC connection pool bean. This application does not currently provide one.
          </p>
          <div class="small">
            <span class="fw-semibold">Reason:</span>
            {{ unavailableReason }}
          </div>
        </div>
      </div>
    </div>

    <template v-else-if="report">
      <LowFootprintBanner class="mb-3" />
      <FoldedInsightsLink class="mb-3" theme="transactions" what="Connections each request held at once" />

      <div v-if="!pools.length" class="alert alert-secondary">
        No database connection pool beans were detected. Configure a JDBC datasource backed by a supported connection
        pool to inspect saturation here.
      </div>

      <div v-else class="row g-3">
        <div class="col-lg-4">
          <div class="card h-100">
            <div class="card-header"><h3>Pools</h3></div>
            <div class="list-group list-group-flush pool-list">
              <button
                v-for="pool in pools"
                :key="poolKey(pool)"
                :class="{active: poolKey(pool) === selectedName}"
                class="list-group-item list-group-item-action"
                type="button"
                @click="selectPool(poolKey(pool))"
              >
                <div class="d-flex justify-content-between align-items-start gap-2">
                  <span class="fw-semibold">{{ pool.poolName || pool.beanName }}</span>
                  <span v-if="pool.available" class="badge text-bg-success">live</span>
                  <span v-else class="badge text-bg-secondary">unavailable</span>
                </div>
                <div class="small text-muted">{{ poolSubtitle(pool) }}</div>
              </button>
            </div>
          </div>
        </div>

        <div class="col-lg-8">
          <div v-if="selectedPool" class="card mb-3">
            <div class="card-header d-flex flex-wrap justify-content-between align-items-start gap-2">
              <div>
                <code class="fs-6">{{ selectedPool.poolName || selectedPool.beanName }}</code>
                <div class="text-muted small">
                  bean: <code>{{ selectedPool.beanName }}</code>
                </div>
              </div>
              <span v-if="selectedPool.readOnly" class="badge text-bg-info">read-only datasource</span>
            </div>
            <div class="card-body">
              <div v-if="!selectedPool.available" class="alert alert-warning small mb-3">
                <i class="bi bi-exclamation-triangle me-1"></i>
                This pool is not reporting live metrics: {{ selectedPool.unavailableReason }}
              </div>

              <div v-else class="row g-3 align-items-stretch mb-3">
                <div class="col-md-4">
                  <div class="d-flex flex-wrap gap-2">
                    <span
                      v-for="series in SERIES"
                      :key="series.key"
                      class="badge"
                      :style="{backgroundColor: series.color}"
                    >
                      {{ series.label }}: {{ formatNumber(currentSnapshot?.[series.key]) }}
                    </span>
                  </div>
                  <div class="small text-muted mt-2">Sampled on each auto-refresh (last 60 points).</div>
                </div>
                <div class="col-md-8">
                  <div class="chart-box">
                    <svg
                      aria-label="Live connection pool graph"
                      preserveAspectRatio="none"
                      role="img"
                      viewBox="0 0 100 48"
                    >
                      <line class="chart-axis" x1="0" x2="100" y1="44" y2="44" />
                      <path
                        v-for="series in SERIES"
                        :key="series.key"
                        :d="chartPath(series.key)"
                        :stroke="series.color"
                        class="chart-line"
                        fill="none"
                      />
                    </svg>
                    <div v-if="history.length < 2" class="chart-empty text-muted small">
                      Waiting for another sample…
                    </div>
                  </div>
                </div>
              </div>

              <div class="table-responsive">
                <table class="table table-sm align-middle mb-0">
                  <tbody>
                    <tr>
                      <th class="text-muted" style="width: 14rem">JDBC URL</th>
                      <td>
                        <code>{{ selectedPool.jdbcUrl || '—' }}</code>
                      </td>
                    </tr>
                    <tr>
                      <th class="text-muted">Username</th>
                      <td>
                        <code>{{ selectedPool.username || '—' }}</code>
                      </td>
                    </tr>
                    <tr>
                      <th class="text-muted">Pool library</th>
                      <td>{{ selectedPool.implementation || '—' }}</td>
                    </tr>
                    <tr>
                      <th class="text-muted">Driver</th>
                      <td>
                        <code>{{ selectedPool.driverClassName || '—' }}</code>
                      </td>
                    </tr>
                    <tr>
                      <th class="text-muted">Sizing</th>
                      <td>
                        <span>
                          min idle {{ selectedPool.minimumIdle }} · max pool {{ selectedPool.maximumPoolSize }}
                        </span>
                        <RouterLink
                          v-if="runtimeInsightsAvailable"
                          :to="{
                            path: '/runtime-insights',
                            query: {
                              theme: 'transactions',
                              q: selectedPool.beanName || selectedPool.poolName,
                              all: '1'
                            }
                          }"
                          class="ms-2 small pool-sizing-link"
                        >
                          Sizing evidence → Runtime Insights
                        </RouterLink>
                      </td>
                    </tr>
                    <tr>
                      <th class="text-muted">Timeouts</th>
                      <td>
                        connection {{ formatMillis(selectedPool.connectionTimeoutMs) }} · validation
                        {{ formatMillis(selectedPool.validationTimeoutMs) }}
                      </td>
                    </tr>
                    <tr>
                      <th class="text-muted">Lifetime</th>
                      <td>
                        idle {{ formatMillis(selectedPool.idleTimeoutMs) }} · max lifetime
                        {{ formatMillis(selectedPool.maxLifetimeMs) }} · keepalive
                        {{ formatMillis(selectedPool.keepaliveTimeMs) }}
                      </td>
                    </tr>
                    <tr>
                      <th class="text-muted">Flags</th>
                      <td>
                        read-only {{ formatFlag(selectedPool.readOnly) }} · auto-commit
                        {{ formatFlag(selectedPool.autoCommit) }}
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </div>
          </div>

          <PoolSizingGuidance
            v-if="selectedPool"
            :error="sizingError"
            :framework="sizingReport?.framework || null"
            :loading="sizingLoading"
            :pool="selectedPool"
            :recommendation="selectedSizing"
            :runtime-insights-available="runtimeInsightsAvailable"
            @retry="fetchSizing"
          />

          <div v-else class="text-muted">Select a pool to inspect live connection usage.</div>
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.pool-list {
  max-height: 44rem;
  overflow: auto;
}

.chart-box {
  background: var(--bootui-surface-alt);
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-lg);
  min-height: 12rem;
  padding: 1rem;
  position: relative;
}

.chart-box svg {
  height: 10rem;
  width: 100%;
}

.chart-axis {
  stroke: var(--bootui-chart-grid);
  stroke-width: 0.5;
}

.chart-line {
  stroke-linecap: round;
  stroke-linejoin: round;
  stroke-width: 1.5;
}

.chart-empty {
  left: 1rem;
  position: absolute;
  top: 1rem;
}
</style>
