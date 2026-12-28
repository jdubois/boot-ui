<script setup>
import {ApiError, getJson} from '../api.js'
import {computed, inject, nextTick, onMounted, ref, watch} from 'vue'
import {
  diagnosticActionError,
  getDiagnosticAcknowledgement,
  isConfigRemoveAcknowledgement
} from '../utils/diagnosticAcknowledgement.js'
import {panelProps, usePanelState} from '../utils/panelState.js'
import {canonicalizeName} from '../utils/relaxedNames.js'
import {useConfirm} from '../utils/useConfirm.js'
import {useServerPagedList} from '../utils/useServerPagedList.js'
import {useFlashMessage} from '../utils/useFlashMessage.js'
import FlashBanner from './components/FlashBanner.vue'
import ServerListFooter from './components/ServerListFooter.vue'
import PanelHeader from './components/PanelHeader.vue'
import PanelSkeleton from './components/PanelSkeleton.vue'

const MAX_PROPERTY_SUGGESTIONS = 200
const props = defineProps(panelProps)
const {readOnly, readOnlyReason} = usePanelState(props)
const {confirm} = useConfirm()

const panels = inject('panels', ref(null))
const platform = computed(() => panels.value?.platform || 'spring-boot')
const frameworkLabel = computed(() => ({quarkus: 'Quarkus', standalone: 'Java'})[platform.value] ?? 'Spring Boot')
const configKeyPlaceholder = computed(
  () => ({quarkus: 'quarkus.application.name', standalone: 'java.version'})[platform.value] ?? 'spring.application.name'
)

const filter = ref('')
const sourceFilter = ref('')
const showOnlyOverrides = ref(false)

const editingName = ref(null)
const editedValue = ref('')
const saving = ref(false)
const confirmingMutation = ref(false)
const newRow = ref(null)
const newRowName = ref('')
const newRowValue = ref('')
const newRowError = ref(null)
const newNameInput = ref(null)
const editInput = ref(null)
const {message: banner, flash, clear} = useFlashMessage(8000)

const {
  data,
  error,
  hasLoaded,
  items: visibleProperties,
  load,
  loadMore,
  loading,
  loadingMore,
  matchedCount,
  pageSize,
  scheduleReload,
  shownCount,
  totalCount
} = useServerPagedList(
  'api/config',
  'properties',
  () => {
    return {
      q: filter.value.trim(),
      source: sourceFilter.value,
      overridesOnly: showOnlyOverrides.value ? 'true' : ''
    }
  },
  {errorContext: 'Could not load configuration properties'}
)

const propertySuggestions = computed(() => data.value?.propertySuggestions || [])

const propertySuggestionQuery = computed(() => canonicalizeName((newRowName.value || '').trim()))

function propertySuggestionMatches(suggestion, query) {
  if (!query) return true
  return canonicalizeName(suggestion.name).includes(query)
}

const matchingPropertySuggestionCount = computed(
  () =>
    propertySuggestions.value.filter((suggestion) =>
      propertySuggestionMatches(suggestion, propertySuggestionQuery.value)
    ).length
)

const visiblePropertySuggestions = computed(() => {
  const query = propertySuggestionQuery.value
  if (!query) return propertySuggestions.value.slice(0, MAX_PROPERTY_SUGGESTIONS)
  const prefixMatches = []
  for (const suggestion of propertySuggestions.value) {
    const name = canonicalizeName(suggestion.name)
    if (name.startsWith(query)) {
      prefixMatches.push(suggestion)
    }
    if (prefixMatches.length >= MAX_PROPERTY_SUGGESTIONS) return prefixMatches
  }
  const containsMatches = []
  for (const suggestion of propertySuggestions.value) {
    const name = canonicalizeName(suggestion.name)
    if (!name.startsWith(query) && name.includes(query)) {
      containsMatches.push(suggestion)
    }
    if (prefixMatches.length + containsMatches.length >= MAX_PROPERTY_SUGGESTIONS) break
  }
  return [...prefixMatches, ...containsMatches].slice(0, MAX_PROPERTY_SUGGESTIONS)
})

const hiddenPropertySuggestionCount = computed(() =>
  Math.max(matchingPropertySuggestionCount.value - visiblePropertySuggestions.value.length, 0)
)

const suggestionByName = computed(() => {
  const byName = new Map()
  propertySuggestions.value.forEach((s) => byName.set(s.name, s))
  return byName
})

const selectedNewSuggestion = computed(() => suggestionByName.value.get((newRowName.value || '').trim()) || null)

const overrideCount = computed(() => data.value?.overrideCount || 0)

function startEdit(p) {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  newRow.value = null
  editingName.value = p.name
  editedValue.value = p.value == null ? '' : String(p.value)
  nextTick(() => {
    const input = Array.isArray(editInput.value) ? editInput.value[0] : editInput.value
    input?.focus()
  })
}

function cancelEdit() {
  editingName.value = null
  editedValue.value = ''
}

async function saveEdit(p) {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  await postOverride(p.name, editedValue.value, 'update')
}

function startCreate() {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  editingName.value = null
  newRow.value = {name: '', value: ''}
  newRowName.value = ''
  newRowValue.value = ''
  newRowError.value = null
  nextTick(() => newNameInput.value?.focus())
}

function cancelCreate() {
  newRow.value = null
  newRowError.value = null
}

function hasDefaultValue(suggestion) {
  return suggestion && suggestion.defaultValue !== null && suggestion.defaultValue !== undefined
}

function formatDefaultValue(value) {
  if (value === null || value === undefined) return ''
  if (typeof value === 'object') return JSON.stringify(value)
  return String(value)
}

function suggestionLabel(suggestion) {
  const parts = []
  if (hasDefaultValue(suggestion)) parts.push(`default: ${formatDefaultValue(suggestion.defaultValue)}`)
  if (suggestion.type) parts.push(suggestion.type)
  if (suggestion.description) parts.push(suggestion.description)
  return parts.join(' - ')
}

function useSelectedDefault() {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  if (hasDefaultValue(selectedNewSuggestion.value)) {
    newRowValue.value = formatDefaultValue(selectedNewSuggestion.value.defaultValue)
  }
}

function metadataFor(name) {
  return suggestionByName.value.get(name)
}

async function saveCreate() {
  if (readOnly.value) {
    showReadOnlyMessage()
    return
  }
  const name = (newRowName.value || '').trim()
  if (!name) {
    newRowError.value = 'Property name is required.'
    nextTick(() => newNameInput.value?.focus())
    return
  }
  if (!/^[A-Za-z0-9._\-[\]]+$/.test(name)) {
    newRowError.value = 'Use letters, digits, dots, dashes, underscores or brackets only.'
    return
  }
  await postOverride(name, newRowValue.value, 'create', () => {
    newRow.value = null
    newRowError.value = null
  })
}

async function postOverride(name, value, action, onSuccess) {
  if (readOnly.value || saving.value || confirmingMutation.value) {
    if (!readOnly.value) return
    showReadOnlyMessage()
    return
  }
  confirmingMutation.value = true
  let confirmed
  try {
    confirmed = await confirm({
      title: action === 'create' ? 'Create configuration override?' : 'Update configuration override?',
      message:
        'Write this property override to .bootui/application-bootui.properties. The running app may require a restart before the new value takes full effect.',
      resource: name,
      confirmLabel: action === 'create' ? 'Create override' : 'Update override'
    })
  } finally {
    confirmingMutation.value = false
  }
  if (!confirmed || readOnly.value) return
  saving.value = true
  try {
    const result = await getJson('api/config/overrides', {
      method: 'POST',
      headers: {'Content-Type': 'application/json'},
      body: JSON.stringify({name, value})
    })
    flash(`Override saved for ${name}. ${result.message || ''}`, 'success')
    editingName.value = null
    if (onSuccess) onSuccess()
    await load()
  } catch (e) {
    flash(diagnosticActionError(e, 'Could not save override'), 'danger')
  } finally {
    saving.value = false
  }
}

async function removeOverride(name) {
  if (readOnly.value || saving.value || confirmingMutation.value) {
    if (!readOnly.value) return
    showReadOnlyMessage()
    return
  }
  confirmingMutation.value = true
  let confirmed
  try {
    confirmed = await confirm({
      title: 'Remove override?',
      message: `Remove the override for "${name}" from .bootui/application-bootui.properties? The property falls back to its underlying value.`,
      resource: name,
      confirmLabel: 'Remove',
      danger: true
    })
  } finally {
    confirmingMutation.value = false
  }
  if (!confirmed || readOnly.value) return
  saving.value = true
  try {
    const result = await getDiagnosticAcknowledgement(
      `api/config/overrides/${encodeURIComponent(name)}`,
      {method: 'DELETE'},
      (value) => isConfigRemoveAcknowledgement(value, name)
    )
    flash(
      result.persisted
        ? `Override removed for ${name}.`
        : `Override removal was not persisted for ${name}. ${result.message}`,
      result.persisted ? 'success' : 'warning'
    )
    await load()
  } catch (e) {
    flash(diagnosticActionError(e, 'Could not remove override'), 'danger')
    if (!(e instanceof ApiError)) await load()
  } finally {
    saving.value = false
  }
}

function showReadOnlyMessage() {
  flash(readOnlyReason.value, 'warning')
}

onMounted(load)
watch([filter, sourceFilter, showOnlyOverrides], scheduleReload)
</script>

<template>
  <div>
    <PanelHeader
      icon="bi-sliders"
      title="Configuration"
      subtitle="Inspect every configuration property the running application can see."
      :error="error"
      @refresh="load"
    >
      <template #actions>
        <button :disabled="readOnly || !!newRow" class="btn btn-success" @click="startCreate">
          <i class="bi bi-plus-lg me-1"></i> Add override
        </button>
      </template>
    </PanelHeader>

    <div :class="readOnly ? 'alert-warning' : 'alert-info'" class="alert d-flex align-items-start mb-3">
      <i :class="readOnly ? 'bi-lock' : 'bi-pencil-square'" class="bi fs-4 me-3"></i>
      <div class="flex-grow-1 small">
        <template v-if="readOnly">
          <strong>Configuration overrides are read-only.</strong>
          {{ readOnlyReason }} Existing properties remain visible, but override edits are disabled.
        </template>
        <template v-else>
          <strong>Properties are editable.</strong>
          Click <span class="badge bg-primary"><i class="bi bi-pencil"></i> Edit</span>
          on any row to set a runtime override, or use
          <strong>Add override</strong> to add a new property. The new-property picker includes known
          {{ frameworkLabel }}
          configuration keys and their defaults. Overrides are persisted to
          <code>.bootui/application-bootui.properties</code> and take precedence over all other property sources.
          <span class="text-muted">
            Note: properties already bound to a <code>@ConfigurationProperties</code> bean keep their value until
            restart.
          </span>
        </template>
      </div>
    </div>

    <FlashBanner :message="banner" with-icon @dismiss="clear" />

    <div class="row g-2 mb-3">
      <div class="col-md-6">
        <div class="input-group">
          <span class="input-group-text"><i class="bi bi-search"></i></span>
          <input
            v-model="filter"
            aria-label="Filter configuration properties"
            class="form-control"
            placeholder="Filter by name or value…"
          />
        </div>
      </div>
      <div class="col-md-4">
        <select v-if="data" v-model="sourceFilter" aria-label="Filter by property source" class="form-select">
          <option value="">All property sources</option>
          <option v-for="s in data.sources" :key="s" :value="s">{{ s }}</option>
        </select>
      </div>
      <div class="col-md-2">
        <div class="form-check form-switch mt-2">
          <input id="onlyOverrides" v-model="showOnlyOverrides" class="form-check-input" type="checkbox" />
          <label class="form-check-label small" for="onlyOverrides"> Only overrides ({{ overrideCount }}) </label>
        </div>
      </div>
    </div>

    <p class="small text-muted">
      Active profiles:
      <span v-for="p in data?.activeProfiles || []" :key="p" class="badge bg-success me-1">{{ p }}</span>
      <span v-if="!data?.activeProfiles?.length">(none)</span>
    </p>

    <PanelSkeleton v-if="loading && !hasLoaded" :rows="8" />

    <div v-else class="table-responsive">
      <table class="table table-sm align-middle">
        <thead class="table-light">
          <tr>
            <th style="width: 30%">Property</th>
            <th style="width: 25%">Value</th>
            <th style="width: 20%">Default</th>
            <th style="width: 13%">Source</th>
            <th class="text-end" style="width: 12%">Actions</th>
          </tr>
        </thead>
        <tbody>
          <!-- New override row -->
          <tr v-if="newRow" class="table-warning">
            <td>
              <input
                ref="newNameInput"
                v-model="newRowName"
                aria-label="New configuration property name"
                :disabled="readOnly"
                class="form-control form-control-sm font-monospace"
                list="bootPropertySuggestions"
                :placeholder="configKeyPlaceholder"
                @keyup.enter="saveCreate"
                @keyup.esc="cancelCreate"
              />
              <datalist id="bootPropertySuggestions">
                <option
                  v-for="s in visiblePropertySuggestions"
                  :key="s.name"
                  :label="suggestionLabel(s)"
                  :value="s.name"
                ></option>
              </datalist>
              <div v-if="hiddenPropertySuggestionCount > 0" class="small text-muted mt-1">
                Showing the first {{ visiblePropertySuggestions.length }} matching suggestions. Keep typing to narrow
                large metadata catalogs.
              </div>
              <div v-if="selectedNewSuggestion" class="small text-muted mt-1">
                <div v-if="selectedNewSuggestion.description">{{ selectedNewSuggestion.description }}</div>
                <div>
                  <span v-if="selectedNewSuggestion.type"
                    >Type: <code>{{ selectedNewSuggestion.type }}</code></span
                  >
                  <span v-if="selectedNewSuggestion.type && hasDefaultValue(selectedNewSuggestion)" class="mx-1"
                    >·</span
                  >
                  <span v-if="hasDefaultValue(selectedNewSuggestion)">
                    Default: <code>{{ formatDefaultValue(selectedNewSuggestion.defaultValue) }}</code>
                  </span>
                </div>
              </div>
              <div v-if="newRowError" class="text-danger small mt-1">
                <i class="bi bi-exclamation-circle"></i> {{ newRowError }}
              </div>
            </td>
            <td>
              <div class="input-group input-group-sm">
                <input
                  v-model="newRowValue"
                  aria-label="New configuration property value"
                  :disabled="readOnly"
                  :placeholder="
                    hasDefaultValue(selectedNewSuggestion)
                      ? `default: ${formatDefaultValue(selectedNewSuggestion.defaultValue)}`
                      : 'new value'
                  "
                  class="form-control font-monospace"
                  @keyup.enter="saveCreate"
                  @keyup.esc="cancelCreate"
                />
                <button
                  v-if="hasDefaultValue(selectedNewSuggestion)"
                  :disabled="readOnly"
                  class="btn btn-outline-secondary"
                  type="button"
                  @click="useSelectedDefault"
                >
                  Use default
                </button>
              </div>
            </td>
            <td>
              <code v-if="hasDefaultValue(selectedNewSuggestion)" class="text-body">
                {{ formatDefaultValue(selectedNewSuggestion.defaultValue) }}
              </code>
              <span v-else class="text-muted">—</span>
            </td>
            <td><span class="badge bg-warning text-dark">new override</span></td>
            <td class="text-end">
              <button
                :disabled="saving || confirmingMutation || readOnly"
                class="btn btn-sm btn-success"
                @click="saveCreate"
              >
                <i class="bi bi-check-lg"></i> Save
              </button>
              <button :disabled="saving" class="btn btn-sm btn-outline-secondary ms-1" @click="cancelCreate">
                Cancel
              </button>
            </td>
          </tr>

          <!-- Existing rows -->
          <tr
            v-for="p in visibleProperties"
            :key="p.name + ':' + p.source"
            :class="{'table-warning': p.override, 'table-active': editingName === p.name}"
          >
            <td class="align-top pt-2">
              <code class="text-body">{{ p.name }}</code>
              <span v-if="p.override" class="badge bg-warning text-dark ms-2">override</span>
              <div v-if="p.description" class="small text-muted mt-1">{{ p.description }}</div>
            </td>
            <td>
              <template v-if="editingName === p.name">
                <input
                  ref="editInput"
                  v-model="editedValue"
                  :aria-label="`Edit value for ${p.name}`"
                  :disabled="readOnly"
                  class="form-control form-control-sm font-monospace"
                  @keyup.enter="saveEdit(p)"
                  @keyup.esc="cancelEdit"
                />
              </template>
              <template v-else>
                <code v-if="!p.masked" class="text-body">{{ p.value }}</code>
                <span v-else class="text-muted"><i class="bi bi-lock-fill"></i> masked</span>
              </template>
            </td>
            <td class="align-top pt-2">
              <code v-if="p.defaultValue !== null && p.defaultValue !== undefined" class="text-body">
                {{ formatDefaultValue(p.defaultValue) }}
              </code>
              <span v-else-if="metadataFor(p.name)?.type" class="text-muted small">
                {{ metadataFor(p.name).type }}
              </span>
              <span v-else class="text-muted">—</span>
            </td>
            <td class="align-top pt-2">
              <small class="text-muted">{{ p.source }}</small>
            </td>
            <td class="text-end align-top pt-1">
              <template v-if="editingName === p.name">
                <button
                  :disabled="saving || confirmingMutation || readOnly"
                  class="btn btn-sm btn-success"
                  @click="saveEdit(p)"
                >
                  <i class="bi bi-check-lg"></i> Save
                </button>
                <button :disabled="saving" class="btn btn-sm btn-outline-secondary ms-1" @click="cancelEdit">
                  Cancel
                </button>
              </template>
              <template v-else>
                <button
                  :disabled="saving || confirmingMutation || readOnly"
                  class="btn btn-sm btn-primary"
                  @click="startEdit(p)"
                >
                  <i class="bi bi-pencil"></i> Edit
                </button>
                <button
                  v-if="p.override"
                  :disabled="saving || confirmingMutation || readOnly"
                  class="btn btn-sm btn-outline-danger ms-1"
                  title="Remove override"
                  @click="removeOverride(p.name)"
                >
                  <i class="bi bi-trash"></i>
                </button>
              </template>
            </td>
          </tr>

          <tr v-if="!loading && matchedCount === 0 && !newRow">
            <td class="text-center text-muted py-4" colspan="5">No properties match your filters.</td>
          </tr>
        </tbody>
      </table>
    </div>
    <ServerListFooter
      v-if="!loading"
      :loading="loadingMore"
      :matched="matchedCount"
      :page-size="pageSize"
      :shown="shownCount"
      :total="totalCount"
      item-label="properties"
      @load-more="loadMore"
    />
  </div>
</template>

<style scoped>
code.text-body {
  word-break: break-all;
}

/* The edited row keeps a cool amber tint from the shared token: a warm cream
   surface is forbidden and would not survive the dark theme. */
.table-active input {
  background: var(--bootui-highlight-bg);
}
</style>
