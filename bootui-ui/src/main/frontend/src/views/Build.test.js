import {flushPromises, mount, RouterLinkStub} from '@vue/test-utils'
import {ref} from 'vue'
import {afterEach, describe, expect, it, vi} from 'vitest'
import Build from './Build.vue'
import BuildAdvisor from './BuildAdvisor.vue'

const panels = ['build', 'build-advisor'].map((id) => ({id, enabled: true, available: true, readOnly: false}))
const run = {
  id: 'latest',
  startedAt: 1735700000000,
  durationMs: 12000,
  goals: ['verify'],
  status: 'SUCCESS',
  mavenVersion: '3.9.9',
  javaVersion: '21',
  modules: [
    {name: 'app', startMs: 3000, durationMs: 9000, status: 'SUCCESS', dependencies: ['core']},
    {name: 'core', startMs: 0, durationMs: 3000, status: 'SUCCESS', dependencies: []}
  ],
  criticalPath: ['core', 'app'],
  executions: [
    {module: 'core', plugin: 'compiler', goal: 'compile', startMs: 0, durationMs: 3000, status: 'SUCCESS'},
    {module: 'app', plugin: 'surefire', goal: 'test', startMs: 4000, durationMs: 8000, status: 'SUCCESS'}
  ],
  downloads: [{artifact: 'app:core', durationMs: 259, bytes: 1024, status: 'SUCCESS'}],
  cache: [{module: 'app', status: 'MISS', reason: 'INPUT_CHANGED'}],
  tests: {run: 23, failed: 0, errors: 0, skipped: 3},
  limitations: []
}
let wrapper

async function open(view, responses, policy = panels) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => {
      const data = responses.shift()
      if (data instanceof Error) throw data
      return new Response(JSON.stringify(data))
    })
  )
  wrapper = mount(view, {
    props: {panel: policy[view === Build ? 0 : 1]},
    global: {provide: {panels: ref({panels: policy})}, stubs: {RouterLink: RouterLinkStub}}
  })
  await flushPromises()
}

afterEach(() => {
  wrapper.unmount()
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('Maven build history', () => {
  it.each([Build, BuildAdvisor])('explains missing checkout without attempting a request', async (view) => {
    await open(
      view,
      [],
      panels.map((panel) => ({...panel, available: false}))
    )
    expect(wrapper.text()).toContain('BOOTUI_MAVEN_ROOT')
    expect(wrapper.text()).toContain('working directory')
    if (view === BuildAdvisor) {
      expect(wrapper.text()).toContain('BOOTUI_GRADLE_ROOT')
      expect(wrapper.text()).toContain('BOOTUI_BUILD_TOOL')
    }
    expect(fetch).not.toHaveBeenCalled()
  })

  it('distinguishes a missing recording from inaccessible history and selects the project command', async () => {
    const workspace = {pom: '../../pom.xml', checkoutId: 'a39e9c75013e', historyId: '39fae931330e', command: 'mvn'}
    await open(Build, [
      {available: true, workspace, builds: []},
      {available: false, workspace, builds: [], message: 'Cannot read local Maven build history.'}
    ])
    expect(wrapper.get('summary').text()).toContain(workspace.historyId)
    expect(wrapper.text()).toContain('bootui maven observe -- mvn verify')
    expect(wrapper.text()).toContain('Plain Maven and IDE builds')
    await wrapper.get('[aria-label="Refresh panel"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('Cannot read local Maven build history.')
    expect(wrapper.text()).toContain('BOOTUI_HOME')
    expect(wrapper.text()).not.toContain('Record a build')
  })

  it('opens only the selected module in start order, keeping repeated goals and the build-wide time scale', async () => {
    const compile = {...run.executions[0], module: 'app', startMs: 3000, durationMs: 600}
    const retry = {...compile, durationMs: 0, status: 'SKIPPED'}
    const failed = {...run.executions[1], status: 'FAILED'}
    const build = {
      ...run,
      modules: [...run.modules, {name: 'parent', startMs: 0, durationMs: 0, status: 'SKIPPED', dependencies: []}],
      executions: [failed, run.executions[0], compile, retry]
    }
    await open(Build, [{available: true, builds: [build, {...run, id: 'older'}]}])
    const [core, app] = wrapper.findAll('.module-toggle')
    expect(app.text()).toContain('3 goals')
    expect(wrapper.get('.module-label').text()).toContain('No goals recorded')
    expect(wrapper.find('.goal-name').exists()).toBe(false)
    await app.trigger('click')
    expect(core.attributes('aria-expanded')).toBe('false')
    expect(app.attributes('aria-expanded')).toBe('true')
    const rows = wrapper.get(`[id="${app.attributes('aria-controls')}"]`).findAll('tr')
    expect(rows.map((row) => row.get('.goal-name').text())).toEqual([
      'compiler:compile',
      'compiler:compile',
      'surefire:test'
    ])
    expect(rows[0].get('.goal-bar').element.style.left).toBe('25%')
    expect(rows[0].get('.goal-bar').element.style.width).toBe('5%')
    expect(rows[1].text()).toContain('SKIPPED')
    expect(rows[1].find('.goal-bar').exists()).toBe(false)
    expect(rows[2].text()).toContain('FAILED')
    expect(rows[2].find('.goal-bar.is-failed').exists()).toBe(true)
    await wrapper.get('#build-tab-goals').trigger('click')
    expect(wrapper.get('.goal-name').text()).toBe('surefire:test')
    expect(wrapper.findAll('.goal-name')).toHaveLength(4)
    await wrapper.get('#build-tab-modules').trigger('click')
    expect(wrapper.findAll('.goal-name')).toHaveLength(3)
    await wrapper.get('#build-run').setValue('older')
    expect(wrapper.find('.goal-name').exists()).toBe(false)
    expect(fetch).toHaveBeenCalledTimes(1)
  })

  it('compares worker counts without treating a different thread limit as different work', async () => {
    const parallelism = {
      workerCapacity: 2,
      peakModules: 2,
      averageModules: 1.5,
      utilizationPercent: 75,
      underfilledMs: 6000,
      underfilledCount: 2,
      underfilledPeriods: [
        {startMs: 0, durationMs: 3000},
        {startMs: 9000, durationMs: 3000}
      ],
      guidance: 'Check the critical path.'
    }
    const current = {...run, requestedWorkers: 4, parallelism}
    const previous = {...run, id: 'one', startedAt: run.startedAt - 1000, durationMs: 15000, requestedWorkers: 1}
    await open(Build, [{available: true, builds: [current, previous, {...run, id: 'legacy'}]}])
    expect(wrapper.get('#build-run').text()).toContain('4 workers')
    expect(wrapper.get('#build-baseline').text()).toContain('1 worker')
    expect(wrapper.get('.comparison').text()).toContain('3 s faster')
    expect(wrapper.get('.comparison').text()).toContain('Requested workers: 1 → 4')
    const summary = wrapper.get('[aria-label="Reactor parallelism"]').text()
    expect(summary).toContain('75% of 2 available slots')
    expect(summary).toContain('2 peak, 1.5 average')
    expect(summary).toContain(parallelism.guidance)
    const bars = wrapper.findAll('.unused-capacity .track span')
    expect(bars.map(({element}) => element.style.left)).toEqual(['0%', '75%'])
    expect(bars[1].element.style.width).toBe('25%')
    await wrapper.get('#build-run').setValue('legacy')
    expect(wrapper.text()).toContain('Requested workers unknown')
    expect(wrapper.find('.unused-capacity').exists()).toBe(false)
    expect(wrapper.find('[aria-label="Reactor parallelism"]').exists()).toBe(false)
  })

  it('compares successful runs with the same goals and keeps actual evidence separate from missing measurements', async () => {
    const previous = {
      ...run,
      id: 'previous',
      startedAt: run.startedAt - 60000,
      durationMs: 15000,
      modules: [
        {...run.modules[1], durationMs: 4000},
        {...run.modules[0], startMs: 4000, durationMs: 11000}
      ],
      executions: [
        {...run.executions[0], durationMs: 4000},
        {...run.executions[1], durationMs: 10000}
      ],
      tests: null,
      cache: []
    }
    const failed = {
      ...run,
      id: 'bad',
      startedAt: run.startedAt - 30000,
      status: 'FAILED',
      executions: [{...run.executions[0], status: 'FAILED'}],
      limitations: ['Incomplete reactor.']
    }
    await open(Build, [{available: true, builds: [run, failed, previous]}])
    expect(wrapper.getComponent(RouterLinkStub).props('to')).toBe('/build-advisor')
    expect(wrapper.text()).toContain('3 s shorter than')
    expect(wrapper.get('.comparison').text()).toContain('20% less time')
    expect(wrapper.get('.comparison').text()).toContain('app / surefire:test')
    expect(wrapper.get('.comparison').text()).toContain('2 s faster')
    expect(wrapper.get('.comparison').text()).toContain('Tests unknown → 23')
    expect(wrapper.text()).toContain('core → app')
    expect(wrapper.get('tbody tr').text()).toContain('core')
    expect(wrapper.get('tbody tr').text()).toContain('1 s shorter')
    expect(wrapper.text()).toContain('23 run, 0 failed, 0 errors, 3 skipped')
    await wrapper.get('#build-tab-goals').trigger('click')
    expect(wrapper.get('tbody tr').text()).toContain('surefire:test')
    expect(wrapper.get('tbody tr .change').text()).toBe('2 s faster')
    await wrapper.get('#build-tab-downloads').trigger('click')
    expect(wrapper.text()).toContain('259 ms')
    await wrapper.get('#build-tab-cache').trigger('click')
    expect(wrapper.text()).toContain('INPUT_CHANGED')
    await wrapper.get('#build-run').setValue('previous')
    expect(wrapper.text()).toContain('Cache outcome unknown')
    expect(wrapper.text()).toContain('No test results recorded')
    expect(wrapper.text()).not.toContain('INPUT_CHANGED')
    expect(wrapper.find('.comparison').exists()).toBe(false)
    await wrapper.get('#build-baseline').setValue('latest')
    expect(wrapper.text()).toContain('3 s longer than')
    await wrapper.get('#build-run').setValue('bad')
    expect(wrapper.get('.text-danger-emphasis').text()).toContain('core / compiler:compile')
    expect(wrapper.text()).toContain('Incomplete reactor.')
    expect(wrapper.text()).not.toContain('faster')
    expect(fetch).toHaveBeenCalledTimes(1)
  })

  it('finds comparable pairs from a launch and only offers successful runs with matching goals and modules', async () => {
    const launch = {...run, id: 'launch', goals: ['spring-boot:run'], status: 'INTERRUPTED'}
    const previous = {...run, id: 'before', startedAt: run.startedAt - 3000, durationMs: 18000}
    const builds = [
      launch,
      run,
      {...previous, id: 'other', goals: ['clean', 'verify']},
      {...previous, id: 'partial', modules: [run.modules[0]]},
      {...previous, id: 'bad', status: 'FAILED'},
      previous,
      {...previous, id: 'first', startedAt: run.startedAt - 6000, durationMs: 9000}
    ]
    await open(Build, [{available: true, builds}])
    expect(wrapper.find('#build-baseline').exists()).toBe(false)
    expect(wrapper.text()).toContain('application uptime')
    await wrapper.get('#build-tab-cache').trigger('click')
    await wrapper.get('.comparison-shortcuts button').trigger('click')
    await flushPromises()
    expect(wrapper.get('#build-run').element.value).toBe('latest')
    expect(wrapper.get('#build-tab-modules').attributes('aria-selected')).toBe('true')
    expect(wrapper.findAll('#build-baseline option').map((option) => option.element.value)).toEqual([
      '',
      'before',
      'first'
    ])
    expect(wrapper.get('.comparison').text()).toContain('6 s faster')
    await wrapper.get('#build-baseline').setValue('first')
    expect(wrapper.get('.comparison').text()).toContain('3 s slower')
    await wrapper.get('#build-baseline').setValue('')
    expect(wrapper.find('.change').exists()).toBe(false)
    expect(wrapper.find('.comparison').exists()).toBe(false)
    expect(fetch).toHaveBeenCalledTimes(1)
  })

  it('separates changes in work from goal timings and ignores download-only truncation', async () => {
    const [compile, test] = run.executions
    const previous = {
      ...run,
      id: 'before',
      startedAt: run.startedAt - 3000,
      durationMs: 16000,
      cache: [{module: 'app', status: 'HIT'}],
      limitations: ['Only the first 250 dependency downloads are shown.'],
      executions: [
        {...test, durationMs: 5000},
        {...test, durationMs: 4000},
        {...compile, status: 'SKIPPED', durationMs: 0}
      ]
    }
    await open(Build, [{available: true, builds: [run, previous]}])
    const comparison = wrapper.get('.comparison').text()
    expect(comparison).toContain('4 s shorter')
    expect(comparison).toContain('compiler:compile: skipped → 1 run (3 s)')
    expect(comparison).toContain('surefire:test: 2 runs (9 s) → 1 run (8 s)')
    expect(comparison).toContain('app / cache: HIT → MISS')
    expect(comparison).not.toContain('faster')
    await wrapper.get('#build-tab-goals').trigger('click')
    expect(wrapper.findAll('tbody .change').map((cell) => cell.text())).toEqual(['—', '—'])
  })

  it('distinguishes an absent goal from a measured improvement during a cache trial', async () => {
    const warm = {...run, executions: [run.executions[1]]}
    const cold = {
      ...run,
      id: 'cold',
      startedAt: run.startedAt - 30000,
      executions: [run.executions[0], {...run.executions[1], durationMs: 8500}]
    }
    await open(Build, [{available: true, builds: [warm, cold]}])
    expect(wrapper.get('.comparison').text()).toContain('compiler:compile: 1 run (3 s) → not recorded')
    expect(wrapper.get('.comparison summary').text()).toContain('Largest change among matching goals')
    expect(wrapper.get('.comparison summary').text()).toContain('500 ms faster')
  })

  it('shows transfer costs and preserves complete timings when only ancillary evidence is limited', async () => {
    const cold = {
      ...run,
      id: 'cold',
      startedAt: run.startedAt - 30000,
      durationMs: 16000,
      downloads: [{...run.downloads[0], durationMs: 4000, status: 'FAILED'}],
      limitations: ['Some events could not be recorded; totals may be incomplete.']
    }
    await open(Build, [{available: true, builds: [run, cold]}])
    expect(wrapper.get('.comparison').text()).toContain('4 s shorter')
    expect(wrapper.get('.comparison').text()).toContain('Recorded downloads 1 (4 s, 1 failed) → 1 (259 ms)')
    expect(wrapper.get('.comparison').text()).toContain('may be incomplete')
  })

  it('counts failed attempts only within the recorded downloads for the selected run', async () => {
    const failure = {...run.downloads[0], status: 'FAILED', bytes: 0}
    const capped = {
      ...run,
      downloads: [failure, ...Array(249).fill(run.downloads[0])],
      limitations: ['Only the first 250 dependency downloads are shown.']
    }
    const failed = {...run, id: 'failed', status: 'FAILED'}
    await open(Build, [{available: true, builds: [capped, failed]}])
    await wrapper.get('#build-tab-downloads').trigger('click')
    const panel = wrapper.get('#build-panel-downloads')
    expect(panel.get('summary').text()).toBe('1 of the first 250 recorded download attempts failed.')
    expect(panel.get('tbody tr').text()).toContain('Unknown')
    expect(panel.text()).toContain('Cause unknown')
    expect(panel.text()).not.toContain('HTTP 429')
    await wrapper.get('#build-run').setValue('failed')
    expect(panel.find('details').exists()).toBe(false)
    expect(panel.text()).not.toContain('HTTP 429')
  })

  it('shows mirror and throttling evidence even when the rate-limited attempt is outside the detail rows', async () => {
    const missing = {...run.downloads[0], status: 'FAILED', mirrorObserved: false, failureReason: 'NOT_FOUND'}
    const success = {...run.downloads[0], mirrorObserved: true}
    const build = {
      ...run,
      downloads: [missing, ...Array(249).fill(success)],
      downloadSummary: {attempts: 251, failed: 2, mirrored: 249, rateLimited: 1},
      limitations: ['Only the first 250 dependency downloads are shown.']
    }
    await open(Build, [{available: true, builds: [build]}])
    await wrapper.get('#build-tab-downloads').trigger('click')
    const panel = wrapper.get('#build-panel-downloads')
    expect(panel.text()).toContain('Maven mirror observed on 249 of 251')
    expect(panel.get('summary').text()).toBe('2 of 251 recorded download attempts failed. Rate limited (HTTP 429): 1.')
    expect(panel.get('tbody tr').text()).toContain('Not reported')
    expect(panel.get('tbody tr').text()).toContain('Artifact not found')
    expect(panel.get('tbody').text()).not.toContain('HTTP 429')
  })

  it('points to startup output only for failed runs without session metadata', async () => {
    const early = {...run, status: 'FAILED', mavenVersion: null, downloads: [], modules: [], executions: []}
    await open(Build, [{available: true, builds: [early, {...run, id: 'warm', downloads: []}]}])
    await wrapper.get('#build-tab-downloads').trigger('click')
    const panel = wrapper.get('#build-panel-downloads')
    expect(panel.text()).toContain('startup output')
    expect(panel.text()).not.toContain('HTTP 429')
    await wrapper.get('#build-run').setValue('warm')
    expect(panel.text()).toBe('No downloads recorded.')
  })

  it('compares repeated goal totals only when the execution counts match', async () => {
    const test = run.executions[1]
    const current = {...run, executions: [test, {...test, durationMs: 500}]}
    const previous = {
      ...run,
      id: 'before',
      startedAt: run.startedAt - 3000,
      executions: [test, {...test, durationMs: 1500}]
    }
    await open(Build, [{available: true, builds: [current, previous]}])
    expect(wrapper.get('.comparison li').text()).toContain('9.5 s (2 runs)')
    expect(wrapper.get('.comparison li').text()).toContain('1 s faster')
    await wrapper.get('#build-tab-goals').trigger('click')
    expect(wrapper.findAll('tbody .change').map((cell) => cell.text())).toEqual(['—', '—'])
  })

  it.each([
    {goals: ['quarkus:dev']},
    {goals: []},
    {modules: [{...run.modules[0], name: '[redacted 1]'}]},
    {executions: [{...run.executions[0], plugin: 'spring-boot-maven-plugin', goal: 'run'}]},
    {executions: [{...run.executions[0], plugin: 'quarkus-maven-plugin', goal: 'dev'}]},
    {executions: [{...run.executions[0], status: 'FAILED'}]},
    {modules: [{...run.modules[0], status: 'FAILED'}]},
    {limitations: ['Only the first 256 modules are shown.']},
    {criticalPath: [], limitations: ['Some events could not be recorded; totals may be incomplete.']}
  ])('does not suggest comparing launches, incomplete builds or unidentified runs: %o', async (overrides) => {
    const selected = {...run, ...overrides}
    await open(Build, [{available: true, builds: [selected, {...selected, id: 'other', startedAt: run.startedAt - 1}]}])
    expect(wrapper.find('#build-baseline').exists()).toBe(false)
    expect(wrapper.text()).toContain('bootui maven observe -- ./mvnw verify')
  })

  it('hides premature cache warnings and replaces the pending message on auto-refresh', async () => {
    vi.useFakeTimers()
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible')
    const pending = {
      ...run,
      status: 'RUNNING',
      cache: [],
      limitations: ['No cache decisions were reported. Skipped work is not a cache hit.', 'Incomplete reactor.']
    }
    await open(Build, [
      {available: true, builds: [pending]},
      {available: true, builds: [run]}
    ])
    await wrapper.get('#build-tab-cache').trigger('click')
    const panel = wrapper.get('#build-panel-cache')
    expect(panel.text()).toContain('only when the build finishes')
    expect(wrapper.text()).not.toContain('No cache decisions were reported')
    expect(wrapper.text()).toContain('Incomplete reactor.')
    const refresh = wrapper.get('[aria-label="Toggle auto-refresh"]')
    await refresh.setValue(false)
    expect(panel.text()).toContain('Auto-refresh is off')
    await refresh.setValue(true)
    expect(panel.text()).not.toContain('Auto-refresh is off')
    await vi.advanceTimersByTimeAsync(10000)
    await flushPromises()
    expect(panel.text()).toContain('INPUT_CHANGED')
    expect(panel.text()).not.toContain('when the build finishes')
  })

  it('shows overlapping work through the last refresh and replaces elapsed times with final measurements', async () => {
    const active = {
      ...run,
      status: 'RUNNING',
      durationMs: 8000,
      modules: [
        {...run.modules[0], startMs: 2000, durationMs: 0, status: 'RUNNING', dependencies: []},
        {...run.modules[1], durationMs: 0, status: 'RUNNING'}
      ],
      executions: [run.executions[0], {...run.executions[1], durationMs: 0, status: 'RUNNING'}],
      criticalPath: []
    }
    await open(Build, [
      {available: true, builds: [active]},
      {available: true, builds: [{...active, durationMs: 10000}]},
      {available: true, builds: [run]}
    ])
    const widths = () => wrapper.findAll('.module-row .track span').map((bar) => bar.element.style.width)
    expect(widths()).toEqual(['100%', '75%'])
    await wrapper.findAll('.module-toggle')[1].trigger('click')
    expect(wrapper.get('.module-window').element.style.width).toBe('75%')
    expect(wrapper.get('.goal-bar').element.style.width).toBe('50%')
    expect(wrapper.get('.module-goals [data-label="Duration"]').text()).toBe('4 s')
    await wrapper.get('#build-tab-goals').trigger('click')
    expect(wrapper.get('.goal-name').text()).toBe('surefire:test')
    await wrapper.get('[aria-label="Refresh panel"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('.goal-bar').element.style.width).toBe('60%')
    expect(wrapper.get('tbody tr').text()).toContain('6 s')
    await wrapper.get('#build-tab-modules').trigger('click')
    expect(widths()).toEqual(['100%', '80%'])
    await wrapper.get('[aria-label="Refresh panel"]').trigger('click')
    await flushPromises()
    expect(widths()).toEqual(['25%', '75%'])
    expect(wrapper.get('.module-goals [data-label="Duration"]').text()).toBe('8 s')
    expect(wrapper.text()).not.toContain('elapsed time')
  })

  it('distinguishes pending cache results from interrupted and completed recordings', async () => {
    const active = {...run, status: 'RUNNING', cache: []}
    const stopped = {
      ...active,
      id: 'stopped',
      status: 'INTERRUPTED',
      modules: [{...run.modules[0], status: 'RUNNING', durationMs: 0}]
    }
    await open(Build, [
      {available: true, builds: [active, stopped]},
      {available: true, builds: [{...active, cache: run.cache}]},
      {available: true, builds: [run]}
    ])
    await wrapper.get('#build-tab-cache').trigger('click')
    const cache = () => wrapper.get('#build-panel-cache').text()
    expect(cache()).toContain('No cache results yet')
    expect(cache()).not.toContain('unknown')
    await wrapper.get('[aria-label="Toggle auto-refresh"]').setValue(false)
    expect(cache()).toContain('Refresh this panel')
    await wrapper.get('#build-run').setValue('stopped')
    expect(cache()).toContain('stopped before Maven wrote')
    expect(cache()).not.toContain('yet')
    await wrapper.get('#build-tab-modules').trigger('click')
    expect(wrapper.find('.module-row .track span').exists()).toBe(false)
    await wrapper.get('#build-tab-cache').trigger('click')
    await wrapper.get('[aria-label="Refresh panel"]').trigger('click')
    await flushPromises()
    expect(cache()).toContain('INPUT_CHANGED')
    expect(cache()).toContain('More cache results may appear')
    await wrapper.get('[aria-label="Refresh panel"]').trigger('click')
    await flushPromises()
    expect(cache()).toContain('Only reported cache outcomes')
    expect(cache()).not.toContain('may appear')
  })

  it('refreshes only recorded history while running and preserves the last response on error', async () => {
    vi.useFakeTimers()
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible')
    await open(Build, [
      {available: true, builds: [{...run, status: 'RUNNING'}]},
      {available: true, builds: [run]},
      new Error('read error')
    ])
    expect(wrapper.text()).toContain('RUNNING')
    await wrapper.get('.module-toggle').trigger('click')
    await vi.advanceTimersByTimeAsync(10000)
    await flushPromises()
    expect(wrapper.text()).not.toContain('RUNNING')
    expect(wrapper.get('.goal-name').text()).toBe('compiler:compile')
    await vi.advanceTimersByTimeAsync(30000)
    expect(fetch).toHaveBeenCalledTimes(2)
    await wrapper.get('[aria-label="Refresh panel"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('read error')
    expect(wrapper.text()).toContain('core → app')
    expect(fetch.mock.calls.map(([url, init]) => [url, init.method ?? 'GET'])).toEqual(
      Array(3).fill(['api/build', 'GET'])
    )
  })

  it('explains the terminal workflow without a build action or link to a disabled advisor', async () => {
    await open(Build, [{available: true, builds: []}], [panels[0], {...panels[1], enabled: false}])
    expect(wrapper.findComponent(RouterLinkStub).exists()).toBe(false)
    expect(wrapper.text()).toContain('bootui maven observe -- ./mvnw verify')
    expect(wrapper.text()).toContain('bootui maven doctor')
    expect(wrapper.text()).toContain('bootui run')
    expect(fetch).toHaveBeenCalledTimes(1)
  })
})

describe('Gradle Build', () => {
  const workspace = {
    tool: 'GRADLE',
    buildFile: '../settings.gradle.kts',
    pom: null,
    checkoutId: 'a39e9c75013e',
    historyId: null
  }
  const policy = [
    {...panels[0], available: false},
    {...panels[1], title: 'Gradle Build'}
  ]

  it('offers the Gradle doctor on a read-only checkout and no history action', async () => {
    await open(
      BuildAdvisor,
      [{workspace, scan: {status: 'NOT_SCANNED'}, results: []}],
      [policy[0], {...policy[1], readOnly: true}]
    )
    expect(wrapper.get('h2').text()).toBe('Gradle Build')
    expect(wrapper.get('.workspace summary').text()).toContain('Gradle project: ../settings.gradle.kts')
    expect(wrapper.get('.workspace').text()).toContain('BOOTUI_GRADLE_ROOT')
    expect(wrapper.get('.card').text()).toContain('bootui gradle doctor')
    expect(wrapper.text()).not.toMatch(/Maven|POM|History|Select Run build checks/)
    expect(wrapper.findComponent(RouterLinkStub).exists()).toBe(false)
    expect(fetch).toHaveBeenCalledTimes(1)
  })

  it('uses the manifest when a failed check has no workspace', async () => {
    await open(BuildAdvisor, [{scan: {status: 'FAILED', message: 'Missing script.'}, results: []}], policy)
    expect(wrapper.text()).toContain('Gradle checks could not finish')
    expect(wrapper.text()).toContain('Missing script.')
    expect(wrapper.text()).not.toMatch(/Maven|pom\.xml|\.mvn/)
  })

  it('distinguishes heuristic checks from literal evidence and preserves it when copying a finding', async () => {
    const rule = {
      id: 'BUILD-TOOLCHAIN-001',
      name: 'Java baseline',
      severity: 'LOW',
      status: 'VIOLATION',
      heuristic: true,
      violationCount: 1,
      sampleViolations: ['build.gradle:4']
    }
    const tip = {
      id: 'BUILD-TOOLCHAIN-002',
      status: 'TIP',
      name: 'Toolchain resolver',
      heuristic: true,
      learnMoreUrl: 'https://docs.gradle.org/current/userguide/toolchains.html'
    }
    await open(BuildAdvisor, [
      {
        workspace,
        scan: {status: 'PARTIAL'},
        evidence: {usable: true, coverageComplete: false, limitations: ['Computed values are not evaluated.']},
        severityCounts: [{severity: 'LOW', count: 1}],
        rulesEvaluated: 3,
        violationsFound: 1,
        rules: [rule, tip, {...tip, id: 'BUILD-MODEL-005', name: 'Archives', heuristic: false}],
        results: [rule]
      }
    ])
    expect(wrapper.text()).not.toMatch(/Maven|POM/)
    expect(wrapper.text()).toContain('Computed values are not evaluated.')
    expect(wrapper.get('.advisor-summary__value').text()).toBe('99')
    const [heuristic, literal] = wrapper.findAll('.build-tip')
    expect(heuristic.get('summary').text()).toContain('Heuristic')
    expect(heuristic.get('a').attributes('href')).toBe(tip.learnMoreUrl)
    expect(heuristic.get('a').text()).toContain('Gradle documentation')
    expect(literal.get('summary').text()).not.toContain('Heuristic')
    expect(literal.find('.bi-lightbulb').exists()).toBe(true)
    expect(wrapper.get('.advisor-rule-result').text()).toContain('Heuristic')
    await wrapper.get('[aria-label="Copy BUILD-TOOLCHAIN-001 for AI"]').trigger('click')
    expect(wrapper.get('.ai-export textarea').element.value).toContain('Heuristic')
    expect(fetch).toHaveBeenCalledTimes(1)
  })
})

describe('Maven Build', () => {
  it('offers a terminal alternative instead of telling a read-only user to click a disabled button', async () => {
    await open(
      BuildAdvisor,
      [{scan: {status: 'NOT_SCANNED'}, results: []}],
      [panels[0], {...panels[1], readOnly: true}]
    )
    expect(wrapper.text()).toContain('bootui maven doctor')
    expect(wrapper.text()).not.toContain('Select Run build checks')
  })

  it('shows recovery instead of a zero-findings result on a failed scan', async () => {
    await open(BuildAdvisor, [{scan: {status: 'FAILED', message: 'Check parent POMs.'}, results: []}])
    expect(wrapper.text()).toContain('Check parent POMs.')
    expect(wrapper.text()).toContain('symbolic links')
    expect(wrapper.text()).not.toContain('No findings')
    expect(wrapper.find('.advisor-score-card').exists()).toBe(false)
  })

  it('surfaces optional experiments alongside a clean result with separately copyable steps', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', {clipboard: {writeText}})
    const trial = {
      id: 'BUILD-CACHE-005',
      status: 'TIP',
      name: 'Try the Apache Maven Build Cache Extension',
      description: 'Reuse outputs of unchanged modules across builds.',
      recommendation: 'Compare a cold run and a warm run.',
      snippet: '<cache/>',
      followUpSnippets: {'.mvn/extensions.xml': '<extensions/>'}
    }
    await open(BuildAdvisor, [
      {
        scan: {status: 'SCANNED'},
        evidence: {usable: true, coverageComplete: true, limitations: []},
        severityCounts: [{severity: 'INFO', count: 0}],
        rulesEvaluated: 3,
        violationsFound: 0,
        results: [],
        rules: [
          trial,
          {id: 'BUILD-SPEED-003', name: 'Benchmark Maven Daemon (mvnd)', status: 'TIP'},
          {id: 'BUILD-TEST-001', name: 'Failure policy', status: 'PASSED'}
        ]
      }
    ])
    const tips = wrapper.get('section[aria-labelledby="build-tips-title"]')
    expect(wrapper.get('.advisor-score-card').element.contains(tips.element)).toBe(true)
    expect(wrapper.get('.advisor-score-card').text()).toContain('2 optional performance tips')
    expect(wrapper.find('.advisor-rule-results').exists()).toBe(false)
    expect(wrapper.text().match(/No active Maven Build findings/g)).toHaveLength(1)
    expect(tips.findAll('summary').map((s) => s.text())).toEqual([
      expect.stringContaining(trial.name),
      'Benchmark Maven Daemon (mvnd)'
    ])
    expect(tips.get('summary').text()).toContain(trial.description)
    expect(tips.get('summary').text()).not.toContain(trial.recommendation)
    expect(tips.findAll('details[open]')).toHaveLength(0)
    expect(wrapper.findAll('#build-tips-title')).toHaveLength(1)
    expect(wrapper.text()).toContain('Passed and skipped rules (1)')
    expect(wrapper.get('.advisor-summary__value').text()).toBe('100')
    await tips.get('[aria-label="Copy command: .mvn/extensions.xml"]').trigger('click')
    expect(writeText).toHaveBeenCalledWith('<extensions/>')
    expect(fetch).toHaveBeenCalledTimes(1)
  })

  it('shows scan limits and keeps snippets selectable and included in the AI preview without changing the project', async () => {
    const rule = {
      id: 'BUILD-1',
      status: 'VIOLATION',
      severity: 'HIGH',
      name: 'Compiler configuration',
      sampleViolations: ['app/pom.xml'],
      violationCount: 1,
      recommendation: 'Set a release.',
      snippet: '<release>21</release>'
    }
    const writeText = vi.fn().mockResolvedValueOnce(undefined).mockRejectedValueOnce(new Error('denied'))
    vi.stubGlobal('navigator', {clipboard: {writeText}})
    await open(BuildAdvisor, [
      {
        scan: {status: 'PARTIAL'},
        evidence: {usable: true, coverageComplete: false, limitations: ['Parent POM unavailable.']},
        severityCounts: [{severity: 'HIGH', count: 1}],
        results: [rule],
        rules: [rule, {...rule, id: 'BUILD-2', status: 'SKIPPED'}]
      }
    ])
    expect(wrapper.getComponent(RouterLinkStub).props('to')).toBe('/build')
    expect(wrapper.find('#build-tips-title').exists()).toBe(false)
    expect(wrapper.get('.advisor-summary__notes').text()).toContain('Parent POM unavailable.')
    expect(wrapper.get('.advisor-summary__value').text()).toBe('90')
    await wrapper.get('.advisor-rule-toggle').trigger('click')
    expect(wrapper.get('.advisor-rule-violations').text()).toContain('app/pom.xml')
    const copy = wrapper.get('[aria-label="Copy snippet for BUILD-1"]')
    await copy.trigger('click')
    await flushPromises()
    expect(writeText).toHaveBeenCalledWith(rule.snippet)
    await copy.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('copy it manually')
    expect(wrapper.get('pre code').text()).toBe(rule.snippet)
    expect(wrapper.find('[aria-label="Copy snippet for BUILD-2"]').exists()).toBe(true)
    await wrapper.get('[aria-label="Copy BUILD-1 for AI"]').trigger('click')
    expect(wrapper.get('.ai-export textarea').element.value).toContain(rule.snippet)
    expect(fetch).toHaveBeenCalledTimes(1)
  })
})
