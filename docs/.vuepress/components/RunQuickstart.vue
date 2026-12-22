<script setup>
import {onMounted, ref} from 'vue'
import {VPTabs} from '@vuepress/plugin-markdown-tab/client'

const ready = ref(false)
onMounted(() => (ready.value = true))

const paths = [{id: 'Install manually'}, {id: 'Prompt for your agent'}]
const installers = [
  {os: 'Linux or macOS', command: 'curl -fsSL https://www.julien-dubois.com/boot-ui/install.sh | sh'},
  {os: 'Windows PowerShell', command: 'irm https://www.julien-dubois.com/boot-ui/install.ps1 | iex'}
]
const prompt =
  'Read https://www.julien-dubois.com/boot-ui/llms.txt. Install or reuse the BootUI CLI for my OS, then run ' +
  '`bootui run` in this trusted project without editing it. Keep the default Java agent and local MCP server. ' +
  'Verify the console and report its URL, agent and MCP status, and how I can stop the app.'
</script>

<template>
  <div class="run-start" :class="{ready}">
    <p>
      Start in a trusted application directory. For Spring Boot 4.x, use Maven (<code>spring-boot:run</code>)
      or Gradle (<code>bootRun</code>). For Quarkus, use standalone Maven (<code>quarkus:dev</code>)
      or Gradle (<code>quarkusDev</code>).
      Gradle builds must be single-project. Use JDK 17+ or JDK 21+ for Quarkus 4.
      BootUI prefers your wrapper and uses the system build tool only if the wrapper is absent.
    </p>
    <p>
      Your build and app run with your permissions. For this launch only, BootUI requests Java instrumentation
      to trace application code (<code>--no-agent</code> to skip) and a local MCP server for coding tools
      (<code>--no-mcp</code> to keep it off). You can combine both flags.
    </p>
    <VPTabs :data="paths">
      <template #title0>{{ paths[0].id }}</template>
      <template #title1>{{ paths[1].id }}</template>
      <template #tab0>
        <p>Already have the CLI? Skip to the version check. These installers fetch the latest release.</p>
        <template v-for="installer in installers" :key="installer.os">
          <strong>{{ installer.os }}</strong>
          <div class="language-text"><pre><code>{{ installer.command }}</code></pre></div>
        </template>
        <p>Follow any PATH instructions, then check for launch support:</p>
        <div class="language-text"><pre><code>bootui --version
bootui run --help</code></pre></div>
        <p>If help lists both flags, start the app. Otherwise, use the Spring Boot starter or Quarkus extension.</p>
        <div class="language-text"><pre><code>bootui run</code></pre></div>
      </template>
      <template #tab1>
        <p>Paste this into your coding agent in the application directory. No BootUI skill or plugin is required.</p>
        <div class="language-text"><pre><code>{{ prompt }}</code></pre></div>
      </template>
    </VPTabs>
    <p>
      Open the console URL reported for this launch. Check the actual agent and MCP states in the terminal.
      Press <kbd>Ctrl+C</kbd> there to stop.
    </p>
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

.run-start :deep(.vp-tab-title + p) {
  margin-top: 0;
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
