<script setup>
import {computed, onMounted, ref} from 'vue'
import {actionBusyMessage, getJson, isActionBusyError} from '../api.js'
import {formatClockTime} from '../utils/format.js'
import {describeLoadError} from '../utils/loadError.js'
import {exactInteger, formatCounter} from '../utils/mysqlFormat.js'
import {oracleColumns} from '../utils/oracleColumns.js'
import {panelProps, usePanelState} from '../utils/panelState.js'
import {useCopyToClipboard} from '../utils/useCopyToClipboard.js'
import MySqlTable from './components/MySqlTable.vue'
import PanelHeader from './components/PanelHeader.vue'
import PanelSkeleton from './components/PanelSkeleton.vue'
import PanelTabs from './components/PanelTabs.vue'
import SpinnerButton from './components/SpinnerButton.vue'
import UnavailableState from './components/UnavailableState.vue'

const props = defineProps(panelProps)
const {readOnly, readOnlyReason, manifestAvailable, manifestUnavailableReason} = usePanelState(props)
const {copiedKey, copyToClipboard} = useCopyToClipboard()
const report = ref(null)
const error = ref(null)
const actionMessage = ref(null)
const loading = ref(false)
const initialLoading = ref(true)
const activeSections = ref({})

const dataSources = computed(() => report.value?.dataSources || [])
const hasRead = computed(() => report.value && report.value.status !== 'NOT_READ')
const diagnostics = computed(() => report.value?.diagnostics || [])
const limitations = computed(() => report.value?.limitations || [])

const scopes = {
  INSTANCE: 'Instance-wide',
  CONTAINER: 'Current container (PDB)',
  SELECTED_SCHEMA: 'Selected schema',
  SCHEMA_QUOTA: 'Schema quota (SESSION_USER)',
  SESSION: 'Connected session'
}
const statusLabels = {
  READ: 'Read',
  LIMITED: 'Limited',
  PARTIAL: 'Partly read',
  ERROR: 'Unreadable',
  DISABLED: 'Unavailable',
  AVAILABLE: 'Available',
  SKIPPED: 'Skipped',
  FAILED: 'Failed'
}

function statusClass(status) {
  if (status === 'READ' || status === 'AVAILABLE') return 'text-bg-success'
  if (status === 'PARTIAL') return 'text-bg-warning'
  if (status === 'ERROR' || status === 'FAILED') return 'text-bg-danger'
  return 'text-bg-secondary'
}

function sectionStatus(part) {
  if (part.status !== 'AVAILABLE') return part.status
  return part.reason ? 'PARTIAL' : part.truncated ? 'LIMITED' : 'AVAILABLE'
}

function completeSections(source) {
  return (
    !source.message &&
    source.sections?.length &&
    source.sections.every((part) => part.status === 'AVAILABLE' && !part.reason)
  )
}

function sourceStatus(source) {
  return source.status === 'PARTIAL' && source.truncated && completeSections(source) ? 'LIMITED' : source.status
}

function formatMetricValue(metric) {
  if (metric.value === 'UNLIMITED') return 'Unlimited'
  if (metric.unit === 'us') {
    const micros = exactInteger(metric.value)
    if (micros === null) return '—'
    const millis = Number(micros) / 1000
    return Number.isFinite(millis)
      ? millis.toLocaleString('en-US', {maximumFractionDigits: 1})
      : formatCounter(metric.value)
  }
  return formatCounter(metric.value)
}

function formatMetricUnit(metric) {
  if (metric.value == null || metric.value === 'UNLIMITED') return ''
  if (metric.unit === 'us') return ' ms'
  return metric.unit ? ` ${metric.unit}` : ''
}

function changeFor(source, metricId) {
  return (source.changes || []).find((change) => change.metric === metricId) || null
}

function formatChangeDelta(change) {
  if (!change) return null
  if (change.unit === 'us') {
    const micros = exactInteger(change.delta)
    if (micros !== null) {
      const millis = Number(micros) / 1000
      if (Number.isFinite(millis)) {
        return `+${millis.toLocaleString('en-US', {maximumFractionDigits: 1})} ms`
      }
    }
  }
  return `+${formatCounter(change.delta)}${change.unit ? ` ${change.unit}` : ''}`
}

function primaryVitalMetrics(source) {
  const vitals = source.vitalSigns || []
  const tm = (source.timeModel || []).filter((item) => item.id === 'DB time' || item.id === 'DB CPU')
  if (!tm.length) return vitals.slice(0, 8)
  return [...vitals.slice(0, 8 - tm.length), ...tm]
}

function extendedVitalMetrics(source) {
  const primaryIds = new Set(primaryVitalMetrics(source).map((item) => `${item.source}:${item.id}`))
  return [...(source.vitalSigns || []), ...(source.timeModel || [])].filter(
    (item) => !primaryIds.has(`${item.source}:${item.id}`)
  )
}

function rowLimitMessage(part) {
  return part.id === 'statements' && !part.reason
    ? `Showing the top ${part.rowCount} statements by total elapsed time. Additional statements are not shown.`
    : `Showing ${part.rowCount} retained rows. Additional rows are not shown because this section reached BootUI's row limit.`
}

const cappedSections = computed(() =>
  dataSources.value.flatMap((source) =>
    (source.sections || [])
      .filter((part) => part.truncated)
      .map((part) => `${source.name} / ${part.title}: ${rowLimitMessage(part)}`)
  )
)
const capLimitations = computed(() =>
  dataSources.value.flatMap((source) =>
    (source.sections || [])
      .filter((part) => part.truncated)
      .map(
        (part) =>
          `${source.name}: ${part.title} retained ${part.rowCount} rows; additional rows were omitted by BootUI caps.`
      )
  )
)
const onlyRowLimits = computed(
  () =>
    report.value?.status === 'PARTIAL' &&
    report.value?.truncated &&
    cappedSections.value.length > 0 &&
    limitations.value.every((item) => capLimitations.value.includes(item) || cappedSections.value.includes(item)) &&
    diagnostics.value.every((item) => item.level === 'INFO') &&
    dataSources.value.every(
      (source) =>
        (source.status === 'READ' || (source.status === 'PARTIAL' && source.truncated)) && completeSections(source)
    )
)
const incomplete = computed(() => !onlyRowLimits.value && ['PARTIAL', 'ERROR'].includes(report.value?.status))
const partialReasons = computed(() => [
  ...new Set(
    [
      ...(onlyRowLimits.value ? [] : [report.value?.message]),
      ...dataSources.value.flatMap((source) => [
        source.message ? `${source.name}: ${source.message}` : null,
        ...(source.sections || []).flatMap((part) => [
          part.reason ? `${source.name} / ${part.title}: ${part.reason}` : null,
          part.truncated ? `${source.name} / ${part.title}: ${rowLimitMessage(part)}` : null
        ])
      ]),
      ...limitations.value
    ].filter(Boolean)
  )
])

function section(source, id) {
  return (source.sections || []).find((part) => part.id === id)
}
function scopedRows(rows) {
  return (rows || []).map((row) => ({...row, scope: scopes[row.scope] || row.scope}))
}
function sectionRows(source, id) {
  if (id === 'waits') return scopedRows(source.waitEvents)
  if (id === 'storage') {
    return (source.tablespaces || []).map((row) => ({
      ...row,
      scope: scopes[row.scope] || row.scope,
      usedPercentOfMax: row.usedPercentOfMax != null ? `${row.usedPercentOfMax.toFixed(2)}%` : null
    }))
  }
  if (id === 'statements') {
    return (source.statements || []).map((row) => ({
      ...row,
      scope: scopes[row.scope] || row.scope,
      rowsPerFetch: row.rowsPerFetch != null ? row.rowsPerFetch.toFixed(1) : null
    }))
  }
  if (id === 'settings') return scopedRows(source.settings)
  return source[id] || []
}

function sessionCohortSummary(source) {
  const rows = source.sessions || []
  const active = rows.filter((row) => row.status === 'ACTIVE').length
  const inactive = rows.filter((row) => row.status === 'INACTIVE').length
  const openTx = rows.filter((row) => row.transactionStatus != null).length
  const blocked = rows.filter((row) => row.blockingStatus != null).length
  return {active, inactive, openTx, blocked, total: rows.length}
}

const sectionExplanations = {
  sessions:
    'Live V$SESSION, V$TRANSACTION, and V$SESSTAT open-cursor counts. BootUI flags its own probe SID rather than hiding it so totals reconcile with connection pools.',
  statements:
    'Pack-free V$SQLSTATS cursors with mandatory literal redaction. Rows/fetch shows JDBC fetch-size behavior; Force signature variants highlight unparameterized SQL.',
  waits:
    'Foreground non-idle waits from V$CON_SYSTEM_EVENT / V$SYSTEM_EVENT, with interval deltas between reads and zero ASH / DBA_HIST_* queries.',
  tables:
    'ALL_TABLES optimizer estimates, ALL_TAB_MODIFICATIONS DML counts since last analyze, and table + LOB segment bytes without COUNT(*).',
  indexes:
    'Catalog structure, partition usability, foreign-key backing, and sampled DBA_INDEX_USAGE counters. Absent sampled reads never mean safe to drop.',
  storage:
    'Tablespace capacity from DBA_TABLESPACE_USAGE_METRICS (or schema quotas) plus 10-minute V$UNDOSTAT ORA-01555 intervals, without scanning DBA_FREE_SPACE.',
  settings: 'Fixed safe allow-list from V$PARAMETER alongside session-versus-database NLS parameters.'
}

function emptyMessage(part) {
  if (part.reason) return 'No rows were retained; this incomplete read does not establish absence.'
  return 'No rows were observed within this read’s scope.'
}
function tabSections(source) {
  return (source.sections || []).filter((part) => part.id !== 'vital-signs')
}
function activeSection(source) {
  const parts = tabSections(source)
  return parts.find((part) => part.id === activeSections.value[source.name]) || parts[0]
}
function selectSection(source, id) {
  activeSections.value = {...activeSections.value, [source.name]: id}
}

async function runRead() {
  if (
    initialLoading.value ||
    loading.value ||
    readOnly.value ||
    !manifestAvailable.value ||
    report.value?.status === 'DISABLED'
  )
    return
  loading.value = true
  actionMessage.value = null
  try {
    report.value = await getJson('api/oracle/read', {method: 'POST'})
    error.value = null
  } catch (failure) {
    if (isActionBusyError(failure)) {
      actionMessage.value = actionBusyMessage(failure)
      error.value = null
    } else {
      error.value = describeLoadError(failure, 'Unable to run the Oracle read')
    }
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  try {
    if (manifestAvailable.value) report.value = await getJson('api/oracle')
  } catch (failure) {
    error.value = describeLoadError(failure, 'Unable to load the Oracle report')
  } finally {
    initialLoading.value = false
  }
})
</script>

<template>
  <div class="oracle-panel">
    <PanelHeader
      icon="bi-database-fill"
      title="Oracle"
      subtitle="Bounded, pack-free observations from Oracle's dynamic performance and dictionary views. Read on demand, never in the background."
      :loading="loading"
      :error="error"
    >
      <template #actions>
        <SpinnerButton
          :loading="loading"
          :disabled="initialLoading || loading || readOnly || !manifestAvailable || report?.status === 'DISABLED'"
          class="btn btn-primary"
          type="button"
          icon="bi-play-circle"
          label="Run Oracle read"
          loading-label="Reading..."
          :aria-label="loading ? 'Reading Oracle' : 'Run Oracle read'"
          @click="runRead"
        />
      </template>
    </PanelHeader>
    <div v-if="actionMessage" class="alert alert-warning" role="status">{{ actionMessage }}</div>
    <p v-if="(error || actionMessage) && report?.readAt" class="small text-muted">
      The last completed report is still shown below. No retry runs automatically.
    </p>
    <PanelSkeleton v-if="initialLoading" />
    <UnavailableState v-else-if="!manifestAvailable" variant="info" role="note">{{
      manifestUnavailableReason
    }}</UnavailableState>
    <UnavailableState v-else-if="report?.status === 'DISABLED'" variant="info" icon="bi-database-slash">
      {{ report.message || 'No supported Oracle JDBC datasource is available.' }}
    </UnavailableState>
    <template v-else-if="report">
      <div class="alert alert-info small py-2 mb-2">
        <strong>Pack-free read-only observations, not an assessment.</strong>
        {{ report.disclaimer }}
        <span v-if="readOnly">{{ readOnlyReason }}</span>
      </div>
      <div v-if="!hasRead" class="card">
        <div class="card-body text-center py-5">
          <i class="bi bi-database-fill fs-2 text-muted" aria-hidden="true"></i>
          <h3 class="fs-6 mt-2">No Oracle data yet</h3>
          <p class="text-muted mb-0">
            Run the Oracle read to inspect the connected Oracle Database (19c and later; tested live on Oracle Database
            Free). BootUI never queries AWR (<code>DBA_HIST_*</code>), ASH (<code>V$ACTIVE_SESSION_HISTORY</code>), or
            SQL Monitor.
          </p>
          <p v-if="report.message" class="small text-muted mt-2 mb-0">{{ report.message }}</p>
        </div>
      </div>
      <template v-else>
        <div
          class="d-flex flex-wrap align-items-center gap-2 small text-muted mb-3"
          :role="!incomplete && !error && !actionMessage && !readOnly ? 'status' : undefined"
        >
          <span class="badge" :class="statusClass(onlyRowLimits ? 'LIMITED' : report.status)">{{
            onlyRowLimits ? 'Limited results' : statusLabels[report.status] || report.status
          }}</span>
          <span v-if="report.readAt != null">Read at {{ formatClockTime(report.readAt) }}</span>
          <span v-if="report.readStartedAt != null">Collection began {{ formatClockTime(report.readStartedAt) }}</span>
          <span>{{ report.dataSourcesRead }} datasource{{ report.dataSourcesRead === 1 ? '' : 's' }} read</span>
        </div>
        <div
          v-if="incomplete"
          class="alert"
          :class="report.status === 'ERROR' ? 'alert-danger' : 'alert-warning'"
          role="status"
        >
          <strong>{{ report.status === 'ERROR' ? 'Read failed.' : 'Incomplete read.' }}</strong>
          <ul v-if="partialReasons.length" class="small mb-0 mt-2">
            <li v-for="reason in partialReasons" :key="reason">{{ reason }}</li>
          </ul>
          <span v-else>Some requested observations could not be read. See the section details and diagnostics.</span>
        </div>
        <details v-if="!incomplete && !onlyRowLimits && limitations.length" class="alert alert-info small py-2 mb-2">
          <summary>What this read does not cover ({{ limitations.length }})</summary>
          <ul class="mb-0 mt-2">
            <li v-for="reason in limitations" :key="reason">{{ reason }}</li>
          </ul>
        </details>

        <article
          v-for="(source, sourceIndex) in dataSources"
          :key="source.name"
          class="card mb-3"
          :aria-label="`${source.name} datasource`"
        >
          <div class="card-header d-flex flex-wrap align-items-center gap-2">
            <span class="badge" :class="statusClass(sourceStatus(source))">{{
              statusLabels[sourceStatus(source)] || source.status
            }}</span>
            <h3 class="fs-6 font-monospace mb-0">{{ source.name }}</h3>
            <span v-if="source.serverVersion" class="small font-monospace text-muted">{{ source.serverVersion }}</span>
            <span v-if="source.databaseRole" class="badge text-bg-secondary font-monospace">{{
              source.databaseRole
            }}</span>
            <span
              v-if="source.racCluster"
              class="badge text-bg-warning"
              title="BootUI queries V$ on the connected instance only, never cross-instance GV$."
            >
              RAC · single-instance view
            </span>
            <span v-if="source.statisticsLevel === 'BASIC'" class="badge text-bg-warning">
              STATISTICS_LEVEL=BASIC
            </span>
            <span v-if="source.containerName" class="small text-muted"
              >Container:
              <span class="font-monospace"
                >{{ source.containerName
                }}<template v-if="source.containerId"> (#{{ source.containerId }})</template></span
              ></span
            >
            <span class="small text-muted"
              >Schema: <span class="font-monospace">{{ source.schemaName || 'not reported' }}</span></span
            >
            <span v-if="source.sessionUser && source.sessionUser !== source.schemaName" class="small text-muted"
              >Login: <span class="font-monospace">{{ source.sessionUser }}</span></span
            >
            <span v-if="source.instanceName" class="small text-muted"
              >Instance:
              <span class="font-monospace"
                >{{ source.instanceName
                }}<template v-if="source.instanceNumber"> (#{{ source.instanceNumber }})</template></span
              ></span
            >
            <span v-if="source.serviceName" class="small text-muted"
              >Service: <span class="font-monospace">{{ source.serviceName }}</span></span
            >
            <span v-if="source.readAt != null" class="small text-muted"
              >Observed {{ formatClockTime(source.readAt) }}</span
            >
          </div>
          <p v-if="source.message" class="card-body border-bottom small mb-0">{{ source.message }}</p>

          <div class="card-body border-bottom py-2">
            <div class="d-flex flex-wrap align-items-center gap-2 mb-2">
              <h4 class="fs-6 mb-0">Vital signs</h4>
              <span class="small text-muted"
                >Container and instance counters include other clients · do not sum across pools</span
              >
              <span
                v-if="section(source, 'vital-signs')"
                class="badge"
                :class="statusClass(sectionStatus(section(source, 'vital-signs')))"
                >{{ statusLabels[sectionStatus(section(source, 'vital-signs'))] }}</span
              >
            </div>
            <p v-if="section(source, 'vital-signs')?.reason" class="small text-muted">
              {{ section(source, 'vital-signs').reason }}
            </p>
            <p v-if="section(source, 'vital-signs')?.hint" class="small text-muted">
              {{ section(source, 'vital-signs').hint }}
            </p>
            <dl v-if="primaryVitalMetrics(source).length" class="row g-2 mb-2">
              <div
                v-for="metric in primaryVitalMetrics(source)"
                :key="`${metric.source}:${metric.id}`"
                class="col-6 col-md-3"
              >
                <dt class="small text-muted fw-normal">{{ metric.label }}</dt>
                <dd class="font-monospace fw-semibold mb-0">
                  {{ formatMetricValue(metric) }}<span class="small fw-normal">{{ formatMetricUnit(metric) }}</span>
                  <span v-if="changeFor(source, metric.id)" class="oracle-metric-delta ms-1 fw-normal text-muted"
                    >({{ formatChangeDelta(changeFor(source, metric.id)) }})</span
                  >
                </dd>
                <div
                  v-if="metric.scope !== 'CONTAINER' && metric.scope !== 'INSTANCE'"
                  class="oracle-metric-scope text-muted"
                >
                  {{ scopes[metric.scope] || metric.scope }}
                </div>
              </div>
            </dl>
            <p class="small text-muted mb-0">
              — means unknown or unavailable, not zero. V$ views are live memory structures, not a read-consistent
              snapshot.
            </p>
          </div>

          <div v-if="tabSections(source).length" class="card-body pb-0">
            <PanelTabs
              :tabs="tabSections(source)"
              :selected="activeSection(source)?.id"
              :id-prefix="`oracle-${sourceIndex}`"
              :label="`${source.name} sections`"
              @select="selectSection(source, $event)"
            >
              <template #tab="{tab: part}">
                <span>{{ part.title }}</span>
                <span
                  v-if="part.status === 'AVAILABLE'"
                  class="bootui-tabs__count"
                  :title="part.id === 'sessions' ? 'Retained sessions and contending locks' : 'Retained rows'"
                  :aria-label="
                    part.id === 'sessions'
                      ? `${part.rowCount} retained sessions and contending locks`
                      : `${part.rowCount} retained rows`
                  "
                  >{{ part.rowCount }}</span
                >
                <span v-if="sectionStatus(part) !== 'AVAILABLE'" class="small">{{
                  statusLabels[sectionStatus(part)] || part.status
                }}</span>
              </template>
            </PanelTabs>
          </div>

          <div
            v-if="activeSection(source)"
            :id="`oracle-${sourceIndex}-panel-${activeSection(source).id}`"
            :key="activeSection(source).id"
            class="card-body"
            role="tabpanel"
            tabindex="0"
            :aria-labelledby="`oracle-${sourceIndex}-tab-${activeSection(source).id}`"
          >
            <div class="d-flex flex-wrap gap-2 align-items-center mb-2">
              <h4 class="fs-6 mb-0">{{ activeSection(source).title }}</h4>
              <span class="badge" :class="statusClass(sectionStatus(activeSection(source)))">{{
                statusLabels[sectionStatus(activeSection(source))] || activeSection(source).status
              }}</span>
              <span class="small text-muted">{{ scopes[activeSection(source).scope] || 'Scope not reported' }}</span>
            </div>
            <p v-if="activeSection(source).reason" class="small mb-2">{{ activeSection(source).reason }}</p>
            <div
              v-if="activeSection(source).hint"
              class="d-flex flex-wrap align-items-start justify-content-between gap-2 mb-2"
            >
              <p class="small text-muted mb-0">{{ activeSection(source).hint }}</p>
              <button
                v-if="activeSection(source).hint.includes('GRANT READ ON')"
                type="button"
                class="btn btn-sm btn-outline-secondary"
                @click="copyToClipboard(activeSection(source).hint, `grant-${source.name}-${activeSection(source).id}`)"
              >
                <i
                  class="bi me-1"
                  :class="
                    copiedKey === `grant-${source.name}-${activeSection(source).id}` ? 'bi-check-lg' : 'bi-clipboard'
                  "
                  aria-hidden="true"
                ></i>
                {{
                  copiedKey === `grant-${source.name}-${activeSection(source).id}` ? 'Copied!' : 'Copy grant guidance'
                }}
              </button>
            </div>
            <p v-if="activeSection(source).truncated" class="small text-muted mb-2">
              {{ rowLimitMessage(activeSection(source)) }}
            </p>
            <p v-if="activeSection(source).status !== 'AVAILABLE'" class="small text-muted mb-0">
              This section was not read. Missing observations do not establish absence.
            </p>
            <template v-else>
              <p class="small text-muted mb-3">{{ sectionExplanations[activeSection(source).id] }}</p>
              <p v-if="activeSection(source).id === 'sessions'" class="small text-muted mb-3">
                Retained cohort:
                <span class="font-monospace">{{ sessionCohortSummary(source).active }}</span> active ·
                <span class="font-monospace">{{ sessionCohortSummary(source).inactive }}</span> inactive ·
                <span class="font-monospace">{{ sessionCohortSummary(source).openTx }}</span> with open transaction ·
                <span class="font-monospace">{{ sessionCohortSummary(source).blocked }}</span> blocked
                <template v-if="source.probeSid">
                  · BootUI probe SID <span class="font-monospace">{{ source.probeSid }}</span>
                </template>
              </p>
              <MySqlTable
                v-if="oracleColumns[activeSection(source).id]"
                :rows="sectionRows(source, activeSection(source).id)"
                :columns="oracleColumns[activeSection(source).id]"
                :label="`${source.name} ${activeSection(source).title.toLowerCase()}`"
                :empty-message="emptyMessage(activeSection(source))"
              />
              <template v-if="activeSection(source).id === 'sessions'">
                <h5 class="fs-6 mt-4">Contending enqueue locks (TX / TM)</h5>
                <p class="small text-muted">
                  Bounded <code>V$LOCK</code> rows where a session holds a blocking lock or waits on a lock request. No
                  <code>V$LOCK</code> self-joins or row payloads are queried.
                </p>
                <MySqlTable
                  :rows="source.lockWaits || []"
                  :columns="oracleColumns.lockWaits"
                  :label="`${source.name} contending enqueue locks`"
                  :empty-message="emptyMessage(activeSection(source))"
                />
              </template>
              <template v-if="activeSection(source).id === 'storage'">
                <h5 class="fs-6 mt-4">Recent 10-minute undo intervals (V$UNDOSTAT)</h5>
                <p class="small text-muted">
                  Independent 10-minute buckets showing undo consumption, longest query length, and
                  <code>ORA-01555</code> snapshot-too-old or space errors without touching AWR history.
                </p>
                <MySqlTable
                  :rows="source.undoIntervals || []"
                  :columns="oracleColumns.undoIntervals"
                  :label="`${source.name} undo intervals`"
                  :empty-message="emptyMessage(activeSection(source))"
                />
              </template>
            </template>
          </div>

          <div
            v-if="extendedVitalMetrics(source).length || source.capabilities?.length || source.changes?.length"
            class="card-body border-top"
          >
            <details v-if="extendedVitalMetrics(source).length" class="small mb-2">
              <summary>Extended vital signs and DB time ({{ extendedVitalMetrics(source).length }})</summary>
              <dl class="row g-2 mt-1 mb-0">
                <div
                  v-for="metric in extendedVitalMetrics(source)"
                  :key="`${metric.source}:${metric.id}`"
                  class="col-6 col-md-3"
                >
                  <dt class="small text-muted fw-normal">{{ metric.label }}</dt>
                  <dd class="font-monospace fw-semibold mb-0">
                    {{ formatMetricValue(metric) }}<span class="small fw-normal">{{ formatMetricUnit(metric) }}</span>
                  </dd>
                  <div class="oracle-metric-scope text-muted">
                    {{ scopes[metric.scope] || metric.scope }}
                  </div>
                </div>
              </dl>
            </details>
            <details v-if="source.capabilities?.length" class="small">
              <summary>Collection capabilities and provenance ({{ source.capabilities.length }})</summary>
              <div class="mt-2">
                <MySqlTable
                  :rows="scopedRows(source.capabilities)"
                  :columns="oracleColumns.capabilities"
                  :label="`${source.name} capabilities`"
                />
              </div>
            </details>
            <details v-if="source.changes?.length" class="small mt-2">
              <summary>Changes between compatible observations ({{ source.changes.length }})</summary>
              <ul class="mt-2 mb-0">
                <li v-for="(change, index) in source.changes" :key="index">
                  <span class="font-monospace">{{ change.metric }}</span>:
                  <span class="font-monospace">{{ formatChangeDelta(change) }}</span>
                  · {{ scopes[change.scope] || change.scope }} · {{ formatClockTime(change.previousReadAt) }}–{{
                    formatClockTime(change.readAt)
                  }}
                  <span v-if="change.qualification"> · {{ change.qualification }}</span>
                </li>
              </ul>
            </details>
          </div>
        </article>

        <details v-if="diagnostics.length" class="card mb-3" open>
          <summary class="card-header">Read diagnostics ({{ diagnostics.length }})</summary>
          <ul class="list-group list-group-flush">
            <li v-for="(item, index) in diagnostics" :key="index" class="list-group-item small">
              <span class="badge text-bg-secondary me-2">{{ item.level }}</span>
              <span class="font-monospace">{{ item.source }}</span> {{ item.message }}
            </li>
          </ul>
        </details>
      </template>
    </template>
  </div>
</template>

<style scoped>
[role='tabpanel']:focus-visible {
  outline: 2px solid var(--bootui-blue);
  outline-offset: 2px;
}
.oracle-metric-scope,
.oracle-metric-delta {
  font-size: 0.75rem;
}
dd {
  overflow-wrap: anywhere;
}
</style>
