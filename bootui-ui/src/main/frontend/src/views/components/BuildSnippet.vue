<script setup>
import {ref, useId} from 'vue'
import {useCopyToClipboard} from '../../utils/useCopyToClipboard.js'

const props = defineProps({
  text: {type: String, required: true},
  label: {type: String, default: 'Suggested snippet'},
  ruleId: {type: String, default: null}
})
const id = useId()
const {copyToClipboard, copiedKey} = useCopyToClipboard()
const failed = ref(false)

async function copy() {
  failed.value = !(await copyToClipboard(props.text))
}
</script>

<template>
  <div class="mt-3">
    <div class="d-flex flex-wrap align-items-center gap-2 mb-2">
      <strong :id="id" class="small">{{ label }}</strong>
      <button
        type="button"
        class="btn btn-sm btn-outline-secondary ms-auto"
        :aria-label="ruleId ? `Copy snippet for ${ruleId}` : `Copy command: ${label}`"
        @click="copy"
      >
        <i class="bi bi-clipboard me-1" aria-hidden="true"></i>Copy
      </button>
      <span role="status" class="small">
        <template v-if="failed">Clipboard unavailable. Select the text below and copy it manually.</template>
        <template v-else-if="copiedKey === text">Copied</template>
      </span>
    </div>
    <pre :aria-labelledby="id" class="mb-0 p-3 rounded border"><code>{{ text }}</code></pre>
  </div>
</template>

<style scoped>
pre {
  background: var(--bootui-surface-alt);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
</style>
