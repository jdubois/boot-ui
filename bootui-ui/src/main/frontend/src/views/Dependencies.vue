<script setup>
import {actionBusyMessage, apiError, apiFetch, getJson, isActionBusyError} from '../api.js'
import {computed, nextTick, onMounted, ref} from 'vue'
import {formatClockTime} from '../utils/format.js'
import {describeLoadError} from '../utils/loadError.js'
import {panelProps, usePanelState, useStandalone} from '../utils/panelState.js'
import {hasScanResult, scanStatusBadgeClass, scanStatusLabel} from '../utils/scanStatus.js'
import {advisorAssessment, hasCompletedDependency, hasCompletedEmptyDependency} from '../utils/scannerScore.js'
import {useCopyToClipboard} from '../utils/useCopyToClipboard.js'
import PanelHeader from './components/PanelHeader.vue'
import PanelSkeleton from './components/PanelSkeleton.vue'
import PanelTabs from './components/PanelTabs.vue'
import SpinnerButton from './components/SpinnerButton.vue'
import AdvisorSummary from './components/AdvisorSummary.vue'

const props = defineProps(panelProps)
const standalone = useStandalone()
const {readOnly, readOnlyReason} = usePanelState(props)
const data = ref(null)
const error = ref(null)
const actionMessage = ref(null)
const loading = ref(false)
const initialLoading = ref(true)
const search = ref('')
const vulnerableOnly = ref(false)
const reachFilter = ref('ALL')
const triageEditor = ref(null)
const triageSaving = ref(false)
const triageAnnouncement = ref('')
let triageTrigger = null
const licenseFilter = ref('ALL')

const vexExplanation =
  'VEX (Vulnerability Exploitability eXchange) describes whether a known vulnerability affects a product and why.'

/** @param {KeyboardEvent} event */
function closeVexHelp(event) {
  if (event.currentTarget instanceof HTMLDetailsElement) {
    event.currentTarget.open = false
  }
}

const triageStates = [
  {value: 'NOT_AFFECTED', label: 'Not affected'},
  {value: 'FALSE_POSITIVE', label: 'False positive'},
  {value: 'ACCEPTED_RISK', label: 'Accepted risk'},
  {value: 'CONFIRMED', label: 'Confirmed'}
]

const triageJustifications = [
  {value: 'code_not_present', label: 'Code not present'},
  {value: 'code_not_reachable', label: 'Code not reachable'},
  {value: 'requires_configuration', label: 'Requires configuration'},
  {value: 'requires_dependency', label: 'Requires dependency'},
  {value: 'requires_environment', label: 'Requires environment'},
  {value: 'protected_by_compiler', label: 'Protected by compiler'},
  {value: 'protected_at_runtime', label: 'Protected at runtime'},
  {value: 'protected_at_perimeter', label: 'Protected at perimeter'},
  {value: 'protected_by_mitigating_control', label: 'Protected by mitigating control'}
]

const severityClasses = {
  CRITICAL: 'text-bg-danger',
  HIGH: 'text-bg-warning',
  MEDIUM: 'text-bg-info',
  LOW: 'text-bg-secondary',
  UNKNOWN: 'text-bg-light',
  NONE: 'text-bg-success'
}

const severityRanks = {
  CRITICAL: 0,
  HIGH: 1,
  MEDIUM: 2,
  LOW: 3,
  UNKNOWN: 4,
  NONE: 5
}

function severityRank(severity) {
  return severityRanks[severity] ?? 6
}

function compareText(left, right) {
  const leftText = (left || '').toString()
  const rightText = (right || '').toString()
  const leftNormalized = leftText.toLowerCase()
  const rightNormalized = rightText.toLowerCase()
  if (leftNormalized < rightNormalized) return -1
  if (leftNormalized > rightNormalized) return 1
  if (leftText < rightText) return -1
  if (leftText > rightText) return 1
  return 0
}

function compareDependencies(left, right) {
  const severity = severityRank(left.highestSeverity) - severityRank(right.highestSeverity)
  if (severity !== 0) return severity
  const packageName = compareText(left.packageName, right.packageName)
  if (packageName !== 0) return packageName
  return compareText(left.version, right.version)
}

function compareVulnerabilities(left, right) {
  // Dismissed vulnerabilities sink to the bottom, mirroring the server's VULNERABILITY_ORDER
  // (DependencyReports) so re-sorting client-side never undoes the dismissed-last ordering.
  const dismissed = (left.dismissed ? 1 : 0) - (right.dismissed ? 1 : 0)
  if (dismissed !== 0) return dismissed
  const severity = severityRank(left.severity) - severityRank(right.severity)
  if (severity !== 0) return severity
  return compareText(left.id, right.id)
}

function sortedVulnerabilities(vulnerabilities) {
  return [...(vulnerabilities || [])].sort(compareVulnerabilities)
}

// The composite key persisted in the shared DismissedRulesStore, matching the engine's
// DependencyReports.dismissalKey(vulnerabilityId, packageName) format exactly.
function dismissalKey(vulnerabilityId, packageName) {
  return `${vulnerabilityId}::${packageName}`
}

function triageLabel(vulnerability) {
  const state = vulnerability.triage?.state || (vulnerability.dismissed ? 'DISMISSED' : null)
  return triageStates.find((option) => option.value === state)?.label || (state === 'DISMISSED' ? 'Dismissed' : state)
}

function triageRow(dependency, vulnerability) {
  return `${dismissalKey(vulnerability.id, dependency.packageName)}::${dependency.version}`
}

function triageFormId(dependency, vulnerability) {
  return `triage-${encodeURIComponent(triageRow(dependency, vulnerability))}`
}

function closeTriage() {
  triageEditor.value = null
  const trigger = triageTrigger
  triageTrigger = null
  nextTick(() => {
    if (trigger?.isConnected && !trigger.disabled) trigger.focus()
  })
}

async function openTriage(dependency, vulnerability, event) {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  if (triageSaving.value) return
  const row = triageRow(dependency, vulnerability)
  if (triageEditor.value?.row === row) {
    closeTriage()
    return
  }
  triageTrigger = event.currentTarget
  triageEditor.value = {
    row,
    key: dismissalKey(vulnerability.id, dependency.packageName),
    state: vulnerability.triage?.state === 'DISMISSED' ? '' : vulnerability.triage?.state || '',
    justification: vulnerability.triage?.justification || '',
    error: null
  }
  const editor = triageEditor.value
  await nextTick()
  if (triageEditor.value === editor && document.activeElement === triageTrigger) {
    const decision = document.getElementById(triageFormId(dependency, vulnerability))?.querySelector('select')
    decision?.focus()
    decision?.scrollIntoView?.({block: 'nearest', inline: 'nearest'})
  }
}

async function mutateTriage(method, editor) {
  if (triageSaving.value || !editor) return
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  triageSaving.value = true
  editor.error = null
  const body =
    method === 'POST'
      ? {
          key: editor.key,
          state: editor.state,
          justification: editor.state === 'NOT_AFFECTED' ? editor.justification : null
        }
      : {key: editor.key}
  try {
    const response = await apiFetch('api/vulnerabilities/triage', {
      method,
      headers: {'Content-Type': 'application/json'},
      body: JSON.stringify(body)
    })
    if (!response.ok) throw await apiError(response)
    await loadDependencies()
    triageAnnouncement.value = method === 'DELETE' ? 'Triage cleared; the finding is active.' : 'Triage saved.'
    closeTriage()
  } catch (e) {
    editor.error = describeLoadError(e, method === 'DELETE' ? 'Unable to clear triage' : 'Unable to save triage')
  } finally {
    triageSaving.value = false
  }
}

function emptyAdvisoryText(dependency) {
  const status = data.value?.scan?.status
  if (status === 'NOT_SCANNED' || status === 'DISABLED') return 'Not scanned'
  if (status === 'ERROR') return 'Unknown (scan failed)'
  if (!['SCANNED', 'PARTIAL'].includes(status)) return 'Unknown (assessment unavailable)'
  return hasCompletedEmptyDependency(dependency)
    ? 'None found in the assessed evidence'
    : 'Unknown (assessment incomplete)'
}

function unassessedIds(dependency) {
  return dependency.assessment?.unassessedAdvisoryIds ?? []
}

function unassessedCount(dependency) {
  return dependency.assessment?.unassessedAdvisoryCount ?? 0
}

function dependencyRisk(dependency) {
  const assessed = ['SCANNED', 'PARTIAL'].includes(data.value?.scan?.status) && hasCompletedDependency(dependency)
  return dependency.highestSeverity === 'NONE' && !assessed ? 'Not assessed' : dependency.highestSeverity
}

// Runtime reach (the BootUI agent's evidence of which jars' classes loaded) is a prioritization hint: it never changes
// a severity, the score, or a count, and the column only appears when the server says rows carry it.
const runtimeReach = computed(() => data.value?.runtimeReach ?? null)
const reachAvailable = computed(() => !standalone.value && runtimeReach.value?.available === true)

const reachLabels = {
  NOT_LOADED: 'Not loaded yet',
  LOADED: 'Loaded',
  AFFECTED_CLASS_LOADED: 'Named class loaded',
  UNKNOWN: 'Unknown'
}

const reachIcons = {
  NOT_LOADED: 'bi-circle',
  LOADED: 'bi-play-circle',
  AFFECTED_CLASS_LOADED: 'bi-bullseye',
  UNKNOWN: 'bi-question-circle'
}

const reachFilters = [
  {value: 'ALL', label: 'Any runtime reach'},
  {value: 'AFFECTED_CLASS_LOADED', label: 'Named class loaded'},
  {value: 'LOADED_ANY', label: 'Loaded (any)'},
  {value: 'NOT_LOADED', label: 'Not loaded yet'},
  {value: 'UNKNOWN', label: 'Unknown'}
]

function reachStatus(item) {
  return item?.runtimeReach?.status ?? 'UNKNOWN'
}

function reachLabel(item) {
  return reachLabels[reachStatus(item)] ?? reachStatus(item)
}

function reachIcon(item) {
  return reachIcons[reachStatus(item)] ?? 'bi-question-circle'
}

function hasClassLoads(item) {
  return Number(item?.runtimeReach?.classesLoadedTotal ?? 0) > 0
}

function classCount(count) {
  return count === 1 ? '1 class' : `${count} classes`
}

function reachTooltip(item) {
  const reach = item?.runtimeReach
  if (!reach) return ''
  const parts = []
  if (reach.status === 'NOT_LOADED') {
    parts.push('No class of this jar has loaded in this JVM yet.')
  } else if (reach.status === 'LOADED' || reach.status === 'AFFECTED_CLASS_LOADED') {
    parts.push(
      `${classCount(reach.classesLoaded)} loaded in this run, ${classCount(reach.classesLoadedTotal)} in this JVM.`
    )
  }
  if (reach.loadedClasses?.length) parts.push(`Named in the advisory and loaded: ${reach.loadedClasses.join(', ')}.`)
  const reason = reachReason(item)
  if (reason) parts.push(reason)
  return parts.join(' ')
}

// A reason shared by every unknown row is sent once, on the summary.
function reachReason(item) {
  const reach = item?.runtimeReach
  if (!reach) return null
  return reach.reason || (reach.status === 'UNKNOWN' ? runtimeReach.value?.incompleteReason : null) || null
}

function matchesReach(dependency) {
  if (!reachAvailable.value || reachFilter.value === 'ALL') return true
  const status = reachStatus(dependency)
  if (reachFilter.value === 'LOADED_ANY') return status === 'LOADED' || status === 'AFFECTED_CLASS_LOADED'
  return status === reachFilter.value
}

// Precomputed like aliasItems, so the template needs no index arithmetic.
function loadedClassItems(item) {
  return (item?.runtimeReach?.loadedClasses ?? []).map((className, index) => ({
    className,
    simpleName: className.substring(className.lastIndexOf('.') + 1),
    showSeparator: index > 0
  }))
}

const licenseCategories = [
  {value: 'PERMISSIVE', label: 'Permissive'},
  {value: 'WEAK_COPYLEFT', label: 'Weak copyleft'},
  {value: 'STRONG_COPYLEFT', label: 'Strong copyleft'},
  {value: 'NETWORK_COPYLEFT', label: 'Network copyleft'},
  {value: 'OTHER_UNKNOWN', label: 'Other / unknown'}
]

function licenseEntries(dependency) {
  return dependency.license?.entries ?? []
}

function licenseCategory(value) {
  return licenseCategories.find((category) => category.value === value)?.label ?? 'Other / unknown'
}

function licenseSourceDetail(source) {
  switch (source) {
    case 'CycloneDX SBOM':
      return "Declared in the dependency's licenses field in the application's embedded CycloneDX SBOM."
    case 'Maven POM':
      return 'Declared in META-INF/maven/<group>/<artifact>/pom.xml inside the dependency JAR.'
    case 'Adjacent Maven POM':
      return 'Declared in a local POM next to the dependency JAR, after matching group, artifact, and version.'
    case 'JAR manifest':
      return 'Declared in a Bundle-License or Implementation-License header in the dependency JAR manifest.'
    default:
      return 'Further source details are unavailable.'
  }
}

function dependencyLicenseCategories(dependency) {
  const entries = licenseEntries(dependency)
  const categories = new Set(
    entries.map((entry) =>
      licenseCategories.some((category) => category.value === entry.category) ? entry.category : 'OTHER_UNKNOWN'
    )
  )
  if (!entries.length || dependency.license?.incomplete) categories.add('OTHER_UNKNOWN')
  return categories
}

const licenseCounts = computed(() =>
  licenseCategories.map((category) => ({
    ...category,
    count: (data.value?.dependencies ?? []).filter((dependency) =>
      dependencyLicenseCategories(dependency).has(category.value)
    ).length
  }))
)

const filteredDependencies = computed(() => {
  if (!data.value) return []
  const q = search.value.trim().toLowerCase()
  return data.value.dependencies
    .filter((dependency) => {
      const matchesSearch =
        !q ||
        dependency.packageName.toLowerCase().includes(q) ||
        dependency.version.toLowerCase().includes(q) ||
        licenseEntries(dependency).some((entry) =>
          [entry.value, entry.spdxId, licenseCategory(entry.category)].some((value) => value?.toLowerCase().includes(q))
        ) ||
        unassessedIds(dependency).some((id) => id.toLowerCase().includes(q))
      const matchesVulnerable =
        !vulnerableOnly.value ||
        dependency.vulnerabilityCount > 0 ||
        dependency.vulnerabilities.some(
          (vulnerability) => vulnerability.triage && vulnerability.triage.state !== 'DISMISSED'
        ) ||
        unassessedCount(dependency) > 0
      const matchesLicense =
        licenseFilter.value === 'ALL' || dependencyLicenseCategories(dependency).has(licenseFilter.value)
      return matchesSearch && matchesVulnerable && matchesReach(dependency) && matchesLicense
    })
    .sort(compareDependencies)
})

const tableColumns = computed(() => (standalone.value ? 3 : reachAvailable.value ? 6 : 5))

const maxSeverityCount = computed(() => {
  if (!data.value?.severityCounts?.length) return 1
  return Math.max(1, ...data.value.severityCounts.map((count) => count.count))
})

const hasScanData = computed(() => hasScanResult(data.value?.scan?.status))
const assessment = computed(() => advisorAssessment(data.value, {vulnerabilities: true}))

// Coverage answers "how much of the application did we actually look at?". Without it a green
// "0 vulnerable" summary reads as full coverage even when the inventory missed most of the
// classpath, which is exactly the failure this panel used to hide.
const coverage = computed(() => data.value?.coverage ?? null)

const coverageIncomplete = computed(() => coverage.value?.status === 'INCOMPLETE')

const coverageUnavailable = computed(() => coverage.value?.status === 'UNAVAILABLE')

const unidentifiedArchiveCount = computed(() => (coverageIncomplete.value ? coverage.value.archivesUnidentified : 0))

const unidentifiedArchives = computed(() => coverage.value?.unidentifiedArchives ?? [])

// First-party archives are the application's own module JARs: they carry no third-party coordinates
// to scan, so they are listed for transparency but never reported as a coverage gap.
const firstPartyArchiveCount = computed(() => coverage.value?.archivesFirstParty ?? 0)

const firstPartyArchives = computed(() => coverage.value?.firstPartyArchives ?? [])

const firstPartyArchiveLabel = computed(() =>
  firstPartyArchiveCount.value === 1
    ? '1 application module JAR'
    : `${firstPartyArchiveCount.value} application module JARs`
)

const packagesSkipped = computed(() => data.value?.scan?.packagesSkipped ?? 0)

const coverageMetric = computed(() => {
  if (coverageUnavailable.value) {
    return {
      label: 'Unidentified JARs',
      value: '—',
      hint: 'BootUI could not enumerate the JARs on this classpath, so scan coverage is unknown.'
    }
  }
  if (!coverage.value) return null
  return {
    label: 'Unidentified JARs',
    value: coverage.value.archivesUnidentified,
    hint:
      `${coverage.value.archivesIdentified} of ${coverage.value.archivesFound} JARs resolved to Maven coordinates.` +
      (firstPartyArchiveCount.value > 0 ? ` ${firstPartyArchiveLabel.value} recognized as first-party.` : '')
  }
})

const summaryMetrics = computed(() => {
  const metrics = [
    {label: 'Dependencies', value: data.value.total},
    {label: 'Vulnerable', value: data.value.vulnerable}
  ]
  if (unassessedCandidateCount.value > 0) {
    metrics.push({
      label: 'Unassessed candidates',
      value: unassessedCandidateCount.value,
      hint: 'Query-returned advisory associations without assessed details. Not included in vulnerability counts.'
    })
  }
  if (coverageMetric.value) metrics.push(coverageMetric.value)
  metrics.push({label: 'Scanner', value: data.value.scan.scanner, hint: data.value.scan.message})
  return metrics
})

const unassessedCandidateCount = computed(() =>
  (data.value?.dependencies ?? []).reduce((count, dependency) => count + unassessedCount(dependency), 0)
)

const scannerName = computed(() => data.value?.scan?.scanner?.trim() || 'OSV.dev')

const scannerShortName = computed(() => (scannerName.value === 'OSV.dev' ? 'OSV' : scannerName.value))

const {copiedKey, copyToClipboard} = useCopyToClipboard(2000)

const providerGuides = [
  {
    id: 'osv',
    label: 'OSV.dev (default)',
    summary:
      'Default zero-configuration public vulnerability lookup, paired with optional FIRST.org EPSS probability enrichment.',
    snippet: [
      'bootui.vulnerabilities.provider=osv',
      'bootui.vulnerabilities.enabled=true',
      'bootui.vulnerabilities.epss-enabled=true'
    ].join('\n')
  },
  {
    id: 'nexus-iq',
    label: 'Sonatype Nexus IQ',
    summary:
      'Stateless Maven lookup via Component Details and Vulnerability Details; set application-id only when you also want policy-aware remediation versions.',
    snippet: [
      'bootui.vulnerabilities.provider=nexus-iq',
      'bootui.vulnerabilities.nexus-iq.base-uri=https://nexus-iq.example.com',
      'bootui.vulnerabilities.nexus-iq.username=${NEXUS_IQ_USERNAME}',
      'bootui.vulnerabilities.nexus-iq.token=${NEXUS_IQ_TOKEN}',
      '# Optional: policy-aware remediation versions',
      '# bootui.vulnerabilities.nexus-iq.application-id=my-app-public-id',
      '# bootui.vulnerabilities.nexus-iq.stage-id=build'
    ].join('\n')
  },
  {
    id: 'dependency-track',
    label: 'OWASP Dependency-Track',
    summary:
      'Reads findings from an existing Dependency-Track project by default without mutating the portfolio; set upload-bom=true to upload a CycloneDX 1.5 BOM on scan.',
    snippet: [
      'bootui.vulnerabilities.provider=dependency-track',
      'bootui.vulnerabilities.dependency-track.base-uri=https://dtrack.example.com',
      'bootui.vulnerabilities.dependency-track.api-key=${DEPENDENCY_TRACK_API_KEY}',
      'bootui.vulnerabilities.dependency-track.project-uuid=00000000-0000-0000-0000-000000000000',
      '# Or match by project-name + project-version instead of project-uuid:',
      '# bootui.vulnerabilities.dependency-track.project-name=my-service',
      '# bootui.vulnerabilities.dependency-track.project-version=1.0.0',
      '# bootui.vulnerabilities.dependency-track.upload-bom=false'
    ].join('\n')
  },
  {
    id: 'snyk',
    label: 'Snyk',
    summary:
      'Queries Snyk package issues over REST. Requires a Snyk Enterprise plan token and the base-uri for your Snyk region (api.snyk.io, api.us.snyk.io, api.eu.snyk.io, or api.au.snyk.io).',
    snippet: [
      'bootui.vulnerabilities.provider=snyk',
      'bootui.vulnerabilities.snyk.base-uri=https://api.snyk.io/rest',
      'bootui.vulnerabilities.snyk.org-id=00000000-0000-0000-0000-000000000000',
      'bootui.vulnerabilities.snyk.token=${SNYK_TOKEN}'
    ].join('\n')
  },
  {
    id: 'custom',
    label: 'Custom SPI bean',
    summary:
      'Implement io.github.jdubois.bootui.spi.VulnerabilityProvider and register it as a Spring @Bean or Quarkus @Singleton CDI bean to override bootui.vulnerabilities.provider.',
    snippet: [
      'public final class InternalScaProvider implements VulnerabilityProvider {',
      '    @Override public String id() { return "internal-sca"; }',
      '    @Override public String displayName() { return "Internal SCA"; }',
      '    @Override public VulnerabilityScanOutcome scan(VulnerabilityScanRequest request) {',
      '        // Query your internal SCA service for request.candidates()',
      '    }',
      '}'
    ].join('\n')
  }
]

const showProviderGuide = ref(false)
const selectedProviderGuide = ref('osv')
let providerGuideInitialized = false

const activeProviderGuide = computed(
  () => providerGuides.find((item) => item.id === selectedProviderGuide.value) ?? providerGuides[0]
)

const disabledScanReason = computed(() => {
  if (data.value?.scanningEnabled !== false) return ''
  const message = data.value?.scan?.message?.trim() || ''
  if (!message || message.startsWith('Dependency inventory loaded.')) return ''
  return message
})

function inferProviderGuideTab(scanner, message) {
  if (scanner === 'Sonatype Nexus IQ' || message.includes('nexus-iq')) return 'nexus-iq'
  if (scanner === 'OWASP Dependency-Track' || message.includes('dependency-track')) return 'dependency-track'
  if (scanner === 'Snyk' || message.includes('.snyk.')) return 'snyk'
  return 'osv'
}

function syncProviderGuideFromReport(report) {
  if (providerGuideInitialized || !report) return
  providerGuideInitialized = true
  const scanner = report.scan?.scanner?.trim() || 'OSV.dev'
  const message = report.scan?.message?.trim() || ''
  selectedProviderGuide.value = inferProviderGuideTab(scanner, message)
  if (
    report.scanningEnabled === false &&
    /requires bootui\.vulnerabilities\.|is invalid|Unknown bootui\.vulnerabilities\.provider/.test(message)
  ) {
    showProviderGuide.value = true
  }
}

function providerTabId(id) {
  return `vuln-provider-${id}-tab`
}

function providerPanelId(id) {
  return `vuln-provider-${id}-panel`
}

const showUnidentifiedArchives = ref(false)

const showFirstPartyArchives = ref(false)

function severityClass(severity) {
  return severityClasses[severity] || 'text-bg-light'
}

function severityWidth(count) {
  if (count === 0) return '0%'
  return `${Math.max(3, (count / maxSeverityCount.value) * 100)}%`
}

function scanTime() {
  if (!data.value?.scan?.scannedAt) return ''
  return formatClockTime(data.value.scan.scannedAt)
}

function formatScore(score) {
  return score != null ? score.toFixed(1) : null
}

function cvssVersionText(vulnerability) {
  if (formatScore(vulnerability.score) == null) return null
  const version = typeof vulnerability.cvssVersion === 'string' ? vulnerability.cvssVersion.trim() : ''
  return version ? `CVSS v${version}` : null
}

function cvssTooltip(vulnerability) {
  const score = formatScore(vulnerability.score)
  const versionLabel = cvssVersionText(vulnerability)
  if (!score || !versionLabel) return undefined
  return versionLabel === 'CVSS v4.0'
    ? `Scored from ${versionLabel} vector (${score}).`
    : `Scored from ${versionLabel} Base vector (${score}).`
}

function formatEpssPercent(score) {
  return score != null ? `${(score * 100).toFixed(1)}%` : null
}

// Ordinal suffix (1st, 2nd, 3rd, 4th, 11th, 12th, 13th, ...) for the EPSS percentile tooltip.
function ordinal(n) {
  const mod100 = n % 100
  if (mod100 >= 11 && mod100 <= 13) return `${n}th`
  switch (n % 10) {
    case 1:
      return `${n}st`
    case 2:
      return `${n}nd`
    case 3:
      return `${n}rd`
    default:
      return `${n}th`
  }
}

function epssBadgeText(vulnerability) {
  const percent = formatEpssPercent(vulnerability.epssScore)
  return percent ? `${percent} EPSS` : null
}

// FIRST.org EPSS (https://www.first.org/epss/) estimates likelihood-of-exploitation in the next 30
// days, complementing CVSS's severity-if-exploited score. The backend selects one available CVE.
function epssTooltip(vulnerability) {
  const percent = formatEpssPercent(vulnerability.epssScore)
  if (!percent) return ''
  const signal = `Highest available CVE EPSS: ${percent} likelihood of exploitation in the next 30 days`
  if (vulnerability.epssPercentile == null) {
    return `${signal}. A prioritization signal, not a combined probability for this advisory.`
  }
  const percentile = ordinal(Math.round(vulnerability.epssPercentile * 100))
  return `${signal}, ${percentile} percentile for that CVE. A prioritization signal, not a combined probability for this advisory.`
}

const aliasLinkBuilders = [
  {prefix: 'CVE-', href: (alias) => `https://nvd.nist.gov/vuln/detail/${alias}`},
  {prefix: 'GHSA-', href: (alias) => `https://github.com/advisories/${alias}`}
]

function aliasHref(alias) {
  const builder = aliasLinkBuilders.find((entry) => alias.startsWith(entry.prefix))
  return builder ? builder.href(alias) : null
}

// Precomputes each alias's link + separator so the template can do a plain single-variable
// v-for (no index arithmetic inline, which vue-tsc can't reliably type against a loosely-typed
// prop array).
function aliasItems(vulnerability) {
  return vulnerability.aliases.map((alias, index) => ({
    alias,
    href: aliasHref(alias),
    showSeparator: index > 0
  }))
}

async function loadDependencies() {
  try {
    data.value = await getJson('api/vulnerabilities')
    syncProviderGuideFromReport(data.value)
    error.value = null
  } catch (e) {
    error.value = describeLoadError(e, 'Unable to load dependencies')
  } finally {
    initialLoading.value = false
  }
}

async function scanDependencies() {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  loading.value = true
  actionMessage.value = null
  try {
    data.value = await getJson('api/vulnerabilities/scan', {method: 'POST'})
    if (data.value.vulnerable > 0 || unassessedCandidateCount.value > 0) {
      vulnerableOnly.value = true
    }
    error.value = null
  } catch (e) {
    if (isActionBusyError(e)) {
      showActionMessage(actionBusyMessage(e))
      error.value = null
    } else {
      error.value = describeLoadError(e, 'Unable to scan dependencies')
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

onMounted(loadDependencies)
</script>

<template>
  <div>
    <PanelHeader
      icon="bi-stack"
      title="Dependencies"
      :subtitle="
        standalone
          ? 'The JVM launch classpath can include packages your application did not declare.'
          : 'Review the local dependency inventory, licence evidence, and known vulnerabilities.'
      "
      :loading="loading"
      :error="error"
    >
      <template v-if="!standalone" #actions>
        <SpinnerButton
          :loading="loading"
          :disabled="loading || readOnly || data?.scanningEnabled === false"
          class="btn btn-primary"
          type="button"
          :label="`Scan dependencies with ${scannerName}`"
          @click="scanDependencies"
        />
      </template>
    </PanelHeader>
    <div v-if="actionMessage" class="alert alert-warning" role="status" aria-live="polite">{{ actionMessage }}</div>
    <div class="visually-hidden" role="status" aria-live="polite" aria-atomic="true">{{ triageAnnouncement }}</div>

    <PanelSkeleton v-if="initialLoading" />

    <template v-if="data">
      <div v-if="standalone" class="alert alert-info">{{ data.scan.message }}</div>
      <div v-else class="alert alert-info">
        <strong>On-demand external scan.</strong>
        BootUI only sends dependency package names and versions to {{ scannerName }} when you click Scan.
        <span v-if="readOnly">Scanning is read-only. {{ readOnlyReason }}</span>
        <span v-if="data.scanningEnabled === false">
          Scanning is disabled by configuration.<template v-if="disabledScanReason"> {{ disabledScanReason }}</template>
        </span>
        <p class="mb-0 mt-2">
          <strong>Scanning provider:</strong>
          {{ scannerName === 'OSV.dev' ? `${scannerName} (default).` : `${scannerName}.` }}
          <template v-if="scannerName === 'OSV.dev'">
            Providers are mutually exclusive — set <code>bootui.vulnerabilities.provider</code> or register a custom
            <code>VulnerabilityProvider</code> bean to switch.
          </template>
          <template v-else>Providers are mutually exclusive — only one scanner runs per application.</template>
          <button
            class="btn btn-sm btn-outline-secondary ms-1 align-baseline"
            type="button"
            :aria-expanded="showProviderGuide"
            aria-controls="vulnerability-provider-guide"
            @click="showProviderGuide = !showProviderGuide"
          >
            {{ showProviderGuide ? 'Hide provider setup' : 'Configure scanning provider' }}
          </button>
        </p>
        <div
          v-if="showProviderGuide"
          id="vulnerability-provider-guide"
          class="provider-guide mt-2 p-3"
          @keydown.escape.stop="showProviderGuide = false"
        >
          <div class="d-flex flex-wrap align-items-center justify-content-between gap-2 mb-2">
            <span class="small">
              Add these settings to <code>application.properties</code> (Spring Boot or Quarkus) and restart.
              Non-default providers keep public FIRST.org EPSS calls off unless
              <code>bootui.vulnerabilities.epss-enabled=true</code> is set.
            </span>
            <button
              type="button"
              class="btn btn-sm"
              :class="copiedKey === 'vuln-provider-config' ? 'btn-success' : 'btn-outline-secondary'"
              @click="copyToClipboard(activeProviderGuide.snippet, 'vuln-provider-config')"
            >
              <i
                :class="['bi', copiedKey === 'vuln-provider-config' ? 'bi-check-lg' : 'bi-clipboard', 'me-1']"
                aria-hidden="true"
              ></i>
              {{ copiedKey === 'vuln-provider-config' ? 'Copied!' : 'Copy snippet' }}
            </button>
          </div>
          <PanelTabs
            class="mb-2"
            :tabs="providerGuides"
            :selected="selectedProviderGuide"
            :tab-id="providerTabId"
            :panel-id="providerPanelId"
            label="Vulnerability scanning provider"
            @select="selectedProviderGuide = $event"
          />
          <div
            :id="providerPanelId(activeProviderGuide.id)"
            :aria-labelledby="providerTabId(activeProviderGuide.id)"
            role="tabpanel"
            tabindex="0"
          >
            <p class="small mb-2">{{ activeProviderGuide.summary }}</p>
            <pre class="provider-guide__code p-3 mb-0 small"><code>{{ activeProviderGuide.snippet }}</code></pre>
          </div>
        </div>
        <p class="mb-0 mt-2">
          <strong>Triage storage.</strong>
          BootUI reads saved decisions from and writes changes to the CycloneDX 1.6 VEX file
          <code>bootui-vex.cdx.json</code> by default. Set <code>bootui.vulnerabilities.vex-file</code> to use another
          path; commit the file to share these decisions.
        </p>
      </div>

      <AdvisorSummary
        v-if="!standalone"
        :score="assessment.score"
        :score-label="assessment.label"
        :score-reason="assessment.reason"
        :incomplete="assessment.incomplete"
        :scan-status-label="scanStatusLabel(data.scan.status)"
        :scan-status-class="scanStatusBadgeClass(data.scan.status)"
        :scan-time="scanTime()"
        :metrics="summaryMetrics"
      />

      <div v-if="coverageIncomplete" class="alert alert-warning" role="status">
        <div class="fw-semibold">
          <i class="bi bi-exclamation-triangle me-1"></i>
          {{ unidentifiedArchiveCount }} of {{ coverage.archivesFound }} JARs could not be identified{{
            standalone ? '' : ' and were not scanned'
          }}
        </div>
        <div v-if="standalone" class="small">
          BootUI could not read Maven coordinates for these JARs. The package list may be incomplete.
        </div>
        <div v-else class="small">
          These archives carry no Maven coordinates, so {{ scannerName }} cannot be queried for them. Results below
          cover the {{ coverage.archivesIdentified }} identified JARs only. Adding the
          <code>cyclonedx-maven-plugin</code> or <code>cyclonedx-gradle-plugin</code> to your build embeds an SBOM that
          BootUI reads to resolve them.
        </div>
        <button
          v-if="unidentifiedArchives.length"
          class="btn btn-sm btn-outline-secondary mt-2"
          type="button"
          @click="showUnidentifiedArchives = !showUnidentifiedArchives"
        >
          {{ showUnidentifiedArchives ? 'Hide' : 'Show' }} unidentified JARs
        </button>
        <ul v-if="showUnidentifiedArchives" class="small mt-2 mb-0 unidentified-archives">
          <li v-for="archive in unidentifiedArchives" :key="archive">{{ archive }}</li>
        </ul>
        <div v-if="showUnidentifiedArchives && coverage.unidentifiedArchivesTruncated" class="small text-muted mt-1">
          Only the first {{ unidentifiedArchives.length }} names are listed.
        </div>
      </div>

      <div v-if="firstPartyArchiveCount > 0" class="alert alert-secondary small py-2" role="note">
        <i class="bi bi-box-seam me-1"></i>
        {{ firstPartyArchiveLabel }} contain only this application's own classes, so they were recognized as first-party
        code and are not counted as unscanned dependencies.
        <button
          v-if="firstPartyArchives.length"
          class="btn btn-sm btn-outline-secondary ms-1 align-baseline"
          type="button"
          :aria-expanded="showFirstPartyArchives"
          @click="showFirstPartyArchives = !showFirstPartyArchives"
        >
          {{ showFirstPartyArchives ? 'Hide' : 'Show' }} first-party JARs
        </button>
        <ul v-if="showFirstPartyArchives" class="mt-2 mb-0 unidentified-archives">
          <li v-for="archive in firstPartyArchives" :key="archive">{{ archive }}</li>
        </ul>
        <div v-if="coverage.firstPartyArchivesTruncated && !firstPartyArchives.length" class="text-muted mt-1">
          Their names were omitted from this response.
        </div>
        <div v-else-if="showFirstPartyArchives && coverage.firstPartyArchivesTruncated" class="text-muted mt-1">
          Only the first {{ firstPartyArchives.length }} names are listed.
        </div>
      </div>

      <div v-if="coverageUnavailable" class="alert alert-warning" role="status">
        <i class="bi bi-exclamation-triangle me-1"></i>
        <template v-if="standalone">BootUI could not determine how many classpath JARs the inventory covers.</template>
        <template v-else
          >BootUI could not enumerate this application's JARs, so it cannot confirm that every dependency was
          scanned.</template
        >
      </div>

      <div v-if="packagesSkipped > 0" class="alert alert-warning" role="status">
        <i class="bi bi-exclamation-triangle me-1"></i>
        {{ packagesSkipped }} {{ packagesSkipped === 1 ? 'package was' : 'packages were' }} not sent to
        {{ scannerName }} because the scan reached the <code>bootui.vulnerabilities.max-packages</code> limit. Raise
        that property to scan the full inventory.
      </div>

      <div v-if="!standalone" class="card mb-3">
        <div class="card-header"><h3>Licence evidence</h3></div>
        <div class="card-body">
          <p class="small text-muted mb-2">
            Categories are informational, not legal advice. Evidence comes from local metadata and may be incomplete.
            Dependencies with multiple or incomplete entries can appear in more than one category. Other / unknown
            includes unrecognized licences and missing or unreadable local metadata; parent POMs are not resolved.
          </p>
          <dl class="d-flex flex-wrap gap-3 mb-0 license-counts">
            <div v-for="category in licenseCounts" :key="category.value">
              <dt class="small">{{ category.label }}</dt>
              <dd class="mb-0">{{ category.count }}</dd>
            </div>
          </dl>
        </div>
      </div>

      <div v-if="!standalone" class="card mb-3">
        <div class="card-header"><h3>Severity breakdown</h3></div>
        <div class="card-body">
          <div v-if="!hasScanData" class="text-center text-muted py-4">
            <i class="bi bi-search fs-2 d-block mb-2"></i>
            <div class="fw-semibold text-body">No vulnerability scan data yet</div>
            <div>Run the dependency scan with {{ scannerName }} to populate the severity breakdown.</div>
          </div>
          <div v-for="item in data.severityCounts" v-else :key="item.severity" class="row align-items-center g-2 mb-2">
            <div class="col-3 col-md-2">
              <span :class="severityClass(item.severity)" class="badge">{{ item.severity }}</span>
            </div>
            <div class="col">
              <div :aria-label="`${item.severity} vulnerabilities: ${item.count}`" class="progress" role="img">
                <div
                  :class="severityClass(item.severity)"
                  :style="{width: severityWidth(item.count)}"
                  class="progress-bar"
                ></div>
              </div>
            </div>
            <div class="col-auto small text-muted">{{ item.count }}</div>
          </div>
        </div>
      </div>

      <div class="card">
        <div class="card-header">
          <div class="d-flex flex-wrap justify-content-between align-items-center gap-2">
            <div>
              <div class="fw-semibold">{{ standalone ? 'Classpath inventory' : 'Runtime JAR dependencies' }}</div>
              <div class="text-muted small">
                {{ filteredDependencies.length }} of {{ data.total }} {{ standalone ? 'packages' : 'dependencies' }}
              </div>
            </div>
            <div class="d-flex flex-wrap gap-2">
              <input
                v-model="search"
                aria-label="Filter runtime dependencies"
                class="form-control form-control-sm dependency-search"
                :placeholder="standalone ? 'Search package or version' : 'Search dependency or licence'"
              />
              <select
                v-if="!standalone"
                v-model="licenseFilter"
                aria-label="Filter by licence category"
                class="form-select form-select-sm reach-filter"
              >
                <option value="ALL">Any licence category</option>
                <option v-for="category in licenseCategories" :key="category.value" :value="category.value">
                  {{ category.label }}
                </option>
              </select>
              <select
                v-if="reachAvailable"
                v-model="reachFilter"
                aria-label="Filter by runtime reach"
                class="form-select form-select-sm reach-filter"
              >
                <option v-for="option in reachFilters" :key="option.value" :value="option.value">
                  {{ option.label }}
                </option>
              </select>
              <div v-if="!standalone" class="form-check form-switch">
                <input id="vulnerableOnly" v-model="vulnerableOnly" class="form-check-input" type="checkbox" />
                <label class="form-check-label small" for="vulnerableOnly">Findings or unassessed candidates</label>
              </div>
            </div>
          </div>
          <div v-if="reachAvailable && runtimeReach.note" class="small text-muted mt-2 runtime-reach-note">
            <i class="bi bi-info-circle me-1" aria-hidden="true"></i>{{ runtimeReach.note }}
          </div>
          <div
            v-if="reachAvailable && runtimeReach.incompleteReason"
            class="small text-muted mt-1 runtime-reach-incomplete"
          >
            <i class="bi bi-question-circle me-1" aria-hidden="true"></i>No dependency can be shown as not loaded yet:
            {{ runtimeReach.incompleteReason }}
          </div>
          <div
            v-else-if="!standalone && runtimeReach && !reachAvailable"
            class="small text-muted mt-2 runtime-reach-note"
          >
            <i class="bi bi-info-circle me-1" aria-hidden="true"></i>Runtime reach is not shown:
            {{ runtimeReach.unavailableReason }}
          </div>
        </div>
        <div class="table-responsive">
          <table class="table table-sm align-middle mb-0">
            <thead>
              <tr>
                <th>{{ standalone ? 'Package' : 'Dependency' }}</th>
                <th>Version</th>
                <th v-if="standalone">Source</th>
                <template v-else>
                  <th>Risk</th>
                  <th>Licence</th>
                  <th v-if="reachAvailable">Runtime reach</th>
                  <th>Advisories</th>
                </template>
              </tr>
            </thead>
            <tbody>
              <tr v-for="dependency in filteredDependencies" :key="`${dependency.packageName}:${dependency.version}`">
                <td>
                  <code>{{ dependency.packageName }}</code>
                </td>
                <td>{{ dependency.version }}</td>
                <td v-if="standalone">{{ dependency.source }}</td>
                <td v-else>
                  <span :class="severityClass(dependencyRisk(dependency))" class="badge">
                    {{ dependencyRisk(dependency) }}
                  </span>
                </td>
                <td v-if="!standalone" class="license-evidence">
                  <span v-if="!licenseEntries(dependency).length" class="text-muted">Unknown</span>
                  <ul v-else class="list-unstyled mb-0">
                    <li
                      v-for="entry in licenseEntries(dependency)"
                      :key="`${entry.source}:${entry.value}:${entry.spdxId}:${entry.category}`"
                    >
                      <span :title="licenseSourceDetail(entry.source)">{{ entry.value }}</span>
                      <span v-if="entry.spdxId && entry.spdxId !== entry.value"> ({{ entry.spdxId }})</span>
                      <div class="small text-muted">
                        {{ licenseCategory(entry.category) }} ·
                        <details class="license-source">
                          <summary :title="licenseSourceDetail(entry.source)">
                            {{ entry.source || 'Source unavailable' }}
                            <i class="bi bi-info-circle" aria-hidden="true"></i>
                          </summary>
                          <span class="license-source__detail">{{ licenseSourceDetail(entry.source) }}</span>
                        </details>
                      </div>
                    </li>
                  </ul>
                  <div v-if="dependency.license?.incomplete" class="small text-muted">Evidence incomplete</div>
                </td>
                <td v-if="reachAvailable" class="runtime-reach">
                  <span
                    :class="`runtime-reach--${reachStatus(dependency).toLowerCase()}`"
                    :title="reachTooltip(dependency)"
                    class="badge runtime-reach__badge"
                  >
                    <i :class="reachIcon(dependency)" class="bi me-1" aria-hidden="true"></i
                    >{{ reachLabel(dependency) }}
                  </span>
                  <div v-if="hasClassLoads(dependency)" class="small text-muted">
                    {{ classCount(dependency.runtimeReach.classesLoaded) }} this run
                  </div>
                  <div v-if="dependency.runtimeReach?.firstRoute" class="small text-muted">
                    first by <code>{{ dependency.runtimeReach.firstRoute }}</code>
                  </div>
                  <div
                    v-if="reachStatus(dependency) === 'UNKNOWN' && reachReason(dependency)"
                    class="small text-muted runtime-reach__reason"
                  >
                    {{ reachReason(dependency) }}
                  </div>
                </td>
                <td v-if="!standalone">
                  <span
                    v-if="dependency.vulnerabilities.length === 0 && !unassessedCount(dependency)"
                    class="text-muted"
                  >
                    {{ emptyAdvisoryText(dependency) }}
                  </span>
                  <div v-else-if="dependency.vulnerabilities.length" class="vulnerability-list">
                    <div
                      v-for="vulnerability in sortedVulnerabilities(dependency.vulnerabilities)"
                      :key="vulnerability.id"
                      class="mb-2"
                    >
                      <div class="d-flex flex-wrap align-items-center gap-2">
                        <span
                          :class="severityClass(vulnerability.severity)"
                          :title="cvssTooltip(vulnerability)"
                          class="badge"
                        >
                          {{ vulnerability.severity
                          }}<template v-if="formatScore(vulnerability.score)">
                            · <span class="cvss-score">{{ formatScore(vulnerability.score) }}</span><span
                              v-if="cvssVersionText(vulnerability)"
                              class="cvss-version"
                            >
                              · {{ cvssVersionText(vulnerability) }}</span
                            ></template
                          >
                        </span>
                        <span
                          v-if="epssBadgeText(vulnerability)"
                          :title="epssTooltip(vulnerability)"
                          class="badge text-bg-light border"
                        >
                          <i class="bi-graph-up-arrow me-1"></i>{{ epssBadgeText(vulnerability) }}
                        </span>
                        <a
                          v-if="vulnerability.references.length"
                          :href="vulnerability.references[0]"
                          class="btn btn-outline-secondary btn-sm"
                          rel="noreferrer"
                          target="_blank"
                        >
                          {{ vulnerability.id }}
                        </a>
                        <span v-else class="fw-semibold">{{ vulnerability.id }}</span>
                        <span v-if="vulnerability.id?.startsWith('MAL-')" class="badge text-bg-danger">
                          Malicious package — remove dependency; do not upgrade
                        </span>
                        <span
                          v-else-if="vulnerability.fixedVersions.length && vulnerability.fixAvailable"
                          class="small text-muted"
                        >
                          fixed in {{ vulnerability.fixedVersions.join(', ') }}
                        </span>
                        <span v-else-if="vulnerability.fixedVersions.length" class="small text-muted">
                          No newer fixed version reported by {{ scannerShortName }} (reported:
                          {{ vulnerability.fixedVersions.join(', ') }})
                        </span>
                        <span v-else class="small text-muted fst-italic"
                          >No fixed version reported by {{ scannerShortName }}</span
                        >
                        <span
                          v-if="triageLabel(vulnerability)"
                          :class="
                            vulnerability.triage?.state === 'CONFIRMED' ? 'text-bg-danger' : 'text-bg-light border'
                          "
                          class="badge"
                        >
                          {{ triageLabel(vulnerability) }}
                        </span>
                        <button
                          :disabled="triageSaving || readOnly"
                          :aria-label="`${triageLabel(vulnerability) ? 'Edit triage for' : 'Triage'} ${vulnerability.id} in ${dependency.packageName}`"
                          :aria-expanded="triageEditor?.row === triageRow(dependency, vulnerability)"
                          :aria-controls="
                            triageEditor?.row === triageRow(dependency, vulnerability)
                              ? triageFormId(dependency, vulnerability)
                              : undefined
                          "
                          class="btn btn-sm btn-outline-secondary ms-auto"
                          type="button"
                          @click="openTriage(dependency, vulnerability, $event)"
                        >
                          <i class="bi bi-pencil-square me-1" aria-hidden="true"></i>
                          {{ triageLabel(vulnerability) ? 'Edit triage' : 'Triage' }}
                        </button>
                      </div>
                      <div class="small">
                        {{ vulnerability.summary || vulnerability.details || 'No advisory summary available.' }}
                      </div>
                      <div
                        v-if="reachAvailable && reachStatus(vulnerability) === 'AFFECTED_CLASS_LOADED'"
                        :title="reachTooltip(vulnerability)"
                        class="small runtime-reach__named"
                      >
                        <i class="bi bi-bullseye me-1" aria-hidden="true"></i>Named class loaded:
                        <template v-for="item in loadedClassItems(vulnerability)" :key="item.className">
                          <span v-if="item.showSeparator">, </span
                          ><code :title="item.className">{{ item.simpleName }}</code>
                        </template>
                        <span v-if="vulnerability.advisorySymbolSource === 'ADVISORY_TEXT'" class="text-muted">
                          (from the advisory text)</span
                        >
                      </div>
                      <div v-if="vulnerability.aliases.length" class="small text-muted">
                        <template v-for="item in aliasItems(vulnerability)" :key="item.alias">
                          <span v-if="item.showSeparator">, </span>
                          <a
                            v-if="item.href"
                            :href="item.href"
                            class="btn btn-outline-secondary btn-sm"
                            rel="noreferrer"
                            target="_blank"
                            >{{ item.alias }}</a
                          >
                          <span v-else>{{ item.alias }}</span>
                        </template>
                      </div>
                      <form
                        v-if="triageEditor?.row === triageRow(dependency, vulnerability)"
                        :id="triageFormId(dependency, vulnerability)"
                        :aria-label="`Triage ${vulnerability.id} in ${dependency.packageName}`"
                        class="triage-editor mt-2"
                        @submit.prevent="mutateTriage('POST', triageEditor)"
                      >
                        <p v-if="triageEditor.error" class="small text-danger mb-2" role="alert">
                          {{ triageEditor.error }}. Your draft is unchanged; try again.
                        </p>
                        <fieldset :disabled="triageSaving || readOnly">
                          <label class="form-label small fw-semibold mb-1">
                            Decision
                            <select v-model="triageEditor.state" class="form-select form-select-sm" required>
                              <option value="" disabled>Choose a decision</option>
                              <option v-for="state in triageStates" :key="state.value" :value="state.value">
                                {{ state.label }}
                              </option>
                            </select>
                          </label>
                          <template v-if="triageEditor.state === 'NOT_AFFECTED'">
                            <label class="form-label small fw-semibold mb-1">
                              <abbr :title="vexExplanation">VEX</abbr> justification
                              <select v-model="triageEditor.justification" class="form-select form-select-sm" required>
                                <option value="" disabled>Choose a justification</option>
                                <option
                                  v-for="justification in triageJustifications"
                                  :key="justification.value"
                                  :value="justification.value"
                                >
                                  {{ justification.label }} ({{ justification.value }})
                                </option>
                              </select>
                            </label>
                            <details class="vex-explanation small mb-2" @keydown.esc.stop="closeVexHelp">
                              <summary>What is VEX?</summary>
                              <p class="text-muted mb-0">{{ vexExplanation }}</p>
                            </details>
                          </template>
                          <p
                            v-if="
                              triageEditor.state === 'NOT_AFFECTED' &&
                              reachAvailable &&
                              reachStatus(vulnerability) === 'NOT_LOADED'
                            "
                            class="small text-muted mb-2"
                          >
                            No classes from this JAR have loaded yet. Consider investigating code not reachable; load
                            evidence alone does not prove it.
                          </p>
                          <div class="d-flex flex-wrap gap-2 mt-2">
                            <button
                              class="btn btn-sm btn-primary"
                              type="submit"
                              :disabled="
                                !triageEditor.state ||
                                (triageEditor.state === 'NOT_AFFECTED' && !triageEditor.justification)
                              "
                            >
                              Save decision
                            </button>
                            <button
                              v-if="triageLabel(vulnerability)"
                              class="btn btn-sm btn-outline-secondary"
                              type="button"
                              @click="mutateTriage('DELETE', triageEditor)"
                            >
                              Clear triage
                            </button>
                            <button class="btn btn-sm btn-outline-secondary" type="button" @click="closeTriage">
                              Cancel
                            </button>
                          </div>
                        </fieldset>
                      </form>
                    </div>
                  </div>
                  <div v-if="unassessedCount(dependency)" class="unassessed-candidates small">
                    <span class="badge text-bg-light border"
                      >Unassessed candidates: {{ unassessedCount(dependency) }}</span
                    >
                    <div class="text-muted">
                      {{ scannerShortName }} returned these IDs, but their details were not assessed. Not counted as
                      vulnerabilities.
                    </div>
                    <ul v-if="unassessedIds(dependency).length" class="mb-1">
                      <li v-for="id in unassessedIds(dependency)" :key="id">
                        <code>{{ id }}</code>
                      </li>
                    </ul>
                    <div v-if="unassessedIds(dependency).length < unassessedCount(dependency)" class="text-muted">
                      {{ unassessedIds(dependency).length }} of {{ unassessedCount(dependency) }} candidate IDs shown.
                    </div>
                  </div>
                </td>
              </tr>
              <tr v-if="filteredDependencies.length === 0">
                <td :colspan="tableColumns" class="text-muted text-center py-4">
                  <template v-if="standalone && !data.total">No Maven coordinates found on the classpath.</template>
                  <template v-else-if="standalone">No packages match your search.</template>
                  <template v-else>No dependencies match the current filters.</template>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.dependency-search {
  min-width: 18rem;
}

.vulnerability-list {
  max-width: 48rem;
}

.triage-editor {
  min-width: min(24rem, calc(100vw - 3rem));
  padding: 0.75rem;
  background: var(--bs-tertiary-bg);
  border: 1px solid var(--bs-border-color);
  border-radius: var(--bs-border-radius);
}

.triage-editor label {
  display: block;
  width: 100%;
  max-width: 100%;
}

.triage-editor select,
.triage-editor textarea {
  max-width: 100%;
}

.license-evidence {
  min-width: 12rem;
  max-width: 20rem;
  overflow-wrap: anywhere;
}

.license-source {
  display: inline-block;
}

.license-source summary {
  cursor: help;
  text-decoration: underline dotted;
  text-underline-offset: 0.15em;
}

.license-source summary:focus-visible {
  outline: 3px solid var(--bootui-blue);
  outline-offset: 2px;
}

.license-source__detail {
  display: block;
  padding-top: 0.25rem;
}

.cvss-score,
.cvss-version {
  font-family: var(--bs-font-monospace);
}

.cvss-version {
  font-weight: 500;
}

.unassessed-candidates {
  max-width: 48rem;
  overflow-wrap: anywhere;
}

.unidentified-archives {
  max-height: 14rem;
  overflow-y: auto;
}

.reach-filter {
  width: auto;
}

.runtime-reach {
  min-width: 9rem;
  max-width: 16rem;
}

.runtime-reach__badge {
  border: 1px solid var(--bs-border-color);
  background-color: var(--bs-tertiary-bg);
  color: var(--bs-emphasis-color);
  font-weight: 500;
}

.runtime-reach--affected_class_loaded {
  border-color: var(--bs-warning-border-subtle);
  background-color: var(--bs-warning-bg-subtle);
  color: var(--bs-warning-text-emphasis);
}

.runtime-reach--not_loaded,
.runtime-reach--unknown {
  color: var(--bs-secondary-color);
}

.runtime-reach__reason {
  white-space: normal;
}

.runtime-reach__named {
  color: var(--bs-warning-text-emphasis);
}

.provider-guide {
  background-color: var(--bs-body-bg);
  border: 1px solid var(--bs-border-color);
  border-radius: var(--bs-border-radius);
  color: var(--bs-body-color);
}

.provider-guide__code {
  background-color: var(--bs-tertiary-bg);
  border: 1px solid var(--bs-border-color);
  border-radius: var(--bs-border-radius-sm);
  color: var(--bs-emphasis-color);
  overflow-x: auto;
}
</style>
