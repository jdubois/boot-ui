<script setup>
import {computed} from 'vue'
import {usePageFrontmatter} from 'vuepress/client'
import release from '../../ci/release.json'
import insightsImage from '../../images/bootui-runtime-insights.webp'
import ShowcaseVideo from './ShowcaseVideo.vue'

const frontmatter = usePageFrontmatter()
const features = computed(() => frontmatter.value.features ?? [])
const showcaseVideo = computed(() => frontmatter.value.showcaseVideo === true)
// Pages checks Maven Central for the manifest version before deploying it.
const [major, minor] = release.version?.split('.').map(Number) ?? []
const runQuickstart = release.available && (major > 2 || (major === 2 && minor >= 9))
</script>

<template>
  <section v-if="runQuickstart" class="bootui-home-section bootui-home-start" aria-labelledby="run-from-source">
    <h2 id="run-from-source"><span>Try BootUI in your app</span></h2>
    <div vp-content>
      <p class="bootui-home-intro">
        <RouteLink to="/cli#run-from-source"><code>bootui run</code></RouteLink> starts your app with a local console
        without changing your build.
      </p>
      <RunQuickstart />
    </div>
  </section>

  <ShowcaseVideo v-if="showcaseVideo" />

  <section class="bootui-home-section" aria-labelledby="bootui-home-paths-title">
    <h2 id="bootui-home-paths-title">Start with what you need</h2>
    <p class="bootui-home-intro">From getting started to understanding the details of a running application.</p>
    <div class="bootui-home-paths">
      <div>
        <h3>Set up BootUI</h3>
        <p>Add BootUI to your application and open the console in development.</p>
        <RouteLink to="/setup">Read the setup guide <span aria-hidden="true">→</span></RouteLink>
      </div>
      <div>
        <h3>Explore your application</h3>
        <p>Inspect runtime health, configuration, connections, and application behavior.</p>
        <RouteLink to="/features">Explore features <span aria-hidden="true">→</span></RouteLink>
      </div>
      <div>
        <h3>Find practical guidance</h3>
        <p>Use advisors to investigate architecture, security, performance, and more.</p>
        <RouteLink to="/features/advisors">Browse advisors <span aria-hidden="true">→</span></RouteLink>
      </div>
    </div>
  </section>

  <section class="bootui-home-section bootui-home-runtime" aria-labelledby="bootui-home-runtime-title">
    <div>
      <h2 id="bootui-home-runtime-title">See what happens at runtime</h2>
      <p class="bootui-home-intro">
        Follow Live Activity and inspect Runtime Insights to make a running application easier to understand.
      </p>
      <RouteLink to="/features/live-activity">Explore diagnostics <span aria-hidden="true">→</span></RouteLink>
    </div>
    <div class="bootui-home-runtime-image">
      <img
        :src="insightsImage"
        alt="BootUI Runtime Insights screen"
        width="1600"
        height="900"
        loading="lazy"
        decoding="async"
      />
    </div>
  </section>

  <section v-if="features.length" class="bootui-home-section" aria-labelledby="bootui-home-features-title">
    <h2 id="bootui-home-features-title">Explore BootUI</h2>
    <div class="bootui-home-features">
      <component
        :is="feature.link ? 'RouteLink' : 'div'"
        v-for="feature in features"
        :key="feature.title"
        v-bind="feature.link ? {to: feature.link} : {}"
        class="bootui-home-feature"
      >
        <h3>{{ feature.title }}</h3>
        <p>{{ feature.details }}</p>
        <span v-if="feature.linkText" class="bootui-home-feature-link">
          {{ feature.linkText }} <span aria-hidden="true">→</span>
        </span>
      </component>
    </div>
  </section>
</template>

<style scoped>
.bootui-home-section {
  padding: 4.375rem 0;
  border-top: 1px solid var(--bootui-border);
}

.bootui-home-start {
  max-width: var(--content-width);
  margin-inline: auto;
  padding-block: 2rem;
}

.bootui-home-section h2 {
  margin: 0 0 0.875rem;
  padding: 0;
  border: 0;
  color: var(--bootui-text);
  font-size: 1.75rem;
  letter-spacing: -0.025em;
  line-height: 1.25;
}

/* VuePress positions the target box itself at the top, ignoring scroll-margin. */
#run-from-source {
  margin-top: calc(-1 * var(--navbar-height) - 2rem);
  padding-top: calc(var(--navbar-height) + 2rem);
  pointer-events: none;
}

.bootui-home-section h3 {
  margin: 0 0 0.6rem;
  color: var(--bootui-text);
  font-size: 1rem;
  line-height: 1.4;
}

.bootui-home-intro,
.bootui-home-paths p,
.bootui-home-feature p {
  color: var(--bootui-text-muted);
  line-height: 1.7;
}

.bootui-home-intro {
  max-width: 38rem;
  margin: 0 0 1.25rem;
}

.bootui-home-paths,
.bootui-home-features {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 2rem;
  margin-top: 2rem;
}

.bootui-home-paths > div,
.bootui-home-feature {
  min-width: 0;
  padding-top: 1.25rem;
  border-top: 1px solid var(--bootui-border-alt);
}

.bootui-home-paths p,
.bootui-home-feature p {
  margin: 0 0 1rem;
  font-size: 0.9rem;
}

.bootui-home-paths a,
.bootui-home-runtime a,
.bootui-home-feature-link {
  color: var(--bootui-green-dark);
  font-size: 0.875rem;
  font-weight: 650;
  text-decoration: none;
}

.bootui-home-paths a:hover,
.bootui-home-runtime a:hover,
.bootui-home-feature:hover .bootui-home-feature-link {
  text-decoration: underline;
  text-underline-offset: 0.2em;
}

.bootui-home-runtime {
  display: grid;
  grid-template-columns: minmax(0, 0.8fr) minmax(0, 1.2fr);
  align-items: center;
  gap: 3.5rem;
}

.bootui-home-runtime-image {
  padding: 0.75rem;
  border-radius: 0.75rem;
  background: var(--bootui-surface-alt);
}

.bootui-home-runtime-image img {
  display: block;
  width: 100%;
  height: auto;
  border: 1px solid var(--bootui-border);
  border-radius: 0.5rem;
}

.bootui-home-feature {
  display: block;
  color: inherit;
  text-decoration: none;
}

@media (max-width: 719px) {
  .bootui-home-section {
    padding: 3rem 0;
  }

  .bootui-home-paths,
  .bootui-home-features,
  .bootui-home-runtime {
    grid-template-columns: 1fr;
    gap: 1.5rem;
  }
}
</style>
