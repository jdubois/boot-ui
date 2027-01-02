import {flushPromises, mount} from '@vue/test-utils'
import {afterEach, describe, expect, it, vi} from 'vitest'
import {defineComponent, h, KeepAlive, ref} from 'vue'
import {createMemoryHistory, createRouter} from 'vue-router'
import {routes} from '../routes.js'
import {availableOnlyPanels, homeAgentGuide, homeGuide, homePanelDescriptions} from '../utils/homeGuide.js'
import Home from './Home.vue'

const panelRoutes = routes.filter((route) => route.name && route.meta?.group && !route.meta.uiOnly)
const completeManifest = (platform = 'spring-boot') => ({
  platform,
  panels: panelRoutes.map((route) => ({id: route.name, available: true, enabled: true, readOnly: false}))
})
const wrappers = []

async function mountHome({panels = ref(completeManifest()), keptAlive = false, realTransitions = false} = {}) {
  const router = createRouter({
    history: createMemoryHistory('/console/'),
    routes: routes.map((route) => (route.redirect ? route : {...route, component: {template: '<div />'}}))
  })
  await router.push('/home')
  const show = ref(true)
  const Host = defineComponent({
    setup() {
      return () => h(KeepAlive, null, {default: () => (show.value ? h(Home) : h('div', 'away'))})
    }
  })
  const wrapper = mount(keptAlive ? Host : Home, {
    attachTo: document.body,
    global: {plugins: [router], provide: {panels}, stubs: {Transition: !realTransitions}}
  })
  wrappers.push(wrapper)
  await flushPromises()
  return {wrapper, router, panels, show}
}

async function openTopic(wrapper, section, topic) {
  if (wrapper.find('[data-home-back="root"]').exists()) {
    await wrapper.get('[data-home-back="root"]').trigger('click')
  }
  await wrapper.get(`[data-home-choice="${section}"]`).trigger('click')
  await wrapper.get(`[data-home-choice="${topic}"]`).trigger('click')
}

afterEach(() => {
  wrappers.splice(0).forEach((wrapper) => wrapper.unmount())
  document.head.querySelector('meta[name="bootui-application-path"]')?.remove()
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('Home decision guides', () => {
  it('links to the application root from the Home header', async () => {
    const {wrapper} = await mountHome()
    expect(wrapper.get('.panel-header a[href="/"]').text()).toBe('Application homepage')
  })

  it('keeps the injected application root available inside a guide', async () => {
    document.head.insertAdjacentHTML('beforeend', '<meta content="/host/" name="bootui-application-path" />')
    const {wrapper} = await mountHome()
    await openTopic(wrapper, 'understand', 'data')
    expect(wrapper.get('.panel-header a[href="/host/"]').text()).toBe('Application homepage')
  })

  it('places the build guide immediately before the agent guide', async () => {
    const {wrapper} = await mountHome()
    expect(wrapper.findAll('.home-guide-choice')).toHaveLength(7)
    expect(wrapper.findAll('.home-guide-choice-title').map((item) => item.text())).toEqual([
      ...homeGuide.slice(0, -1).map((section) => section.title),
      'Improve its build',
      homeAgentGuide.title
    ])
    for (const choice of wrapper.findAll('.home-guide-choice')) {
      expect(choice.get('.home-guide-explanation').text().length).toBeGreaterThan(20)
      expect(document.getElementById(choice.attributes('aria-labelledby'))).toBeTruthy()
      expect(document.getElementById(choice.attributes('aria-describedby'))).toBeTruthy()
    }
    expect(wrapper.find('[data-home-panel]').exists()).toBe(false)
    expect(wrapper.find('.home-guide-path').exists()).toBe(false)
    expect(wrapper.find('[aria-label="Toggle auto-refresh"]').exists()).toBe(false)
    expect(wrapper.find('[aria-label="Refresh panel"]').exists()).toBe(false)
  })

  it('shows only available build links and follows changes to the selected tool', async () => {
    const panels = ref(null)
    const {wrapper} = await mountHome({panels})
    const fetch = vi.fn()
    vi.stubGlobal('fetch', fetch)
    await wrapper.get('[data-home-choice="build"]').trigger('click')
    expect(wrapper.text()).toContain('Waiting for application capabilities')
    panels.value = {panels: []}
    await flushPromises()
    expect(wrapper.text()).toContain('not reported')
    expect(wrapper.text()).toContain('bootui maven doctor')
    expect(wrapper.text()).toContain('bootui gradle doctor')
    expect(wrapper.find('[data-home-panel]').exists()).toBe(false)
    panels.value.panels = [
      {id: 'build', enabled: true, available: false, unavailableReason: 'Gradle project'},
      {id: 'build-advisor', enabled: false, available: true}
    ]
    await flushPromises()
    expect(wrapper.text()).toContain('bootui.panels.build-advisor.enabled=false')
    const docs = wrapper.get('.home-guide-documentation')
    expect(docs.attributes('href')).toBe('https://www.julien-dubois.com/boot-ui/setup/build-tools')
    docs.element.focus()
    Object.assign(panels.value.panels[1], {title: 'Gradle Build', enabled: true, readOnly: true})
    await flushPromises()
    expect(document.activeElement).toBe(wrapper.get('.home-guide-step-heading').element)
    expect(wrapper.find('.home-guide-documentation').exists()).toBe(false)
    expect(wrapper.get('[data-home-panel="build-advisor"] a').attributes('href')).toBe('/console/build-advisor')
    expect(wrapper.get('[data-home-panel="build-advisor"]').text()).toContain('Gradle Build')
    expect(wrapper.text()).not.toContain('Maven')
    expect(wrapper.find('[data-home-panel="build"]').exists()).toBe(false)
    expect(wrapper.find('[data-home-choice]').exists()).toBe(false)
    expect(wrapper.find('[data-home-back="topics"]').exists()).toBe(false)
    panels.value.panels[0].available = true
    panels.value.panels[1].title = 'Maven Build'
    await flushPromises()
    expect(wrapper.get('[data-home-panel="build-advisor"]').text()).toContain('Maven Build')
    expect(wrapper.get('[data-home-panel="build"] a').attributes('href')).toBe('/console/build')
    panels.value.panels[1].enabled = false
    await flushPromises()
    expect(wrapper.find('[data-home-panel="build-advisor"]').exists()).toBe(false)
    expect(wrapper.find('[data-home-panel="build"]').exists()).toBe(true)
    expect(wrapper.find('.home-guide-documentation').exists()).toBe(false)
    panels.value.panels[0].available = false
    await flushPromises()
    expect(wrapper.text()).toContain('Set up Maven or Gradle')
    expect(fetch).not.toHaveBeenCalled()
    await wrapper.get('[data-home-back="root"]').trigger('click')
    expect(wrapper.find('[data-home-choice="build"]').exists()).toBe(true)
    expect(wrapper.find('[data-home-choice="agents"]').exists()).toBe(true)
  })

  it('progressively reaches exactly the existing panel catalogue through explained custom-base links', async () => {
    const placements = homeGuide.flatMap((section) => section.panels ?? section.topics.flatMap((topic) => topic.panels))
    expect(new Set(placements)).toEqual(new Set(panelRoutes.map((route) => route.name)))
    expect([...availableOnlyPanels].every((name) => panelRoutes.some((route) => route.name === name))).toBe(true)
    expect(Object.keys(homePanelDescriptions).sort()).toEqual(panelRoutes.map((route) => route.name).sort())
    for (const [sectionId, topicId, expectedPanels] of [
      ['understand', 'data', ['postgresql', 'mysql', 'flyway', 'liquibase', 'hibernate', 'database-advisor']],
      ['behavior', 'database', ['postgresql', 'mysql', 'hibernate-statistics', 'transactions']],
      ['security', 'posture', ['tailscale-access']],
      ['tune', 'database', ['postgresql', 'mysql', 'hibernate', 'database-advisor']],
      ['understand', 'services', ['health', 'rest-client-trace', 'kafka', 'rabbitmq', 'jms', 'email', 'websockets']],
      ['behavior', 'messages', ['activity', 'kafka', 'rabbitmq', 'jms', 'email', 'websockets']]
    ]) {
      const topic = homeGuide
        .find((section) => section.id === sectionId)
        .topics.find((candidate) => candidate.id === topicId)
      expect(topic.panels).toEqual(expect.arrayContaining(expectedPanels))
    }
    const {wrapper} = await mountHome()
    const reached = []
    for (const section of homeGuide) {
      await wrapper.get(`[data-home-choice="${section.id}"]`).trigger('click')
      expect(wrapper.findAll('[data-home-choice]')).toHaveLength(section.topics?.length ?? 0)
      const direct = wrapper.findAll('[data-home-panel]').map((entry) => entry.attributes('data-home-panel'))
      expect(direct).toEqual(section.panels ?? [])
      reached.push(...direct)
      for (const topic of section.topics ?? []) {
        expect(new Set(topic.panels).size).toBe(topic.panels.length)
        expect(topic.panels.some((name) => !availableOnlyPanels.has(name))).toBe(true)
        await wrapper.get(`[data-home-choice="${topic.id}"]`).trigger('click')
        expect(wrapper.find('[data-home-choice]').exists()).toBe(false)
        expect(wrapper.get('.home-guide-step-heading').text()).toBe(topic.title)
        expect(wrapper.findAll('[data-home-panel]')).toHaveLength(topic.panels.length)
        for (const name of topic.panels) {
          const entry = wrapper.get(`[data-home-panel="${name}"]`)
          const route = panelRoutes.find((candidate) => candidate.name === name)
          expect(entry.get('a').attributes('href')).toBe(`/console${route.path}`)
          expect(entry.get('.home-guide-explanation').text().length).toBeGreaterThan(15)
          expect(entry.get('a .home-guide-arrow').exists()).toBe(true)
          reached.push(name)
        }
        await wrapper.get('[data-home-back="topics"]').trigger('click')
      }
      await wrapper.get('[data-home-back="root"]').trigger('click')
    }
    expect(reached).toEqual(placements)
  })

  it('does not fetch, scan, poll or mount destination panels while exploring', async () => {
    vi.useFakeTimers()
    const fetch = vi.fn(() => {
      throw new Error('Home must not collect panel evidence')
    })

    vi.stubGlobal('fetch', fetch)
    const {wrapper, router} = await mountHome()
    await openTopic(wrapper, 'understand', 'memory')
    await vi.advanceTimersByTimeAsync(60_000)
    expect(router.currentRoute.value.path).toBe('/home')
    expect(fetch).not.toHaveBeenCalled()
    await wrapper.get('[data-home-panel="jvm-tuning"] a').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/jvm-tuning')
    expect(fetch).not.toHaveBeenCalled()
  })

  it('returns to the initial choices from the header icon or title without collecting evidence', async () => {
    const fetch = vi.fn()
    vi.stubGlobal('fetch', fetch)
    const {wrapper} = await mountHome()
    await openTopic(wrapper, 'behavior', 'errors')
    await wrapper.get('.panel-header__title-action .bi-house').trigger('click')
    expect(wrapper.findAll('[data-home-choice]')).toHaveLength(7)
    expect(wrapper.find('.home-guide-path').exists()).toBe(false)
    expect(wrapper.find('[data-home-panel]').exists()).toBe(false)

    await wrapper.get('[data-home-choice="agents"]').trigger('click')
    await wrapper.get('.panel-header__title-action').trigger('click')
    expect(wrapper.findAll('[data-home-choice]')).toHaveLength(7)
    expect(fetch).not.toHaveBeenCalled()
  })

  it('updates late capabilities and keeps disabled, missing, read-only and agent destinations honest', async () => {
    const panels = ref(null)
    const {wrapper} = await mountHome({panels})
    await openTopic(wrapper, 'understand', 'wiring')
    expect(wrapper.find('a.home-guide-panel-link').exists()).toBe(false)
    expect(wrapper.get('[data-home-panel="config"]').text()).toContain('Checking availability')
    panels.value = completeManifest('quarkus')
    panels.value.panels = panels.value.panels.filter(
      (panel) => panel.id !== 'sql-trace' && panel.id !== 'mysql' && panel.id !== 'jms'
    )
    Object.assign(
      panels.value.panels.find((panel) => panel.id === 'config'),
      {enabled: false}
    )
    Object.assign(
      panels.value.panels.find((panel) => panel.id === 'code-paths'),
      {
        available: false,
        unavailableReason: 'Attach the Java agent to inspect code paths.'
      }
    )
    Object.assign(
      panels.value.panels.find((panel) => panel.id === 'memory'),
      {
        readOnly: true,
        readOnlyReason: 'Read-only by local policy.'
      }
    )
    await flushPromises()
    expect(wrapper.get('[data-home-panel="config"]').text()).toContain('bootui.panels.config.enabled=false')
    expect(wrapper.get('[data-home-panel="config"]').find('a').exists()).toBe(false)
    const disabled = wrapper.get('[data-home-panel="config"] [aria-disabled="true"]')
    expect(document.getElementById(disabled.attributes('aria-describedby')).textContent).toContain(
      'bootui.panels.config.enabled=false'
    )
    await openTopic(wrapper, 'review', 'design')
    expect(wrapper.get('[data-home-panel="spring"] .home-guide-choice-title').text()).toBe('Quarkus')
    await openTopic(wrapper, 'behavior', 'database')
    expect(wrapper.get('[data-home-panel="sql-trace"]').text()).toContain('not reported')
    expect(wrapper.get('[data-home-panel="sql-trace"]').find('a').exists()).toBe(false)
    expect(wrapper.find('[data-home-panel="mysql"]').exists()).toBe(false)
    await openTopic(wrapper, 'behavior', 'messages')
    expect(wrapper.find('[data-home-panel="jms"]').exists()).toBe(false)
    await openTopic(wrapper, 'behavior', 'code')
    expect(wrapper.get('[data-home-panel="code-paths"]').text()).toContain('Attach the Java agent')
    expect(wrapper.get('[data-home-panel="code-paths"]').find('a').exists()).toBe(false)
    await openTopic(wrapper, 'understand', 'memory')
    expect(wrapper.get('[data-home-panel="memory"]').text()).toContain('Read-only by local policy.')
    expect(wrapper.get('[data-home-panel="memory"] a').exists()).toBe(true)
    panels.value.panels.find((panel) => panel.id === 'memory').available = false
    await flushPromises()
    expect(wrapper.get('[data-home-panel="memory"]').find('a').exists()).toBe(false)
  })

  it('shows optional integration panels only when available while keeping disabled policy and focus honest', async () => {
    const panels = ref(null)
    const {wrapper} = await mountHome({panels})
    const databaseTopics = [
      ['understand', 'data'],
      ['behavior', 'database'],
      ['tune', 'database']
    ]
    for (const [section, topic] of databaseTopics) {
      await openTopic(wrapper, section, topic)
      expect(wrapper.get('[data-home-panel="database-connection-pools"]').text()).toContain('Checking availability')
      expect(wrapper.find('[data-home-panel="postgresql"]').exists()).toBe(false)
      expect(wrapper.find('[data-home-panel="mysql"]').exists()).toBe(false)
      expect(wrapper.find('[data-home-panel="oracle"]').exists()).toBe(false)
    }
    for (const [section, topic, corePanel] of [
      ['understand', 'services', 'health'],
      ['behavior', 'messages', 'activity']
    ]) {
      await openTopic(wrapper, section, topic)
      expect(wrapper.get(`[data-home-panel="${corePanel}"]`).text()).toContain('Checking availability')
      expect(wrapper.find('[data-home-panel="jms"]').exists()).toBe(false)
      expect(wrapper.find('[data-home-panel="kafka"]').exists()).toBe(false)
      expect(wrapper.find('[data-home-panel="rabbitmq"]').exists()).toBe(false)
    }

    const manifest = completeManifest()
    for (const unavailableId of ['mysql', 'oracle', 'jms', 'rabbitmq']) {
      Object.assign(
        manifest.panels.find((panel) => panel.id === unavailableId),
        {available: false, unavailableReason: `${unavailableId} is not configured.`}
      )
    }
    panels.value = manifest
    await flushPromises()

    for (const [section, topic] of [
      ['understand', 'services'],
      ['behavior', 'messages']
    ]) {
      await openTopic(wrapper, section, topic)
      expect(wrapper.get('[data-home-panel="kafka"] a').attributes('href')).toBe('/console/kafka')
      expect(wrapper.find('[data-home-panel="jms"]').exists()).toBe(false)
      expect(wrapper.find('[data-home-panel="rabbitmq"]').exists()).toBe(false)
    }

    for (const [section, topic] of databaseTopics) {
      await openTopic(wrapper, section, topic)
      expect(wrapper.get('[data-home-panel="postgresql"] a').attributes('href')).toBe('/console/postgresql')
      expect(wrapper.find('[data-home-panel="mysql"]').exists()).toBe(false)
      expect(wrapper.find('[data-home-panel="oracle"]').exists()).toBe(false)
    }

    panels.value.panels.find((panel) => panel.id === 'postgresql').enabled = false
    await flushPromises()
    expect(wrapper.get('[data-home-panel="postgresql"]').text()).toContain('bootui.panels.postgresql.enabled=false')
    expect(wrapper.get('[data-home-panel="postgresql"]').find('a').exists()).toBe(false)

    panels.value.panels.find((panel) => panel.id === 'postgresql').enabled = true
    await flushPromises()
    const postgresLink = wrapper.get('[data-home-panel="postgresql"] a')
    postgresLink.element.focus()
    expect(document.activeElement).toBe(postgresLink.element)

    panels.value.panels.find((panel) => panel.id === 'postgresql').available = false
    await flushPromises()
    expect(wrapper.find('[data-home-panel="postgresql"]').exists()).toBe(false)
    expect(document.activeElement).toBe(wrapper.get('.home-guide-step-heading').element)
  })

  it('hides not-applicable panels and omits empty topics when platform capabilities arrive', async () => {
    const panels = ref(null)
    const {wrapper} = await mountHome({panels})
    await openTopic(wrapper, 'review', 'deployment')
    expect(wrapper.get('.home-guide-step-heading').text()).toBe('Native images or checkpoint readiness')
    expect(wrapper.get('[data-home-panel="graalvm"]').text()).toContain('Checking availability')

    const quarkusManifest = completeManifest('quarkus')
    for (const id of ['graalvm', 'crac', 'conditions', 'startup']) {
      Object.assign(
        quarkusManifest.panels.find((panel) => panel.id === id),
        {
          available: false,
          unavailableReason: `Not applicable on Quarkus: ${id} targets Spring Boot.`
        }
      )
    }
    panels.value = quarkusManifest
    await flushPromises()

    // Selecting 'deployment' before manifest load steps back cleanly to 'Review its code' once 'deployment' becomes empty.
    expect(wrapper.get('.home-guide-step-heading').text()).toBe('Review its code')
    expect(wrapper.find('[data-home-choice="deployment"]').exists()).toBe(false)
    expect(wrapper.findAll('[data-home-choice]')).toHaveLength(6)

    await openTopic(wrapper, 'understand', 'wiring')
    expect(wrapper.find('[data-home-panel="conditions"]').exists()).toBe(false)
    expect(wrapper.get('[data-home-panel="beans"] a').exists()).toBe(true)

    await openTopic(wrapper, 'tune', 'startup')
    expect(wrapper.get('[data-home-panel="jvm-tuning"] a').exists()).toBe(true)
    expect(wrapper.find('[data-home-panel="startup"]').exists()).toBe(false)
    expect(wrapper.find('[data-home-panel="crac"]').exists()).toBe(false)
    expect(wrapper.find('[data-home-panel="graalvm"]').exists()).toBe(false)

    // Rescues focus to the section heading if a focused topic choice becomes empty and disappears.
    const springManifest = completeManifest('spring-boot')
    panels.value = springManifest
    await flushPromises()
    await wrapper.get('[data-home-back="root"]').trigger('click')
    await wrapper.get('[data-home-choice="review"]').trigger('click')
    const deploymentChoice = wrapper.get('[data-home-choice="deployment"]')
    deploymentChoice.element.focus()
    expect(document.activeElement).toBe(deploymentChoice.element)

    for (const id of ['graalvm', 'crac']) {
      Object.assign(
        panels.value.panels.find((panel) => panel.id === id),
        {available: false, unavailableReason: `Not applicable on Quarkus: ${id}.`}
      )
    }
    await flushPromises()
    expect(wrapper.find('[data-home-choice="deployment"]').exists()).toBe(false)
    expect(document.activeElement).toBe(wrapper.get('.home-guide-step-heading').element)
  })

  it('shows Oracle on the Welcome guide only when available in the running application', async () => {
    const panels = ref(null)
    const {wrapper} = await mountHome({panels})
    await openTopic(wrapper, 'behavior', 'database')
    expect(wrapper.find('[data-home-panel="oracle"]').exists()).toBe(false)

    const manifest = completeManifest()
    Object.assign(
      manifest.panels.find((panel) => panel.id === 'oracle'),
      {available: false, unavailableReason: 'No Oracle JDBC datasource is configured.'}
    )
    panels.value = manifest
    await flushPromises()
    for (const [section, topic] of [
      ['understand', 'data'],
      ['behavior', 'database'],
      ['tune', 'database']
    ]) {
      await openTopic(wrapper, section, topic)
      expect(wrapper.find('[data-home-panel="oracle"]').exists()).toBe(false)
    }

    panels.value.panels.find((panel) => panel.id === 'oracle').available = true
    await flushPromises()
    for (const [section, topic] of [
      ['understand', 'data'],
      ['behavior', 'database'],
      ['tune', 'database']
    ]) {
      await openTopic(wrapper, section, topic)
      expect(wrapper.get('[data-home-panel="oracle"] a').attributes('href')).toBe('/console/oracle')
    }
    expect(availableOnlyPanels.has('oracle')).toBe(true)
  })

  it('preserves the chosen level and focus through capability updates and cached return navigation', async () => {
    const {wrapper, show, panels} = await mountHome({keptAlive: true})
    await openTopic(wrapper, 'understand', 'memory')
    const link = wrapper.get('[data-home-panel="jvm-tuning"] a')
    link.element.focus()
    panels.value = completeManifest()
    await flushPromises()
    expect(document.activeElement).toBe(link.element)
    expect(wrapper.get('.home-guide-step-heading').text()).toBe('Memory and JVM')
    show.value = false
    await flushPromises()
    show.value = true
    await flushPromises()
    expect(wrapper.get('.home-guide-step-heading').text()).toBe('Memory and JVM')
    expect(wrapper.get('[data-home-panel="memory"] a').exists()).toBe(true)
  })

  it('moves focus to the current heading when policy revokes a focused destination', async () => {
    const {wrapper, panels} = await mountHome()
    await openTopic(wrapper, 'understand', 'wiring')
    const link = wrapper.get('[data-home-panel="config"] a')
    link.element.focus()
    panels.value.panels.find((panel) => panel.id === 'config').enabled = false
    await flushPromises()
    expect(wrapper.get('[data-home-panel="config"]').find('a').exists()).toBe(false)
    expect(document.activeElement).toBe(wrapper.get('.home-guide-step-heading').element)
    expect(wrapper.get('.home-guide-step-heading').text()).toBe('Configuration and wiring')
  })

  it('explains agent delegation and links existing skills, playbooks and policy-gated local setup', async () => {
    const fetch = vi.fn()
    vi.stubGlobal('fetch', fetch)
    const {wrapper, panels, router} = await mountHome()
    panels.value.panels.find((panel) => panel.id === 'mcp-server').enabled = false
    await wrapper.get('[data-home-choice="agents"]').trigger('click')
    expect(wrapper.text()).toContain('You decide what it may run or change')
    expect(wrapper.text()).toContain('Eight playbooks')
    expect(wrapper.find('a[target="_blank"]').exists()).toBe(false)
    expect(wrapper.get('[data-home-panel="mcp-server"]').find('a').exists()).toBe(false)
    expect(wrapper.get('[data-home-panel="cli"] a').attributes('href')).toBe('/console/cli')
    for (const resource of homeAgentGuide.resources) {
      await wrapper.get(`[data-home-choice="${resource.id}"]`).trigger('click')
      expect(wrapper.get('.home-guide-step-heading').text()).toBe(resource.title)
      expect(wrapper.get('.home-guide-resource').text()).toContain(
        resource.id === 'agent-skill' ? 'plain HTTP' : 'existing evidence'
      )
      const link = wrapper.get('a[target="_blank"]')
      expect(wrapper.findAll('a[target="_blank"]')).toHaveLength(1)
      expect(link.attributes('href')).toBe(resource.href)
      expect(link.attributes('rel')).toBe('noopener noreferrer')
      expect(link.attributes('aria-label')).toContain('opens in a new tab')
      expect(wrapper.get('.home-guide-resource').text()).toContain('Find the full documentation at:')
      if (resource.id === 'agent-skill') {
        expect(wrapper.findAll('.home-guide-resource pre code').map((code) => code.text())).toEqual([
          'npx skills add https://github.com/jdubois/boot-ui/tree/main/skills/bootui',
          'gh skill preview jdubois/boot-ui skills/bootui\ngh skill install jdubois/boot-ui skills/bootui'
        ])
      }
      expect(wrapper.find('[data-home-panel]').exists()).toBe(false)
      expect(router.currentRoute.value.path).toBe('/home')
      await wrapper.get('[data-home-back="topics"]').trigger('click')
      expect(wrapper.find('a[target="_blank"]').exists()).toBe(false)
    }
    expect(fetch).not.toHaveBeenCalled()
  })

  it('copies each complete command block only on request and confirms the selected block', async () => {
    const writeText = vi.fn().mockResolvedValue()
    vi.stubGlobal('navigator', {clipboard: {writeText}})
    const fetch = vi.fn()
    vi.stubGlobal('fetch', fetch)
    const {wrapper} = await mountHome()
    await openTopic(wrapper, 'agents', 'agent-skill')
    expect(writeText).not.toHaveBeenCalled()
    const commands = wrapper.findAll('.home-guide-command')
    expect(commands).toHaveLength(2)
    for (const command of commands) {
      await command.get('button[aria-label^="Copy commands:"]').trigger('click')
      await flushPromises()
      expect(writeText).toHaveBeenLastCalledWith(command.get('code').text())
      expect(command.get('[role="status"]').text()).toBe('Copied!')
      expect(command.find('.bi-check-lg').exists()).toBe(true)
      expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    }
    expect(writeText).toHaveBeenCalledTimes(2)
    expect(fetch).not.toHaveBeenCalled()
  })

  it('explains a denied copy without stale success feedback or removing selectable commands', async () => {
    const writeText = vi.fn().mockResolvedValueOnce().mockRejectedValueOnce(new Error('denied'))
    vi.stubGlobal('navigator', {clipboard: {writeText}})
    const {wrapper} = await mountHome()
    await openTopic(wrapper, 'agents', 'agent-skill')
    const command = wrapper.get('.home-guide-command')
    const button = command.get('button')
    await button.trigger('click')
    await flushPromises()
    expect(command.get('[role="status"]').text()).toBe('Copied!')
    await button.trigger('click')
    await flushPromises()
    expect(command.get('[role="status"]').text()).toBe('')
    expect(command.find('.bi-check-lg').exists()).toBe(false)
    expect(wrapper.get('[role="alert"]').text()).toContain('Select the commands and copy them manually')
    expect(command.get('pre').attributes('tabindex')).toBe('0')
    expect(command.get('code').text()).toBe('npx skills add https://github.com/jdubois/boot-ui/tree/main/skills/bootui')
  })

  it('clears copy feedback when leaving the step or deactivating Home', async () => {
    vi.stubGlobal('navigator', {clipboard: {writeText: vi.fn().mockRejectedValue(new Error('denied'))}})
    const {wrapper, show} = await mountHome({keptAlive: true})
    await openTopic(wrapper, 'agents', 'agent-skill')
    await wrapper.get('.home-guide-copy').trigger('click')
    await flushPromises()
    expect(wrapper.find('[role="alert"]').exists()).toBe(true)
    await wrapper.get('[data-home-back="topics"]').trigger('click')
    await wrapper.get('[data-home-choice="agent-skill"]').trigger('click')
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)

    await wrapper.get('.home-guide-copy').trigger('click')
    await flushPromises()
    expect(wrapper.find('[role="alert"]').exists()).toBe(true)
    show.value = false
    await flushPromises()
    show.value = true
    await flushPromises()
    expect(wrapper.get('.home-guide-step-heading').text()).toBe(
      homeAgentGuide.resources.find((resource) => resource.id === 'agent-skill').title
    )
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
  })

  it('makes transitioning views inert and restores keyboard focus after forward and back motion', async () => {
    vi.useFakeTimers()
    const {wrapper} = await mountHome({realTransitions: true})
    const firstStep = wrapper.get('.home-guide-step')
    await wrapper.get('[data-home-choice="understand"]').trigger('click')
    expect(firstStep.element.inert).toBe(true)
    await vi.advanceTimersByTimeAsync(600)
    expect(wrapper.get('.home-guide-step').element.inert).toBe(false)
    expect(document.activeElement).toBe(wrapper.get('.home-guide-step-heading').element)
    await wrapper.get('[data-home-choice="memory"]').trigger('click')
    await vi.advanceTimersByTimeAsync(600)
    expect(document.activeElement).toBe(wrapper.get('.home-guide-step-heading').element)
    expect(wrapper.get('.home-guide-step-heading').text()).toBe('Memory and JVM')
    await wrapper.get('[data-home-back="topics"]').trigger('click')
    await vi.advanceTimersByTimeAsync(600)
    expect(document.activeElement).toBe(wrapper.get('[data-home-choice="memory"]').element)
    await wrapper.get('[data-home-back="root"]').trigger('click')
    await vi.advanceTimersByTimeAsync(600)
    expect(document.activeElement).toBe(wrapper.get('[data-home-choice="understand"]').element)
    await wrapper.get('[data-home-choice="agents"]').trigger('click')
    await vi.advanceTimersByTimeAsync(600)
    await wrapper.get('[data-home-choice="agent-skill"]').trigger('click')
    await vi.advanceTimersByTimeAsync(600)
    expect(document.activeElement).toBe(wrapper.get('.home-guide-step-heading').element)
    await wrapper.get('[data-home-back="topics"]').trigger('click')
    await vi.advanceTimersByTimeAsync(600)
    expect(document.activeElement).toBe(wrapper.get('[data-home-choice="agent-skill"]').element)
  })
})
