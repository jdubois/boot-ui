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
      Maven project: <code>{{ workspace.pom }}</code> · Checkout <code>{{ workspace.checkoutId }}</code>
      <template v-if="history && workspace.historyId">
        · History <code>{{ workspace.historyId }}</code></template
      >
    </summary>
    <p>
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
    <h3>Working with a Maven project?</h3>
    <p>
      If you only use Gradle, these panels don’t apply. For Maven, set the IDE working directory to the folder
      containing <code>pom.xml</code>. For a Spring Boot JAR launched from another folder, set
      <code>BOOTUI_MAVEN_ROOT</code> to the absolute Maven project directory before starting the app. In a container,
      mount the checkout and use its path inside the container.
    </p>
    <p class="mb-0">
      A packaged JAR alone has no checkout to inspect. For Quarkus, use JVM dev mode. You can still run
      <code>bootui maven doctor</code> from your Maven sources without starting the app.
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
