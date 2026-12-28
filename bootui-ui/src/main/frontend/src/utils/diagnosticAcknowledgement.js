import {ApiError, getJson, isPanelAccessError} from '../api.js'
import {formatLoadError} from './loadError.js'

const UNKNOWN_OUTCOME =
  'The action outcome is unknown: no valid acknowledgement was received. Re-reading the current state; the action was not retried.'

function isRecord(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
}

function isNonemptyString(value) {
  return typeof value === 'string' && value.trim().length > 0
}

function isNullableString(value) {
  return value === null || typeof value === 'string'
}

export function isLoggerAcknowledgement(value, name) {
  return (
    isRecord(value) &&
    value.name === name &&
    isNullableString(value.configuredLevel) &&
    isNonemptyString(value.effectiveLevel)
  )
}

export function isConfigRemoveAcknowledgement(value, name) {
  return (
    isRecord(value) &&
    value.name === name &&
    value.value === null &&
    isNullableString(value.previousValue) &&
    typeof value.persisted === 'boolean' &&
    isNonemptyString(value.message)
  )
}

export function isHibernateStatisticsReport(value) {
  return (
    isRecord(value) &&
    typeof value.available === 'boolean' &&
    typeof value.enableAvailable === 'boolean' &&
    isNullableString(value.unavailableReason) &&
    (isRecord(value.statistics) || (!value.available && value.statistics === null))
  )
}

// The shared capture controls return reports, including unavailable and unchanged outcomes.
export function isCaptureReport(value) {
  return (
    isRecord(value) &&
    typeof value.available === 'boolean' &&
    isNullableString(value.unavailableReason) &&
    typeof value.capturing === 'boolean' &&
    Number.isInteger(value.bufferSize) &&
    value.bufferSize >= 0 &&
    typeof value.totalCaptured === 'number' &&
    Number.isFinite(value.totalCaptured) &&
    value.totalCaptured >= 0 &&
    isRecord(value.stats) &&
    Array.isArray(value.entries) &&
    value.entries.every(isRecord)
  )
}

export function isWebSocketReport(value) {
  return (
    isRecord(value) &&
    typeof value.available === 'boolean' &&
    isNullableString(value.unavailableReason) &&
    typeof value.capturing === 'boolean' &&
    typeof value.frameCaptureSupported === 'boolean' &&
    Array.isArray(value.activity) &&
    value.activity.every(isRecord)
  )
}

export function isJournalClearAcknowledgement(value) {
  return (
    isRecord(value) &&
    value.status === 'cleared' &&
    isNonemptyString(value.message) &&
    Number.isInteger(value.clearedEvents) &&
    value.clearedEvents >= 0
  )
}

export function isDatasourceSwitchAcknowledgement(value) {
  return (
    isRecord(value) &&
    ['success', 'already-active'].includes(value.status) &&
    isNonemptyString(value.message) &&
    isNonemptyString(value.tableName)
  )
}

export function isTailscaleCheck(value) {
  return (
    isRecord(value) &&
    ['CONNECTED', 'DISCONNECTED', 'UNKNOWN'].includes(value.connection) &&
    Number.isSafeInteger(value.checkedAt) &&
    typeof value.temporaryHost === 'boolean' &&
    (value.httpsPort === null ||
      (Number.isInteger(value.httpsPort) && value.httpsPort > 0 && value.httpsPort <= 65535)) &&
    [null, 'LocalAPI', 'CLI'].includes(value.source) &&
    ['login', 'displayName', 'hostname', 'message', 'checkId'].every((key) => isNullableString(value[key])) &&
    ['hostAllowed', 'magicDns', 'serve', 'funnel'].every(
      (key) => value[key] === null || typeof value[key] === 'boolean'
    ) &&
    (value.checkId === null ||
      (value.connection === 'CONNECTED' && isNonemptyString(value.login) && isNonemptyString(value.checkId)))
  )
}

export function isTailscaleAccessStatus(value) {
  return (
    isRecord(value) &&
    ['enabled', 'overridden', 'vetoed', 'locked', 'canToggle'].every((key) => typeof value[key] === 'boolean') &&
    ['ON', 'OFF', 'AUTO'].includes(value.configuredMode) &&
    isRecord(value.request) &&
    ['DIRECT', 'REMOTE', 'PROXY', 'TAILSCALE_SERVE', 'TAILSCALE_FUNNEL', 'TAILSCALE_NO_IDENTITY'].includes(
      value.request.origin
    ) &&
    isNullableString(value.request.login) &&
    typeof value.applicationProtected === 'boolean' &&
    Number.isSafeInteger(value.applicationOnlyUserCount) &&
    value.applicationOnlyUserCount >= 0 &&
    Array.isArray(value.applicationOnlyUserNames) &&
    value.applicationOnlyUserNames.every(isNonemptyString) &&
    Number.isSafeInteger(value.allowedUserCount) &&
    value.allowedUserCount >= 0 &&
    typeof value.temporaryUser === 'boolean' &&
    Array.isArray(value.allowedUsers) &&
    value.allowedUsers.every(isNonemptyString) &&
    Array.isArray(value.allowedUserNames) &&
    value.allowedUserNames.every(isNonemptyString) &&
    isNullableString(value.configuredHostname) &&
    (value.lastCheck === null || isTailscaleCheck(value.lastCheck)) &&
    Array.isArray(value.readiness) &&
    value.readiness.every(
      (check) =>
        isRecord(check) &&
        isNonemptyString(check.id) &&
        isNonemptyString(check.severity) &&
        isNonemptyString(check.message) &&
        isNullableString(check.fix)
    ) &&
    isRecord(value.accessLog) &&
    isRecord(value.accessLog.byReason) &&
    [value.accessLog.allowed, value.accessLog.denied, ...Object.values(value.accessLog.byReason)].every(
      (count) => Number.isSafeInteger(count) && count >= 0
    ) &&
    Array.isArray(value.accessLog.recent) &&
    value.accessLog.recent.length <= 50 &&
    value.accessLog.recent.every(
      (event) =>
        isRecord(event) &&
        Number.isSafeInteger(event.time) &&
        isNullableString(event.login) &&
        isNullableString(event.displayName) &&
        typeof event.allowed === 'boolean' &&
        (event.allowed ? event.reason === null : isNonemptyString(event.reason)) &&
        isNonemptyString(event.method) &&
        isNonemptyString(event.path)
    ) &&
    Number.isInteger(value.port) &&
    value.port > 0 &&
    value.port <= 65535 &&
    isNonemptyString(value.apiPath)
  )
}

export function isMcpServerStatus(value) {
  return (
    isRecord(value) &&
    typeof value.enabled === 'boolean' &&
    typeof value.overridden === 'boolean' &&
    ['ON', 'OFF', 'AUTO'].includes(value.configuredMode) &&
    ['serverName', 'serverVersion', 'transport', 'endpoint', 'protocolVersion'].every((key) =>
      isNonemptyString(value[key])
    ) &&
    Number.isSafeInteger(value.maxResults) &&
    value.maxResults > 0 &&
    Number.isSafeInteger(value.toolCount) &&
    value.toolCount >= 0 &&
    Array.isArray(value.tools) &&
    value.tools.every((tool) => isRecord(tool) && isNonemptyString(tool.name) && typeof tool.action === 'boolean')
  )
}

export function isHttpSessionAcknowledgement(value, action, sessionKey) {
  return (
    isRecord(value) &&
    value.status === (action === 'clear' ? 'cleared' : 'destroyed') &&
    value.sessionKey === sessionKey &&
    isNonemptyString(value.message) &&
    Number.isSafeInteger(value.affectedAttributes) &&
    value.affectedAttributes >= 0
  )
}

export function isDevToolsAcknowledgement(value, action = 'restart') {
  return (
    isRecord(value) &&
    action === 'restart' &&
    value.action === 'restart' &&
    value.status === 'scheduled' &&
    isNonemptyString(value.message)
  )
}

export function isDevToolsStatus(value) {
  return (
    isRecord(value) &&
    [
      'devToolsPresent',
      'restartAvailable',
      'restartPending',
      'automaticRestartEnabled',
      'triggerFileOmitted',
      'propertyDefaultsActive',
      'valuesOmitted'
    ].every((key) => typeof value[key] === 'boolean') &&
    isNullableString(value.restartUnavailableReason) &&
    isNullableString(value.automaticRestartReason) &&
    isNullableString(value.triggerFile) &&
    isNullableString(value.propertyDefaultsReason) &&
    Number.isSafeInteger(value.watchedClasspathEntries) &&
    value.watchedClasspathEntries >= 0 &&
    Array.isArray(value.propertyDefaults) &&
    value.propertyDefaults.every(
      (entry) =>
        isRecord(entry) &&
        isNonemptyString(entry.name) &&
        isNullableString(entry.value) &&
        typeof entry.masked === 'boolean' &&
        typeof entry.effective === 'boolean'
    )
  )
}

export function isCacheClearAcknowledgement(value) {
  return (
    isRecord(value) &&
    value.status === 'cleared' &&
    isNonemptyString(value.message) &&
    Number.isSafeInteger(value.clearedCaches) &&
    value.clearedCaches >= 0 &&
    Array.isArray(value.caches) &&
    value.caches.every(isNonemptyString)
  )
}

export function isDevServiceRestartAcknowledgement(value, id) {
  return isRecord(value) && value.id === id && value.status === 'restarted' && isNonemptyString(value.message)
}

// Recognize the report, not a particular installation outcome. Nullable diagnostics and future fields remain valid.
export function isJavaAgentReport(value) {
  return (
    isRecord(value) &&
    isNonemptyString(value.state) &&
    isNonemptyString(value.bootUiVersion) &&
    isNonemptyString(value.jdk) &&
    Number.isSafeInteger(value.expectedProtocol) &&
    value.expectedProtocol >= 0 &&
    ['sensors', 'toggles', 'messages', 'warnings'].every((key) => Array.isArray(value[key])) &&
    value.toggles.every(
      (toggle) =>
        isRecord(toggle) &&
        isNonemptyString(toggle.id) &&
        typeof toggle.enabled === 'boolean' &&
        typeof toggle.configured === 'boolean' &&
        typeof toggle.overridden === 'boolean' &&
        typeof toggle.available === 'boolean' &&
        isNonemptyString(toggle.state)
    )
  )
}

export async function getDiagnosticAcknowledgement(input, init, accepts) {
  let body
  try {
    body = await getJson(input, init)
  } catch (error) {
    if (error instanceof ApiError) throw error
    throw new Error(UNKNOWN_OUTCOME, {cause: error})
  }
  if (!accepts(body)) throw new Error(UNKNOWN_OUTCOME)
  return body
}

export function diagnosticActionError(error, context) {
  if (isPanelAccessError(error)) return formatLoadError(error, context)
  if (error instanceof ApiError) {
    const detail = [error.body?.reason, error.body?.message, error.body?.error].find(isNonemptyString)
    return detail || error.message
  }
  return formatLoadError(error, context)
}
