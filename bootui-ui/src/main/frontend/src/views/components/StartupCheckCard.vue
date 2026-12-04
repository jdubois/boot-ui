<script setup>
import {computed, onMounted, ref} from 'vue'
import {resolveBootUiApiUrl} from '../../utils/bootUiPath.js'
import {formatNumber} from '../../utils/format.js'

const SEVERITY_CLASSES = {MEDIUM: 'text-bg-warning', LOW: 'text-bg-info', INFO: 'text-bg-secondary'}
const LAUNCH_KINDS = {JAR: 'Executable archive', MAIN_CLASS: 'Main class', UNKNOWN: 'Unknown'}

const report = ref(null)

// Anything that is not a start-up check report renders nothing rather than a misleading card.
const valid = computed(() => typeof report.value?.applicable === 'boolean' && Array.isArray(report.value?.findings))
const signals = computed(() => report.value?.signals ?? null)

function yesNo(value) {
  if (value == null) return 'Unknown'
  return value ? 'Yes' : 'No'
}

onMounted(async () => {
  try {
    const res = await fetch(resolveBootUiApiUrl('api/jvm-tuning/startup-check'))
    if (res.ok) report.value = await res.json()
  } catch {
    report.value = null
  }
})
</script>

<template>
  <div v-if="valid" class="card mb-4 startup-check">
    <div class="card-header"><i class="bi bi-speedometer2 me-2"></i>Start-up check</div>
    <div class="card-body">
      <p v-if="!report.applicable" class="text-muted small mb-0">{{ report.notApplicableReason }}</p>
      <template v-else>
        <dl v-if="signals" class="row small mb-3">
          <dt class="col-sm-4">JDK</dt>
          <dd class="col-sm-8">{{ signals.jdkFeatureVersion }} ({{ signals.javaVendor || 'unknown vendor' }})</dd>
          <dt class="col-sm-4">Launch form</dt>
          <dd class="col-sm-8">{{ LAUNCH_KINDS[signals.launchKind] || signals.launchKind }}</dd>
          <dt class="col-sm-4">Nested-JAR class loader</dt>
          <dd class="col-sm-8">{{ yesNo(signals.nestedJarClassLoader) }}</dd>
          <dt class="col-sm-4">AOT cache or CDS archive</dt>
          <dd class="col-sm-8">
            {{ signals.aotCacheRequested ? 'Requested' : 'Not requested' }} ·
            {{ signals.sharedArchiveMapped ? 'sharing active' : 'no sharing' }}
          </dd>
          <dt class="col-sm-4">BootUI Java agent</dt>
          <dd class="col-sm-8">{{ signals.bootUiAgentAttached ? 'Attached' : 'Not attached' }}</dd>
          <dt class="col-sm-4">Processors</dt>
          <dd class="col-sm-8">{{ signals.availableProcessors }}</dd>
          <dt class="col-sm-4">Time to ready</dt>
          <dd class="col-sm-8">
            {{ signals.startupDurationMs == null ? 'Unknown' : `${formatNumber(signals.startupDurationMs)} ms` }}
          </dd>
        </dl>
        <p v-if="!report.findings.length" class="text-muted small mb-0">No start-up findings.</p>
        <ul v-else class="list-unstyled mb-0">
          <li v-for="finding in report.findings" :key="finding.id" class="border rounded p-2 mb-2 small">
            <div class="d-flex flex-wrap align-items-center gap-2 mb-1">
              <span :class="['badge', SEVERITY_CLASSES[finding.severity] || 'text-bg-secondary']">
                {{ finding.severity }}
              </span>
              <span class="fw-semibold">{{ finding.title }}</span>
              <code class="text-muted">{{ finding.id }}</code>
            </div>
            <div class="text-muted">{{ finding.evidence }}</div>
            <div>{{ finding.suggestion }}</div>
            <div class="text-muted"><span class="fw-semibold">Verify:</span> {{ finding.verification }}</div>
          </li>
        </ul>
      </template>
    </div>
  </div>
</template>
