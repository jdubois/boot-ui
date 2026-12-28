<script setup>
defineProps({
  workspace: {type: Object, default: null},
  history: {type: Boolean, default: false}
})
</script>

<template>
  <p v-if="workspace?.notice" class="text-warning-emphasis small">{{ workspace.notice }}</p>
  <details v-if="workspace" class="workspace small text-muted mb-3">
    <summary>
      {{ workspace.tool === 'GRADLE' ? 'Gradle' : 'Maven' }} project:
      <code>{{ workspace.buildFile ?? workspace.pom }}</code> · Checkout <code>{{ workspace.checkoutId }}</code>
      <template v-if="history && workspace.historyId">
        · History <code>{{ workspace.historyId }}</code></template
      >
    </summary>
    <p v-if="workspace.tool === 'GRADLE'">
      This is the root build script or settings file. Run <code>bootui gradle doctor</code> in the intended checkout and
      compare checkout IDs. If they differ, set <code>BOOTUI_GRADLE_ROOT</code> to the absolute directory containing
      that file for both the app and the CLI, then restart the app.
    </p>
    <p v-else>
      The POM path is relative to the app’s working directory or the module you launched with <code>bootui run</code>,
      unless you selected a root explicitly. Run <code>bootui maven doctor</code> in the intended checkout to see the
      full POM path and compare checkout IDs. If they differ, set <code>BOOTUI_MAVEN_ROOT</code>
      to the absolute directory containing that POM for both the app and the CLI, then restart the app.
    </p>
    <p v-if="history">
      Compare both IDs with the output of <code>bootui maven observe</code>. Different history IDs for the same checkout
      mean different storage paths. Use the same absolute <code>BOOTUI_HOME</code> (default <code>~/.bootui</code>). In
      containers, the paths and the files must match. Run the CLI inside the container if possible.
    </p>
  </details>
  <section v-else class="card card-body workspace">
    <h3>{{ history ? 'Maven Dashboard requires a Maven checkout' : 'Choose a local build project' }}</h3>
    <p v-if="history">
      Set the IDE working directory to the folder containing <code>pom.xml</code> or set
      <code>BOOTUI_MAVEN_ROOT</code> to the absolute Maven project directory before starting the app.
    </p>
    <p v-else>
      Set the working directory to the project containing <code>pom.xml</code>, <code>build.gradle</code> or
      <code>settings.gradle</code> (including <code>.kts</code> variants). If both tools are present, set
      <code>BOOTUI_BUILD_TOOL</code> to <code>maven</code> or <code>gradle</code>. To select a different directory, set
      either <code>BOOTUI_MAVEN_ROOT</code> or <code>BOOTUI_GRADLE_ROOT</code> to its absolute path and restart the app.
    </p>
    <p class="mb-0">
      A packaged JAR alone has no checkout to inspect. In a container, mount the checkout and use its path inside the
      container. For Quarkus, use JVM dev mode.
      <template v-if="!history">
        You can also run <code>bootui maven doctor</code> or <code>bootui gradle doctor</code> from your project without
        starting the app.
      </template>
    </p>
  </section>
</template>

<style scoped>
.workspace {
  overflow-wrap: anywhere;
}
.workspace p {
  max-width: 76ch;
}
details p {
  margin: 0.5rem 0 0;
}
summary {
  width: fit-content;
  cursor: pointer;
}
summary:focus-visible {
  outline: 2px solid var(--bootui-blue);
  outline-offset: 2px;
}
</style>
