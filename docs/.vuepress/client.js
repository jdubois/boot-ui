import {nextTick, onMounted, onUnmounted, watch} from 'vue'
import {defineClientConfig, onContentUpdated, useRoute} from 'vuepress/client'
import './styles/index.css'
import RuleIndex from './components/RuleIndex.vue'
import RunQuickstart from './components/RunQuickstart.vue'
import CookieConsent from './components/CookieConsent.vue'
import CookieSettings from './components/CookieSettings.vue'
import Layout from './layouts/Layout.vue'
import {trackPageView} from './analytics.js'

export default defineClientConfig({
  enhance({app}) {
    app.component('RuleIndex', RuleIndex)
    app.component('RunQuickstart', RunQuickstart)
    app.component('CookieSettings', CookieSettings)
  },
  layouts: {Layout},
  rootComponents: [CookieConsent],
  setup() {
    const route = useRoute()
    let scheduleSidebarSync = () => {}
    let cleanupSidebarSync = () => {}
    let refreshSidebarLinkToggles = () => {}
    let cleanupSidebarLinkToggles = () => {}
    let refreshCodeBlocks = () => {}
    let cleanupCodeBlocks = () => {}
    let cleanupProgressLabel = () => {}
    let cleanupSamePageHashNavigation = () => {}

    let resumeSidebarSync = () => {}

    const syncAfterDomUpdate = () => {
      void nextTick(() => {
        refreshSidebarLinkToggles()
        refreshCodeBlocks()
        resumeSidebarSync()
        scheduleSidebarSync()
      })
    }

    onMounted(() => {
      const sidebarSync = setupSidebarScrollSync()
      scheduleSidebarSync = sidebarSync.schedule
      cleanupSidebarSync = sidebarSync.cleanup
      resumeSidebarSync = sidebarSync.resume
      const sidebarLinkToggles = setupSidebarLinkToggles(() => scheduleSidebarSync())
      refreshSidebarLinkToggles = sidebarLinkToggles.refresh
      cleanupSidebarLinkToggles = sidebarLinkToggles.cleanup
      const codeBlocks = setupScrollableCodeBlocks()
      refreshCodeBlocks = codeBlocks.refresh
      cleanupCodeBlocks = codeBlocks.cleanup
      cleanupProgressLabel = setupReadingProgressLabel()
      cleanupSamePageHashNavigation = setupSamePageHashNavigation()
      refreshSidebarLinkToggles()
      refreshCodeBlocks()
      scheduleSidebarSync()
    })

    onContentUpdated(syncAfterDomUpdate)
    watch(
      () => route.fullPath,
      () => {
        syncAfterDomUpdate()
        // Client-side navigation replaces the page without a document load, so gtag.js never sees
        // it. The title is only correct once Vue has flushed, hence the nextTick.
        void nextTick(() => trackPageView(window.location.pathname))
      }
    )

    onUnmounted(() => {
      cleanupSidebarSync()
      cleanupSidebarLinkToggles()
      cleanupCodeBlocks()
      cleanupProgressLabel()
      cleanupSamePageHashNavigation()
    })
  }
})

function setupReadingProgressLabel() {
  const labelProgress = () => {
    const progress = document.querySelector('.vp-scroll-progress')
    if (progress && !progress.hasAttribute('aria-label')) progress.setAttribute('aria-label', 'Reading progress')
  }
  const observer = new MutationObserver(labelProgress)
  observer.observe(document.body, {childList: true, subtree: true})
  labelProgress()
  return () => observer.disconnect()
}

function setupScrollableCodeBlocks() {
  const blocks = new Set()
  let frame = 0

  const update = (block) => {
    if (!block.getClientRects().length) return
    const managed = block.dataset.bootuiScrollFocus === 'true'
    if (block.scrollWidth > block.clientWidth && !block.hasAttribute('tabindex')) {
      block.setAttribute('tabindex', '0')
      block.dataset.bootuiScrollFocus = 'true'
    } else if (block.scrollWidth <= block.clientWidth && managed) {
      block.removeAttribute('tabindex')
      delete block.dataset.bootuiScrollFocus
    }
  }

  const observer =
    'ResizeObserver' in window ? new ResizeObserver((entries) => entries.forEach(({target}) => update(target))) : null
  const refresh = () => {
    frame = 0
    const current = new Set(document.querySelectorAll('[vp-content] pre'))
    blocks.forEach((block) => {
      if (!current.has(block)) {
        observer?.unobserve(block)
        blocks.delete(block)
      }
    })
    current.forEach((block) => {
      if (!blocks.has(block)) {
        blocks.add(block)
        observer?.observe(block)
      }
      update(block)
    })
  }
  const schedule = () => {
    if (!frame) frame = window.requestAnimationFrame(refresh)
  }
  const onClick = (event) => {
    if (event.target instanceof Element && event.target.closest('.vp-tab-nav, .vp-code-tab-nav, summary')) schedule()
  }

  window.addEventListener('resize', schedule, {passive: true})
  document.addEventListener('click', onClick)
  return {
    refresh,
    cleanup() {
      observer?.disconnect()
      window.removeEventListener('resize', schedule)
      document.removeEventListener('click', onClick)
      window.cancelAnimationFrame(frame)
      blocks.forEach((block) => {
        if (block.dataset.bootuiScrollFocus === 'true') {
          block.removeAttribute('tabindex')
          delete block.dataset.bootuiScrollFocus
        }
      })
    }
  }
}

function setupSamePageHashNavigation() {
  let frame = 0
  const onHashChange = (event) => {
    const previous = new URL(event.oldURL)
    const destination = new URL(event.newURL)
    if (previous.pathname !== destination.pathname || previous.search !== destination.search || !destination.hash) {
      return
    }

    const target = document.getElementById(decodeHash(destination.hash))
    if (!target) {
      return
    }
    if (frame) {
      window.cancelAnimationFrame(frame)
    }
    frame = window.requestAnimationFrame(() => {
      frame = 0
      if (window.location.href === destination.href && target.isConnected) {
        target.scrollIntoView({block: 'start', behavior: 'instant'})
      }
    })
  }

  window.addEventListener('hashchange', onHashChange)
  return () => {
    window.removeEventListener('hashchange', onHashChange)
    if (frame) {
      window.cancelAnimationFrame(frame)
    }
  }
}

function setupSidebarLinkToggles(scheduleSidebarSync) {
  const onClick = (event) => {
    if (!isPlainLeftClick(event)) {
      return
    }

    if (!(event.target instanceof Element)) {
      return
    }

    const link = event.target.closest('.vp-sidebar .vp-sidebar-item.auto-link[href]')
    if (!link || !isCurrentSidebarLink(link)) {
      return
    }

    const children = getToggleChildren(link)
    if (!children) {
      return
    }

    event.preventDefault()
    toggleSidebarLinkChildren(link, children)
    scheduleSidebarSync()
  }

  document.addEventListener('click', onClick)

  return {
    refresh: refreshSidebarLinkToggles,
    cleanup() {
      document.removeEventListener('click', onClick)
    }
  }
}

function refreshSidebarLinkToggles() {
  document.querySelectorAll('.vp-sidebar .vp-sidebar-item.auto-link[href]').forEach((link) => {
    const children = getToggleChildren(link)
    link.classList.toggle('bootui-sidebar-link-toggle', Boolean(children))

    if (children) {
      syncSidebarLinkToggleState(link, children)
    } else {
      link.classList.remove('bootui-sidebar-link-toggle--collapsed')
      link.removeAttribute('aria-expanded')
    }
  })
}

function isPlainLeftClick(event) {
  return event.button === 0 && !event.altKey && !event.ctrlKey && !event.metaKey && !event.shiftKey
}

function isCurrentSidebarLink(link) {
  const url = toUrl(link)
  if (!url || normalizePathname(url.pathname) !== normalizePathname(window.location.pathname)) {
    return false
  }

  return !url.hash || link.classList.contains('bootui-sidebar-current')
}

function getToggleChildren(link) {
  const sibling = link.nextElementSibling
  return sibling?.classList.contains('vp-sidebar-children') ? sibling : null
}

function toggleSidebarLinkChildren(link, children) {
  children.hidden = !children.hidden
  syncSidebarLinkToggleState(link, children)
}

function syncSidebarLinkToggleState(link, children) {
  const expanded = !children.hidden
  link.classList.toggle('bootui-sidebar-link-toggle--collapsed', !expanded)
  link.setAttribute('aria-expanded', String(expanded))
}

function setupSidebarScrollSync() {
  let frame = 0
  // Reading the page moves the sidebar to follow the current section. Scrolling
  // the sidebar by hand is the opposite intent: the reader is looking somewhere
  // else in the menu. Without this flag every page scroll, including the one the
  // sidebar chains into when it hits its own end, would yank the menu back.
  let userControlled = false

  const claimForUser = (event) => {
    if (event.target instanceof Element && event.target.closest('.vp-sidebar')) {
      userControlled = true
    }
  }

  const resume = () => {
    userControlled = false
  }

  const schedule = () => {
    if (frame) {
      return
    }

    frame = window.requestAnimationFrame(() => {
      frame = 0
      syncSidebarToCurrentSection()
    })
  }

  const syncSidebarToCurrentSection = () => {
    const sidebar = document.querySelector('.vp-sidebar')
    if (!sidebar) {
      return
    }

    const target = findCurrentSidebarLink()
    updateCurrentSidebarHeading(sidebar, target)
    if (!target) {
      return
    }

    if (userControlled) {
      // Automatic tracking resumes once the reader has brought the current
      // section back into view themselves.
      if (!isElementSettled(sidebar, target)) {
        return
      }

      userControlled = false
    }

    keepElementVisible(sidebar, target)
  }

  const cleanup = () => {
    window.removeEventListener('scroll', schedule)
    window.removeEventListener('resize', schedule)
    document.removeEventListener('wheel', claimForUser, true)
    document.removeEventListener('touchmove', claimForUser, true)

    if (frame) {
      window.cancelAnimationFrame(frame)
    }
  }

  window.addEventListener('scroll', schedule, {passive: true})
  window.addEventListener('resize', schedule)
  document.addEventListener('wheel', claimForUser, {capture: true, passive: true})
  document.addEventListener('touchmove', claimForUser, {capture: true, passive: true})

  return {schedule, cleanup, resume}
}

function updateCurrentSidebarHeading(sidebar, target) {
  sidebar.querySelectorAll('.vp-sidebar-item.auto-link[href*="#"]').forEach((link) => {
    const current = link === target
    // VuePress derives its active class from the last clicked hash, which can be stale.
    link.classList.remove('active')
    link.classList.toggle('bootui-sidebar-current', current)
    if (current) {
      link.setAttribute('aria-current', 'location')
    } else {
      link.removeAttribute('aria-current')
    }
  })
}

function findCurrentSidebarLink() {
  const links = Array.from(document.querySelectorAll('.vp-sidebar .vp-sidebar-item.auto-link[href]')).filter(
    isElementVisible
  )
  const currentPath = normalizePathname(window.location.pathname)
  const pageLinks = []
  const headingLinks = []

  links.forEach((link) => {
    const url = toUrl(link)
    if (!url || normalizePathname(url.pathname) !== currentPath) {
      return
    }

    if (url.hash) {
      headingLinks.push({link, id: decodeHash(url.hash)})
    } else {
      pageLinks.push(link)
    }
  })

  const headingTargets = headingLinks
    .map(({link, id}) => ({link, element: document.getElementById(id)}))
    .filter(({element}) => element)
  const activeHeading = findActiveHeading(headingTargets)

  return activeHeading?.link ?? pageLinks[0] ?? headingTargets[0]?.link
}

function findActiveHeading(headingTargets) {
  const maxScroll = document.documentElement.scrollHeight - window.innerHeight
  if (maxScroll > 0 && window.scrollY >= maxScroll - 1) {
    return headingTargets.at(-1) ?? null
  }

  const topOffset = getScrollTopOffset()
  let activeHeading = null

  headingTargets.forEach((headingTarget) => {
    if (headingTarget.element.getBoundingClientRect().top <= topOffset) {
      activeHeading = headingTarget
    }
  })

  return activeHeading
}

function getScrollTopOffset() {
  const navbar = document.querySelector('.vp-navbar')
  return (navbar?.getBoundingClientRect().height ?? 0) + 32
}

const SIDEBAR_VISIBILITY_MARGIN = 56

function keepElementVisible(container, element) {
  const containerRect = container.getBoundingClientRect()
  const elementRect = element.getBoundingClientRect()
  const margin = SIDEBAR_VISIBILITY_MARGIN

  if (elementRect.top < containerRect.top + margin) {
    container.scrollTop += elementRect.top - containerRect.top - margin
  } else if (elementRect.bottom > containerRect.bottom - margin) {
    container.scrollTop += elementRect.bottom - containerRect.bottom + margin
  }
}

function isElementSettled(container, element) {
  const containerRect = container.getBoundingClientRect()
  const elementRect = element.getBoundingClientRect()
  const margin = SIDEBAR_VISIBILITY_MARGIN

  return elementRect.top >= containerRect.top + margin && elementRect.bottom <= containerRect.bottom - margin
}

function isElementVisible(element) {
  return element.getClientRects().length > 0
}

function toUrl(link) {
  const href = link.getAttribute('href')
  return href ? new URL(href, window.location.href) : null
}

function normalizePathname(pathname) {
  return pathname.endsWith('/') ? `${pathname}index.html` : pathname
}

function decodeHash(hash) {
  const fragment = hash.slice(1)
  try {
    return decodeURIComponent(fragment)
  } catch (error) {
    if (!(error instanceof URIError)) {
      throw error
    }
    return fragment
  }
}
