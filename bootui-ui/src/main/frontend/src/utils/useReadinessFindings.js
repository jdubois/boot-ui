import {computed, ref} from 'vue'

export const READINESS_SEVERITY_CLASSES = {
  CRITICAL: 'text-bg-danger',
  HIGH: 'text-bg-danger',
  MEDIUM: 'text-bg-warning',
  LOW: 'text-bg-info',
  INFO: 'text-bg-secondary'
}

export const READINESS_SEVERITY_ORDER = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW', 'INFO']

export function readinessSeverityClass(severity) {
  return READINESS_SEVERITY_CLASSES[severity] || 'text-bg-light border text-dark'
}

export function alertClassForStatus(status) {
  switch (status) {
    case 'WRITTEN':
      return 'alert-success'
    case 'EXISTS':
      return 'alert-warning'
    case 'ERROR':
      return 'alert-danger'
    default:
      return 'alert-info'
  }
}

export function pluralize(count, singular, plural = `${singular}s`) {
  return count === 1 ? singular : plural
}

export function occurrenceCountLabel(count) {
  return `${count} ${pluralize(count, 'occurrence')} found`
}

export function useReadinessFindings(report) {
  const severityFilter = ref([])
  const categoryFilter = ref('')
  const searchText = ref('')

  const allFindings = computed(() => report.value?.findings || [])

  const maxSeverityCount = computed(() => {
    if (!report.value?.severityCounts?.length) return 1
    return Math.max(1, ...report.value.severityCounts.map((count) => count.count))
  })

  const availableSeverities = computed(() => {
    const present = new Set(allFindings.value.map((finding) => finding.severity))
    const known = READINESS_SEVERITY_ORDER.filter((severity) => present.has(severity))
    const extra = [...present].filter((severity) => !READINESS_SEVERITY_ORDER.includes(severity)).sort()
    return [...known, ...extra]
  })

  const availableCategories = computed(() =>
    [...new Set(allFindings.value.map((finding) => finding.category).filter(Boolean))].sort()
  )

  const visibleFindings = computed(() => {
    const term = searchText.value.trim().toLowerCase()
    return allFindings.value.filter((finding) => {
      if (severityFilter.value.length && !severityFilter.value.includes(finding.severity)) return false
      if (categoryFilter.value && finding.category !== categoryFilter.value) return false
      if (term) {
        const haystack = [
          finding.name,
          finding.description,
          finding.id,
          finding.category,
          ...(finding.sampleOccurrences || [])
        ]
          .filter(Boolean)
          .join(' ')
          .toLowerCase()
        if (!haystack.includes(term)) return false
      }
      return true
    })
  })

  const filtersActive = computed(
    () => severityFilter.value.length > 0 || categoryFilter.value !== '' || searchText.value.trim() !== ''
  )

  function toggleSeverity(severity) {
    if (severityFilter.value.includes(severity)) {
      severityFilter.value = severityFilter.value.filter((value) => value !== severity)
    } else {
      severityFilter.value = [...severityFilter.value, severity]
    }
  }

  function severityChipCount(severity) {
    return allFindings.value.filter((finding) => finding.severity === severity).length
  }

  function clearFilters() {
    severityFilter.value = []
    categoryFilter.value = ''
    searchText.value = ''
  }

  function severityWidth(count) {
    if (count === 0) return '0%'
    return `${Math.max(3, (count / maxSeverityCount.value) * 100)}%`
  }

  return {
    severityFilter,
    categoryFilter,
    searchText,
    availableSeverities,
    availableCategories,
    visibleFindings,
    filtersActive,
    toggleSeverity,
    severityChipCount,
    clearFilters,
    severityClass: readinessSeverityClass,
    severityWidth
  }
}
