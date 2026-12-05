<script setup>
import {computed, nextTick, onBeforeUnmount, onMounted, ref, watch} from 'vue'
import {useHeaders} from '@theme/useHeaders'

const headers = useHeaders()
const sections = computed(() => {
  const items = headers.value[0]?.level === 1 ? headers.value[0].children : headers.value
  return items.filter((header) => header.level === 2)
})
const current = ref('')
let frame = 0

function updateCurrent() {
  frame = 0
  const headings = sections.value
    .map((section) => ({section, element: document.getElementById(section.slug)}))
    .filter(({element}) => element && element.getClientRects().length > 0)
  if (!headings.length) {
    current.value = ''
    return
  }
  const atBottom = window.scrollY + window.innerHeight >= document.documentElement.scrollHeight - 1
  const offset = (document.querySelector('.vp-navbar')?.getBoundingClientRect().height ?? 0) + 32
  const passed = headings.filter(({element}) => element.getBoundingClientRect().top <= offset)
  current.value = (atBottom ? headings[headings.length - 1] : (passed[passed.length - 1] ?? headings[0])).section.slug
}

function scheduleUpdate() {
  if (!frame) frame = window.requestAnimationFrame(updateCurrent)
}

watch(sections, () => nextTick(scheduleUpdate))

onMounted(() => {
  window.addEventListener('scroll', scheduleUpdate, {passive: true})
  window.addEventListener('resize', scheduleUpdate, {passive: true})
  scheduleUpdate()
})

onBeforeUnmount(() => {
  window.removeEventListener('scroll', scheduleUpdate)
  window.removeEventListener('resize', scheduleUpdate)
  window.cancelAnimationFrame(frame)
})
</script>

<template>
  <nav v-if="sections.length" class="bootui-page-toc" aria-label="On this page">
    <p>On this page</p>
    <ul>
      <li v-for="section in sections" :key="section.slug">
        <RouteLink :to="section.link" :aria-current="current === section.slug ? 'location' : undefined">
          {{ section.title }}
        </RouteLink>
      </li>
    </ul>
  </nav>
</template>

<style scoped>
.bootui-page-toc {
  display: none;
}

@media (min-width: 1440px) {
  .bootui-page-toc {
    position: fixed;
    top: calc(var(--navbar-height) + 2.5rem);
    right: max(2rem, calc((100vw - 90rem) / 2));
    display: block;
    width: 10rem;
    max-height: calc(100vh - var(--navbar-height) - 4rem);
    overflow-y: auto;
    overscroll-behavior: contain;
    font-size: 0.85rem;
    line-height: 1.5;
  }

  .bootui-page-toc p {
    margin: 0 0 0.6rem;
    color: var(--bootui-text);
    font-weight: 700;
  }

  .bootui-page-toc ul {
    margin: 0;
    padding: 0;
    list-style: none;
  }

  .bootui-page-toc a {
    display: block;
    padding: 0.3rem 0;
    color: var(--bootui-text-muted);
    text-decoration: none;
  }

  .bootui-page-toc a:hover,
  .bootui-page-toc a[aria-current='location'] {
    color: var(--bootui-green-dark);
    text-decoration: underline;
    text-underline-offset: 0.2em;
  }
}
</style>
