<script setup>
import {computed, reactive, useId} from 'vue'

const props = defineProps({
  optimizer: {type: Object, required: true},
  severityClass: {type: Function, required: true}
})

// Vendor priorities shown on the same badge scale as BootUI rule severities.
const PRIORITY_SEVERITY = {BLOCKER: 'CRITICAL', CRITICAL: 'CRITICAL', MAJOR: 'HIGH', MINOR: 'MEDIUM'}

const prefix = `optimizer-findings-${useId()}`
const expanded = reactive(new Set())
const findings = computed(() => props.optimizer.findings || [])
const total = computed(() => findings.value.reduce((count, item) => count + item.occurrences, 0))
const multipleUnits = computed(() => new Set(findings.value.map((finding) => finding.unit)).size > 1)

function key(finding) {
  return `${finding.unit}:${finding.eventType}:${finding.category}:${finding.priority}`
}
function findingId(finding, index) {
  return `${prefix}-${index}`
}
function toggle(finding) {
  const id = key(finding)
  if (expanded.has(id)) expanded.delete(id)
  else expanded.add(id)
}
function priorityClass(priority) {
  return props.severityClass(PRIORITY_SEVERITY[priority] || 'LOW')
}
function plural(count, word) {
  return `${count} ${word}${count === 1 ? '' : 's'}`
}
</script>

<template>
  <section class="card mb-3 optimizer-findings" :aria-labelledby="`${prefix}-heading`">
    <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
      <div>
        <h2 :id="`${prefix}-heading`" class="fs-6 fw-semibold mb-0">Hypersistence Optimizer</h2>
        <div class="small text-muted">
          <template v-if="findings.length > 0">
            {{ plural(findings.length, 'finding type') }}, sorted by importance
          </template>
          <template v-else>Retained findings from an existing application-managed instance</template>
        </div>
      </div>
      <span class="badge text-bg-secondary">{{ plural(total, 'occurrence') }}</span>
    </div>
    <div class="card-body pb-2">
      <p class="small text-muted mb-2">
        These findings come from an existing application-managed instance. They are separate from BootUI checks and do
        not affect their score or dismissals. BootUI does not verify Optimizer license status.
      </p>
      <div v-if="!optimizer.complete || optimizer.omitted > 0" class="alert alert-warning py-2 mb-2" role="status">
        <div v-if="!optimizer.complete">The event snapshot is incomplete.</div>
        <div v-if="optimizer.omitted > 0">
          BootUI omitted {{ plural(optimizer.omitted, 'event') }} because the finding group limit was reached.
        </div>
      </div>
      <div v-if="findings.length === 0" class="text-muted">No retained Optimizer findings are available.</div>
    </div>
    <div v-if="findings.length > 0" class="list-group list-group-flush">
      <div
        v-for="(finding, index) in findings"
        :key="key(finding)"
        class="list-group-item optimizer-finding"
        :data-event-type="finding.eventType"
      >
        <div class="d-flex flex-wrap align-items-center gap-2">
          <h3 class="h6 mb-0 optimizer-finding-heading">
            <button
              :id="`${findingId(finding, index)}-toggle`"
              type="button"
              class="btn btn-sm btn-outline-secondary optimizer-finding-toggle text-start"
              :aria-expanded="expanded.has(key(finding))"
              :aria-controls="findingId(finding, index)"
              @click="toggle(finding)"
            >
              <i
                :class="['bi', expanded.has(key(finding)) ? 'bi-chevron-down' : 'bi-chevron-right', 'me-1']"
                aria-hidden="true"
              ></i>
              <span class="font-monospace">{{ finding.eventType }}</span>
            </button>
          </h3>
          <span :class="priorityClass(finding.priority)" class="badge">{{ finding.priority }}</span>
          <span class="badge text-bg-light border font-monospace">{{ finding.category }}</span>
          <span v-if="multipleUnits" class="badge text-bg-light border font-monospace">{{ finding.unit }}</span>
          <span class="small text-muted">{{ plural(finding.occurrences, 'occurrence') }}</span>
        </div>
        <div
          :id="findingId(finding, index)"
          v-show="expanded.has(key(finding))"
          :aria-labelledby="`${findingId(finding, index)}-toggle`"
          class="mt-3"
        >
          <div class="small mb-2">
            <strong>What happened:</strong>
            Hypersistence Optimizer reported {{ plural(finding.occurrences, 'occurrence') }} of this event in
            <span class="font-monospace">{{ finding.unit }}</span>.
          </div>
          <ul v-if="finding.samples && finding.samples.length > 0" class="small text-muted optimizer-samples mb-2">
            <li v-for="sample in finding.samples" :key="sample">{{ sample }}</li>
          </ul>
          <p v-else class="small text-muted mb-2">
            Descriptions are withheld by <code>bootui.expose-values</code> or were not provided by this Optimizer
            version.
          </p>
          <p
            v-if="finding.samples && finding.samples.length > 0 && finding.samples.length < finding.occurrences"
            class="small text-muted mb-2"
          >
            Showing {{ finding.samples.length }} distinct description(s); quoted SQL values are replaced with
            <code>?</code>.
          </p>
          <div v-if="finding.infoUrl" class="small">
            <strong>Recommendation:</strong>
            See the Hypersistence Optimizer user guide for this event.
            <a
              :href="finding.infoUrl"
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
  </section>
</template>

<style scoped>
.optimizer-finding-heading {
  min-width: 0;
}
.optimizer-finding-toggle {
  overflow-wrap: anywhere;
  min-width: 0;
}
.optimizer-samples {
  padding-left: 1.25rem;
  overflow-wrap: anywhere;
}
.optimizer-findings :is(button, a):focus-visible {
  outline: 2px solid var(--bootui-blue);
  outline-offset: 2px;
}
</style>
