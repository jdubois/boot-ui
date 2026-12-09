/**
 * Helpers for Runtime Insights' Profile resources session (docs/PLAN-v2.md §5.11): an opt-in JFR recording whose CPU,
 * allocation, and virtual-thread pinning events are joined to the requests that ran during it.
 */
import {formatBytes, formatDuration, formatNumber} from './format.js'

/** Whether a response is a resource profile rather than an error body. */
export function isResourceProfile(value) {
  return typeof value?.state === 'string' && Array.isArray(value?.routes)
}

/** The sampler that ran, in words. */
export function samplerLabel(sampler) {
  if (sampler === 'jdk.CPUTimeSample') return 'CPU-time sampler'
  if (sampler === 'jdk.ExecutionSample') return 'execution sampler'
  return null
}

/** The share, in whole percent, of the session's CPU samples taken while a request ran, or null without samples. */
export function requestShare(profile) {
  const total = profile?.cpuSamples ?? 0
  if (total <= 0) return null
  return Math.round((100 * Math.max(0, total - (profile.outsideSamples ?? 0))) / total)
}

/**
 * Summarizes the session's virtual-thread carrier-pinning events (`jdk.VirtualThreadPinned`) when supported by the
 * runtime, or returns null on runtimes without virtual-thread pinning support (such as JDK 17).
 */
export function pinningSummary(profile) {
  if (!profile?.virtualThreadPinningSupported) return null
  const events = profile.pinnedEvents ?? 0
  if (events <= 0) return '0 virtual-thread pinned events (≥ 1 ms threshold).'
  const outside = profile.outsidePinnedEvents ?? 0
  const duration = formatDuration((profile.pinnedDurationMicros ?? 0) * 1000)
  const noun = events === 1 ? 'virtual-thread pinned event' : 'virtual-thread pinned events'
  return `${formatNumber(events)} ${noun} (${duration} total, ${formatNumber(outside)} outside requests).`
}

/**
 * Each route with its share of the CPU samples joined to requests, which sizes its bar, and whether it took the most.
 * Shares are rounded, and a route with samples never shows 0 %.
 */
export function profileRows(profile) {
  const routes = profile?.routes ?? []
  const joined = routes.reduce((sum, route) => sum + (route.cpuSamples ?? 0), 0)
  const most = Math.max(0, ...routes.map((route) => route.cpuSamples ?? 0))
  return routes.map((route) => {
    const share = joined > 0 ? (100 * (route.cpuSamples ?? 0)) / joined : 0
    return {
      ...route,
      share,
      shareLabel: route.cpuSamples > 0 ? `${Math.max(1, Math.round(share))} %` : '0 %',
      top: most > 0 && route.cpuSamples === most
    }
  })
}

/** The whole seconds left before a running session ends on its own, never negative. */
export function remainingSeconds(profile, now = Date.now()) {
  if (profile?.state !== 'RUNNING' || profile.endsAt == null) return 0
  return Math.max(0, Math.ceil((profile.endsAt - now) / 1000))
}

/** How far a running session has gone, in percent. */
export function elapsedPercent(profile, now = Date.now()) {
  if (profile?.state !== 'RUNNING' || profile.startedAt == null || profile.endsAt == null) return 0
  const span = profile.endsAt - profile.startedAt
  if (span <= 0) return 100
  return Math.min(100, Math.max(0, Math.round((100 * (now - profile.startedAt)) / span)))
}

/** A session length in words, such as "30 seconds" or "2 minutes". */
export function durationLabel(seconds) {
  const value = Number(seconds) || 0
  if (value >= 60 && value % 60 === 0) {
    const minutes = value / 60
    return `${minutes} ${minutes === 1 ? 'minute' : 'minutes'}`
  }
  return `${value} ${value === 1 ? 'second' : 'seconds'}`
}

/** A frame without its package, such as "OrderService.price:42", which the full name explains on hover. */
export function frameLabel(frame) {
  const value = String(frame ?? '')
  const method = value.lastIndexOf('.', value.includes(':') ? value.lastIndexOf(':') : value.length)
  const type = method > 0 ? value.lastIndexOf('.', method - 1) : -1
  return type >= 0 ? value.substring(type + 1) : value
}

const JFR_DIFF_BADGES = {
  GREW: {status: 'GREW', label: 'Grew', shortLabel: 'grew', icon: 'bi-arrow-up-right', tone: 'grew'},
  SHRANK: {status: 'SHRANK', label: 'Shrank', shortLabel: 'shrank', icon: 'bi-arrow-down-right', tone: 'shrank'},
  NEW: {status: 'NEW', label: 'New', shortLabel: 'new', icon: 'bi-plus-lg', tone: 'new'},
  GONE: {status: 'GONE', label: 'Gone', shortLabel: 'gone', icon: 'bi-dash-lg', tone: 'gone'}
}

/** Accessible badge metadata for a JFR route or hot-frame change, or null when unchanged. */
export function jfrDiffBadge(status) {
  return JFR_DIFF_BADGES[status] ?? null
}

/** Formats a signed integer count delta, such as "+36" or "−12". */
export function formatSignedCount(delta) {
  if (delta == null || !Number.isFinite(delta)) return '0'
  if (delta === 0) return '0'
  return `${delta > 0 ? '+' : '−'}${formatNumber(Math.abs(delta))}`
}

/** Formats a signed percentage-point delta, such as "+24.5 pts" or "−10 pts". */
export function formatSignedPoints(delta) {
  if (delta == null || !Number.isFinite(delta)) return '0 pts'
  if (delta === 0) return '0 pts'
  const abs = Math.abs(delta)
  const text = Number.isInteger(abs) ? String(abs) : abs.toFixed(1)
  return `${delta > 0 ? '+' : '−'}${text} pts`
}

/** Formats a signed byte-count delta, such as "+512.0 KB" or "−1.2 MB". */
export function formatSignedBytes(delta) {
  if (delta == null || !Number.isFinite(delta)) return '0 B'
  if (delta === 0) return '0 B'
  return `${delta > 0 ? '+' : '−'}${formatBytes(Math.abs(delta))}`
}

/** Formats a signed microsecond duration delta, such as "+12.0 ms" or "−450.0 µs". */
export function formatSignedMicros(deltaMicros) {
  if (deltaMicros == null || !Number.isFinite(deltaMicros) || deltaMicros === 0) return '0 ms'
  return `${deltaMicros > 0 ? '+' : '−'}${formatDuration(Math.abs(deltaMicros) * 1000)}`
}
