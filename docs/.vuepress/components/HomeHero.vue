<script setup>
import {computed, ref, watch} from 'vue'
import {usePageFrontmatter} from 'vuepress/client'
import VPAutoLink from '@theme/VPAutoLink.vue'
import HeroSlideshow from './HeroSlideshow.vue'
import {useHeroRotation} from './useHeroRotation.js'

const frontmatter = usePageFrontmatter()
const actions = computed(() => frontmatter.value.actions ?? [])
const [firstVerb, ...rest] = frontmatter.value.heroText.split(' ')
const verbs = [firstVerb, 'Tune', 'Optimize', 'Observe', 'Audit', 'Fix', 'Pen test']
const verb = ref(null)
const index = ref(0)
const text = ref(firstVerb)
const phase = ref('')
const {playing, reducedMotion, shouldRotate} = useHeroRotation(verb, 2800, () => {
  index.value = (index.value + 1) % verbs.length
})

watch(reducedMotion, (reduce) => {
  playing.value = !reduce
  if (reduce) index.value = 0
})

watch([index, shouldRotate], ([current, active], [previous], onCleanup) => {
  const word = verbs[current]
  if (!active || current === previous) {
    text.value = word
    phase.value = ''
    return
  }

  phase.value = 'selecting'
  let length = 0
  function type() {
    text.value = word.slice(0, length)
    if (length === word.length) {
      phase.value = 'typed'
      return
    }
    phase.value = 'typing'
    length++
    timer = window.setTimeout(type, 365 / word.length)
  }
  let timer = window.setTimeout(type, 345)
  onCleanup(() => window.clearTimeout(timer))
})
</script>

<template>
  <header id="main-content" class="vp-hero bootui-skip-target" tabindex="-1">
    <div class="bootui-hero-copy">
      <h1 id="main-title" :aria-label="frontmatter.heroText">
        <span ref="verb" class="bootui-verb" aria-hidden="true">
          <span :class="phase">{{ text }}</span>
        </span>
        {{ rest.join(' ') }}
      </h1>
      <p class="vp-hero-description">{{ frontmatter.tagline }}</p>
      <div class="vp-hero-actions">
        <VPAutoLink
          v-for="action in actions"
          :key="action.text"
          class="vp-hero-action-button"
          :class="action.type"
          :config="action"
        />
      </div>
    </div>
    <HeroSlideshow />
  </header>
</template>

<style scoped>
.bootui-verb {
  display: block;
  height: 1lh;
  color: var(--bootui-green);
}

.bootui-verb > span {
  position: relative;
  display: inline-block;
  height: 100%;
  vertical-align: top;
  white-space: pre;
}

.bootui-verb .selecting::after,
.bootui-verb .typing::after,
.bootui-verb .typed::after {
  position: absolute;
  inset: 10% auto 10% 100%;
  width: 0.055em;
  background: currentColor;
  content: '';
}

.bootui-verb .selecting::after {
  inset: 5% 0;
  width: auto;
  background: color-mix(in srgb, currentColor 20%, transparent);
  border-inline-end: 0.055em solid currentColor;
  transform-origin: left;
  animation: select-word 280ms cubic-bezier(0.5, 0, 0.25, 1);
}

.bootui-verb .typed::after {
  animation: fade-caret 155ms 190ms forwards;
}

@keyframes select-word {
  from {
    transform: scaleX(0);
  }
}

@keyframes fade-caret {
  to {
    opacity: 0;
  }
}
</style>
