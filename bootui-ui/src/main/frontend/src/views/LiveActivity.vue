<script setup>
import {computed, defineAsyncComponent, inject, onBeforeUnmount, onMounted, ref, watch} from 'vue'
import {useRoute} from 'vue-router'
import {ApiError, apiFetch, getJson} from '../api.js'
import PanelHeader from './components/PanelHeader.vue'
import LowFootprintBanner from './components/LowFootprintBanner.vue'
import PanelSkeleton from './components/PanelSkeleton.vue'
import PanelTabs from './components/PanelTabs.vue'
import UnavailableState from './components/UnavailableState.vue'
import AiExportPreview from './components/AiExportPreview.vue'
import FlashBanner from './components/FlashBanner.vue'
import SpinnerButton from './components/SpinnerButton.vue'
import {insightsUsable} from '../utils/insightsPanel.js'
import RequestCodePath from './components/RequestCodePath.vue'
import RequestJournalProfile from './components/RequestJournalProfile.vue'
import RuntimeJournalStatus from './components/RuntimeJournalStatus.vue'
import RuntimeResources from './components/RuntimeResources.vue'
import TraceWaterfall from './components/TraceWaterfall.vue'
import {formatBytes, formatClockTime, formatMillis, formatNumber} from '../utils/format.js'
import {formatLoadError} from '../utils/loadError.js'
import {panelProps, usePanelState} from '../utils/panelState.js'
import {safeLocalStorage} from '../utils/safeStorage.js'
import {useConfirm} from '../utils/useConfirm.js'
import {useFlashMessage} from '../utils/useFlashMessage.js'
import {useEventStreamRefresh} from '../utils/useEventStreamRefresh.js'
import {useCopyToClipboard} from '../utils/useCopyToClipboard.js'
import {
  diagnosticActionError,
  getDiagnosticAcknowledgement,
  isDatasourceSwitchAcknowledgement
} from '../utils/diagnosticAcknowledgement.js'
import {
  cacheAccessSummary,
  childTierLabel,
  profileSections,
  requestHighlights,
  requestWorkBreakdown,
  restCallSummary,
  securityEventExact,
  unavailableTiersText
} from '../utils/requestProfile.js'
import {loadProfileExceptionDetails, profileMarkdown} from '../utils/markdownExport.js'
import {
  appendOlderPage,
  activityEntryKey,
  bucketEntries,
  markerPositions,
  buildActivityQueryParams,
  deepLink,
  filterEntries,
  groupEntries,
  hasActivityArchiveScope,
  mergeActivityPages,
  nestEntries
} from '../utils/activityStream.js'

// Live Flow is a second reading of the same evidence, so it ships inside this panel rather than as a
// panel of its own. Keep its layout and motion code in a route-level async chunk.
const LiveFlowMode = defineAsyncComponent(() => import('./LiveFlowMode.vue'))

const TYPES = [
  'REQUEST',
  'SQL',
  'EXCEPTION',
  'SECURITY',
  'CACHE',
  'SCHEDULED',
  'MESSAGING',
  'MAIL',
  'REST_CLIENT',
  'FAULT_TOLERANCE',
  'TRANSACTION',
  'AI',
  'LOG',
  'APP_EVENT',
  'WEBSOCKET',
  'ORM',
  'ASYNC',
  'HYPERSISTENCE_OPTIMIZER'
]
const OPTIMIZER_ACTIVITY_TYPE = 'HYPERSISTENCE_OPTIMIZER'
const SEVERITIES = ['OK', 'SLOW', 'WARN', 'ERROR']
const FILTERS_STORAGE_KEY = 'bootui.activity.filters'
const FLOW_COLLAPSED_STORAGE_KEY = 'bootui.activity.flowCollapsed'
const PERSISTENCE_DOCS_URL = 'https://www.julien-dubois.com/boot-ui/properties#live-activity-durable-persistence'

const props = defineProps(panelProps)
const route = useRoute()
const {readOnly, readOnlyReason, manifestAvailable, manifestUnavailableReason} = usePanelState(props)
const {confirm} = useConfirm()
const {message: banner, flash, clear: clearBanner} = useFlashMessage()

const report = ref(null)
const error = ref(null)
const lastFetched = ref(null)
const flowCollapsed = ref(safeLocalStorage.getItem(FLOW_COLLAPSED_STORAGE_KEY) === 'true')
// Incremented after every successful feed refresh so the map re-reads the same evidence off the same
// SSE tick instead of running a second poll of its own.
const flowRefreshTick = ref(0)
const typeFilter = ref('')
const severityFilter = ref('')
const textFilter = ref('')
const errorsOnly = ref(false)
// Where the feed comes from: '' leaves it to bootui.activity.feed-source, 'journal' asks for the feed rendered from the
// runtime journal, which alone can filter by route, request id, and work outside any request, and 'buffers' asks for
// 1.x's feed merged from the panel buffers (docs/PLAN-v2.md §5.3).
const feedSource = ref('')
const routeFilter = ref('')
const requestIdFilter = ref('')
const runFilter = ref('')
const namespaceFilter = ref('')
const applicationFilter = ref('')
const noRequestOnly = ref(false)
const JOURNAL_SOURCE_LABEL = 'Runtime journal'
// The journal serves the feed when asked for, or by default when the server's last report came from it.
const fromJournal = computed(
  () =>
    feedSource.value === 'journal' ||
    (feedSource.value === '' && (report.value?.sources ?? []).includes(JOURNAL_SOURCE_LABEL))
)

// "Use a database" disclosure: reveals setup documentation (and, when a DataSource is already
// configured, the "Use the existing datasource" switch action) next to the title. Collapsed by
// default so the panel never surprises the user with an unsolicited call to action.
const showDatabaseInfo = ref(false)
// The runtime journal's status block, opened on demand so the panel makes no extra request on render.
const showJournal = ref(false)
// The CPU ledger and resource track, opened on demand like the journal status (docs/PLAN-v2.md §5.11).
const showResources = ref(false)
const switchingToDatabase = ref(false)
const journalStatus = ref(null)
const journalStatusLoading = ref(false)
const journalStatusError = ref('')
let journalStatusToken = 0
const datasourceSwitchReason = computed(() => {
  if (journalStatusLoading.value) return 'Checking the runtime journal status before switching.'
  if (journalStatusError.value) return journalStatusError.value
  if (!journalStatus.value) return 'The runtime journal status must be checked before switching.'
  return journalStatus.value.enabled
    ? ''
    : 'The runtime journal is disabled. Enable bootui.runtime-journal.enabled to save events to a database.'
})

async function loadJournalStatus() {
  const token = ++journalStatusToken
  journalStatusLoading.value = true
  journalStatusError.value = ''
  try {
    const loaded = await getJson('api/activity/journal')
    if (typeof loaded?.enabled !== 'boolean') throw new Error('Invalid runtime journal status response')
    if (disposed || token !== journalStatusToken) return
    journalStatus.value = loaded
  } catch (err) {
    if (disposed || token !== journalStatusToken) return
    journalStatus.value = null
    journalStatusError.value = formatLoadError(err, 'Could not verify the runtime journal status')
  } finally {
    if (token === journalStatusToken) journalStatusLoading.value = false
  }
}

function onJournalStatus(loaded) {
  journalStatusToken++
  journalStatusLoading.value = false
  journalStatus.value = typeof loaded?.enabled === 'boolean' ? loaded : null
  journalStatusError.value = journalStatus.value ? '' : 'Could not verify the runtime journal status.'
}

const profile = ref(null)
const profileLoading = ref(false)
const profileError = ref(null)
const profileRequestId = ref(null)
const profileEntry = ref(null)
const profileOrigin = ref(null)
const profileTab = ref('all')
const drawerExpanded = ref(false)
// The runtime journal's view of the open request, loaded right after its profile (docs/PLAN-v2.md §5.3).
const journalProfile = ref(null)
const drawerEl = ref(null)
const profileOpenerEl = ref(null)
// Bumped by every profile load and by closing the drawer, so a late response never lands on a different row.
let profileLoadToken = 0
// The "Copy for AI" preview of the open profile, or null while the profile itself is shown.
const aiExport = ref(null)

// "Load older" pagination state. Only ever populated when the backing store is durable (see
// `persistent` below); stays empty for the default in-memory mode so nothing here changes its
// behavior. `olderEntries` accumulates pages fetched by clicking "Load older"; `olderPageInfo`
// tracks the pagination cursor for the *next* such click (falls back to the live head's own
// pageInfo until the first click).
const olderEntries = ref([])
const olderPageInfo = ref(null)
const loadingOlder = ref(false)
const activityGeneration = ref(0)
const headGeneration = ref(-1)
let headLoadToken = 0
let disposed = false

function resetOlderPages() {
  activityGeneration.value++
  olderEntries.value = []
  olderPageInfo.value = null
  loadingOlder.value = false
}

function invalidateAfterMutation() {
  activityGeneration.value++
  loadingOlder.value = false
}

function backingFeed(report) {
  return `${report?.pageInfo?.persistent === true}:${(report?.sources ?? []).includes(JOURNAL_SOURCE_LABEL)}`
}

const {copiedKey, copyToClipboard} = useCopyToClipboard(2000)

restoreFilters()

// Whether the backend served this response from the durable activity store rather than the
// default live in-memory re-merge. Only known once the first response arrives.
const persistent = computed(() => report.value?.pageInfo?.persistent === true)
// Learn the query capability before publishing the first durable page, including while its filtered replacement loads.
const lastKnownPersistent = ref(false)
const durableFilters = computed(() =>
  buildActivityQueryParams({
    type: typeFilter.value,
    severity: severityFilter.value,
    text: textFilter.value,
    errorsOnly: errorsOnly.value
  })
)

// Drives the "Currently saving X events in memory" tip and "Use a database" disclosure: always
// populated on every response (see ActivityPersistenceOptionDto), independent of whether persistence
// is currently active, so the disclosure can explain how to enable it even before the first switch.
const persistenceOption = computed(() => report.value?.persistenceOption ?? null)
const dataSourceAvailable = computed(() => persistenceOption.value?.dataSourceAvailable === true)
const memoryEventCount = computed(() => report.value?.entries?.length ?? 0)

// Builds the request URL for the head (page-1) fetch. Filters are only pushed down as server-side
// query params once persistence is confirmed active, so the default in-memory mode's request never
// changes shape (it keeps fetching the bare, unfiltered endpoint exactly as before and filters
// entirely client-side). When persistent, pushing filters server-side lets search/filter reach the
// full durable history instead of only whatever fits in the live merge window.
/** @param {{cursor?: string | null, queryPersistent?: boolean}} [options] */
function activityUrl({cursor, queryPersistent = persistent.value} = {}) {
  const params = new URLSearchParams()
  if (queryPersistent) {
    for (const [key, value] of Object.entries(durableFilters.value)) params.set(key, value)
  }
  if (feedSource.value && !queryPersistent) params.set('source', feedSource.value)
  if (fromJournal.value || queryPersistent) {
    if (routeFilter.value.trim()) params.set('route', routeFilter.value.trim())
    if (requestIdFilter.value.trim()) params.set('requestId', requestIdFilter.value.trim())
    if (runFilter.value.trim()) params.set('run', runFilter.value.trim())
    if (noRequestOnly.value) params.set('noRequest', 'true')
  }
  if (namespaceFilter.value.trim()) params.set('namespace', namespaceFilter.value.trim())
  if (applicationFilter.value.trim()) params.set('application', applicationFilter.value.trim())
  if (cursor != null) params.set('cursor', cursor)
  const qs = params.toString()
  return qs ? `api/activity?${qs}` : 'api/activity'
}

async function fetchActivityPage(url) {
  const response = await apiFetch(url)
  if (!response.ok) throw new Error(`Request failed with status ${response.status}`)
  return response.json()
}

async function loadActivity({propagateError = true} = {}) {
  if (disposed) return
  const generation = activityGeneration.value
  const token = ++headLoadToken
  const isCurrent = () => !disposed && generation === activityGeneration.value && token === headLoadToken
  try {
    const requestedPersistent = lastKnownPersistent.value
    let loaded = await fetchActivityPage(activityUrl({queryPersistent: requestedPersistent}))
    if (!isCurrent()) return
    if (!requestedPersistent && loaded?.pageInfo?.persistent === true && Object.keys(durableFilters.value).length) {
      // The discovery page omitted the durable filters. Neither its rows nor its cursor answer this query.
      lastKnownPersistent.value = true
      loaded = await fetchActivityPage(activityUrl({queryPersistent: true}))
      if (!isCurrent()) return
    }
    lastKnownPersistent.value = loaded?.pageInfo?.persistent === true
    if (backingFeed(loaded) !== backingFeed(report.value)) resetOlderPages()
    report.value = {
      ...loaded,
      entries: entriesWithOrigins(loaded.entries, loaded.origins, loaded.pageInfo?.persistent === true)
    }
    headGeneration.value = activityGeneration.value
    error.value = null
    lastFetched.value = Date.now()
    flowRefreshTick.value += 1
  } catch (err) {
    if (!isCurrent()) return
    error.value = err.message || 'Could not load activity'
    // The first filtered-read failure is handled by the panel alert and the explicit clearing action.
    if (propagateError && !canClearFailedSavedFilters.value) throw err
  }
}

const {
  autoRefresh,
  initialLoading,
  loading,
  load: refreshNow,
  retryConnection,
  connectionState
} = useEventStreamRefresh('api/activity/stream', loadActivity, {
  enabled: manifestAvailable
})

// Pagination info driving the "Load older" button: once at least one older page has been fetched,
// its pageInfo takes over from the live head's, so repeated clicks keep paging further back.
const effectivePageInfo = computed(() => olderPageInfo.value ?? report.value?.pageInfo ?? null)
const canLoadOlder = computed(
  () =>
    persistent.value &&
    headGeneration.value === activityGeneration.value &&
    !!effectivePageInfo.value?.hasMore &&
    !!effectivePageInfo.value?.nextCursor
)

async function loadOlder() {
  const info = effectivePageInfo.value
  if (!canLoadOlder.value || !info?.hasMore || !info.nextCursor || loadingOlder.value) return
  const generation = activityGeneration.value
  const isCurrent = () => !disposed && generation === activityGeneration.value
  loadingOlder.value = true
  try {
    const page = await fetchActivityPage(activityUrl({cursor: info.nextCursor}))
    if (!isCurrent()) return
    olderEntries.value = appendOlderPage(
      report.value?.entries,
      olderEntries.value,
      entriesWithOrigins(page.entries, page.origins, true)
    )
    olderPageInfo.value = page.pageInfo ?? null
    error.value = null
  } catch (err) {
    if (!isCurrent()) return
    error.value = err.message || 'Could not load older activity'
  } finally {
    if (isCurrent()) loadingOlder.value = false
  }
}

function toggleDatabaseInfo() {
  showDatabaseInfo.value = !showDatabaseInfo.value
  if (showDatabaseInfo.value && dataSourceAvailable.value) void loadJournalStatus()
}

// Hot-switches this running instance from the in-memory buffer to the existing DataSource, gated by
// the same destructive-action confirmation used elsewhere (Flyway migrate/clean, cache clear, …): it
// creates a database table (if missing) and starts writing to it. Mirrors Flyway.vue's runAction shape.
async function useExistingDatasource() {
  if (readOnly.value) {
    flash(readOnlyReason.value, 'warning')
    return
  }
  if (datasourceSwitchReason.value) {
    flash(datasourceSwitchReason.value, 'warning')
    return
  }
  const confirmed = await confirm({
    title: 'Use the existing datasource?',
    message:
      'Checks the current datasource, creates the Live Activity table if it does not already exist, and switches ' +
      'this running instance to it instead of the in-memory buffer. This switch is runtime-only: a restart reverts ' +
      'to in-memory storage unless persistence is also enabled in configuration.',
    confirmLabel: 'Use the existing datasource',
    danger: true
  })
  if (!confirmed || readOnly.value || switchingToDatabase.value) return

  switchingToDatabase.value = true
  clearBanner()
  try {
    const result = await getDiagnosticAcknowledgement(
      'api/activity/use-existing-datasource',
      {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({confirm: true})
      },
      isDatasourceSwitchAcknowledgement
    )
    flash(result.message, 'success')
    showDatabaseInfo.value = false
    invalidateAfterMutation()
    await loadActivity({propagateError: false})
  } catch (err) {
    flash(
      diagnosticActionError(err, 'Could not switch Live Activity to a database'),
      err instanceof ApiError ? 'warning' : 'danger'
    )
    if (!(err instanceof ApiError) || err.status >= 500) {
      invalidateAfterMutation()
      await loadActivity({propagateError: false})
    }
  } finally {
    switchingToDatabase.value = false
  }
}

// The combined dataset the table renders: the live, always-refreshing head page plus any
// additional older pages paged in via "Load older". Degrades to exactly `report.entries` when no
// older page has been loaded (including always, for the default in-memory mode).
const combinedEntries = computed(() => mergeActivityPages(report.value?.entries, olderEntries.value))

const available = computed(() => report.value?.available ?? false)
const kpis = computed(() => report.value?.kpis ?? null)

function entriesWithOrigins(entries, origins, persisted) {
  if (!Array.isArray(entries)) return entries ?? []
  const byEntryId = new Map()
  for (const origin of Array.isArray(origins) ? origins : []) {
    if (!origin?.entryId) continue
    const queue = byEntryId.get(origin.entryId) ?? []
    queue.push(origin)
    byEntryId.set(origin.entryId, queue)
  }
  const used = new Map()
  return entries.map((entry) => {
    const index = used.get(entry.id) ?? 0
    const origin = byEntryId.get(entry.id)?.[index]
    if (!origin) return persisted ? {...entry, archiveOriginMissing: true} : entry
    used.set(entry.id, index + 1)
    return {...entry, archiveOrigin: origin}
  })
}

const archiveOrigins = computed(() =>
  combinedEntries.value.map((entry) => entry.archiveOrigin).filter((origin) => origin != null)
)
const archiveScopeCount = computed(
  () =>
    new Set(
      archiveOrigins.value.map(
        (origin) => `${origin.namespace ?? ''}\0${origin.application ?? ''}\0${origin.run ?? ''}`
      )
    ).size
)
const distinctOriginValues = (field) => new Set(archiveOrigins.value.map((origin) => origin?.[field] ?? ''))
const showArchiveOrigin = computed(() => {
  const origins = archiveOrigins.value
  const scopes = new Set(origins.map((origin) => `${origin.namespace ?? ''}\0${origin.application ?? ''}`))
  return {
    scope: scopes.size > 1 || (origins.length > 0 && (namespaceFilter.value.trim() || applicationFilter.value.trim())),
    run: distinctOriginValues('run').size > 1,
    instance: distinctOriginValues('instanceId').size > 1
  }
})

function shortArchiveValue(value) {
  const text = String(value ?? '')
  return text.length > 13 ? `${text.slice(0, 10)}…` : text
}

function onFeedSourceChange(event) {
  if (event.target instanceof HTMLSelectElement) {
    feedSource.value = event.target.value
  }
}

function originBadges(entry) {
  const origin = entry?.archiveOrigin
  if (!origin) return []
  const badges = []
  if (showArchiveOrigin.value.scope && (origin.namespace || origin.application)) {
    const label = [origin.namespace, origin.application].filter(Boolean).join(' / ')
    badges.push({
      key: 'scope',
      label,
      title: `Namespace: ${origin.namespace ?? '—'}\nApplication: ${origin.application ?? '—'}`
    })
  }
  if (showArchiveOrigin.value.run && origin.run) {
    badges.push({key: 'run', label: `run ${shortArchiveValue(origin.run)}`, title: `Run: ${origin.run}`})
  }
  if (showArchiveOrigin.value.instance && origin.instanceId) {
    badges.push({
      key: 'instance',
      label: `instance ${shortArchiveValue(origin.instanceId)}`,
      title: `Instance: ${origin.instanceId}`
    })
  }
  return badges
}

// The slowest request links to its route's row in the HTTP Exchanges route summary, ranked by slowest
// request so the row is on screen. A server that predates route summaries sends no route id, so the link
// falls back to a path search.
const slowestEndpointLink = computed(() => {
  const k = kpis.value
  if (!k?.slowestEndpoint) return undefined
  return k.slowestEndpointRouteId
    ? {path: '/http-exchanges', query: {route: k.slowestEndpointRouteId, rank: 'maxDurationMs'}}
    : {path: '/http-exchanges', query: {q: k.slowestEndpoint}}
})

// The slowest route's time breakdown in Runtime Insights, when that panel can be opened.
const panels = inject('panels', ref(null))
const whySlowLink = computed(() => {
  const routeId = kpis.value?.slowestEndpointRouteId
  if (!routeId || !insightsUsable(panels.value)) return null
  return {path: '/runtime-insights', query: {q: routeId}}
})

const slowestEndpointTitle = computed(() => {
  const k = kpis.value
  if (!k?.slowestEndpoint) return null
  return k.slowestEndpointRouteId
    ? `Open ${k.slowestEndpointRouteId}, the route of the slowest request (${k.slowestEndpoint}), in HTTP Exchanges`
    : `Open ${k.slowestEndpoint} in HTTP Exchanges`
})
const sources = computed(() => report.value?.sources ?? [])
const warnings = computed(() => report.value?.warnings ?? [])

const hasActiveFilters = computed(
  () => !!typeFilter.value || !!severityFilter.value || !!textFilter.value.trim() || errorsOnly.value
)
const canClearFailedSavedFilters = computed(
  () => !report.value && !!error.value && lastKnownPersistent.value && hasActiveFilters.value
)

// Collapsed parent ids in the nested view. Requests are expanded by default, so we only track the
// ones the developer has explicitly folded away.
const collapsed = ref(new Set())

const visibleEntries = computed(() => {
  const all = combinedEntries.value
  // While filtering/searching, keep the flat grouped list so the search spans every signal; nesting
  // would hide children whose parent request was filtered out. When persistent, the server has
  // already scoped `all` to these same filters (see `activityUrl`); re-applying them here is a
  // harmless no-op that keeps a single filtering code path for both modes.
  if (hasActiveFilters.value) {
    return groupEntries(
      filterEntries(all, {
        type: typeFilter.value,
        severity: severityFilter.value,
        text: textFilter.value,
        errorsOnly: errorsOnly.value
      })
    )
  }
  return nestEntries(all)
})

function hasChildren(entry) {
  return Array.isArray(entry.children) && entry.children.length > 0
}

function isCollapsed(id) {
  return collapsed.value.has(id)
}

function toggleExpand(id) {
  if (collapsed.value.has(id)) {
    collapsed.value.delete(id)
  } else {
    collapsed.value.add(id)
  }
}

// Requests-over-time mini timeline: bucket the unfiltered stream so spikes and error bursts stay
// visible even while a filter narrows the table below.
const SPARKLINE_BUCKETS = 32
const SPARKLINE_HEIGHT = 36
const sparkline = computed(() => bucketEntries(report.value?.entries ?? [], SPARKLINE_BUCKETS))
const sparklineMax = computed(() => sparkline.value.reduce((max, bucket) => Math.max(max, bucket.count), 0))
// BootUI actions, availability changes, refreshes, and shutdown, drawn on the same axis to explain a change in traffic.
const sparkMarkers = computed(() => markerPositions(report.value?.entries ?? []))
const sparkBars = computed(() => {
  const data = sparkline.value
  const max = sparklineMax.value
  if (!data.length || max <= 0) return []
  const slot = 100 / data.length
  return data.map((bucket, index) => {
    const height = (bucket.count / max) * SPARKLINE_HEIGHT
    return {
      key: index,
      x: index * slot,
      width: slot,
      height,
      y: SPARKLINE_HEIGHT - height,
      errorHeight: max > 0 ? (bucket.errors / max) * SPARKLINE_HEIGHT : 0,
      count: bucket.count,
      errors: bucket.errors
    }
  })
})

const subtitle = computed(() => {
  if (!manifestAvailable.value) return manifestUnavailableReason.value
  const counts = report.value?.typeCounts ?? {}
  const total = Object.values(counts).reduce((sum, value) => sum + value, 0)
  const base = `${formatNumber(total)} recent events · ${sources.value.length} source${sources.value.length === 1 ? '' : 's'}`
  const archiveScopes = persistent.value && archiveScopeCount.value > 1 ? ` · ${archiveScopeCount.value} scopes` : ''
  return persistent.value ? `${base} · persisted history${archiveScopes}` : base
})

const paused = computed(() => !autoRefresh.value)

const timingSummary = computed(() => {
  const timing = profile.value?.timing
  if (!timing) return ''
  const sqlAvailable = profileSections(profile.value).SQL?.available !== false
  let text = sqlAvailable
    ? `${timing.sqlCount} SQL statement(s), ${formatMillis(timing.sqlMs)} ms in SQL`
    : 'SQL execution timing unavailable'
  if (sqlAvailable && timing.sqlPercent != null) {
    text += ` (${timing.sqlPercent}% of request)`
  }
  if (timing.restCallCount) {
    text += `, ${timing.restCallCount} REST client call(s), ${formatDurationMs(timing.restCallMs)} outbound`
  }
  return text
})

// Per-section correlation metadata (tier, availability, truncation). Empty for an older server's profile.
const sections = computed(() => profileSections(profile.value))
const tiersNote = computed(() => unavailableTiersText(profile.value))
const workBreakdown = computed(() => requestWorkBreakdown(profile.value, journalProfile.value))
const highlights = computed(() => requestHighlights(profile.value, journalProfile.value))

const PROFILE_TABS = [
  {id: 'all', label: 'All sections', icon: 'bi-layers'},
  {id: 'journal', label: 'Timeline & journal', icon: 'bi-bar-chart-steps'},
  {id: 'sql', label: 'SQL & cache', icon: 'bi-database'},
  {id: 'security', label: 'Exceptions & security', icon: 'bi-shield-lock'},
  {id: 'outbound', label: 'REST & traces', icon: 'bi-globe2'}
]

const backToInsightsLink = computed(() => {
  const fromInsight = route?.query?.fromInsight
  if (typeof fromInsight !== 'string' || !fromInsight) return null
  const query = {insight: fromInsight}
  if (typeof route?.query?.fromQuery === 'string' && route.query.fromQuery) query.q = route.query.fromQuery
  if (typeof route?.query?.fromTheme === 'string' && route.query.fromTheme) query.theme = route.query.fromTheme
  if (route?.query?.fromGroupBy === 'subject') query.groupBy = 'subject'
  return {path: '/runtime-insights', query}
})

const profileableEntries = computed(() => visibleEntries.value.filter((entry) => entry?.profileable))
const currentProfileIndex = computed(() =>
  profileRequestId.value
    ? profileableEntries.value.findIndex((entry) =>
        profileEntry.value
          ? activityEntryKey(entry) === activityEntryKey(profileEntry.value)
          : entry.id === profileRequestId.value
      )
    : -1
)

function stepProfile(direction) {
  const idx = currentProfileIndex.value
  if (idx < 0) return
  const nextEntry = profileableEntries.value[idx + direction]
  if (nextEntry) {
    void openProfile(nextEntry, profileOpenerEl.value)
  }
}

function jumpToProfileSection(sectionId) {
  const tabMap = {
    journal: 'journal',
    sql: 'sql',
    exceptions: 'security',
    outbound: 'outbound'
  }
  profileTab.value = tabMap[sectionId] ?? 'all'
}

function togglePause() {
  autoRefresh.value = !autoRefresh.value
}

// Display names for types whose stable API value is too wide for the Type column; filters keep the API value.
const TYPE_LABELS = {HYPERSISTENCE_OPTIMIZER: 'OPTIMIZER'}

function typeLabel(type) {
  return TYPE_LABELS[type] || type
}

function typeIcon(type) {
  return (
    {
      REQUEST: 'bi-arrow-left-right',
      SQL: 'bi-database',
      REST_CLIENT: 'bi-globe2',
      EXCEPTION: 'bi-exclamation-octagon',
      SECURITY: 'bi-shield-lock',
      CACHE: 'bi-lightning-charge',
      SCHEDULED: 'bi-clock-history',
      MESSAGING: 'bi-diagram-3',
      MAIL: 'bi-envelope',
      FAULT_TOLERANCE: 'bi-shield-check',
      TRANSACTION: 'bi-arrow-repeat',
      AI: 'bi-cpu',
      LOG: 'bi-journal-text',
      MARKER: 'bi-flag',
      APP_EVENT: 'bi-broadcast',
      WEBSOCKET: 'bi-plug',
      ORM: 'bi-layers',
      ASYNC: 'bi-signpost-split',
      HYPERSISTENCE_OPTIMIZER: 'bi-lightning-charge'
    }[type] || 'bi-dot'
  )
}

// An ASYNC entry's state (docs/PLAN-v2.md M5-2): a task the BootUI agent propagated from its request to an executor.
const ENTRY_BADGES = {
  AFTER_RESPONSE: {
    label: 'after response',
    title: 'Still running once the response started',
    className: 'text-bg-warning'
  },
  RUNNING: {label: 'running', title: 'Still running now', className: 'text-bg-info'},
  CAPPED: {
    label: 'past deadline',
    title:
      'Ended more than bootui.agent.executors.max-handoff after it started: its later work is not attributed to the request',
    className: 'text-bg-secondary'
  }
}

function entryBadges(entry) {
  return (entry?.badges ?? []).map((badge) => ({
    id: badge,
    ...(ENTRY_BADGES[badge] ?? {label: badge, title: badge, className: 'text-bg-light'})
  }))
}

function severityBadgeClass(severity) {
  return (
    {
      OK: 'text-bg-success',
      SLOW: 'text-bg-warning',
      WARN: 'text-bg-warning',
      ERROR: 'text-bg-danger'
    }[severity] || 'text-bg-secondary'
  )
}

function rowClass(entry) {
  if (entry.type === 'REQUEST') {
    if (entry.severity === 'ERROR') return 'table-danger'
    const level = slowLevel(entry)
    if (level > 0) return `activity-slow-${level}`
    if (entry.severity === 'WARN') return 'table-warning'
    return ''
  }
  if (entry.severity === 'ERROR') return 'table-danger'
  if (entry.severity === 'SLOW' || entry.severity === 'WARN') return 'table-warning'
  return ''
}

// Graduated latency heat for HTTP requests: 100/200/500/1000 ms map to four levels that the row and
// duration badge color from yellow to bright red, so slow requests stand out by how slow they are.
function slowLevel(entry) {
  if (entry.type !== 'REQUEST' || entry.durationMs == null) return 0
  const ms = entry.durationMs
  if (ms >= 1000) return 4
  if (ms >= 500) return 3
  if (ms >= 200) return 2
  if (ms >= 100) return 1
  return 0
}

function latencyBadgeClass(entry) {
  return `activity-lat-${slowLevel(entry)}`
}

function formatDurationMs(durationMs) {
  if (durationMs == null) return ''
  if (durationMs < 1) return '<1 ms'
  if (durationMs < 1000) return `${durationMs} ms`
  return `${(durationMs / 1000).toFixed(2)} s`
}

function entryLink(entry) {
  return deepLink(entry)
}

function profileExceptionLink(exception) {
  return deepLink({
    type: 'EXCEPTION',
    summary: exception.exceptionClassName,
    exceptionGroupId: exception.exceptionGroupId,
    parentId: profileRequestId.value
  })
}

function onRowClick(entry, event) {
  if (entry.profileable) {
    openProfile(entry, event.currentTarget instanceof HTMLElement ? event.currentTarget : null)
  }
}

function openProfileFromButton(entry, event) {
  openProfile(entry, event.currentTarget instanceof HTMLElement ? event.currentTarget : null)
}

async function openProfile(
  entry,
  opener = document.activeElement instanceof HTMLElement ? document.activeElement : null
) {
  if (!entry.profileable) return
  await loadProfile(
    entry.id,
    opener,
    entry.type === 'SCHEDULED' || (entry.type === 'MESSAGING' && fromJournal.value),
    entry
  )
}

let journalLoadToken = 0
let journalPendingPromise = null

function profileUrl(id, origin = null, suffix = '', extra = null) {
  const params = new URLSearchParams()
  if (origin?.namespace) params.set('namespace', origin.namespace)
  if (origin?.application) params.set('application', origin.application)
  if (origin?.run) params.set('run', origin.run)
  if (origin?.instanceId) params.set('instance', origin.instanceId)
  for (const [name, value] of Object.entries(extra ?? {})) {
    if (value != null && value !== '') params.set(name, value)
  }
  const query = params.toString()
  return `api/activity/request/${encodeURIComponent(id)}${suffix}${query ? `?${query}` : ''}`
}

async function loadProfile(id, opener, execution = false, entry = null, origin = entry?.archiveOrigin ?? null) {
  profileOpenerEl.value =
    opener?.matches?.('button, a, input, select, textarea, [tabindex]:not([tabindex="-1"])') === true
      ? opener
      : opener?.querySelector?.('.bootui-keyboard-target') || null
  profileRequestId.value = id
  profileEntry.value = entry
  profileOrigin.value = origin
  profileTab.value = 'all'
  const token = ++profileLoadToken
  const jToken = ++journalLoadToken
  const isCurrent = () => token === profileLoadToken
  const isCurrentJournal = () => token === profileLoadToken && jToken === journalLoadToken
  profileLoading.value = true
  profileError.value = null
  profile.value = null
  journalProfile.value = null
  aiExport.value = null
  try {
    if ((entry?.archiveOriginMissing || origin !== null) && !hasActivityArchiveScope(origin)) {
      profileError.value = 'This persisted request does not identify a recording. Its profile is unavailable.'
      return
    }
    // A durable row belongs to its archive scope. The process-local buffer cannot read that scope and may contain a
    // different current-run request with the same id, so archived profiles begin with the journal lookup.
    if (!execution && !origin) {
      const response = await apiFetch(profileUrl(id))
      if (!isCurrent()) return
      if (!response.ok) {
        throw new Error(`Request failed with status ${response.status}`)
      }
      const loaded = await response.json()
      if (!isCurrent()) return
      profile.value = loaded
    }
    await loadJournalProfile(profile.value?.request?.requestId || id, isCurrentJournal, null, origin)
  } catch (err) {
    if (!isCurrent()) return
    await loadJournalProfile(id, isCurrentJournal, null, origin)
    if (isCurrent() && !journalProfile.value?.available) {
      profileError.value = err.message || 'Could not load request profile'
    }
  } finally {
    if (isCurrent()) {
      profileLoading.value = false
      focusDrawer()
    }
  }
}

const resolvedProfileEntry = computed(
  () =>
    profileEntry.value ||
    combinedEntries.value.find(
      (candidate) => candidate.type === 'REQUEST' && candidate.id === profileRequestId.value
    ) ||
    null
)

async function loadJournalProfile(requestId, isCurrent, compareWith = null, origin = profileOrigin.value) {
  const run = async () => {
    try {
      const response = await apiFetch(profileUrl(requestId, origin, '/journal', compareWith ? {compareWith} : null))
      if (!isCurrent()) return
      if (!response.ok) throw new Error(`status ${response.status}`)
      const loaded = await response.json()
      if (isCurrent()) journalProfile.value = loaded
    } catch (err) {
      if (!isCurrent()) return
      if (compareWith && journalProfile.value?.available) {
        return
      }
      journalProfile.value = {
        available: false,
        unavailableReason: `Could not load the runtime journal's record of this request (${err.message}).`
      }
    }
  }
  const pending = run()
  journalPendingPromise = pending
  try {
    await pending
  } finally {
    if (journalPendingPromise === pending) {
      journalPendingPromise = null
    }
  }
}

async function compareJournalBaseline(compareWithId) {
  const requestId = journalProfile.value?.requestId || profile.value?.request?.requestId || profileRequestId.value
  if (!requestId || !compareWithId) return
  const token = profileLoadToken
  const jToken = ++journalLoadToken
  const isCurrent = () => token === profileLoadToken && jToken === journalLoadToken
  await loadJournalProfile(requestId, isCurrent, compareWithId, profileOrigin.value)
}

function openBaselineRequest(baselineRequestId) {
  if (!baselineRequestId) return
  void loadProfile(baselineRequestId, profileOpenerEl.value, false, null, profileOrigin.value)
}

function closeProfile() {
  profileLoadToken++
  journalLoadToken++
  journalPendingPromise = null
  profileLoading.value = false
  const opener = profileOpenerEl.value
  profileRequestId.value = null
  profileEntry.value = null
  profileOrigin.value = null
  profileTab.value = 'all'
  profile.value = null
  journalProfile.value = null
  profileError.value = null
  profileOpenerEl.value = null
  aiExport.value = null
  requestAnimationFrame(() => opener?.focus?.())
}

function focusDrawer() {
  requestAnimationFrame(() => {
    drawerEl.value?.focus?.()
  })
}

function onKeydown(event) {
  if (!profileRequestId.value) return
  if (event.key === 'Escape') {
    closeProfile()
    return
  }
  if (event.key === 'Tab') {
    trapFocus(event)
  }
}

// Minimal focus trap so keyboard users cannot tab out of the open drawer.
function trapFocus(event) {
  const root = drawerEl.value
  if (!root) return
  // Native controls can still have a negative tabindex, and v-show leaves hidden descendants mounted.
  const tabbable = [...root.querySelectorAll('a[href], button, input, select, textarea, [tabindex]')].filter(
    (element) =>
      element instanceof HTMLElement &&
      element.tabIndex >= 0 &&
      !element.matches(':disabled') &&
      !element.closest('[inert]') &&
      element.getClientRects().length > 0 &&
      getComputedStyle(element).visibility === 'visible'
  )
  if (!tabbable.length) return
  const first = tabbable[0]
  const last = tabbable[tabbable.length - 1]
  const active = document.activeElement
  // Recover focus that fell to the page without intercepting native scroll stops inside the drawer.
  const outsideDrawer = !root.contains(active)
  if (event.shiftKey && (active === first || active === root || outsideDrawer)) {
    event.preventDefault()
    last.focus()
  } else if (!event.shiftKey && (active === last || outsideDrawer)) {
    event.preventDefault()
    first.focus()
  }
}

async function copyProfile() {
  if (journalPendingPromise) {
    await journalPendingPromise
  }
  if (!profile.value?.available) return
  copyToClipboard(profileMarkdown(profile.value, {journalProfile: journalProfile.value}).markdown, 'profile')
}

// "Copy for AI" previews the profile's Markdown with each correlated exception's stack trace and recent
// occurrences, loaded through the existing Exceptions read endpoint. Copying the preview sends nothing.
async function openAiExport() {
  const current = profile.value
  if (!current?.available) return
  aiExport.value = {loading: true, error: null, markdown: '', omissions: []}
  try {
    if (journalPendingPromise) {
      await journalPendingPromise
    }
    const {exceptionDetails, omissions} = await loadProfileExceptionDetails(current, getJson)
    if (profile.value !== current) return
    aiExport.value = {
      loading: false,
      error: null,
      ...profileMarkdown(current, {exceptionDetails, omissions, journalProfile: journalProfile.value})
    }
  } catch (err) {
    if (profile.value !== current) return
    aiExport.value = {
      loading: false,
      error: formatLoadError(err, 'Could not prepare the export'),
      markdown: '',
      omissions: []
    }
  }
}

function closeAiExport() {
  aiExport.value = null
  focusDrawer()
}

function restoreFilters() {
  const saved = safeLocalStorage.getJson(FILTERS_STORAGE_KEY, null)
  if (!saved || Array.isArray(saved) || typeof saved !== 'object') return
  if (saved.type === '' || TYPES.includes(saved.type)) typeFilter.value = saved.type
  if (saved.severity === '' || SEVERITIES.includes(saved.severity)) severityFilter.value = saved.severity
  if (typeof saved.text === 'string') textFilter.value = saved.text
  if (typeof saved.errorsOnly === 'boolean') errorsOnly.value = saved.errorsOnly
  if (['', 'journal', 'buffers'].includes(saved.source)) feedSource.value = saved.source
}

function persistFilters() {
  return safeLocalStorage.setJson(FILTERS_STORAGE_KEY, {
    type: typeFilter.value,
    severity: severityFilter.value,
    text: textFilter.value,
    errorsOnly: errorsOnly.value,
    source: feedSource.value
  })
}

// A filter change invalidates any accumulated "older" pages (they were queried under the old
// filters), and — only when persistent — needs a fresh server-side query so filtering/search reach
// the full durable history, not just the currently loaded window. Debounced so typing in the
// free-text box doesn't fire a request per keystroke; the default in-memory mode never reaches the
// `persistent` branch, so it keeps filtering purely client-side with no network calls, unchanged.
let filterReloadTimer = null

watch([typeFilter, severityFilter, textFilter, errorsOnly], () => {
  persistFilters()
  if (!lastKnownPersistent.value) return
  resetOlderPages()
  if (filterReloadTimer) clearTimeout(filterReloadTimer)
  filterReloadTimer = setTimeout(refreshNow, 300)
})

// The journal's filters run on the server, so changing one reloads the feed.
watch([feedSource, routeFilter, requestIdFilter, runFilter, namespaceFilter, applicationFilter, noRequestOnly], () => {
  persistFilters()
  resetOlderPages()
  if (filterReloadTimer) clearTimeout(filterReloadTimer)
  filterReloadTimer = setTimeout(refreshNow, 300)
})

const hasJournalFilters = computed(
  () =>
    (fromJournal.value || persistent.value) &&
    (!!routeFilter.value.trim() || !!requestIdFilter.value.trim() || !!runFilter.value.trim() || noRequestOnly.value)
)
const hasScopeFilters = computed(
  () => !!namespaceFilter.value.trim() || !!applicationFilter.value.trim() || !!runFilter.value.trim()
)
const typeOptions = computed(() => {
  const optimizerAvailable =
    report.value?.sources?.includes('Hypersistence Optimizer') ||
    (report.value?.typeCounts?.[OPTIMIZER_ACTIVITY_TYPE] ?? 0) > 0
  return optimizerAvailable ? TYPES : TYPES.filter((type) => type !== OPTIMIZER_ACTIVITY_TYPE)
})

const activeTypePills = computed(() => {
  const counts = report.value?.typeCounts ?? {}
  const items = TYPES.filter((t) => (counts[t] ?? 0) > 0 || typeFilter.value === t).map((t) => ({
    type: t,
    icon: typeIcon(t),
    count: counts[t] ?? 0
  }))
  return items
})

watch(report, (latest) => {
  if (
    typeFilter.value === OPTIMIZER_ACTIVITY_TYPE &&
    !latest?.sources?.includes('Hypersistence Optimizer') &&
    !(latest?.typeCounts?.[OPTIMIZER_ACTIVITY_TYPE] > 0)
  ) {
    typeFilter.value = ''
  }
})

watch(
  () => route?.query?.request,
  (linkedRequest) => {
    if (typeof linkedRequest === 'string' && linkedRequest && linkedRequest !== profileRequestId.value) {
      void loadProfile(linkedRequest, null)
    }
  }
)

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
  // HTTP Exchanges links each exchange here with ?request=<exchange id>. The profile endpoint answers
  // honestly for any id, including one that is no longer retained or carries no trace id.
  const linkedRequest = route?.query?.request
  if (typeof linkedRequest === 'string' && linkedRequest) {
    loadProfile(linkedRequest, null)
  }
})
onBeforeUnmount(() => {
  disposed = true
  resetOlderPages()
  window.removeEventListener('keydown', onKeydown)
  if (filterReloadTimer) clearTimeout(filterReloadTimer)
})

function clearFilters() {
  typeFilter.value = ''
  severityFilter.value = ''
  textFilter.value = ''
  errorsOnly.value = false
  routeFilter.value = ''
  requestIdFilter.value = ''
  runFilter.value = ''
  namespaceFilter.value = ''
  applicationFilter.value = ''
  noRequestOnly.value = false
}

function toggleFlow() {
  flowCollapsed.value = !flowCollapsed.value
  safeLocalStorage.setItem(FLOW_COLLAPSED_STORAGE_KEY, String(flowCollapsed.value))
}
</script>

<template>
  <div>
    <PanelHeader
      icon="bi-broadcast"
      title="Live Activity"
      :subtitle="subtitle"
      :loading="loading"
      :error="error"
      :last-fetched="lastFetched"
      v-model:auto-refresh="autoRefresh"
      auto-refresh-title="Stream new activity live over Server-Sent Events while this tab is visible"
      :auto-refresh-state="connectionState"
      @refresh="refreshNow"
      @retry-auto-refresh="retryConnection"
    >
      <template #subtitle-actions>
        <span v-if="report && !persistent">
          Currently saving {{ formatNumber(memoryEventCount) }} event{{ memoryEventCount === 1 ? '' : 's' }} in memory
        </span>
        <button
          v-if="report && !persistent"
          type="button"
          class="btn btn-outline-secondary btn-sm"
          :aria-expanded="showDatabaseInfo"
          @click="toggleDatabaseInfo"
        >
          <i class="bi bi-database-add me-1" aria-hidden="true"></i>Use a database
        </button>
        <button
          v-if="report"
          type="button"
          class="btn btn-outline-secondary btn-sm"
          aria-controls="activity-runtime-journal"
          :aria-expanded="showJournal"
          @click="showJournal = !showJournal"
        >
          <i class="bi bi-journal-text me-1" aria-hidden="true"></i>Recording
        </button>
        <button
          v-if="report"
          type="button"
          class="btn btn-outline-secondary btn-sm"
          aria-controls="activity-runtime-resources"
          :aria-expanded="showResources"
          @click="showResources = !showResources"
        >
          <i class="bi bi-cpu me-1" aria-hidden="true"></i>Resources
        </button>
      </template>
    </PanelHeader>
    <LowFootprintBanner />

    <FlashBanner :message="banner" @dismiss="clearBanner" />

    <RuntimeJournalStatus
      v-if="showJournal"
      id="activity-runtime-journal"
      :read-only="readOnly"
      :read-only-reason="readOnlyReason"
      @flash="flash"
      @loaded="onJournalStatus"
    />

    <RuntimeResources v-if="showResources" id="activity-runtime-resources" />

    <div
      v-if="showDatabaseInfo && report && !persistent"
      class="alert alert-info activity-database-info d-flex align-items-start gap-2 mb-3"
    >
      <i class="bi bi-database-add fs-4 flex-shrink-0"></i>
      <div class="flex-grow-1 small">
        <strong class="d-block mb-1">Store Live Activity in a database</strong>
        <p class="mb-2">
          By default, Live Activity buffers the last {{ formatNumber(memoryEventCount) }} event{{
            memoryEventCount === 1 ? '' : 's'
          }}
          in memory only, and history is lost on restart. Storing entries in a database keeps them across restarts and
          lets you page back further.
        </p>
        <template v-if="dataSourceAvailable">
          <p class="mb-2">
            A <code>DataSource</code> is already configured in this application. You can configure a dedicated, second
            datasource just for Live Activity, or reuse the existing one while the runtime journal is recording.
          </p>
          <p v-if="datasourceSwitchReason" class="mb-2" role="note">{{ datasourceSwitchReason }}</p>
          <div class="d-flex flex-wrap align-items-center gap-2">
            <SpinnerButton
              :loading="switchingToDatabase"
              :disabled="readOnly || switchingToDatabase || Boolean(datasourceSwitchReason)"
              :title="
                readOnly
                  ? readOnlyReason
                  : datasourceSwitchReason || 'Switch this running instance to the existing datasource'
              "
              class="btn btn-sm btn-outline-primary"
              icon="bi-database-up"
              label="Use the existing datasource"
              @click="useExistingDatasource"
            />
            <a
              :href="PERSISTENCE_DOCS_URL"
              class="btn btn-outline-secondary btn-sm"
              rel="noopener noreferrer"
              target="_blank"
            >
              View setup documentation <i class="bi bi-box-arrow-up-right"></i>
            </a>
          </div>
        </template>
        <template v-else>
          <p class="mb-2">
            No <code>DataSource</code> bean was found in this application. Configure one and set
            <code>bootui.activity.persistence.enabled=true</code> (or add a dedicated JDBC URL) to store Live Activity
            durably.
          </p>
          <a
            :href="PERSISTENCE_DOCS_URL"
            class="btn btn-outline-secondary btn-sm"
            rel="noopener noreferrer"
            target="_blank"
          >
            View setup documentation <i class="bi bi-box-arrow-up-right"></i>
          </a>
        </template>
      </div>
      <button type="button" class="btn-close" aria-label="Close" @click="showDatabaseInfo = false"></button>
    </div>

    <UnavailableState v-if="!manifestAvailable" icon="bi-broadcast" :message="manifestUnavailableReason" />

    <PanelSkeleton v-else-if="initialLoading && !report" :rows="8" />

    <div v-else-if="canClearFailedSavedFilters" class="d-flex flex-wrap align-items-center gap-2 mb-3">
      <span class="small text-muted">The saved filters could not be applied. Clear them to load the feed.</span>
      <button type="button" class="btn btn-sm btn-outline-secondary" @click="clearFilters">Clear filters</button>
    </div>

    <template v-else-if="report">
      <UnavailableState
        v-if="!available"
        icon="bi-broadcast"
        message="No live activity sources are available yet. Enable HTTP exchange recording, SQL tracing, REST client tracing, exception capture, or security logs to populate this stream."
      />

      <div v-if="available && kpis" class="row g-2 mb-3 activity-kpis">
        <div class="col-6 col-lg-3">
          <div class="card h-100 activity-kpi-card">
            <div class="card-body py-2 d-flex align-items-center gap-2">
              <span class="activity-kpi-icon activity-kpi-icon--green" aria-hidden="true">
                <i class="bi bi-activity"></i>
              </span>
              <div class="min-width-0">
                <div class="text-muted small">Requests/min</div>
                <div class="fs-5 fw-bold">{{ formatNumber(kpis.requestsPerMinute) }}</div>
              </div>
            </div>
          </div>
        </div>
        <div class="col-6 col-lg-3">
          <div class="card h-100 activity-kpi-card">
            <div class="card-body py-2 d-flex align-items-center gap-2">
              <span
                class="activity-kpi-icon"
                :class="kpis.errorRatePercent > 0 ? 'activity-kpi-icon--danger' : 'activity-kpi-icon--green'"
                aria-hidden="true"
              >
                <i class="bi bi-exclamation-octagon"></i>
              </span>
              <div class="min-width-0">
                <div class="text-muted small">Error rate</div>
                <div class="fs-5 fw-bold">{{ kpis.errorRatePercent }}%</div>
              </div>
            </div>
          </div>
        </div>
        <div class="col-6 col-lg-3">
          <div class="card h-100 activity-kpi-card">
            <div class="card-body py-2 d-flex align-items-center gap-2">
              <span class="activity-kpi-icon activity-kpi-icon--blue" aria-hidden="true">
                <i class="bi bi-stopwatch"></i>
              </span>
              <div class="min-width-0">
                <div class="text-muted small">Latency p50 / p95</div>
                <div class="fs-5 fw-bold">{{ kpis.p50LatencyMs ?? '—' }} / {{ kpis.p95LatencyMs ?? '—' }} ms</div>
                <div v-if="kpis.latencySampleCount != null" class="text-muted small activity-kpi-latency-samples">
                  over {{ formatNumber(kpis.latencySampleCount) }} retained
                  {{ kpis.latencySampleCount === 1 ? 'request' : 'requests' }}
                </div>
              </div>
            </div>
          </div>
        </div>
        <div class="col-6 col-lg-3">
          <div class="card h-100 activity-kpi-card">
            <div class="card-body py-2 d-flex align-items-center gap-2">
              <span class="activity-kpi-icon activity-kpi-icon--green" aria-hidden="true">
                <i class="bi bi-database"></i>
              </span>
              <div class="min-width-0">
                <div class="text-muted small">SQL/min</div>
                <div class="fs-5 fw-bold">{{ formatNumber(kpis.sqlPerMinute) }}</div>
              </div>
            </div>
          </div>
        </div>
        <div class="col-6 col-lg-3">
          <router-link
            class="card h-100 text-reset text-decoration-none activity-kpi-link activity-kpi-card"
            :to="{path: '/rest-client-trace'}"
            title="Open the REST Client panel"
          >
            <div class="card-body py-2 d-flex align-items-center gap-2">
              <span class="activity-kpi-icon activity-kpi-icon--blue" aria-hidden="true">
                <i class="bi bi-globe2"></i>
              </span>
              <div class="min-width-0">
                <div class="text-muted small">
                  Outbound errors / p95
                  <i class="bi bi-box-arrow-up-right ms-1"></i>
                </div>
                <div class="fs-5 fw-bold">
                  {{ kpis.restCallErrorRatePercent ?? '—' }}% / {{ kpis.restCallP95LatencyMs ?? '—' }} ms
                </div>
              </div>
            </div>
          </router-link>
        </div>
        <div class="col-6 col-lg-3">
          <component
            :is="kpis.slowestEndpoint ? 'router-link' : 'div'"
            class="card h-100 text-reset text-decoration-none activity-kpi-slowest activity-kpi-card"
            :class="{'activity-kpi-link': kpis.slowestEndpoint}"
            :to="kpis.slowestEndpoint ? slowestEndpointLink : undefined"
            :title="kpis.slowestEndpoint ? slowestEndpointTitle : null"
          >
            <div class="card-body py-2 d-flex align-items-center gap-2">
              <span class="activity-kpi-icon activity-kpi-icon--amber" aria-hidden="true">
                <i class="bi bi-fire"></i>
              </span>
              <div class="min-width-0">
                <div class="text-muted small">
                  Slowest endpoint
                  <i v-if="kpis.slowestEndpoint" class="bi bi-box-arrow-up-right ms-1"></i>
                </div>
                <div class="fs-5 fw-bold text-truncate">
                  <template v-if="kpis.slowestEndpoint">
                    {{ kpis.slowestEndpointMs ?? '—' }} ms
                    <span class="text-muted small fw-normal d-block text-truncate activity-kpi-slowest-route">
                      {{ kpis.slowestEndpointRouteId ?? kpis.slowestEndpoint }}
                    </span>
                  </template>
                  <template v-else>—</template>
                </div>
              </div>
            </div>
          </component>
        </div>
        <div class="col-6 col-lg-3">
          <router-link
            class="card h-100 text-reset text-decoration-none activity-kpi-link activity-kpi-card"
            :to="{path: '/exceptions'}"
            title="Open the Exceptions panel"
          >
            <div class="card-body py-2 d-flex align-items-center gap-2">
              <span
                class="activity-kpi-icon"
                :class="kpis.activeExceptionCount > 0 ? 'activity-kpi-icon--danger' : 'activity-kpi-icon--green'"
                aria-hidden="true"
              >
                <i class="bi bi-bug"></i>
              </span>
              <div class="min-width-0">
                <div class="text-muted small">
                  Active exceptions
                  <i class="bi bi-box-arrow-up-right ms-1"></i>
                </div>
                <div class="fs-5 fw-bold">{{ formatNumber(kpis.activeExceptionCount) }}</div>
              </div>
            </div>
          </router-link>
        </div>
        <div class="col-6 col-lg-3">
          <router-link
            class="card h-100 text-reset text-decoration-none activity-kpi-link activity-kpi-card"
            :to="{path: '/health'}"
            title="Open the Health panel"
          >
            <div class="card-body py-2 d-flex align-items-center gap-2">
              <span class="activity-kpi-icon activity-kpi-icon--green" aria-hidden="true">
                <i class="bi bi-heart-pulse"></i>
              </span>
              <div class="min-width-0">
                <div class="text-muted small">
                  Health
                  <i class="bi bi-box-arrow-up-right ms-1"></i>
                </div>
                <div class="fs-5 fw-bold">{{ kpis.healthStatus ?? '—' }}</div>
              </div>
            </div>
          </router-link>
        </div>
        <div class="col-6 col-lg-3">
          <router-link
            class="card h-100 text-reset text-decoration-none activity-kpi-link activity-kpi-card"
            :to="{path: '/heap-dump'}"
            title="Open the Heap Dump panel"
          >
            <div class="card-body py-2 d-flex align-items-center gap-2">
              <span class="activity-kpi-icon activity-kpi-icon--blue" aria-hidden="true">
                <i class="bi bi-memory"></i>
              </span>
              <div class="min-width-0">
                <div class="text-muted small">
                  Heap used
                  <i class="bi bi-box-arrow-up-right ms-1"></i>
                </div>
                <div class="fs-5 fw-bold">{{ formatBytes(kpis.heapUsedBytes) }}</div>
              </div>
            </div>
          </router-link>
        </div>
        <div class="col-6 col-lg-3">
          <router-link
            class="card h-100 text-reset text-decoration-none activity-kpi-link activity-kpi-card"
            :to="{path: '/cache'}"
            title="Open the Cache panel"
          >
            <div class="card-body py-2 d-flex align-items-center gap-2">
              <span class="activity-kpi-icon activity-kpi-icon--green" aria-hidden="true">
                <i class="bi bi-lightning-charge"></i>
              </span>
              <div class="min-width-0">
                <div class="text-muted small">
                  Cache hit ratio
                  <i class="bi bi-box-arrow-up-right ms-1"></i>
                </div>
                <div class="fs-5 fw-bold">
                  {{ kpis.cacheHitRatioPercent != null ? `${kpis.cacheHitRatioPercent}%` : '—' }}
                </div>
              </div>
            </div>
          </router-link>
        </div>
        <div class="col-6 col-lg-3">
          <router-link
            class="card h-100 text-reset text-decoration-none activity-kpi-link activity-kpi-card"
            :to="{path: '/scheduled'}"
            title="Open the Scheduled Tasks panel"
          >
            <div class="card-body py-2 d-flex align-items-center gap-2">
              <span
                class="activity-kpi-icon"
                :class="
                  (kpis.scheduledTaskFailureCount ?? 0) > 0 ? 'activity-kpi-icon--danger' : 'activity-kpi-icon--blue'
                "
                aria-hidden="true"
              >
                <i class="bi bi-clock-history"></i>
              </span>
              <div class="min-width-0">
                <div class="text-muted small">
                  Scheduled failures
                  <i class="bi bi-box-arrow-up-right ms-1"></i>
                </div>
                <div class="fs-5 fw-bold">{{ formatNumber(kpis.scheduledTaskFailureCount ?? 0) }}</div>
              </div>
            </div>
          </router-link>
        </div>
      </div>
      <p v-if="available && whySlowLink" class="small mb-3 activity-why-slow">
        <router-link :to="whySlowLink" class="btn btn-outline-secondary btn-sm">
          Why is <code>{{ kpis.slowestEndpointRouteId }}</code> slow? Open its time breakdown in Runtime Insights
        </router-link>
      </p>

      <section class="activity-flow mb-3" aria-labelledby="activity-flow-title">
        <div class="activity-flow__header">
          <div>
            <h3 id="activity-flow-title" class="h5 mb-1">
              <i class="bi bi-diagram-2 me-2" aria-hidden="true"></i>Live flow
            </h3>
            <p class="text-muted small mb-0">
              A live service map assembled from the same retained activity as the feed.
            </p>
          </div>
          <button
            type="button"
            class="btn btn-sm btn-outline-secondary"
            :aria-expanded="!flowCollapsed"
            aria-controls="activity-live-flow"
            @click="toggleFlow"
          >
            <i :class="['bi', flowCollapsed ? 'bi-chevron-down' : 'bi-chevron-up', 'me-1']" aria-hidden="true"></i>
            {{ flowCollapsed ? 'Show map' : 'Minimize map' }}
          </button>
        </div>
        <div id="activity-live-flow" v-show="!flowCollapsed" class="activity-flow__body">
          <LiveFlowMode :refresh-tick="flowRefreshTick" :paused="paused" :visible="!flowCollapsed" />
        </div>
      </section>

      <template v-if="available">
        <div class="activity-feed-controls d-flex flex-wrap align-items-end gap-2 mb-3">
          <div class="activity-text-filter">
            <label class="form-label small mb-1" for="activity-text-filter">Filter</label>
            <input
              id="activity-text-filter"
              v-model="textFilter"
              type="search"
              class="form-control form-control-sm"
              placeholder="Path, status, SQL, exception…"
            />
          </div>
          <div>
            <label class="form-label small mb-1" for="activity-type-filter">Type</label>
            <select id="activity-type-filter" v-model="typeFilter" class="form-select form-select-sm">
              <option value="">All types</option>
              <option v-for="type in typeOptions" :key="type" :value="type">{{ typeLabel(type) }}</option>
            </select>
          </div>
          <div>
            <label class="form-label small mb-1" for="activity-severity-filter">Severity</label>
            <select id="activity-severity-filter" v-model="severityFilter" class="form-select form-select-sm">
              <option value="">All severities</option>
              <option v-for="severity in SEVERITIES" :key="severity" :value="severity">{{ severity }}</option>
            </select>
          </div>
          <div class="form-check mb-1">
            <input id="activity-errors-only" v-model="errorsOnly" class="form-check-input" type="checkbox" />
            <label class="form-check-label small" for="activity-errors-only">Errors only</label>
          </div>
          <div>
            <label class="form-label small mb-1" for="activity-feed-source">Recorded by</label>
            <select
              id="activity-feed-source"
              :value="persistent ? 'journal' : feedSource"
              class="form-select form-select-sm"
              :disabled="persistent"
              :title="persistent ? 'Persisted history is read from the runtime journal' : undefined"
              @change="onFeedSourceChange"
            >
              <option value="">Default</option>
              <option value="journal">Runtime journal</option>
              <option value="buffers">Panel buffers</option>
            </select>
          </div>
          <template v-if="fromJournal || persistent">
            <div>
              <label class="form-label small mb-1" for="activity-route-filter">Route</label>
              <input
                id="activity-route-filter"
                v-model="routeFilter"
                type="search"
                class="form-control form-control-sm"
                placeholder="GET /api/orders/{id}"
              />
            </div>
            <div>
              <label class="form-label small mb-1" for="activity-request-filter">Request id</label>
              <input
                id="activity-request-filter"
                v-model="requestIdFilter"
                aria-describedby="activity-request-filter-tip"
                type="search"
                class="form-control form-control-sm"
                placeholder="X-BootUI-Request-Id"
                title="Paste the X-BootUI-Request-Id response header from browser DevTools"
              />
              <div id="activity-request-filter-tip" class="form-text small activity-request-id-tip">
                From the <code>X-BootUI-Request-Id</code> response header in browser DevTools
              </div>
            </div>
            <div v-if="!persistent">
              <label class="form-label small mb-1" for="activity-run-filter">Run scope</label>
              <input
                id="activity-run-filter"
                v-model="runFilter"
                type="search"
                class="form-control form-control-sm"
                placeholder="Run id (see Runtime journal)"
              />
            </div>
            <div class="form-check mb-1">
              <input id="activity-no-request" v-model="noRequestOnly" class="form-check-input" type="checkbox" />
              <label class="form-check-label small" for="activity-no-request">No request</label>
            </div>
          </template>
          <template v-if="persistent">
            <div class="activity-scope-filter">
              <label class="form-label small mb-1" for="activity-namespace-filter">Namespace scope</label>
              <input
                id="activity-namespace-filter"
                v-model="namespaceFilter"
                type="search"
                class="form-control form-control-sm"
                placeholder="Current namespace"
                autocomplete="off"
              />
            </div>
            <div class="activity-scope-filter">
              <label class="form-label small mb-1" for="activity-application-filter">Application scope</label>
              <input
                id="activity-application-filter"
                v-model="applicationFilter"
                type="search"
                class="form-control form-control-sm"
                placeholder="Current application"
                autocomplete="off"
              />
            </div>
            <div class="activity-scope-filter">
              <label class="form-label small mb-1" for="activity-archive-run-filter">Run scope</label>
              <input
                id="activity-archive-run-filter"
                v-model="runFilter"
                type="search"
                class="form-control form-control-sm"
                placeholder="All runs"
                autocomplete="off"
              />
            </div>
          </template>
          <button
            v-if="hasActiveFilters || hasJournalFilters || hasScopeFilters"
            class="btn btn-sm btn-outline-secondary"
            type="button"
            @click="clearFilters"
          >
            Clear
          </button>
          <div class="ms-auto">
            <button
              class="btn btn-sm"
              :class="paused ? 'btn-success' : 'btn-outline-secondary'"
              type="button"
              @click="togglePause"
            >
              <i :class="['bi', paused ? 'bi-play-fill' : 'bi-pause-fill', 'me-1']"></i>
              {{ paused ? 'Resume' : 'Pause' }}
            </button>
          </div>
        </div>
        <p v-if="persistent" class="activity-archive-note small text-muted mb-3" role="note">
          <i class="bi bi-info-circle me-1" aria-hidden="true"></i>
          By default, persisted history spans all runs in the current namespace and application. Choose another
          namespace only when the API allows cross-namespace reads.
        </p>

        <div
          v-if="activeTypePills.length > 1"
          class="d-flex flex-wrap gap-1 mb-2 activity-type-pills"
          aria-hidden="true"
        >
          <button
            type="button"
            tabindex="-1"
            class="btn btn-sm activity-type-pill"
            :class="typeFilter === '' ? 'btn-primary' : 'btn-outline-secondary'"
            @click="typeFilter = ''"
          >
            <i class="bi bi-layers me-1"></i>All signals
          </button>
          <button
            v-for="pill in activeTypePills"
            :key="pill.type"
            type="button"
            tabindex="-1"
            class="btn btn-sm activity-type-pill"
            :class="typeFilter === pill.type ? 'btn-primary' : 'btn-outline-secondary'"
            @click="typeFilter = pill.type"
          >
            <i :class="['bi', pill.icon, 'me-1']"></i>{{ typeLabel(pill.type) }}
            <span class="activity-type-pill__count ms-1">{{ formatNumber(pill.count) }}</span>
          </button>
        </div>

        <div v-for="warning in warnings" :key="warning" class="alert alert-warning py-2 small" role="alert">
          {{ warning }}
        </div>

        <figure v-if="sparkBars.length" class="activity-sparkline mb-3" aria-hidden="true">
          <figcaption class="text-muted small mb-1">
            Events over time (red = errors<template v-if="sparkMarkers.length"
              >, lines = BootUI actions and lifecycle changes</template
            >)
          </figcaption>
          <svg viewBox="0 0 100 36" preserveAspectRatio="none" class="w-100 activity-sparkline-svg">
            <g v-for="bar in sparkBars" :key="bar.key">
              <rect :x="bar.x" :y="bar.y" :width="bar.width" :height="bar.height" class="activity-spark-bar">
                <title>{{ bar.count }} events, {{ bar.errors }} errors</title>
              </rect>
              <rect
                v-if="bar.errors"
                :x="bar.x"
                :y="36 - bar.errorHeight"
                :width="bar.width"
                :height="bar.errorHeight"
                class="activity-spark-error"
              />
            </g>
            <line
              v-for="marker in sparkMarkers"
              :key="marker.key"
              :x1="marker.x"
              :x2="marker.x"
              y1="0"
              y2="36"
              class="activity-spark-marker"
              vector-effect="non-scaling-stroke"
            >
              <title>{{ marker.label }}</title>
            </line>
          </svg>
        </figure>

        <div class="card activity-feed-card overflow-hidden">
          <div class="table-responsive">
            <table class="table table-sm align-middle activity-table">
              <colgroup>
                <col class="activity-col-time" />
                <col class="activity-col-type" />
                <col class="activity-col-severity" />
                <col class="activity-col-summary" />
                <col class="activity-col-duration" />
                <col class="activity-col-actions" />
              </colgroup>
              <thead>
                <tr>
                  <th class="text-nowrap">Time</th>
                  <th>Type</th>
                  <th>Severity</th>
                  <th>Activity</th>
                  <th class="text-end text-nowrap">Duration</th>
                  <th></th>
                </tr>
              </thead>
              <tbody>
                <template v-for="entry in visibleEntries" :key="activityEntryKey(entry)">
                  <tr
                    :class="[
                      rowClass(entry),
                      entry.profileable ? 'activity-row-clickable' : '',
                      hasChildren(entry) ? 'activity-parent-row' : ''
                    ]"
                    data-keyboard-delegate="openProfileFromButton(entry, $event)"
                    @click="onRowClick(entry, $event)"
                  >
                    <td class="text-nowrap small">{{ formatClockTime(entry.timestamp) }}</td>
                    <td class="text-nowrap" :title="entry.type">
                      <i :class="['bi', typeIcon(entry.type), 'me-1']"></i>{{ typeLabel(entry.type) }}
                    </td>
                    <td>
                      <span :class="['badge', severityBadgeClass(entry.severity)]">{{ entry.severity }}</span>
                    </td>
                    <td class="activity-summary-cell">
                      <button
                        v-if="hasChildren(entry)"
                        class="btn btn-outline-secondary btn-sm me-2 align-baseline activity-disclosure"
                        type="button"
                        :aria-expanded="!isCollapsed(activityEntryKey(entry))"
                        :title="
                          isCollapsed(activityEntryKey(entry))
                            ? 'Expand correlated signals'
                            : 'Collapse correlated signals'
                        "
                        @click.stop="toggleExpand(activityEntryKey(entry))"
                      >
                        <i
                          :class="['bi', isCollapsed(activityEntryKey(entry)) ? 'bi-chevron-right' : 'bi-chevron-down']"
                        ></i>
                      </button>
                      <i
                        v-if="entry.securedPrincipal != null"
                        class="bi bi-lock-fill text-secondary me-1"
                        title="Authenticated request"
                      ></i>
                      <span>{{ entry.summary }}</span>
                      <span
                        v-if="entry.securedPrincipal"
                        class="badge rounded-pill text-bg-light ms-2 activity-principal-tag"
                        :title="`Authenticated as ${entry.securedPrincipal}`"
                        ><i class="bi bi-person me-1"></i>{{ entry.securedPrincipal }}</span
                      >
                      <span v-if="entry.count > 1" class="badge rounded-pill text-bg-light ms-2"
                        >×{{ entry.count }}</span
                      >
                      <span
                        v-if="hasChildren(entry)"
                        class="badge rounded-pill text-bg-light ms-2"
                        title="Correlated SQL, exceptions and security events"
                        >+{{ entry.children.length }}</span
                      >
                      <span
                        v-if="entry.sqlNPlusOneSuspected"
                        class="badge rounded-pill text-bg-danger ms-2"
                        title="Correlated SQL includes a suspected N+1 query pattern — open the profile for details"
                        >N+1</span
                      >
                      <span
                        v-for="badge in entryBadges(entry)"
                        :key="badge.id"
                        :class="['badge', 'rounded-pill', 'ms-2', 'activity-entry-badge', badge.className]"
                        :title="badge.title"
                        >{{ badge.label }}</span
                      >
                      <span
                        v-if="entry.detail"
                        :class="[
                          'd-block text-muted small',
                          {'activity-detail--clamped': entry.type === 'HYPERSISTENCE_OPTIMIZER'}
                        ]"
                        :title="entry.type === 'HYPERSISTENCE_OPTIMIZER' ? entry.detail : undefined"
                        >{{ entry.detail }}</span
                      >
                      <span v-if="originBadges(entry).length" class="activity-origin-meta d-flex flex-wrap gap-1 mt-1">
                        <span
                          v-for="badge in originBadges(entry)"
                          :key="badge.key"
                          class="badge rounded-pill text-bg-light activity-origin-badge"
                          :title="badge.title"
                        >
                          {{ badge.label }}
                        </span>
                      </span>
                    </td>
                    <td class="text-end text-nowrap small">
                      <span v-if="slowLevel(entry) > 0" :class="['badge', latencyBadgeClass(entry)]">{{
                        formatDurationMs(entry.durationMs)
                      }}</span>
                      <template v-else>{{ formatDurationMs(entry.durationMs) }}</template>
                    </td>
                    <td class="text-end text-nowrap" @click.stop>
                      <router-link
                        v-if="entryLink(entry)"
                        :to="{path: entryLink(entry).path, query: entryLink(entry).query}"
                        class="btn btn-outline-secondary btn-sm rounded-pill bootui-icon-link me-1"
                        :title="entryLink(entry).label"
                      >
                        <i class="bi bi-box-arrow-up-right"></i>
                      </router-link>
                      <button
                        v-if="entry.profileable"
                        class="btn btn-outline-primary btn-sm rounded-pill bootui-keyboard-target"
                        type="button"
                        @click="openProfileFromButton(entry, $event)"
                      >
                        <i class="bi bi-search me-1"></i>Profile
                      </button>
                    </td>
                  </tr>
                  <tr
                    v-for="child in hasChildren(entry) && !isCollapsed(activityEntryKey(entry)) ? entry.children : []"
                    :key="activityEntryKey(child)"
                    :class="['activity-child-row']"
                  >
                    <td class="text-nowrap small">{{ formatClockTime(child.timestamp) }}</td>
                    <td class="text-nowrap activity-child-type" :title="child.type">
                      <i :class="['bi', typeIcon(child.type), 'me-1']"></i>{{ typeLabel(child.type) }}
                    </td>
                    <td>
                      <span :class="['badge', severityBadgeClass(child.severity)]">{{ child.severity }}</span>
                    </td>
                    <td class="activity-summary-cell">
                      <span>{{ child.summary }}</span>
                      <span
                        v-for="badge in entryBadges(child)"
                        :key="badge.id"
                        :class="['badge', 'rounded-pill', 'ms-2', 'activity-entry-badge', badge.className]"
                        :title="badge.title"
                        >{{ badge.label }}</span
                      >
                      <span v-if="child.detail" class="d-block text-muted small">{{ child.detail }}</span>
                      <span v-if="originBadges(child).length" class="activity-origin-meta d-flex flex-wrap gap-1 mt-1">
                        <span
                          v-for="badge in originBadges(child)"
                          :key="badge.key"
                          class="badge rounded-pill text-bg-light activity-origin-badge"
                          :title="badge.title"
                        >
                          {{ badge.label }}
                        </span>
                      </span>
                    </td>
                    <td class="text-end text-nowrap small">{{ formatDurationMs(child.durationMs) }}</td>
                    <td class="text-end text-nowrap" @click.stop>
                      <router-link
                        v-if="entryLink(child)"
                        :to="{path: entryLink(child).path, query: entryLink(child).query}"
                        class="btn btn-outline-secondary btn-sm rounded-pill bootui-icon-link"
                        :title="entryLink(child).label"
                      >
                        <i class="bi bi-box-arrow-up-right"></i>
                      </router-link>
                    </td>
                  </tr>
                </template>
                <tr v-if="!visibleEntries.length">
                  <td
                    v-if="hasActiveFilters || hasJournalFilters || hasScopeFilters"
                    colspan="6"
                    class="text-center text-muted py-4"
                  >
                    No activity matches the current filters.
                  </td>
                  <td v-else-if="persistent" colspan="6" class="text-center text-muted py-4">
                    No visible rows on this page. Rows from a disabled panel are hidden<template v-if="canLoadOlder"
                      >; older history is available below</template
                    >.
                  </td>
                  <td v-else colspan="6" class="text-center text-muted py-4">
                    No activity recorded yet. Send a request to the application, and its requests, SQL, exceptions, and
                    security events appear here.
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>

        <div v-if="canLoadOlder || loadingOlder" class="text-center my-3">
          <button class="btn btn-sm btn-outline-secondary" type="button" :disabled="loadingOlder" @click="loadOlder">
            <span
              v-if="loadingOlder"
              class="spinner-border spinner-border-sm me-1"
              role="status"
              aria-hidden="true"
            ></span>
            {{ loadingOlder ? 'Loading…' : 'Load older activity' }}
          </button>
        </div>
      </template>
    </template>

    <!-- Per-request profiler drawer -->
    <div v-if="profileRequestId" class="activity-drawer-backdrop" @click.self="closeProfile">
      <aside
        ref="drawerEl"
        class="activity-drawer card shadow"
        :class="{'activity-drawer--expanded': drawerExpanded}"
        tabindex="-1"
        role="dialog"
        aria-modal="true"
        aria-label="Request profile"
      >
        <div class="card-header d-flex flex-wrap align-items-center justify-content-between gap-2">
          <div class="d-flex align-items-center gap-2">
            <router-link
              v-if="backToInsightsLink"
              :to="backToInsightsLink"
              class="btn btn-sm btn-outline-secondary activity-back-insights"
            >
              <i class="bi bi-arrow-left me-1" aria-hidden="true"></i>Back to Runtime Insights
            </router-link>
            <h2 class="h6 mb-0">Request profile</h2>
          </div>
          <div class="d-flex flex-wrap align-items-center gap-2">
            <div
              v-if="currentProfileIndex >= 0 && profileableEntries.length > 1"
              class="btn-group btn-group-sm activity-drawer-stepping"
              role="group"
              aria-label="Step between profileable entries"
            >
              <button
                type="button"
                class="btn btn-outline-secondary activity-prev-request"
                aria-label="Previous profileable entry"
                :disabled="currentProfileIndex <= 0"
                @click="stepProfile(-1)"
              >
                <i class="bi bi-chevron-left" aria-hidden="true"></i>
              </button>
              <button
                type="button"
                class="btn btn-outline-secondary activity-next-request"
                aria-label="Next profileable entry"
                :disabled="currentProfileIndex >= profileableEntries.length - 1"
                @click="stepProfile(1)"
              >
                <i class="bi bi-chevron-right" aria-hidden="true"></i>
              </button>
            </div>
            <button
              type="button"
              class="btn btn-sm btn-outline-secondary activity-drawer-expand"
              :aria-pressed="drawerExpanded ? 'true' : 'false'"
              :title="drawerExpanded ? 'Restore standard sheet width' : 'Expand profile sheet width'"
              @click="drawerExpanded = !drawerExpanded"
            >
              <i
                class="bi me-1"
                :class="drawerExpanded ? 'bi-arrows-angle-contract' : 'bi-arrows-angle-expand'"
                aria-hidden="true"
              ></i
              >{{ drawerExpanded ? 'Compact' : 'Wide' }}
            </button>
            <template v-if="profile && profile.available && !profileLoading && !aiExport">
              <button class="btn btn-sm btn-outline-secondary activity-copy-ai" type="button" @click="openAiExport">
                <i class="bi bi-stars me-1" aria-hidden="true"></i>Copy for AI
              </button>
              <button class="btn btn-sm btn-outline-secondary" type="button" @click="copyProfile">
                <i class="bi bi-clipboard me-1" aria-hidden="true"></i
                >{{ copiedKey === 'profile' ? 'Copied' : 'Copy profile' }}
              </button>
            </template>
            <button class="btn-close" type="button" aria-label="Close" @click="closeProfile"></button>
          </div>
        </div>
        <div class="card-body activity-drawer-body">
          <div v-if="profileLoading" class="text-muted">Loading…</div>
          <div v-else-if="profileError" class="alert alert-danger">{{ profileError }}</div>
          <AiExportPreview
            v-else-if="aiExport"
            :error="aiExport.error"
            :loading="aiExport.loading"
            :markdown="aiExport.markdown"
            :omissions="aiExport.omissions"
            heading="Copy profile for AI"
            @close="closeAiExport"
          />
          <div v-else-if="!profile?.available">
            <section
              v-if="journalProfile?.available"
              class="mb-3 activity-profile-section"
              aria-labelledby="activity-execution-heading"
            >
              <h3 id="activity-execution-heading" class="activity-profile-section__title">
                <span class="activity-profile-section__icon" aria-hidden="true">
                  <i class="bi bi-arrow-left-right"></i>
                </span>
                <span>{{
                  journalProfile.route?.startsWith('Scheduled:') || journalProfile.route?.startsWith('Message:')
                    ? 'Execution'
                    : 'Request'
                }}</span>
              </h3>
              <dl class="row small mb-0">
                <dt class="col-4">Route</dt>
                <dd class="col-8">
                  <code>{{ journalProfile.route }}</code>
                </dd>
                <template v-if="journalProfile.status != null">
                  <dt class="col-4">Status</dt>
                  <dd class="col-8">{{ journalProfile.status }}</dd>
                </template>
                <dt class="col-4">Duration</dt>
                <dd class="col-8">{{ formatDurationMs(journalProfile.durationMicros / 1000) }}</dd>
                <template v-if="journalProfile.requestId">
                  <dt class="col-4">Request id</dt>
                  <dd class="col-8">
                    <code>{{ journalProfile.requestId }}</code>
                    <span class="text-muted ms-1">(<code>X-BootUI-Request-Id</code> header)</span>
                  </dd>
                </template>
              </dl>
            </section>
            <section
              v-if="highlights.length"
              class="mb-3 activity-profile-section activity-stands-out"
              aria-label="What stands out"
            >
              <h3 class="activity-profile-section__title">
                <span class="activity-profile-section__icon" aria-hidden="true">
                  <i class="bi bi-binoculars"></i>
                </span>
                <span>What stands out</span>
              </h3>
              <ul class="list-unstyled small mb-0 activity-stands-out__list">
                <li v-for="item in highlights" :key="item.id" class="activity-stands-out__item">
                  <span class="badge" :class="`text-bg-${item.tone}`">{{ item.badge }}</span>
                  <code class="activity-stands-out__text">{{ item.text }}</code>
                  <span v-if="item.detail" class="text-muted"> · {{ item.detail }}</span>
                </li>
              </ul>
            </section>
            <p v-if="profile?.unavailableReason && journalProfile?.status != null" class="small text-muted">
              HTTP-exchange details unavailable: {{ profile.unavailableReason }}
            </p>
            <div v-if="profile?.unavailableReason && !journalProfile?.available" class="alert alert-warning">
              {{ profile.unavailableReason }}
            </div>
            <RequestJournalProfile
              v-if="journalProfile"
              :profile="journalProfile"
              :origin="profileOrigin"
              :method="profile?.request?.method || resolvedProfileEntry?.method"
              :path="profile?.request?.path || resolvedProfileEntry?.path"
              :status="profile?.request?.status ?? resolvedProfileEntry?.status"
              @compare-with="compareJournalBaseline"
              @open-request="openBaselineRequest"
            />
            <RequestCodePath
              :request-id="journalProfile?.requestId || profileRequestId"
              :route="journalProfile?.route"
            />
          </div>
          <div v-else-if="profile">
            <section class="mb-3 activity-profile-section">
              <h3 class="activity-profile-section__title">
                <span class="activity-profile-section__icon" aria-hidden="true">
                  <i class="bi bi-arrow-left-right"></i>
                </span>
                <span>Request</span>
              </h3>
              <dl class="row small mb-0">
                <dt class="col-4">Method · Path</dt>
                <dd class="col-8">
                  <code>{{ profile.request.method }} {{ profile.request.path }}</code>
                </dd>
                <dt class="col-4">Status</dt>
                <dd class="col-8">{{ profile.request.status }}</dd>
                <dt class="col-4">Duration</dt>
                <dd class="col-8">{{ formatDurationMs(profile.request.durationMs) }}</dd>
                <template v-if="profile.request.principal">
                  <dt class="col-4">Principal</dt>
                  <dd class="col-8">{{ profile.request.principal }}</dd>
                </template>
                <template v-if="profile.request.requestId || journalProfile?.requestId">
                  <dt class="col-4">Request id</dt>
                  <dd class="col-8">
                    <code>{{ profile.request.requestId || journalProfile?.requestId }}</code>
                    <span class="text-muted ms-1">(<code>X-BootUI-Request-Id</code> header)</span>
                  </dd>
                </template>
                <template v-if="profile.request.traceId">
                  <dt class="col-4">Trace id</dt>
                  <dd class="col-8">
                    <code>{{ profile.request.traceId }}</code>
                  </dd>
                </template>
              </dl>
            </section>

            <section v-if="profile.timing" class="mb-3 activity-profile-section">
              <h3 class="activity-profile-section__title">
                <span class="activity-profile-section__icon" aria-hidden="true">
                  <i class="bi bi-stopwatch"></i>
                </span>
                <span>Timing</span>
              </h3>
              <p class="small mb-1">{{ timingSummary }}</p>
              <div v-if="workBreakdown" class="activity-work-breakdown mt-2" aria-hidden="true">
                <div class="activity-work-bar">
                  <span
                    v-for="segment in workBreakdown.segments"
                    :key="segment.id"
                    class="activity-work-segment"
                    :class="`activity-work-segment--${segment.tone}`"
                    :style="{width: `${segment.share}%`}"
                    :title="segment.label"
                  ></span>
                </div>
                <div class="activity-work-legend small text-muted mt-1">
                  <span v-for="segment in workBreakdown.segments" :key="segment.id" class="activity-work-legend__item">
                    <span class="activity-work-swatch" :class="`activity-work-segment--${segment.tone}`"></span>
                    <code>{{ segment.label }}</code>
                  </span>
                </div>
              </div>
            </section>

            <section
              v-if="highlights.length"
              class="mb-3 activity-profile-section activity-stands-out"
              aria-label="What stands out"
            >
              <h3 class="activity-profile-section__title">
                <span class="activity-profile-section__icon" aria-hidden="true">
                  <i class="bi bi-binoculars"></i>
                </span>
                <span>What stands out</span>
              </h3>
              <ul class="list-unstyled small mb-0 activity-stands-out__list">
                <li v-for="item in highlights" :key="item.id">
                  <button
                    type="button"
                    class="activity-stands-out__item activity-stands-out__btn bootui-keyboard-target"
                    @click="jumpToProfileSection(item.section)"
                  >
                    <span class="badge" :class="`text-bg-${item.tone}`">{{ item.badge }}</span>
                    <code class="activity-stands-out__text">{{ item.text }}</code>
                    <span v-if="item.detail" class="text-muted"> · {{ item.detail }}</span>
                  </button>
                </li>
              </ul>
            </section>

            <PanelTabs
              class="mb-3 activity-profile-tabs"
              :tabs="PROFILE_TABS"
              :selected="profileTab"
              id-prefix="request-profile"
              label="Request profile sections"
              @select="profileTab = $event"
            />

            <p v-if="profile.approximate" class="alert alert-secondary small py-2 mb-3" role="note">
              <i class="bi bi-info-circle me-1" aria-hidden="true"></i>Parts of this profile are approximate: some
              signals were matched by time window only.
            </p>

            <div v-show="profileTab === 'all' || profileTab === 'journal'">
              <RequestJournalProfile
                v-if="journalProfile"
                :profile="journalProfile"
                :origin="profileOrigin"
                :method="profile.request?.method || resolvedProfileEntry?.method"
                :path="profile.request?.path || resolvedProfileEntry?.path"
                :status="profile.request?.status ?? resolvedProfileEntry?.status"
                @compare-with="compareJournalBaseline"
                @open-request="openBaselineRequest"
              />
            </div>

            <section
              v-if="profile.exceptions.length || (sections.EXCEPTION && !sections.EXCEPTION.available)"
              v-show="profileTab === 'all' || profileTab === 'security'"
              class="mb-3 activity-profile-section"
            >
              <h3 class="activity-profile-section__title">
                <span class="activity-profile-section__icon" aria-hidden="true">
                  <i class="bi bi-exclamation-octagon"></i>
                </span>
                <span>Exceptions</span>
                <span
                  v-if="sections.EXCEPTION?.tierLabel"
                  class="badge text-bg-light border fw-normal ms-1 activity-tier"
                  :title="sections.EXCEPTION.tierTitle"
                  >{{ sections.EXCEPTION.tierLabel }}</span
                >
              </h3>
              <p v-if="sections.EXCEPTION && !sections.EXCEPTION.available" class="text-muted small mb-0">
                {{ sections.EXCEPTION.unavailableReason }}
              </p>
              <div v-for="(ex, index) in profile.exceptions" :key="index" class="small mb-1">
                <router-link
                  v-if="profileExceptionLink(ex)"
                  :to="profileExceptionLink(ex)"
                  class="btn btn-outline-secondary btn-sm align-baseline"
                  :title="profileExceptionLink(ex).label"
                  ><code>{{ ex.exceptionClassName }}</code></router-link
                >
                <code v-else>{{ ex.exceptionClassName }}</code>
                <span v-if="ex.message" class="text-muted">: {{ ex.message }}</span>
                <span v-if="childTierLabel(sections.EXCEPTION, index)" class="text-muted activity-child-tier">
                  · {{ childTierLabel(sections.EXCEPTION, index) }}</span
                >
                <span v-if="ex.location" class="d-block text-muted">{{ ex.location }}</span>
                <div
                  v-if="ex.bindingDiagnostics && ex.bindingDiagnostics.length"
                  class="mt-1 activity-binding-diagnostics"
                >
                  <span
                    v-for="(d, di) in ex.bindingDiagnostics"
                    :key="di"
                    class="badge text-bg-light border fw-normal me-1"
                  >
                    <code>{{ d.targetType }}</code> · <code>{{ d.fieldPath }}</code> ({{ d.reason }})
                  </span>
                </div>
                <span v-if="profileExceptionLink(ex) && !ex.exceptionGroupId?.trim()" class="d-block text-muted">
                  Group ID unavailable; opens a class-name search.
                </span>
              </div>
              <p v-if="sections.EXCEPTION?.truncationText" class="text-muted small mb-0">
                {{ sections.EXCEPTION.truncationText }}
              </p>
            </section>

            <section v-show="profileTab === 'all' || profileTab === 'sql'" class="mb-3 activity-profile-section">
              <h3 class="activity-profile-section__title">
                <span class="activity-profile-section__icon" aria-hidden="true">
                  <i class="bi bi-database"></i>
                </span>
                <span>SQL</span>
                <span
                  v-if="profile.sqlCorrelationApproximate"
                  class="badge text-bg-secondary ms-1"
                  title="Correlated by time window only (no trace id or uniquely identifiable serving thread)"
                >
                  approximate
                </span>
                <span
                  v-else-if="profile.sql && profile.sql.length"
                  class="badge text-bg-success ms-1"
                  title="Correlated exactly by trace id or the request's serving thread"
                >
                  exact
                </span>
                <span
                  v-if="sections.SQL?.tierLabel"
                  class="badge text-bg-light border fw-normal ms-1 activity-tier"
                  :title="sections.SQL.tierTitle"
                  >{{ sections.SQL.tierLabel }}</span
                >
              </h3>
              <div v-for="group in profile.sqlGroups" :key="group.sql" class="small mb-1">
                <span v-if="group.potentialNPlusOne" class="badge text-bg-danger me-1">
                  N+1 · {{ group.executions }} identical
                </span>
                <span v-else class="badge text-bg-light me-1">×{{ group.executions }}</span>
                <code>{{ group.sql }}</code>
                <div v-if="group.callSites && group.callSites.length" class="call-sites text-muted">
                  <div v-for="site in group.callSites" :key="site" class="font-monospace">at {{ site }}</div>
                </div>
              </div>
              <p v-if="sections.SQL && !sections.SQL.available" class="text-muted small mb-0">
                {{ sections.SQL.unavailableReason }}
              </p>
              <p v-else-if="!profile.sql.length" class="text-muted small mb-0">No SQL correlated to this request.</p>
              <p v-if="sections.SQL?.truncationText" class="text-muted small mb-0">
                {{ sections.SQL.truncationText }}
              </p>
            </section>

            <section
              v-if="sections.CACHE"
              v-show="profileTab === 'all' || profileTab === 'sql'"
              class="mb-3 activity-profile-section"
            >
              <h3 class="activity-profile-section__title">
                <span class="activity-profile-section__icon" aria-hidden="true">
                  <i class="bi bi-lightning-charge"></i>
                </span>
                <span>Cache accesses</span>
                <span
                  v-if="sections.CACHE.tierLabel"
                  class="badge text-bg-light border fw-normal ms-1 activity-tier"
                  :title="sections.CACHE.tierLabel"
                  >{{ sections.CACHE.tierLabel }}</span
                >
              </h3>
              <p v-if="!sections.CACHE.available" class="text-muted small mb-0">
                {{ sections.CACHE.unavailableReason }}
              </p>
              <template v-else>
                <div
                  v-for="(access, index) in profile.cacheAccesses"
                  :key="index"
                  class="small mb-1 activity-cache-access"
                >
                  <code>{{ cacheAccessSummary(access) }}</code>
                  <span v-if="access.keyHash" class="text-muted"> · key {{ access.keyHash }}</span>
                  <span v-if="childTierLabel(sections.CACHE, index)" class="text-muted activity-child-tier">
                    · {{ childTierLabel(sections.CACHE, index) }}</span
                  >
                </div>
                <p v-if="!profile.cacheAccesses?.length" class="text-muted small mb-0">
                  No cache accesses correlated to this request.
                </p>
                <p v-if="sections.CACHE.truncationText" class="text-muted small mb-0">
                  {{ sections.CACHE.truncationText }}
                </p>
              </template>
            </section>

            <section
              v-if="sections.REST_CLIENT"
              v-show="profileTab === 'all' || profileTab === 'outbound'"
              class="mb-3 activity-profile-section"
            >
              <h3 class="activity-profile-section__title">
                <span class="activity-profile-section__icon" aria-hidden="true">
                  <i class="bi bi-globe2"></i>
                </span>
                <span>REST client calls</span>
                <span
                  v-if="sections.REST_CLIENT.tierLabel"
                  class="badge text-bg-light border fw-normal ms-1 activity-tier"
                  :title="sections.REST_CLIENT.tierTitle"
                  >{{ sections.REST_CLIENT.tierLabel }}</span
                >
              </h3>
              <p v-if="!sections.REST_CLIENT.available" class="text-muted small mb-0">
                {{ sections.REST_CLIENT.unavailableReason }}
              </p>
              <template v-else>
                <div v-for="(call, index) in profile.restCalls" :key="call.id" class="small mb-1 activity-rest-call">
                  <code>{{ restCallSummary(call) }}</code>
                  <span class="text-muted"> · {{ formatDurationMs(call.durationMillis) }}</span>
                  <span v-if="childTierLabel(sections.REST_CLIENT, index)" class="text-muted activity-child-tier">
                    · {{ childTierLabel(sections.REST_CLIENT, index) }}</span
                  >
                  <span v-if="!call.success && call.errorMessage" class="d-block text-muted">{{
                    call.errorMessage
                  }}</span>
                  <div v-if="call.callSite" class="call-sites text-muted font-monospace">at {{ call.callSite }}</div>
                </div>
                <p v-if="!profile.restCalls?.length" class="text-muted small mb-0">
                  No REST client calls correlated to this request.
                </p>
                <p v-if="sections.REST_CLIENT.truncationText" class="text-muted small mb-0">
                  {{ sections.REST_CLIENT.truncationText }}
                </p>
              </template>
            </section>

            <section
              v-if="profile.trace && profile.trace.spans.length"
              v-show="profileTab === 'all' || profileTab === 'outbound'"
              class="mb-3 activity-profile-section"
            >
              <h3 class="activity-profile-section__title">
                <span class="activity-profile-section__icon" aria-hidden="true">
                  <i class="bi bi-bezier2"></i>
                </span>
                <span>Trace waterfall</span>
              </h3>
              <TraceWaterfall :spans="profile.trace.spans" compact focus-on-overflow />
            </section>

            <section
              v-if="
                (profile.security && profile.security.length) || (sections.SECURITY && !sections.SECURITY.available)
              "
              v-show="profileTab === 'all' || profileTab === 'security'"
              class="mb-3 activity-profile-section"
            >
              <h3 class="activity-profile-section__title">
                <span class="activity-profile-section__icon" aria-hidden="true">
                  <i class="bi bi-shield-lock"></i>
                </span>
                <span>Security events</span>
                <span
                  v-if="sections.SECURITY?.tierLabel"
                  class="badge text-bg-light border fw-normal ms-1 activity-tier"
                  :title="sections.SECURITY.tierTitle"
                  >{{ sections.SECURITY.tierLabel }}</span
                >
              </h3>
              <p v-if="sections.SECURITY && !sections.SECURITY.available" class="text-muted small mb-0">
                {{ sections.SECURITY.unavailableReason }}
              </p>
              <div v-for="(event, index) in profile.security" :key="index" class="small mb-1">
                <code>{{ event.type }}</code>
                <span v-if="event.principal" class="text-muted"> · {{ event.principal }}</span>
                <span
                  v-if="securityEventExact(sections.SECURITY, event, index)"
                  class="badge text-bg-success ms-1"
                  title="Correlated exactly by the request's serving thread or its BootUI request id"
                >
                  exact
                </span>
                <span
                  v-else-if="event.principalMatched"
                  class="badge text-bg-light ms-1"
                  title="Principal matches the request"
                >
                  principal
                </span>
                <span v-if="childTierLabel(sections.SECURITY, index)" class="text-muted activity-child-tier">
                  · {{ childTierLabel(sections.SECURITY, index) }}</span
                >
              </div>
              <p v-if="sections.SECURITY?.truncationText" class="text-muted small mb-0">
                {{ sections.SECURITY.truncationText }}
              </p>
            </section>

            <div v-show="profileTab === 'all' || profileTab === 'journal'">
              <RequestCodePath
                :request-id="journalProfile?.requestId || profileRequestId"
                :route="journalProfile?.route"
              />
            </div>

            <section v-if="profile.notes.length || tiersNote" class="activity-profile-section">
              <h3 class="activity-profile-section__title">
                <span class="activity-profile-section__icon" aria-hidden="true">
                  <i class="bi bi-info-circle"></i>
                </span>
                <span>Notes</span>
              </h3>
              <ul class="small text-muted mb-0">
                <li v-for="(note, index) in profile.notes" :key="index">{{ note }}</li>
                <li v-if="tiersNote">{{ tiersNote }}</li>
              </ul>
            </section>
          </div>
        </div>
      </aside>
    </div>
  </div>
</template>

<style scoped>
.activity-detail--clamped {
  display: -webkit-box !important;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 3;
  line-clamp: 3;
  overflow: hidden;
  overflow-wrap: anywhere;
}

.activity-flow {
  border-top: 1px solid var(--bootui-border);
  padding-top: 1rem;
}

.activity-flow__header {
  align-items: center;
  display: flex;
  flex-wrap: wrap;
  gap: 0.75rem;
  justify-content: space-between;
  margin-bottom: 0.85rem;
}

.activity-drawer-backdrop {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.35);
  display: flex;
  justify-content: flex-end;
  z-index: 1050;
}

.activity-drawer.card {
  background: var(--bootui-surface-solid);
  width: min(880px, 100%);
  height: 100%;
  border-radius: 0;
  overflow: hidden;
}

.activity-drawer--expanded.card {
  width: min(1260px, 100%);
}

.activity-drawer-body {
  overflow-y: auto;
}

.activity-work-bar {
  display: flex;
  gap: 2px;
  height: 0.55rem;
  background: var(--bootui-surface-alt);
  border-radius: var(--bootui-radius-pill);
  overflow: hidden;
}

.activity-work-segment {
  display: block;
  min-width: 4px;
}

.activity-work-segment--danger {
  background: var(--bootui-danger);
}

.activity-work-segment--warning {
  background: var(--bootui-warning);
}

.activity-work-segment--success {
  background: var(--bootui-green);
}

.activity-work-segment--primary {
  background: var(--bootui-blue);
}

.activity-work-segment--info {
  background: var(--bootui-info);
}

.activity-work-segment--neutral {
  background: var(--bootui-text-subtle);
}

.activity-work-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 0.75rem;
}

.activity-work-legend__item {
  align-items: center;
  display: inline-flex;
  gap: 0.35rem;
}

.activity-work-swatch {
  border-radius: 50%;
  display: inline-block;
  height: 0.55rem;
  width: 0.55rem;
}

.activity-profile-section {
  background: var(--bootui-surface-alt);
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-md);
  padding: 0.85rem 1rem;
}

.activity-profile-section__title {
  align-items: center;
  color: var(--bootui-text);
  display: flex;
  flex-wrap: wrap;
  font-size: 1rem;
  font-weight: 700;
  gap: 0.5rem;
  margin-bottom: 0.65rem;
}

.activity-profile-section__icon {
  align-items: center;
  background: var(--bootui-nav-hover-bg);
  border-radius: var(--bootui-radius-xs);
  color: var(--bootui-green-dark);
  display: inline-flex;
  font-size: 1rem;
  height: 1.75rem;
  justify-content: center;
  width: 1.75rem;
}

.activity-stands-out {
  background: var(--bootui-surface-alt);
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-md);
  padding: 0.85rem 1rem;
}

.activity-stands-out__list {
  display: grid;
  gap: 0.5rem;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
}

.activity-kpi-icon {
  align-items: center;
  border-radius: var(--bootui-radius-sm);
  display: inline-flex;
  flex-shrink: 0;
  font-size: 1.15rem;
  height: 2.35rem;
  justify-content: center;
  width: 2.35rem;
}

.activity-kpi-icon--green {
  background: rgba(25, 135, 84, 0.12);
  color: var(--bootui-green-dark);
}

.activity-kpi-icon--blue {
  background: rgba(13, 110, 253, 0.12);
  color: var(--bootui-blue);
}

.activity-kpi-icon--amber {
  background: rgba(255, 193, 7, 0.18);
  color: var(--bootui-warning-text-strong);
}

.activity-kpi-icon--danger {
  background: rgba(220, 53, 69, 0.12);
  color: var(--bootui-danger-text);
}

.activity-type-pill {
  border-radius: var(--bootui-radius-pill);
  font-size: 0.85rem;
  padding: 0.2rem 0.65rem;
}

.activity-type-pill__count {
  background: rgba(15, 23, 42, 0.08);
  border-radius: var(--bootui-radius-pill);
  font-size: 0.72rem;
  padding: 0.05rem 0.4rem;
}

.btn-primary .activity-type-pill__count {
  background: rgba(255, 255, 255, 0.22);
}

.activity-feed-card {
  background: var(--bootui-surface-solid);
}

.activity-stands-out__item {
  align-items: center;
  background: var(--bootui-surface-solid);
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-sm);
  color: var(--bootui-text);
  display: flex;
  flex-wrap: wrap;
  gap: 0.45rem;
  padding: 0.35rem 0.6rem;
  text-align: start;
  width: 100%;
}

.activity-stands-out__btn {
  cursor: pointer;
  transition: background-color 150ms ease;
}

.activity-stands-out__btn:hover {
  background: var(--bootui-nav-hover-bg);
}

.activity-stands-out__text {
  overflow-wrap: anywhere;
}

.activity-row-clickable {
  cursor: pointer;
}

.activity-kpi-link {
  transition:
    border-color 0.15s ease,
    box-shadow 0.15s ease;
}

.activity-kpi-link:hover,
.activity-kpi-link:focus-visible {
  border-color: var(--bs-primary);
  box-shadow: 0 0 0 0.15rem rgba(var(--bs-primary-rgb), 0.25);
}

.activity-table {
  table-layout: fixed;
  width: 100%;
  min-width: 40rem;
}

.activity-col-time {
  width: 5.5rem;
}

.activity-col-type {
  width: 8.5rem;
}

.activity-col-severity {
  width: 5rem;
}

.activity-col-summary {
  width: auto;
}

.activity-col-duration {
  width: 5.5rem;
}

.activity-col-actions {
  width: 8rem;
}

.activity-summary-cell {
  overflow-wrap: anywhere;
  word-break: break-word;
  white-space: normal;
}

.activity-child-row > td {
  background-color: var(--bs-secondary-bg);
  color: var(--bs-secondary-color);
  border-top-color: transparent;
}

.activity-child-row > td:first-child {
  box-shadow: inset 0.2rem 0 0 var(--bs-primary-border-subtle, var(--bs-primary));
}

.activity-child-type {
  padding-left: 0.75rem;
}

.activity-principal-tag {
  font-weight: 500;
}

/* Latency heat: shared yellow-to-red ramp used for both the row tint and the duration badge. */
.activity-slow-1 > td {
  background-color: rgba(255, 193, 7, 0.16);
}

.activity-slow-2 > td {
  background-color: rgba(253, 126, 20, 0.2);
}

.activity-slow-3 > td {
  background-color: rgba(220, 53, 69, 0.22);
}

.activity-slow-4 > td {
  background-color: rgba(176, 0, 32, 0.32);
}

.activity-lat-1 {
  color: var(--bootui-heat-low-text);
  background-color: var(--bootui-heat-low-bg);
}

.activity-lat-2 {
  color: #fff;
  background-color: var(--bootui-high);
}

.activity-lat-3 {
  color: #fff;
  background-color: var(--bootui-danger);
}

.activity-lat-4 {
  color: #fff;
  background-color: var(--bootui-critical);
}

.activity-text-filter {
  min-width: 16rem;
  flex: 1 1 16rem;
}

.activity-scope-filter {
  flex: 1 1 10rem;
  max-width: 16rem;
  min-width: 10rem;
}

.activity-archive-note {
  padding-left: 0.75rem;
}

.activity-origin-badge {
  border: 1px solid var(--bootui-border);
  font-family: var(--bs-font-monospace);
  font-size: 0.72rem;
  font-weight: 500;
  max-width: 22rem;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.activity-sparkline-svg {
  height: 36px;
  display: block;
}

.activity-spark-bar {
  fill: var(--bs-primary, #0d6efd);
  opacity: 0.55;
}

.activity-spark-error {
  fill: var(--bs-danger, #dc3545);
}
.activity-spark-marker {
  stroke: var(--bootui-text-muted);
  stroke-width: 1px;
  stroke-dasharray: 3 2;
}
@media (prefers-reduced-motion: reduce) {
  .activity-kpi-link,
  .activity-stands-out__btn {
    transition: none;
  }
}
</style>
