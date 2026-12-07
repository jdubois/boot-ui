<script setup>
import {onBeforeUnmount, onMounted, ref} from 'vue'
import {useData} from '@theme/useData'

defineEmits(['toggle'])

const {themeLocale} = useData()
const button = ref(null)
const expanded = ref(false)
let observer

onMounted(() => {
  const container = button.value.closest('.vp-theme-container')
  const syncState = () => {
    const isOpen = container.classList.contains('sidebar-open')
    if (expanded.value && !isOpen && container.querySelector('.vp-sidebar')?.contains(document.activeElement)) {
      button.value.focus({preventScroll: true})
    }
    expanded.value = isOpen
  }
  observer = new MutationObserver(syncState)
  observer.observe(container, {attributes: true, attributeFilter: ['class']})
  syncState()
})

onBeforeUnmount(() => observer?.disconnect())
</script>

<template>
  <button
    ref="button"
    class="vp-toggle-sidebar-button"
    type="button"
    :aria-label="themeLocale.toggleSidebar"
    :aria-expanded="expanded"
    @click="$emit('toggle')"
  >
    <span class="icon" aria-hidden="true"><span></span><span></span><span></span></span>
  </button>
</template>

<style scoped>
.vp-toggle-sidebar-button {
  position: absolute;
  inset-inline-start: 1rem;
  display: none;
  padding: 0.6rem;
  cursor: pointer;
}

.icon {
  display: flex;
  width: 1.25rem;
  height: 1.25rem;
  flex-direction: column;
  align-items: center;
  justify-content: center;
}

.icon span {
  width: 100%;
  height: 2px;
  border-radius: 999px;
  background: currentColor;
  transition:
    opacity 150ms ease,
    transform 150ms ease;
}

.icon span + span {
  margin-top: 4px;
}

[aria-expanded='true'] .icon span:first-child {
  transform: translateY(6px) rotate(45deg);
}

[aria-expanded='true'] .icon span:nth-child(2) {
  opacity: 0;
}

[aria-expanded='true'] .icon span:last-child {
  transform: translateY(-6px) rotate(-45deg);
}

@media (max-width: 1180px) {
  .vp-toggle-sidebar-button {
    display: block;
  }
}
</style>
