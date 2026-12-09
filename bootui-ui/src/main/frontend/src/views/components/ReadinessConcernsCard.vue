<script setup>
import {toRef} from 'vue'
import {occurrenceCountLabel, pluralize, useReadinessFindings} from '../../utils/useReadinessFindings.js'

const props = defineProps({
  report: {type: Object, required: true},
  hasScanData: {type: Boolean, required: true},
  emptyIcon: {type: String, required: true},
  emptyTitle: {type: String, required: true},
  emptyHint: {type: String, required: true}
})

const {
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
  severityClass
} = useReadinessFindings(toRef(props, 'report'))
</script>

<template>
  <div class="card">
    <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
      <div>
        <div class="fw-semibold">Readiness concerns</div>
        <div class="text-muted small">
          <template v-if="hasScanData && report.findingsFound > 0">
            <template v-if="filtersActive"
              >Showing {{ visibleFindings.length }} of {{ report.findingsFound }}
              {{ pluralize(report.findingsFound, 'concern') }}</template
            >
            <template v-else
              >{{ report.findingsFound }} {{ pluralize(report.findingsFound, 'concern') }}, sorted by
              importance</template
            >
          </template>
          <template v-else>{{ report.findingsFound }} concern(s) to review</template>
        </div>
      </div>
      <span v-if="hasScanData && report.findingsFound === 0" class="badge text-bg-success">No concerns</span>
    </div>
    <div
      v-if="hasScanData && report.findingsFound > 0"
      class="card-header d-flex flex-wrap align-items-center gap-2 border-top"
    >
      <span class="small fw-semibold text-muted me-1">Filter</span>
      <div class="btn-group btn-group-sm" role="group" aria-label="Filter concerns by severity">
        <button
          v-for="sev in availableSeverities"
          :key="sev"
          type="button"
          class="btn"
          :class="severityFilter.includes(sev) ? severityClass(sev) : 'btn-outline-secondary'"
          :aria-pressed="severityFilter.includes(sev)"
          @click="toggleSeverity(sev)"
        >
          {{ sev }} <span class="opacity-75">{{ severityChipCount(sev) }}</span>
        </button>
      </div>
      <select v-model="categoryFilter" class="form-select form-select-sm w-auto" aria-label="Filter by category">
        <option value="">All categories</option>
        <option v-for="cat in availableCategories" :key="cat" :value="cat">{{ cat }}</option>
      </select>
      <input
        v-model="searchText"
        type="search"
        class="form-control form-control-sm w-auto"
        placeholder="Search concerns"
        aria-label="Search concerns"
      />
      <button v-if="filtersActive" type="button" class="btn btn-sm btn-outline-secondary ms-auto" @click="clearFilters">
        Clear filters
      </button>
    </div>
    <div v-if="visibleFindings.length === 0" class="card-body text-center text-muted py-5">
      <template v-if="filtersActive">
        <i class="bi bi-funnel fs-2 d-block mb-2"></i>
        <div class="fw-semibold text-body">No concerns match the active filters</div>
        <button type="button" class="btn btn-sm btn-outline-secondary mt-2" @click="clearFilters">Clear filters</button>
      </template>
      <template v-else>
        <i :class="['bi', emptyIcon, 'fs-2 d-block mb-2']"></i>
        <div class="fw-semibold text-body">{{ emptyTitle }}</div>
        <div>{{ emptyHint }}</div>
      </template>
    </div>
    <div v-else class="list-group list-group-flush">
      <div v-for="finding in visibleFindings" :key="finding.id" class="list-group-item">
        <div class="d-flex flex-wrap align-items-center gap-2 mb-2">
          <span class="badge text-bg-warning">{{ finding.status }}</span>
          <span :class="severityClass(finding.severity)" class="badge">{{ finding.severity }}</span>
          <span class="badge text-bg-light border">{{ finding.category }}</span>
          <span class="text-muted small font-monospace">{{ finding.id }}</span>
        </div>
        <h3 class="h6 mb-1">{{ finding.name }}</h3>
        <div class="small text-muted mb-2">{{ finding.description }}</div>
        <div class="small mb-2">
          <strong>What happened:</strong>
          <template v-if="finding.status === 'ERROR'">
            {{ finding.sampleOccurrences?.[0] || 'Check could not be evaluated.' }}
          </template>
          <template v-else>{{ occurrenceCountLabel(finding.occurrenceCount) }} for this check.</template>
        </div>
        <div v-if="finding.sampleOccurrences && finding.sampleOccurrences.length" class="mb-2">
          <div class="small fw-semibold">
            Sample details (showing {{ finding.sampleOccurrences.length }} of {{ finding.occurrenceCount }})
          </div>
          <ul class="small mb-0">
            <li v-for="(sample, index) in finding.sampleOccurrences" :key="index" class="font-monospace">
              {{ sample }}
            </li>
          </ul>
        </div>
        <div class="small">
          <strong>Recommendation:</strong>
          {{ finding.recommendation }}
          <a
            v-if="finding.learnMoreUrl"
            :href="finding.learnMoreUrl"
            class="btn btn-outline-secondary btn-sm ms-1"
            rel="noopener noreferrer"
            target="_blank"
          >
            Learn more
          </a>
        </div>
      </div>
    </div>
  </div>
</template>
