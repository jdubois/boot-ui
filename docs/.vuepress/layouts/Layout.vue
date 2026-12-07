<script setup>
import ParentLayout from '@vuepress/theme-classic/layouts/Layout.vue'
import OnThisPage from '../components/OnThisPage.vue'
import SiteCopyright from '../components/SiteCopyright.vue'

function skipToContent(event) {
  const target = document.getElementById('main-content')
  if (!target) return
  event.preventDefault()
  target.focus({preventScroll: true})
  target.scrollIntoView({block: 'start', behavior: 'instant'})
}
</script>

<template>
  <a class="bootui-skip-link" href="#main-content" @click="skipToContent">Skip to main content</a>
  <ParentLayout>
    <template #page-top>
      <OnThisPage />
    </template>
    <template #page-content-top>
      <div id="main-content" class="bootui-skip-target" tabindex="-1"></div>
    </template>
    <template #page-bottom>
      <footer class="bootui-page-footer">
        <SiteCopyright />
      </footer>
    </template>
  </ParentLayout>
</template>
