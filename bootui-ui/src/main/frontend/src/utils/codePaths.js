import {shortName} from './format.js'

/** A method key's short label, {@code SimpleClass.method}, from {@code binary.Class#method(descriptor)}. */
export function methodLabel(key) {
  if (!key) return '—'
  const hash = key.indexOf('#')
  if (hash < 0) return key
  const paren = key.indexOf('(', hash)
  return `${shortName(key.slice(0, hash))}.${key.slice(hash + 1, paren < 0 ? key.length : paren)}`
}

/** A route's HTTP method and path, {@code GET /api/quote}; a route without a method keeps it all as its path. */
export function splitRoute(route) {
  const text = route ?? ''
  const space = text.indexOf(' ')
  return space > 0 ? {verb: text.slice(0, space), path: text.slice(space + 1)} : {verb: '', path: text}
}

/**
 * A key per tree node that survives a refresh: the node's chain of callers, kinds, methods, and phases. Node ids are
 * positions in one read, so they can shift when a route's tree grows; these keys do not.
 */
export function nodeKeys(nodes) {
  const keys = new Map()
  for (const node of nodes ?? []) {
    const parent = node.parent == null ? '' : (keys.get(node.parent) ?? `#${node.parent}`)
    keys.set(node.id, `${parent}/${node.kind}:${node.method ?? ''}:${node.phase ?? ''}${node.async ? ':async' : ''}`)
  }
  return keys
}

/**
 * The hot path: from the request, the child that took the most time per request at each level, down to a leaf.
 * Executor work is shown apart, beside the request rather than inside it, so the path never enters it.
 */
export function hotPath(nodes) {
  const children = new Map()
  for (const node of nodes ?? []) {
    if (node.parent == null || node.async || node.kind === 'ASYNC') continue
    if (!children.has(node.parent)) children.set(node.parent, [])
    children.get(node.parent).push(node)
  }
  const path = new Set()
  let current = (nodes ?? []).find((node) => node.parent == null && node.kind === 'REQUEST')
  while (current) {
    path.add(current.id)
    const next = children.get(current.id)
    current = next?.length ? next.reduce((top, node) => (node.totalMillis > top.totalMillis ? node : top)) : null
  }
  return path
}

const DIFF_BADGES = {
  SLOWER: {status: 'SLOWER', label: 'Slower', icon: 'bi-arrow-up-right', tone: 'slower'},
  FASTER: {status: 'FASTER', label: 'Faster', icon: 'bi-arrow-down-right', tone: 'faster'},
  NEW: {status: 'NEW', label: 'New', icon: 'bi-plus-lg', tone: 'new'},
  REMOVED: {status: 'REMOVED', label: 'Removed', icon: 'bi-dash-lg', tone: 'removed'},
  NOT_EXERCISED: {status: 'NOT_EXERCISED', label: 'Not exercised', icon: 'bi-hourglass', tone: 'removed'}
}

/** Accessible badge metadata (text + icon + tone) for a route or node diff status, or null when unchanged. */
export function diffBadge(status) {
  return DIFF_BADGES[status] ?? null
}

/** Formats a signed millisecond delta with explicit + or − sign. */
export function formatSignedMillis(delta, formatFn) {
  if (delta == null || !Number.isFinite(delta)) return null
  if (delta === 0) return '0 ms'
  const sign = delta > 0 ? '+' : '−'
  return `${sign}${formatFn(Math.abs(delta))} ms`
}

/** Formats a signed percentage delta, such as "+140.2%" or "−75%". */
export function formatSignedPercent(percent) {
  if (percent == null || !Number.isFinite(percent)) return null
  if (percent === 0) return '0%'
  const abs = Math.abs(percent)
  const formatted = Number.isInteger(abs) ? String(abs) : abs.toFixed(1)
  return `${percent > 0 ? '+' : '−'}${formatted}%`
}

/** Formats a signed calls-per-request delta, or null when zero/absent. */
export function formatSignedCalls(delta, formatNumberFn) {
  if (delta == null || !Number.isFinite(delta) || delta === 0) return null
  return `${delta > 0 ? '+' : '−'}${formatNumberFn(Math.abs(delta))}`
}

/**
 * Node ids belonging to changed paths (nodes whose status is SLOWER, FASTER, NEW, or REMOVED, or whose calls per
 * request changed, together with their caller chain up to the request root so tree hierarchy stays intact).
 */
export function changedPathNodeIds(nodes) {
  const byId = new Map((nodes ?? []).map((node) => [node.id, node]))
  const kept = new Set()
  for (const node of nodes ?? []) {
    if (node.kind === 'REQUEST') {
      kept.add(node.id)
      continue
    }
    const status = node.diff?.status
    const callsDelta = node.diff?.deltaCallsPerRequest ?? 0
    const statusChanged = Boolean(status && status !== 'UNCHANGED' && status !== 'NOT_EXERCISED')
    const callsChanged = Number.isFinite(callsDelta) && Math.abs(callsDelta) > 0
    if (!statusChanged && !callsChanged) continue
    let cursor = node
    while (cursor && !kept.has(cursor.id)) {
      kept.add(cursor.id)
      cursor = cursor.parent == null ? null : byId.get(cursor.parent)
    }
  }
  return kept
}
