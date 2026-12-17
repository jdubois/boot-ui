// Pure helpers for the Live Activity stream so the grouping/filtering logic can be unit-tested
// independently of the Vue component.

/**
 * Nest correlated child signals (SQL, REST client calls, exceptions, security events) under the HTTP
 * request entry they belong to, using the server-computed {@code parentId}. Top-level entries keep their
 * newest-first input order; each request's {@code children} are ordered chronologically (oldest first) so
 * they read as the sequence of things that happened while the request was handled.
 *
 * An entry whose {@code parentId} is absent, self-referential, or not present in the supplied list
 * stays top-level (so nothing is hidden when its parent has scrolled out of the window). Every returned
 * entry carries a {@code children} array (possibly empty).
 *
 * @param {Array<object>} entries flat entries, newest-first, each optionally carrying `parentId`
 * @returns {Array<object & {children: Array<object>}>}
 */
export function nestEntries(entries) {
  const list = entries || []
  const byId = new Map(list.map((entry) => [parentIdentity(entry, entry.id), entry]))
  const childrenByParent = new Map()
  const topLevel = []
  for (const entry of list) {
    const parentId = entry.parentId
    const parentKey = parentIdentity(entry, parentId)
    if (parentId && parentId !== entry.id && byId.has(parentKey)) {
      const bucket = childrenByParent.get(parentKey) || []
      bucket.push(entry)
      childrenByParent.set(parentKey, bucket)
    } else {
      topLevel.push(entry)
    }
  }
  return topLevel.map((entry) => {
    const kids = childrenByParent.get(parentIdentity(entry, entry.id)) || []
    const children = [...kids].sort((a, b) => (a.timestamp || 0) - (b.timestamp || 0))
    return {...entry, children}
  })
}

/**
 * Filter activity entries by type, severity and a free-text needle (all case-insensitive). An
 * {@code errorsOnly} flag keeps only ERROR-severity entries. Empty/false filters match all.
 *
 * The free-text needle is matched against the entry summary, detail, path, method and type so a
 * developer can quickly narrow to a path fragment, status, exception class or SQL snippet.
 *
 * @param {Array<object>} entries
 * @param {{type?: string, severity?: string, text?: string, errorsOnly?: boolean}} filters
 * @returns {Array<object>}
 */
export function filterEntries(entries, {type = '', severity = '', text = '', errorsOnly = false} = {}) {
  const typeFilter = (type || '').toUpperCase()
  const severityFilter = (severity || '').toUpperCase()
  const needle = (text || '').trim().toLowerCase()
  return (entries || []).filter((entry) => {
    if (errorsOnly && (entry.severity || '').toUpperCase() !== 'ERROR') return false
    if (typeFilter && (entry.type || '').toUpperCase() !== typeFilter) return false
    if (severityFilter && (entry.severity || '').toUpperCase() !== severityFilter) return false
    if (needle && !matchesText(entry, needle)) return false
    return true
  })
}

function matchesText(entry, needle) {
  const haystack = [entry.summary, entry.detail, entry.path, entry.method, entry.type]
    .filter((value) => value != null)
    .join(' ')
    .toLowerCase()
  return haystack.includes(needle)
}

/**
 * Collapse runs of adjacent entries that share the same type, severity and summary into a single
 * row carrying an occurrence count, to cut noise from repeated activity. Order is preserved and the
 * first entry of each run is kept as the representative (so its id/timestamp drive interactions).
 * Exceptions also keep distinct group identities separate, even when their visible summaries match.
 *
 * @param {Array<object>} entries already sorted newest-first
 * @returns {Array<object & {count: number}>}
 */
export function groupEntries(entries) {
  const grouped = []
  for (const entry of entries || []) {
    const previous = grouped[grouped.length - 1]
    if (
      previous &&
      previous.type === entry.type &&
      previous.severity === entry.severity &&
      previous.summary === entry.summary &&
      sameOrigin(previous, entry) &&
      (entry.type !== 'EXCEPTION' || previous.exceptionGroupId === entry.exceptionGroupId)
    ) {
      previous.count += 1
      continue
    }
    grouped.push({...entry, count: 1})
  }
  return grouped
}

/**
 * Bucket entries into a fixed number of equal-width time slots spanning the observed time range, to
 * drive a requests-over-time sparkline. Each bucket reports the total number of entries and how many
 * were ERROR severity, so spikes and error bursts are visible at a glance. Returns an empty array
 * when there are no entries.
 *
 * @param {Array<object>} entries entries carrying a numeric `timestamp` (epoch ms)
 * @param {number} bucketCount number of buckets to produce (clamped to at least 1)
 * @returns {Array<{start: number, end: number, count: number, errors: number}>} oldest bucket first
 */
export function bucketEntries(entries, bucketCount = 24) {
  const list = (entries || []).filter((entry) => typeof entry.timestamp === 'number')
  const buckets = Math.max(1, Math.floor(bucketCount))
  if (!list.length) return []
  let min = Infinity
  let max = -Infinity
  for (const entry of list) {
    if (entry.timestamp < min) min = entry.timestamp
    if (entry.timestamp > max) max = entry.timestamp
  }
  const span = max - min
  const width = span <= 0 ? 0 : span / buckets
  const result = Array.from({length: buckets}, (_, index) => ({
    start: min + index * (width || 0),
    end: min + (index + 1) * (width || 0),
    count: 0,
    errors: 0
  }))
  for (const entry of list) {
    let index = width <= 0 ? buckets - 1 : Math.floor((entry.timestamp - min) / width)
    if (index >= buckets) index = buckets - 1
    if (index < 0) index = 0
    result[index].count += 1
    if ((entry.severity || '').toUpperCase() === 'ERROR') result[index].errors += 1
  }
  return result
}

/**
 * Where each control or availability marker (a MARKER entry: a BootUI action, an availability change, a configuration
 * refresh, or shutdown) falls on the same time axis as {@link bucketEntries}, in percent of its width.
 */
export function markerPositions(entries) {
  const list = (entries || []).filter((entry) => typeof entry.timestamp === 'number')
  const markers = list.filter((entry) => entry.type === 'MARKER')
  if (!markers.length) return []
  let min = Infinity
  let max = -Infinity
  for (const entry of list) {
    if (entry.timestamp < min) min = entry.timestamp
    if (entry.timestamp > max) max = entry.timestamp
  }
  const span = max - min
  return markers.map((entry) => ({
    key: entry.id,
    x: span <= 0 ? 100 : ((entry.timestamp - min) / span) * 100,
    label: entry.detail ? `${entry.summary}: ${entry.detail}` : entry.summary
  }))
}

/**
 * Build a deep link from a merged stream entry to the dedicated panel that owns that signal, so the
 * Live Activity view is a launchpad rather than a dead end. Most link types prefill the target panel's
 * free-text filter (read from {@code ?q=}) to surface the originating record. Exceptions with a retained
 * group id and captured emails instead link by {@code ?id=} to open that exact record's detail.
 *
 * Returns {@code null} for entry types without a dedicated drill-down (for example SECURITY) or when
 * there is no useful needle to filter by.
 *
 * @param {object} entry a merged activity entry
 * @returns {{path: string, query?: object, label: string}|null}
 */
// A runtime journal event id: the run id, then the event's sequence in that run.
const JOURNAL_EVENT_ID = /^(?:[0-9a-f]{8}|[0-9a-f]{32})-\d+$/

export function deepLink(entry) {
  if (!entry) return null
  switch (entry.type) {
    case 'REQUEST':
      return entry.path ? {path: '/http-exchanges', query: {q: entry.path}, label: 'Open in HTTP Exchanges'} : null
    case 'SQL': {
      const needle = sqlNeedle(entry.summary)
      return needle ? {path: '/sql-trace', query: {q: needle}, label: 'Open in SQL Trace'} : null
    }
    case 'REST_CLIENT':
      return entry.path ? {path: '/rest-client-trace', query: {q: entry.path}, label: 'Open in REST Client'} : null
    case 'EXCEPTION': {
      if (typeof entry.exceptionGroupId === 'string' && entry.exceptionGroupId.trim()) {
        return {
          path: '/exceptions',
          query: {
            id: entry.exceptionGroupId,
            ...(entry.parentId ? {request: entry.parentId} : {})
          },
          label: 'Open exception details'
        }
      }
      const needle = exceptionNeedle(entry.summary)
      return needle ? {path: '/exceptions', query: {q: needle}, label: 'Open in Exceptions'} : null
    }
    case 'SCHEDULED': {
      const needle = (entry.summary || '').trim()
      return needle ? {path: '/scheduled', query: {q: needle}, label: 'Open in Scheduled Tasks'} : null
    }
    case 'CACHE':
      return {path: '/cache', label: 'Open in Cache'}
    case 'MAIL':
      // A row from the runtime journal carries no Email panel id, so it opens the panel itself.
      if (JOURNAL_EVENT_ID.test(entry.id || '')) return {path: '/email', label: 'Open in Email'}
      return entry.id ? {path: '/email', query: {id: entry.id}, label: 'Open in Email'} : null
    case 'FAULT_TOLERANCE': {
      const needle = faultToleranceNeedle(entry.summary)
      return needle
        ? {path: '/fault-tolerance', query: {q: needle}, label: 'Open in Fault Tolerance'}
        : {path: '/fault-tolerance', label: 'Open in Fault Tolerance'}
    }
    case 'TRANSACTION':
      return {path: '/transactions', label: 'Open in Transactions'}
    case 'LOG':
      return {path: '/log-tail', label: 'Open in Log Tail'}
    case 'AI':
      return {path: '/ai', label: 'Open in AI Framework'}
    case 'WEBSOCKET':
      return {path: '/websockets', label: 'Open in WebSockets'}
    case 'ORM':
      return {path: '/hibernate-statistics', label: 'Open in Hibernate Statistics'}
    case 'HYPERSISTENCE_OPTIMIZER':
      return {path: '/hibernate', label: 'Open in Hibernate Advisor'}
    case 'MESSAGING': {
      // Rows rendered from the runtime journal name their broker in the detail line instead of an id prefix.
      if ((entry.id || '').startsWith('jms-') || entry.detail === 'jms') {
        const needle = jmsNeedle(entry.summary)
        return needle ? {path: '/jms', query: {q: needle}, label: 'Open in JMS'} : {path: '/jms', label: 'Open in JMS'}
      }
      if ((entry.id || '').startsWith('rabbit-') || entry.detail === 'rabbitmq') {
        const needle = rabbitNeedle(entry)
        return needle
          ? {path: '/rabbitmq', query: {q: needle}, label: 'Open in RabbitMQ'}
          : {path: '/rabbitmq', label: 'Open in RabbitMQ'}
      }
      const needle = kafkaNeedle(entry.summary)
      return needle
        ? {path: '/kafka', query: {q: needle}, label: 'Open in Kafka'}
        : {path: '/kafka', label: 'Open in Kafka'}
    }
    default:
      return null
  }
}

function sqlNeedle(summary) {
  return (summary || '').replace(/…$/, '').trim()
}

function exceptionNeedle(summary) {
  const text = (summary || '').trim()
  if (!text) return ''
  const colon = text.indexOf(': ')
  return colon > 0 ? text.slice(0, colon) : text
}

function kafkaNeedle(summary) {
  return messagingNeedle(summary)
    .replace(/\s*\[\d+]$/, '')
    .trim()
}

function rabbitNeedle(entry) {
  const value = messagingNeedle(entry.summary)
  if (value === '(unknown queue)' || value === '(default)') {
    return rabbitDetailValue(entry.detail, 'routingKey') || rabbitDetailValue(entry.detail, 'exchange')
  }
  const separator = value.lastIndexOf('/')
  if (separator < 0) return value
  return value.slice(separator + 1).trim() || value.slice(0, separator).trim()
}

function rabbitDetailValue(detail, key) {
  const value = (detail || '').trim()
  const marker = `${key}=`
  const start = value.indexOf(marker)
  if (start < 0) return ''
  const tail = value.slice(start + marker.length)
  const boundaries = [' exchange=', ' routingKey=', ' correlationId=', ' Message processing failed']
    .map((boundary) => tail.indexOf(boundary))
    .filter((index) => index >= 0)
  const end = boundaries.length ? Math.min(...boundaries) : tail.length
  return tail.slice(0, end).trim()
}

/**
 * The policy name inside a FAULT_TOLERANCE summary, which the engine renders as
 * `OUTCOME policyName (readable type)`. Both the leading outcome and the trailing parenthesised type are
 * dropped so the needle filters the Fault Tolerance panel by policy name alone.
 */
function faultToleranceNeedle(summary) {
  const withoutOutcome = (summary || '').trim().replace(/^\S+\s+/, '')
  return withoutOutcome.replace(/\s*\([^)]*\)\s*$/, '').trim()
}

function jmsNeedle(summary) {
  const value = messagingNeedle(summary)
  return value === '(unknown destination)' ? '' : value
}

function messagingNeedle(summary) {
  return (summary || '').replace(/^[→←]\s*/, '').trim()
}

/**
 * Merge the live head page (the always-refreshing first page) with any additional "older" pages
 * fetched via cursor pagination, dropping ids already present in the head. This only matters when
 * activity persistence is enabled server-side: the default in-memory mode never accumulates an
 * older page, so this is a no-op identity pass-through for it.
 *
 * A duplicate can happen because the head page is re-fetched on every refresh tick and its oldest
 * boundary can drift forward over time; de-duplicating keeps the combined list stable instead of
 * showing the same entry twice. Order is preserved: head entries first (newest-first), then any
 * non-duplicate older entries, so the combined list stays newest-first overall.
 *
 * @param {Array<object>} head newest-first entries from the current (page-1) response
 * @param {Array<object>} older accumulated newest-first entries from "load older" pages
 * @returns {Array<object>}
 */
export function mergeActivityPages(head, older) {
  const headList = head || []
  const olderList = older || []
  if (!olderList.length) return headList
  const seen = new Set(headList.map(activityEntryKey))
  const rest = olderList.filter((entry) => !seen.has(activityEntryKey(entry)))
  return [...headList, ...rest]
}

/**
 * Append a newly fetched "load older" page to the already-accumulated older-entries list, dropping
 * any entries already visible in the live head or already accumulated. Keeps insertion order, so
 * repeated "load older" clicks page monotonically further back in history.
 *
 * @param {Array<object>} head the current live head entries
 * @param {Array<object>} older the already-accumulated older entries
 * @param {Array<object>} newEntries the entries from the freshly fetched older page
 * @returns {Array<object>}
 */
export function appendOlderPage(head, older, newEntries) {
  const seen = new Set([...(head || []), ...(older || [])].map(activityEntryKey))
  const fresh = (newEntries || []).filter((entry) => !seen.has(activityEntryKey(entry)))
  return [...(older || []), ...fresh]
}

export function hasActivityArchiveScope(origin) {
  return ['namespace', 'application', 'run'].every((field) => {
    const value = origin?.[field]
    return typeof value === 'string' && value.trim().length > 0
  })
}

/** A durable global sequence disambiguates equal entry ids from different archive scopes. */
export function activityEntryKey(entry) {
  const sequence = entry?.archiveOrigin?.globalSequence
  return sequence != null ? `archive:${sequence}` : `entry:${entry?.id ?? ''}`
}

function parentIdentity(entry, id) {
  const origin = entry?.archiveOrigin
  const scope = origin ? `${origin.namespace ?? ''}\0${origin.application ?? ''}\0${origin.run ?? ''}\0` : ''
  return `${scope}${id ?? ''}`
}

function sameOrigin(left, right) {
  const a = left?.archiveOrigin
  const b = right?.archiveOrigin
  if (!a && !b) return true
  if (!a || !b) return false
  return (
    a.namespace === b.namespace && a.application === b.application && a.run === b.run && a.instanceId === b.instanceId
  )
}

/**
 * Build the server-side query parameters for a durable-store-backed activity fetch from the
 * dashboard's current filter selections, so filtering/search is pushed down to the store (SQL WHERE
 * clause, when persistence is enabled) instead of only ever operating on whichever page already
 * happens to be loaded in the browser. Blank/falsy filters are omitted.
 *
 * `errorsOnly` takes priority over an explicit severity selection, mirroring {@link filterEntries}
 * which always requires ERROR severity when `errorsOnly` is set.
 *
 * @param {{type?: string, severity?: string, text?: string, errorsOnly?: boolean}} filters
 * @returns {Record<string, string>}
 */
export function buildActivityQueryParams({type = '', severity = '', text = '', errorsOnly = false} = {}) {
  /** @type {Record<string, string>} */
  const params = {}
  if (type) params.type = type
  const effectiveSeverity = errorsOnly ? 'ERROR' : severity
  if (effectiveSeverity) params.severity = effectiveSeverity
  const needle = (text || '').trim()
  if (needle) params.q = needle
  return params
}
