import {computed, onBeforeUnmount, onMounted, ref, watch} from 'vue'

export function useHeroRotation(target, delay, advance, hovering = ref(false)) {
  const playing = ref(false)
  const reducedMotion = ref(true)
  const inView = ref(false)
  const documentVisible = ref(true)
  const shouldRotate = computed(() => playing.value && !hovering.value && inView.value && documentVisible.value)

  let observer
  let motionPreference

  function onVisibilityChange() {
    documentVisible.value = !document.hidden
  }

  function onMotionPreferenceChange(event) {
    reducedMotion.value = event.matches
    if (event.matches) playing.value = false
  }

  watch(shouldRotate, (rotate, _, onCleanup) => {
    if (!rotate) return
    const timer = window.setInterval(advance, delay)
    onCleanup(() => window.clearInterval(timer))
  })

  onMounted(() => {
    motionPreference = window.matchMedia('(prefers-reduced-motion: reduce)')
    reducedMotion.value = motionPreference.matches
    playing.value = !reducedMotion.value
    motionPreference.addEventListener('change', onMotionPreferenceChange)
    onVisibilityChange()
    document.addEventListener('visibilitychange', onVisibilityChange)

    if ('IntersectionObserver' in window) {
      observer = new IntersectionObserver(([entry]) => {
        inView.value = entry.isIntersecting
      })
      observer.observe(target.value)
    } else {
      inView.value = true
    }
  })

  onBeforeUnmount(() => {
    observer?.disconnect()
    motionPreference?.removeEventListener('change', onMotionPreferenceChange)
    document.removeEventListener('visibilitychange', onVisibilityChange)
  })

  return {playing, reducedMotion, shouldRotate}
}
