<script setup>
import {computed, onBeforeUnmount, onMounted, ref, watch} from 'vue'
import activityImage from '../../images/bootui-activity.webp'
import scorecardImage from '../../images/bootui-overview.webp'
import insightsImage from '../../images/bootui-runtime-insights.webp'
import sqlImage from '../../images/bootui-sql-trace.webp'
import quarkusImage from '../../images/bootui-quarkus.webp'

const slides = [
  {title: 'Live Activity', image: activityImage, alt: 'BootUI Live Activity screen'},
  {title: 'Scorecard', image: scorecardImage, alt: 'BootUI application scorecard'},
  {title: 'Runtime Insights', image: insightsImage, alt: 'BootUI Runtime Insights screen'},
  {title: 'SQL Trace', image: sqlImage, alt: 'BootUI SQL Trace screen'},
  {title: 'Quarkus advisor', image: quarkusImage, alt: 'BootUI Quarkus advisor screen'}
]

const carousel = ref(null)
const activeIndex = ref(0)
const playing = ref(false)
const hovering = ref(false)
const inView = ref(false)
const documentVisible = ref(true)
const announcement = ref('')
const shouldRotate = computed(() => playing.value && !hovering.value && inView.value && documentVisible.value)

let timer
let observer
let motionPreference
let playbackBeforePointer = null

function showSlide(index, announce = true) {
  activeIndex.value = (index + slides.length) % slides.length
  if (announce) {
    announcement.value = `${slides[activeIndex.value].title}, ${activeIndex.value + 1} of ${slides.length}`
  }
}

function stopForFocus() {
  playing.value = false
}

function rememberPlayback() {
  playbackBeforePointer = playing.value
}

function togglePlayback(event) {
  const previous = event.detail > 0 && playbackBeforePointer !== null ? playbackBeforePointer : playing.value
  playing.value = !previous
  playbackBeforePointer = null
}

function onPointerEnter(event) {
  if (event.pointerType === 'mouse') hovering.value = true
}

function onPointerLeave(event) {
  if (event.pointerType === 'mouse') hovering.value = false
}

function onVisibilityChange() {
  documentVisible.value = !document.hidden
}

function onMotionPreferenceChange(event) {
  if (event.matches) playing.value = false
}

watch(shouldRotate, (rotate) => {
  window.clearInterval(timer)
  if (rotate) timer = window.setInterval(() => showSlide(activeIndex.value + 1, false), 7000)
})

onMounted(() => {
  motionPreference = window.matchMedia('(prefers-reduced-motion: reduce)')
  playing.value = !motionPreference.matches
  motionPreference.addEventListener('change', onMotionPreferenceChange)
  onVisibilityChange()
  document.addEventListener('visibilitychange', onVisibilityChange)

  if ('IntersectionObserver' in window) {
    observer = new IntersectionObserver(([entry]) => {
      inView.value = entry.isIntersecting
    })
    observer.observe(carousel.value)
  } else {
    inView.value = true
  }
})

onBeforeUnmount(() => {
  window.clearInterval(timer)
  observer?.disconnect()
  motionPreference?.removeEventListener('change', onMotionPreferenceChange)
  document.removeEventListener('visibilitychange', onVisibilityChange)
})
</script>

<template>
  <div
    ref="carousel"
    class="bootui-slideshow"
    role="region"
    aria-roledescription="carousel"
    aria-label="BootUI screenshots"
    @focusin="stopForFocus"
    @pointerenter="onPointerEnter"
    @pointerleave="onPointerLeave"
  >
    <div
      v-for="(slide, index) in slides"
      :key="slide.title"
      :hidden="index !== activeIndex"
      role="group"
      aria-roledescription="slide"
      :aria-label="`${slide.title}, ${index + 1} of ${slides.length}`"
    >
      <img
        class="bootui-slideshow-image"
        :src="slide.image"
        :alt="slide.alt"
        width="1600"
        height="900"
        :loading="index === 0 ? 'eager' : 'lazy'"
        :fetchpriority="index === 0 ? 'high' : 'auto'"
        decoding="async"
      />
    </div>
    <div class="bootui-slideshow-bar">
      <div class="bootui-slideshow-meta">
        <div class="bootui-slideshow-label">
          <strong>{{ slides[activeIndex].title }}</strong>
          <span>{{ activeIndex + 1 }} / {{ slides.length }}</span>
        </div>
        <div class="bootui-slideshow-dots" aria-label="Choose a screenshot">
          <button
            v-for="(slide, index) in slides"
            :key="slide.title"
            type="button"
            class="bootui-slideshow-dot"
            :aria-label="`Show ${slide.title} screenshot`"
            :aria-pressed="index === activeIndex"
            @click="showSlide(index)"
          ></button>
        </div>
      </div>
      <div class="bootui-slideshow-actions">
        <button
          type="button"
          class="bootui-slideshow-toggle"
          :aria-label="playing ? 'Pause automatic slideshow' : 'Start automatic slideshow'"
          @pointerdown="rememberPlayback"
          @click="togglePlayback"
        >
          {{ playing ? 'Pause' : 'Play' }}
        </button>
        <button type="button" aria-label="Previous screenshot" @click="showSlide(activeIndex - 1)">
          <svg viewBox="0 0 16 16" aria-hidden="true"><path d="M10 3 5 8l5 5" /></svg>
        </button>
        <button type="button" aria-label="Next screenshot" @click="showSlide(activeIndex + 1)">
          <svg viewBox="0 0 16 16" aria-hidden="true"><path d="m6 3 5 5-5 5" /></svg>
        </button>
      </div>
    </div>
    <span class="bootui-visually-hidden" role="status" aria-live="polite">{{ announcement }}</span>
  </div>
</template>

<style scoped>
.bootui-slideshow {
  min-width: 0;
  padding: 0.875rem;
  border-radius: 0.75rem;
  background: var(--bootui-surface-alt);
}

.bootui-slideshow [hidden] {
  display: none;
}

.bootui-slideshow-image {
  display: block;
  width: 100%;
  height: auto;
  aspect-ratio: 16 / 9;
  border: 1px solid var(--bootui-border);
  border-radius: 0.5rem;
  box-shadow: var(--bootui-shadow-sm);
}

.bootui-slideshow-bar,
.bootui-slideshow-label,
.bootui-slideshow-actions,
.bootui-slideshow-dots {
  display: flex;
  align-items: center;
}

.bootui-slideshow-bar {
  justify-content: space-between;
  gap: 0.5rem;
  padding-top: 0.75rem;
}

.bootui-slideshow-meta {
  min-width: 0;
}

.bootui-slideshow-label {
  gap: 0.55rem;
  color: var(--bootui-text);
  font-size: 0.85rem;
}

.bootui-slideshow-label strong {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.bootui-slideshow-label span {
  color: var(--bootui-text-muted);
  font-size: 0.75rem;
  white-space: nowrap;
}

.bootui-slideshow-dots {
  margin: 0.2rem 0 -0.2rem -0.4rem;
}

.bootui-slideshow-dot {
  display: grid;
  width: 1.5rem;
  height: 1.5rem;
  place-items: center;
  padding: 0;
  border: 0;
  background: transparent;
  cursor: pointer;
}

.bootui-slideshow-dot::after {
  width: 0.4rem;
  height: 0.4rem;
  border-radius: 999px;
  background: var(--bootui-control-border);
  content: '';
}

.bootui-slideshow-dot[aria-pressed='true']::after {
  width: 0.85rem;
  background: var(--bootui-green-dark);
}

.bootui-slideshow-actions {
  flex: none;
  gap: 0.25rem;
}

.bootui-slideshow-actions button {
  display: grid;
  min-width: 2rem;
  height: 2rem;
  place-items: center;
  padding: 0 0.5rem;
  border: 1px solid var(--bootui-control-border);
  border-radius: 0.375rem;
  color: var(--bootui-text);
  background: var(--bootui-surface);
  cursor: pointer;
}

.bootui-slideshow-actions button:hover {
  background: var(--bootui-nav-hover-bg);
}

.bootui-slideshow-toggle {
  margin-right: 0.25rem;
  font: inherit;
  font-size: 0.75rem;
  font-weight: 650;
}

.bootui-slideshow-actions svg {
  width: 1rem;
  height: 1rem;
  fill: none;
  stroke: currentColor;
  stroke-linecap: round;
  stroke-linejoin: round;
  stroke-width: 1.7;
}
</style>
