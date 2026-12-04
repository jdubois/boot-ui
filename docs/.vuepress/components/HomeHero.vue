<script setup>
import {computed} from 'vue'
import {usePageFrontmatter} from 'vuepress/client'
import VPAutoLink from '@theme/VPAutoLink.vue'
import HeroSlideshow from './HeroSlideshow.vue'

const frontmatter = usePageFrontmatter()
const actions = computed(() => frontmatter.value.actions ?? [])
</script>

<template>
  <header id="main-content" class="vp-hero bootui-skip-target" tabindex="-1">
    <div class="bootui-hero-copy">
      <h1 id="main-title">{{ frontmatter.heroText }}</h1>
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
