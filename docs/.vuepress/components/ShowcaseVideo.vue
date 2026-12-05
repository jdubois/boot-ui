<script setup>
import {onBeforeUnmount, onMounted, ref} from 'vue'
import {withBase} from 'vuepress/client'

// The hero's "Watch the video" action links to this anchor. The click is a user gesture, so the
// browser allows playback with sound once the player is scrolled into view.
const ANCHOR = 'showcase-video'

const videoSrc = withBase('/videos/bootui-showcase.mp4')
const posterSrc = withBase('/videos/bootui-showcase-poster.jpg')
const captionsSrc = withBase('/videos/bootui-showcase.en.vtt')

const section = ref(null)
const player = ref(null)
const playbackError = ref('')

function watchVideo(event) {
  if (!(event.target instanceof Element)) return
  const link = event.target.closest(`a[href$="#${ANCHOR}"]`)
  if (!link || !section.value || !player.value) return
  event.preventDefault()
  const reduceMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches
  section.value.scrollIntoView({behavior: reduceMotion ? 'auto' : 'smooth', block: 'center'})
  player.value.focus({preventScroll: true})
  player.value.play().catch(() => {
    playbackError.value = 'The video could not start. Use the player controls to try again.'
  })
}

onMounted(() => document.addEventListener('click', watchVideo))
onBeforeUnmount(() => document.removeEventListener('click', watchVideo))
</script>

<template>
  <section :id="ANCHOR" ref="section" class="bootui-showcase-video" aria-labelledby="bootui-showcase-video-title">
    <div>
      <h2 id="bootui-showcase-video-title" class="bootui-showcase-video-title">See BootUI in under five minutes</h2>
      <p id="bootui-showcase-video-caption" class="bootui-showcase-video-caption">
        The Spring Boot sample app from start-up to fix: advisors, Live Activity, runtime panels, the Java agent's deep
        visibility into your code, and an AI agent verifying its change over MCP.
      </p>
    </div>
    <div class="bootui-showcase-video-frame">
      <video
        ref="player"
        class="bootui-showcase-video-player"
        controls
        playsinline
        preload="none"
        width="1920"
        height="1080"
        :poster="posterSrc"
        aria-describedby="bootui-showcase-video-caption"
        @play="playbackError = ''"
      >
        <source :src="videoSrc" type="video/mp4" />
        <track kind="captions" srclang="en" label="English" :src="captionsSrc" default />
        <a :href="videoSrc">Download the BootUI showcase video (MP4)</a>
      </video>
      <p v-if="playbackError" class="bootui-showcase-video-error" role="status">{{ playbackError }}</p>
    </div>
  </section>
</template>

<style scoped>
.bootui-showcase-video {
  display: grid;
  width: 100%;
  grid-template-columns: minmax(0, 0.7fr) minmax(0, 1.3fr);
  align-items: start;
  gap: 3.5rem;
  padding: 4.375rem 0;
  border-top: 1px solid var(--bootui-border);
  scroll-margin-top: calc(var(--navbar-height) + 1rem);
}

.bootui-showcase-video-title {
  margin: 0 0 0.875rem;
  padding: 0;
  border: 0;
  color: var(--bootui-text);
  font-size: 1.75rem;
  letter-spacing: -0.025em;
  line-height: 1.25;
}

.bootui-showcase-video-frame {
  overflow: hidden;
  border: 1px solid var(--bootui-border);
  border-radius: 0.5rem;
  background: var(--bootui-surface);
}

.bootui-showcase-video-player {
  display: block;
  width: 100%;
  height: auto;
  aspect-ratio: 16 / 9;
  background: #0a1120;
}

.bootui-showcase-video-caption {
  margin: 0;
  color: var(--bootui-text-muted);
  line-height: 1.7;
}

.bootui-showcase-video-error {
  margin: 0;
  padding: 0.75rem;
  color: var(--bootui-text);
  font-size: 0.875rem;
}

@media (max-width: 719px) {
  .bootui-showcase-video {
    grid-template-columns: 1fr;
    gap: 1.5rem;
    padding: 3rem 0;
  }
}
</style>
