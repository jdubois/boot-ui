<script setup>
import {apiFetch, getJson} from '../api.js'
import {computed, inject, nextTick, ref, useId, watch} from 'vue'
import {formatNumber, shortName} from '../utils/format.js'
import {insightsUsable} from '../utils/insightsPanel.js'
import {describeLoadError} from '../utils/loadError.js'
import PanelHeader from './components/PanelHeader.vue'
import FoldedInsightsLink from './components/FoldedInsightsLink.vue'
import LowFootprintBanner from './components/LowFootprintBanner.vue'
import PanelSkeleton from './components/PanelSkeleton.vue'
import PanelTabs from './components/PanelTabs.vue'
import PoolSizingGuidance from './components/PoolSizingGuidance.vue'
import {useAutoRefresh} from '../utils/useAutoRefresh.js'

const props = defineProps({
  panel: {type: Object, default: null}
})

const tabPrefix = `pool-detail-${useId()}`
const activeTab = ref('sizing')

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
const selectorStripRef = ref(null)
let sizingRequestSeq = 0
let snapshotRequestSeq = 0

const SERIES = [
  // Categorical chart series read from the theme tokens so both shells stay legible.
  {key: 'active', label: 'Active', color: 'var(--bootui-danger)'},
  {key: 'idle', label: 'Idle', color: 'var(--bootui-chart-calls)'},
  {key: 'total', label: 'Total', color: 'var(--bootui-chart-input)'},
  {key: 'pending', label: 'Pending', color: 'var(--bootui-chart-vector)'}
]

const pools = computed(() => report.value?.pools ?? [])

const selectedPool = computed(() => pools.value.find((pool) => poolKey(pool) === selectedName.value) || null)

function sizingForPool(pool) {
  const candidates = sizingReport.value?.pools ?? []
  if (!pool || !candidates.length) return null
  return (
    candidates.find((item) => item.beanName && item.beanName === pool.beanName) ||
    candidates.find((item) => item.poolName && item.poolName === pool.poolName) ||
    null
  )
}

const selectedSizing = computed(() => sizingForPool(selectedPool.value))

const detailTabs = computed(() => {
  const rec = selectedSizing.value
  let chip = null
  if (rec?.status === 'CANDIDATE_EXPERIMENT' && rec.candidateMaximumPoolSize != null) {
    chip = `${rec.currentMaximumPoolSize ?? '—'} → ${rec.candidateMaximumPoolSize}`
  } else if (rec?.status === 'SHORTEN_HOLD_TIME_FIRST') {
    chip = 'Hold time'
  }
  return [
    {id: 'sizing', label: 'Pool sizing', icon: 'bi-sliders2-vertical', chip},
    {id: 'configuration', label: 'Configuration', icon: 'bi-table'}
  ]
})

const resolvedTab = computed(() =>
  detailTabs.value.some((tab) => tab.id === activeTab.value) ? activeTab.value : 'sizing'
)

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
  const hadFocusInStrip =
    typeof document !== 'undefined' &&
    document.activeElement instanceof HTMLElement &&
    Boolean(selectorStripRef.value?.contains(document.activeElement))
  try {
    report.value = await getJson('api/database-connection-pools/pools')
    lastUpdated.value = Date.now()
    if (!pools.value.length) {
      snapshotRequestSeq++
      selectedName.value = ''
      history.value = []
      sizingReport.value = null
      sizingError.value = null
      return
    }
    if (!selectedPool.value) {
      resetSelectedPool(poolKey(pools.value[0]))
    } else if (!selectedPool.value.available) {
      snapshotRequestSeq++
      history.value = []
    }
    if (hadFocusInStrip && pools.value.length <= 1) {
      await nextTick()
      document.getElementById(`${tabPrefix}-tab-${resolvedTab.value}`)?.focus()
    }
    await Promise.all([loadSnapshot(), fetchSizing()])
  } catch (e) {
    error.value = describeLoadError(e, 'Unable to load database connection pools')
  }
}

function resetSelectedPool(name) {
  snapshotRequestSeq++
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
  const targetKey = pool ? poolKey(pool) : ''
  if (!endpointAvailable.value || !pool || !pool.available || !pool.poolName) return
  const seq = ++snapshotRequestSeq
  try {
    const res = await apiFetch(`api/database-connection-pools/pools/${encodeURIComponent(pool.poolName)}/snapshot`)
    if (seq !== snapshotRequestSeq || !endpointAvailable.value || selectedName.value !== targetKey || !res.ok) return
    const snapshot = await res.json()
    if (seq !== snapshotRequestSeq || !endpointAvailable.value || selectedName.value !== targetKey) return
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
    snapshotRequestSeq++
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

      <template v-else>
        <div
          v-if="pools.length > 1"
          ref="selectorStripRef"
          aria-label="Connection pools"
          class="pool-pill-strip pool-list mb-3"
          data-testid="pool-selector-strip"
          role="group"
        >
          <button
            v-for="pool in pools"
            :key="poolKey(pool)"
            :aria-pressed="poolKey(pool) === selectedName ? 'true' : 'false'"
            :class="['pool-pill-btn', 'bootui-keyboard-target', {active: poolKey(pool) === selectedName}]"
            type="button"
            @click="selectPool(poolKey(pool))"
          >
            <span :class="['pool-pill-dot', pool.available ? 'is-live' : 'is-off']" aria-hidden="true"></span>
            <span v-if="pool.available" class="visually-hidden">live</span>
            <span class="font-monospace fw-semibold">{{ pool.poolName || pool.beanName }}</span>
            <span v-if="pool.poolName && pool.beanName && pool.poolName !== pool.beanName" class="pool-pill-bean small">
              ({{ pool.beanName }})
            </span>
            <span
              v-if="
                sizingForPool(pool)?.status === 'CANDIDATE_EXPERIMENT' &&
                sizingForPool(pool)?.candidateMaximumPoolSize != null
              "
              class="badge text-bg-primary pool-pill-signal font-monospace"
            >
              max → {{ sizingForPool(pool).candidateMaximumPoolSize }}
            </span>
            <span
              v-else-if="sizingForPool(pool)?.status === 'SHORTEN_HOLD_TIME_FIRST'"
              class="badge text-bg-warning pool-pill-signal"
            >
              hold time
            </span>
            <span v-if="!pool.available" class="badge text-bg-secondary">unavailable</span>
          </button>
        </div>

        <div v-if="selectedPool">
          <div class="card mb-3">
            <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
              <div class="d-flex flex-wrap align-items-center gap-2">
                <code class="fs-6">{{ selectedPool.poolName || selectedPool.beanName }}</code>
                <span class="text-muted small">
                  bean: <code>{{ selectedPool.beanName }}</code>
                </span>
                <span v-if="poolSubtitle(selectedPool)" class="text-muted small pool-subtitle">
                  · {{ poolSubtitle(selectedPool) }}
                </span>
                <span v-if="selectedPool.available" class="badge text-bg-success">live</span>
                <span v-else class="badge text-bg-secondary">unavailable</span>
                <span v-if="selectedPool.readOnly" class="badge text-bg-info">read-only datasource</span>
              </div>

              <div v-if="selectedPool.available" class="d-flex flex-wrap align-items-center gap-1">
                <span v-for="series in SERIES" :key="series.key" class="badge" :style="{backgroundColor: series.color}">
                  {{ series.label }}: {{ formatNumber(currentSnapshot?.[series.key]) }}
                </span>
              </div>
            </div>

            <div class="card-body py-2">
              <div v-if="!selectedPool.available" class="alert alert-warning small mb-0">
                <i class="bi bi-exclamation-triangle me-1" aria-hidden="true"></i>
                This pool is not reporting live metrics: {{ selectedPool.unavailableReason }}
              </div>

              <div v-else>
                <div class="chart-box chart-box--compact">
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
                  <div v-if="history.length < 2" class="chart-empty text-muted small">Waiting for another sample…</div>
                </div>
                <div class="small text-muted mt-1">Sampled on each auto-refresh (last 60 points).</div>
              </div>
            </div>
          </div>

          <PanelTabs
            class="mb-3"
            :tabs="detailTabs"
            :selected="resolvedTab"
            :id-prefix="tabPrefix"
            label="Selected connection pool sections"
            @select="activeTab = $event"
          >
            <template #tab="{tab}">
              <i :class="['bi', tab.icon]" aria-hidden="true"></i>
              <span>{{ tab.label }}</span>
              <span v-if="tab.chip" class="bootui-tabs__count">{{ tab.chip }}</span>
            </template>
          </PanelTabs>

          <div
            :id="`${tabPrefix}-panel-sizing`"
            :aria-labelledby="`${tabPrefix}-tab-sizing`"
            :hidden="resolvedTab !== 'sizing' || undefined"
            role="tabpanel"
          >
            <PoolSizingGuidance
              v-if="resolvedTab === 'sizing'"
              :error="sizingError"
              :framework="sizingReport?.framework || null"
              :loading="sizingLoading"
              :pool="selectedPool"
              :recommendation="selectedSizing"
              :runtime-insights-available="runtimeInsightsAvailable"
              @retry="fetchSizing"
            />
          </div>

          <div
            :id="`${tabPrefix}-panel-configuration`"
            :aria-labelledby="`${tabPrefix}-tab-configuration`"
            :hidden="resolvedTab !== 'configuration' || undefined"
            role="tabpanel"
          >
            <div v-if="resolvedTab === 'configuration'" class="card">
              <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
                <h3 class="mb-0">Pool configuration</h3>
                <code class="small">{{ selectedPool.beanName }}</code>
              </div>
              <div class="card-body">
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
                                ...(selectedSizing?.runtimeInsightsObservationId
                                  ? {insight: selectedSizing.runtimeInsightsObservationId}
                                  : {}),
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
          </div>
        </div>

        <div v-else class="text-muted">Select a pool to inspect live connection usage.</div>
      </template>
    </template>
  </div>
</template>

<style scoped>
.pool-pill-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 0.5rem;
}

.pool-pill-btn {
  align-items: center;
  background: var(--bootui-surface);
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-pill);
  box-shadow: var(--bootui-shadow-sm);
  color: var(--bootui-text);
  display: inline-flex;
  font-size: 0.85rem;
  gap: 0.45rem;
  min-height: 2.35rem;
  padding: 0.35rem 0.85rem;
  transition:
    background-color 150ms ease,
    border-color 150ms ease;
}

.pool-pill-btn:hover:not(.active) {
  background: var(--bootui-nav-hover-bg);
  border-color: var(--bootui-green);
}

.pool-pill-btn.active {
  background: var(--bootui-nav-active-bg);
  border-color: transparent;
  color: var(--bootui-nav-active-color);
}

.pool-pill-bean {
  color: var(--bootui-text-muted);
}

.pool-pill-btn.active .pool-pill-bean {
  color: inherit;
}

.pool-pill-btn.active .pool-pill-signal.text-bg-primary {
  background: var(--bootui-surface-solid) !important;
  border: 1px solid var(--bootui-border);
  color: var(--bootui-text) !important;
}

.pool-pill-dot {
  border-radius: var(--bootui-radius-pill);
  display: inline-block;
  height: 0.5rem;
  width: 0.5rem;
}

.pool-pill-dot.is-live {
  background: var(--bootui-green);
}

.pool-pill-btn.active .pool-pill-dot.is-live {
  background: var(--bootui-nav-active-color);
}

.pool-pill-dot.is-off {
  background: var(--bootui-secondary);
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

.chart-box.chart-box--compact {
  min-height: 5.5rem;
  padding: 0.55rem 0.85rem;
}

.chart-box.chart-box--compact svg {
  height: 4.4rem;
}

.chart-axis {
  stroke: var(--bootui-chart-grid);
  stroke-width: 1px;
  vector-effect: non-scaling-stroke;
}

.chart-line {
  stroke-linecap: round;
  stroke-linejoin: round;
  stroke-width: 1.75px;
  vector-effect: non-scaling-stroke;
}

.chart-empty {
  left: 1rem;
  position: absolute;
  top: 1rem;
}

@media (max-width: 575.98px) {
  .pool-pill-btn {
    min-height: 44px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .pool-pill-btn {
    transition: none;
  }
}
</style>
