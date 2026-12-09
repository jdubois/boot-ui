<script setup>
import {computed} from 'vue'
import {formatNumber} from '../../utils/format.js'

const props = defineProps({
  report: {type: Object, default: null}
})

const SEVERITY_CLASSES = {MEDIUM: 'text-bg-warning', LOW: 'text-bg-info', INFO: 'text-bg-secondary'}
const LAUNCH_KINDS = {JAR: 'Executable archive', MAIN_CLASS: 'Main class', UNKNOWN: 'Unknown'}

// Anything that is not a start-up check report renders nothing rather than a misleading card.
const valid = computed(() => typeof props.report?.applicable === 'boolean' && Array.isArray(props.report?.findings))
const signals = computed(() => props.report?.signals ?? null)
const findingsSummary = computed(() => {
  if (!props.report?.applicable) return null
  const count = props.report.findings.length
  if (count === 0) return 'No findings'
  return `${formatNumber(count)} ${count === 1 ? 'finding' : 'findings'}`
})

function yesNo(value) {
  if (value == null) return 'Unknown'
  return value ? 'Yes' : 'No'
}
</script>

<template>
  <div v-if="valid" class="card startup-check">
    <div class="card-header d-flex flex-wrap justify-content-between align-items-center gap-2">
      <h3><i class="bi bi-speedometer2 me-2 text-success" aria-hidden="true"></i>Start-up check</h3>
      <span v-if="findingsSummary" class="text-muted small">{{ findingsSummary }}</span>
    </div>
    <div class="card-body">
      <p v-if="!report.applicable" class="text-muted small mb-0">{{ report.notApplicableReason }}</p>
      <template v-else>
        <dl v-if="signals" class="startup-signals mb-0">
          <div class="startup-signal">
            <dt class="text-muted small">JDK</dt>
            <dd class="fw-semibold mb-0">
              {{ signals.jdkFeatureVersion }}
              <span class="text-muted fw-normal">({{ signals.javaVendor || 'unknown vendor' }})</span>
            </dd>
          </div>
          <div class="startup-signal">
            <dt class="text-muted small">Launch form</dt>
            <dd class="fw-semibold mb-0">{{ LAUNCH_KINDS[signals.launchKind] || signals.launchKind }}</dd>
          </div>
          <div class="startup-signal">
            <dt class="text-muted small">Nested-JAR class loader</dt>
            <dd class="fw-semibold mb-0">{{ yesNo(signals.nestedJarClassLoader) }}</dd>
          </div>
          <div class="startup-signal">
            <dt class="text-muted small">AOT cache or CDS archive</dt>
            <dd class="fw-semibold mb-0">
              {{ signals.aotCacheRequested ? 'Requested' : 'Not requested' }}
              <span class="text-muted fw-normal"
                >· {{ signals.sharedArchiveMapped ? 'sharing active' : 'no sharing' }}</span
              >
            </dd>
          </div>
          <div class="startup-signal">
            <dt class="text-muted small">BootUI Java agent</dt>
            <dd class="fw-semibold mb-0">{{ signals.bootUiAgentAttached ? 'Attached' : 'Not attached' }}</dd>
          </div>
          <div class="startup-signal">
            <dt class="text-muted small">Processors</dt>
            <dd class="fw-semibold font-monospace mb-0">{{ signals.availableProcessors }}</dd>
          </div>
          <div class="startup-signal">
            <dt class="text-muted small">Time to ready</dt>
            <dd class="fw-semibold font-monospace mb-0">
              {{ signals.startupDurationMs == null ? 'Unknown' : `${formatNumber(signals.startupDurationMs)} ms` }}
            </dd>
          </div>
        </dl>
        <p v-if="!report.findings.length" class="text-muted small mb-0 mt-3">No start-up findings.</p>
        <ul v-else class="startup-findings list-unstyled mb-0 mt-3">
          <li v-for="finding in report.findings" :key="finding.id" class="startup-finding">
            <div class="d-flex flex-wrap align-items-center gap-2 mb-1">
              <span :class="['badge', SEVERITY_CLASSES[finding.severity] || 'text-bg-secondary']">
                {{ finding.severity }}
              </span>
              <span class="fw-semibold">{{ finding.title }}</span>
              <code class="text-muted bootui-break-anywhere">{{ finding.id }}</code>
            </div>
            <p class="text-muted small mb-1 startup-prose">{{ finding.evidence }}</p>
            <p class="small mb-1 startup-prose">{{ finding.suggestion }}</p>
            <p class="text-muted small mb-0 startup-prose">
              <span class="fw-semibold">Verify:</span> {{ finding.verification }}
            </p>
          </li>
        </ul>
      </template>
    </div>
  </div>
</template>

<style scoped>
.startup-signals {
  display: grid;
  gap: 0.6rem;
  grid-template-columns: repeat(auto-fit, minmax(14rem, 1fr));
}

.startup-signal {
  background: var(--bootui-surface-alt);
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-md);
  font-variant-numeric: tabular-nums;
  padding: 0.55rem 0.8rem;
}

.startup-signal dt {
  font-weight: 500;
  margin-bottom: 0.1rem;
}

.startup-findings {
  border: 1px solid var(--bootui-border);
  border-radius: var(--bootui-radius-md);
  overflow: hidden;
}

.startup-finding {
  padding: 0.75rem 0.95rem;
}

.startup-finding + .startup-finding {
  border-top: 1px solid var(--bootui-border-subtle);
}

.startup-prose {
  max-width: 72ch;
}
</style>
