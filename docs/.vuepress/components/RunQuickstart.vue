<script setup>
import {onBeforeUnmount, onMounted, ref} from 'vue'
import {VPTabs} from '@vuepress/plugin-markdown-tab/client'

const ready = ref(false)
onMounted(() => (ready.value = true))

const paths = [{id: 'Coding agent'}, {id: 'Install manually'}]
const installers = [
  {os: 'Linux or macOS', command: 'curl -fsSL https://www.julien-dubois.com/boot-ui/install.sh | sh'},
  {os: 'Windows PowerShell', command: 'irm https://www.julien-dubois.com/boot-ui/install.ps1 | iex'}
]
const prompt = ref(null)
const copyStatus = ref('')
let resetStatus
onBeforeUnmount(() => clearTimeout(resetStatus))

async function copyPrompt() {
  clearTimeout(resetStatus)
  try {
    await navigator.clipboard.writeText(prompt.value.innerText)
    copyStatus.value = 'Copied! Paste into your coding agent.'
    resetStatus = setTimeout(() => (copyStatus.value = ''), 3000)
  } catch {
    copyStatus.value = 'Clipboard unavailable. Select the prompt above and copy it manually.'
  }
}
</script>

<template>
  <div class="run-start" :class="{ready}">
    <VPTabs :data="paths">
      <template #title0>{{ paths[0].id }}</template>
      <template #title1>{{ paths[1].id }}</template>
      <template #tab0>
        <p ref="prompt" class="run-prompt">
          Follow https://www.julien-dubois.com/boot-ui/llms.txt to reuse the BootUI CLI or install it if missing.
          Use <code>bootui run</code> to start this trusted app without editing project files.
          Report the verified console URL, Java agent and local MCP status, and how to stop the app.
        </p>
        <div class="run-actions">
          <button v-if="ready" type="button" @click="copyPrompt">
            <svg aria-hidden="true" viewBox="0 0 16 16" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.4">
              <rect x="5.5" y="5.5" width="9" height="9" rx="1.5" />
              <path d="M10.5 3.5V3A1.5 1.5 0 0 0 9 1.5H3A1.5 1.5 0 0 0 1.5 3v6A1.5 1.5 0 0 0 3 10.5h.5" />
            </svg>
            Copy prompt
          </button>
          <span role="status">{{ copyStatus || 'Paste into your coding agent with the project open.' }}</span>
        </div>
        <p>The CLI stays installed. BootUI runs in your app for this launch only.</p>
      </template>
      <template #tab1>
        <p>Already have the CLI? Skip to the version check.</p>
        <template v-for="installer in installers" :key="installer.os">
          <strong>{{ installer.os }}</strong>
          <div class="language-text"><pre><code>{{ installer.command }}</code></pre></div>
        </template>
        <p>Follow any PATH instructions. Check the CLI version in your trusted app directory:</p>
        <div class="language-text"><pre><code>bootui --version
bootui run --help</code></pre></div>
        <p>If help lists <code>--no-agent</code> and <code>--no-mcp</code>, start your app:</p>
        <div class="language-text"><pre><code>bootui run</code></pre></div>
        <p>
          Check the terminal for the console URL and Java agent and MCP status.
          Press <kbd>Ctrl+C</kbd> to stop.
        </p>
      </template>
    </VPTabs>
    <details>
      <summary>Requirements and launch options</summary>
      <p>
        Use JDK 17+ (21+ for Quarkus 4) and a
        <RouteLink to="/cli#run-from-source">supported Maven or Gradle project</RouteLink>.
        Your build and app run with your permissions. Only run projects you trust.
      </p>
      <p>
        On Spring Boot and Quarkus, BootUI requests the Java agent and a local MCP server for this launch.
        Skip either or both with <code>--no-agent</code> and <code>--no-mcp</code>.
      </p>
      <p>
        For a permanent install, add the <RouteLink to="/setup#add-the-starter-dependency">Spring Boot starter</RouteLink>
        or <RouteLink to="/setup/quarkus">Quarkus extension</RouteLink>.
      </p>
    </details>
  </div>
</template>

<style scoped>
/* Keep both sets of instructions readable until the tab controls work. */
.run-start:not(.ready) :deep(.vp-tabs-nav) {
  display: none;
}

.run-start:not(.ready) :deep(.vp-tab),
.run-start:not(.ready) :deep(.vp-tab-title) {
  display: block;
}

.run-start :deep(.vp-tabs) {
  margin: 0;
  border: 0;
  border-radius: 0;
  box-shadow: none;
  background: transparent;
}

.run-start :deep(.vp-tabs-nav) {
  gap: 1.25rem;
  padding: 0;
  background: transparent;
}

.run-start :deep(.vp-tab-nav) {
  min-height: 2.75rem;
  padding: 0.5rem 0.25rem;
  border-radius: 0;
  background: transparent;
}

.run-start :deep(.vp-tab-nav.active) {
  box-shadow: inset 0 -3px currentColor;
}

.run-start :deep(.vp-tab-nav:focus-visible) {
  outline-offset: -3px;
}

.run-start :deep(.vp-tab) {
  padding: 1.25rem 0 0;
  background: transparent;
}

.run-start :deep(.vp-tab-title + p) {
  margin: 0 0 1rem;
}

.run-start .run-prompt {
  padding: 1rem 1.25rem;
  border-radius: 0.75rem;
  background: var(--bootui-surface-alt);
  color: var(--bootui-text);
  line-height: 1.6;
  overflow-wrap: anywhere;
  user-select: all;
}

.run-prompt code {
  padding: 0;
  color: inherit;
  background: transparent;
  white-space: nowrap;
}

.run-actions {
  display: flex;
  align-items: center;
  gap: 0.75rem 1rem;
  flex-wrap: wrap;
  color: var(--bootui-text-muted);
  line-height: 1.5;
}

.run-actions button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 0.5rem;
  min-height: 2.75rem;
  padding: 0.5rem 1rem;
  border: 0;
  border-radius: 0.5rem;
  background: var(--bootui-btn-primary-bg);
  color: white;
  font: inherit;
  font-weight: 650;
  cursor: pointer;
  transition: background 150ms ease-out;
}

.run-actions button:hover {
  background: var(--bootui-btn-primary-bg-hover);
}

.run-start details {
  margin-top: 1rem;
}

.run-start summary {
  width: fit-content;
  padding-block: 0.75rem;
  color: var(--bootui-green-dark);
  font-weight: 600;
  cursor: pointer;
}

@media (max-width: 719px) {
  .run-actions button {
    width: 100%;
  }
}

.run-start .language-text {
  margin: 0.4rem 0 1rem;
}

.run-start .language-text pre code {
  width: 100%;
  padding: 1rem 3.5rem 1rem 1rem;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.run-start :deep(.vp-copy-code-button) {
  opacity: 1;
  --copy-code-c-text: var(--code-c-text);
}

.run-start :deep(.vp-copy-code-button:focus-visible) {
  outline: 3px solid var(--bootui-focus);
}
</style>
