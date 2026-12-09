<script setup>
import {computed} from 'vue'
import {readinessSeverityClass} from '../../utils/useReadinessFindings.js'

const props = defineProps({
  hasScanData: {type: Boolean, required: true},
  severityCounts: {type: Array, default: () => []},
  badgeColClass: {type: String, default: 'col-3'}
})

const items = computed(() => /** @type {Array<{severity: string, count: number}>} */ (props.severityCounts || []))

function severityWidth(count) {
  if (count === 0) return '0%'
  const max = items.value.length ? Math.max(1, ...items.value.map((item) => item.count)) : 1
  return `${Math.max(3, (count / max) * 100)}%`
}
</script>

<template>
  <div class="card h-100">
    <div class="card-header"><h3>Concerns by severity</h3></div>
    <div class="card-body">
      <div v-if="!hasScanData" class="text-center text-muted py-4">
        <i class="bi bi-search fs-2 d-block mb-2"></i>
        <div class="fw-semibold text-body">No readiness data yet</div>
        <div>Run readiness checks to populate the results.</div>
      </div>
      <div v-for="item in items" v-else :key="item.severity" class="row align-items-center g-2 mb-2">
        <div :class="badgeColClass">
          <span :class="readinessSeverityClass(item.severity)" class="badge">{{ item.severity }}</span>
        </div>
        <div class="col">
          <div :aria-label="`${item.severity} concerns: ${item.count}`" class="progress" role="img">
            <div
              :class="readinessSeverityClass(item.severity)"
              :style="{width: severityWidth(item.count)}"
              class="progress-bar"
            ></div>
          </div>
        </div>
        <div class="col-auto small text-muted">{{ item.count }}</div>
      </div>
    </div>
  </div>
</template>
