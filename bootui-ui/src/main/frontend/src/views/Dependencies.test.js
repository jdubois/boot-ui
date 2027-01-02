import {flushPromises, mount} from '@vue/test-utils'
import {afterEach, describe, expect, it, vi} from 'vitest'
import {ref} from 'vue'

import Dependencies from './Dependencies.vue'

function vulnerability(id, severity, dismissed = false, overrides = {}) {
  return {
    id,
    summary: `${id} summary`,
    details: null,
    severity,
    score: null,
    aliases: [],
    references: [],
    fixedVersions: [],
    fixAvailable: false,
    epssScore: null,
    epssPercentile: null,
    dismissed,
    ...overrides
  }
}

function dependency(packageName, version, vulnerabilities, highestSeverity) {
  return {
    groupId: packageName.split(':')[0],
    artifactId: packageName.split(':')[1],
    version,
    packageName,
    source: 'test',
    vulnerabilityCount: vulnerabilities.filter((v) => !v.dismissed).length,
    highestSeverity,
    assessment: {queryComplete: true, detailAssessmentComplete: true},
    vulnerabilities
  }
}

function coverage(overrides = {}) {
  return {
    status: 'COMPLETE',
    archivesFound: 0,
    archivesIdentified: 0,
    archivesUnidentified: 0,
    unidentifiedArchives: [],
    unidentifiedArchivesTruncated: false,
    archivesFirstParty: 0,
    firstPartyArchives: [],
    firstPartyArchivesTruncated: false,
    ...overrides
  }
}

function report(
  dependencies,
  vulnerable = dependencies.filter((d) => d.vulnerabilityCount > 0).length,
  status = 'SCANNED',
  overrides = {}
) {
  const base = {
    scanningEnabled: true,
    evidence: {
      usable: dependencies.length > 0,
      coverageComplete: true,
      limitations: []
    },
    total: dependencies.length,
    vulnerable,
    severityCounts: [
      {severity: 'CRITICAL', count: 0},
      {severity: 'HIGH', count: 0},
      {severity: 'MEDIUM', count: 0},
      {severity: 'LOW', count: 0}
    ],
    scan: {
      scanner: 'OSV.dev',
      status,
      message: 'Scan completed against OSV.dev.',
      scannedAt: 1_700_000_000_000,
      packagesScanned: dependencies.length,
      packagesSkipped: 0,
      vulnerabilitiesFound: dependencies.reduce((sum, d) => sum + d.vulnerabilityCount, 0)
    },
    coverage: coverage({archivesFound: dependencies.length, archivesIdentified: dependencies.length}),
    dependencies
  }
  return {...base, ...overrides, scan: {...base.scan, ...(overrides.scan || {})}}
}

/**
 * Stubs global fetch so GET api/vulnerabilities serves successive entries of `reports` (the last
 * entry repeats once exhausted, so a reload after the fixture list runs out still resolves), while
 * triage mutations are acknowledged without changing
 * the fixture. Each test supplies the next report to represent the server-side result.
 */
async function mountWithReports(reports, props = {}, provide = {}) {
  let callIndex = 0
  const fetchMock = vi.fn((input, init) => {
    const url = typeof input === 'string' ? input : input.toString()
    const method = (init?.method || 'GET').toUpperCase()
    if (url.startsWith('api/vulnerabilities/triage')) {
      return Promise.resolve(new Response(null, {status: 204}))
    }
    if (url === 'api/vulnerabilities' && method === 'GET') {
      const nextReport = reports[Math.min(callIndex, reports.length - 1)]
      callIndex++
      return Promise.resolve(new Response(JSON.stringify(nextReport), {status: 200}))
    }
    return Promise.resolve(new Response('{}', {status: 200}))
  })
  vi.stubGlobal('fetch', fetchMock)

  const wrapper = mount(Dependencies, {props, global: {provide}})
  await flushPromises()
  return {wrapper, fetchMock}
}

async function openTriage(wrapper) {
  const button = wrapper
    .findAll('.vulnerability-list button')
    .find((item) => /^(Edit triage|Triage)$/.test(item.text()))
  await button.trigger('click')
  await flushPromises()
  return wrapper.get('form.triage-editor')
}

async function saveDecision(wrapper, state) {
  const editor = await openTriage(wrapper)
  await editor.get('select').setValue(state)
  await editor.trigger('submit')
  await flushPromises()
}

describe('Dependencies', () => {
  it('shows a standalone inventory without offering a remote scan or provider setup', async () => {
    const snapshot = report([], 0, 'DISABLED', {scanningEnabled: false, scan: {message: 'Local inventory only.'}})
    const {wrapper, fetchMock} = await mountWithReports(
      [snapshot],
      {panel: {readOnly: true}},
      {
        panels: ref({platform: 'standalone'})
      }
    )
    expect(wrapper.text()).toContain('Local inventory only.')
    expect(wrapper.text()).toContain('No Maven coordinates found on the classpath.')
    expect(wrapper.text()).not.toMatch(/Scan dependencies with|Configure scanning provider|Severity breakdown/)
    expect(fetchMock).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('keeps shared and application packages searchable without presenting an unscanned inventory as safe', async () => {
    const snapshot = report(
      [
        {...dependency('org.slf4j:slf4j-api', '2', [], 'NONE'), source: 'BootUI runtime library (Maven metadata)'},
        {...dependency('org.example:widget', '1', [], 'NONE'), source: 'CycloneDX SBOM'}
      ],
      0,
      'DISABLED',
      {
        scanningEnabled: false,
        scan: {message: 'Vulnerability scanning is unavailable.'},
        coverage: coverage({
          status: 'INCOMPLETE',
          archivesFound: 2,
          archivesIdentified: 1,
          archivesUnidentified: 1,
          unidentifiedArchives: ['unknown.jar']
        })
      }
    )
    const {wrapper} = await mountWithReports([snapshot], {}, {panels: ref({platform: 'standalone'})})
    expect(wrapper.findAll('th').map((th) => th.text())).toEqual(['Package', 'Version', 'Source'])
    expect(wrapper.text()).toContain('BootUI runtime library (Maven metadata)')
    expect(wrapper.text()).toContain('1 of 2 JARs could not be identified')
    expect(wrapper.text()).not.toMatch(/Vulnerable|were not scanned|Findings or unassessed|Licence evidence/)
    await wrapper.get('.alert-warning button').trigger('click')
    expect(wrapper.text()).toContain('unknown.jar')
    const search = wrapper.get('[aria-label="Filter runtime dependencies"]')
    await search.setValue('widget')
    expect(wrapper.get('tbody').text()).toContain('CycloneDX SBOM')
    expect(wrapper.get('tbody').text()).not.toContain('slf4j')
    await search.setValue('no-match')
    expect(wrapper.get('tbody td').attributes('colspan')).toBe('3')
    expect(wrapper.text()).toContain('No packages match your search.')
    wrapper.unmount()
  })

  afterEach(() => {
    document.cookie = 'XSRF-TOKEN=; Max-Age=0; path=/'
    vi.unstubAllGlobals()
  })

  it('shows local licence evidence and filters nonexclusive categories without scanning', async () => {
    const mixed = {
      ...dependency('org.example:mixed', '1.0', [], 'NONE'),
      license: {
        entries: [
          {value: 'Apache License, Version 2.0', spdxId: 'Apache-2.0', category: 'PERMISSIVE', source: 'Maven POM'},
          {value: 'MPL-2.0', spdxId: 'MPL-2.0', category: 'WEAK_COPYLEFT', source: 'Adjacent Maven POM'}
        ],
        incomplete: true
      }
    }
    const unknown = dependency('org.example:unknown', '2.0', [], 'NONE')
    const {wrapper, fetchMock} = await mountWithReports([report([mixed, unknown], 0, 'NOT_SCANNED')])

    expect(wrapper.text()).toContain('Apache License, Version 2.0 (Apache-2.0)')
    expect(wrapper.text()).toContain('Weak copyleft · Adjacent Maven POM')
    expect(wrapper.text()).toContain('Evidence incomplete')
    expect(wrapper.get('.license-counts').text()).toContain('Permissive1')
    expect(wrapper.get('.license-counts').text()).toContain('Weak copyleft1')
    expect(wrapper.get('.license-counts').text()).toContain('Other / unknown2')
    expect(wrapper.text()).toContain('not legal advice')

    const filter = wrapper.get('select[aria-label="Filter by licence category"]')
    await filter.setValue('WEAK_COPYLEFT')
    expect(wrapper.get('tbody').text()).toContain('org.example:mixed')
    expect(wrapper.get('tbody').text()).not.toContain('org.example:unknown')
    await filter.setValue('OTHER_UNKNOWN')
    expect(wrapper.get('tbody').text()).toContain('org.example:mixed')
    expect(wrapper.get('tbody').text()).toContain('org.example:unknown')
    await filter.setValue('ALL')
    await wrapper.get('input[aria-label="Filter runtime dependencies"]').setValue('Apache-2.0')
    expect(wrapper.get('tbody').text()).toContain('org.example:mixed')
    expect(wrapper.get('tbody').text()).not.toContain('org.example:unknown')
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it('keeps triaged findings visible when the findings and licence filters are combined', async () => {
    const item = {
      ...dependency(
        'org.example:library',
        '1.0',
        [vulnerability('GHSA-test', 'HIGH', true, {triage: {state: 'FALSE_POSITIVE'}})],
        'NONE'
      ),
      license: {
        entries: [{value: 'MIT', spdxId: 'MIT', category: 'PERMISSIVE', source: 'Maven POM'}],
        incomplete: false
      }
    }
    const {wrapper} = await mountWithReports([report([item])])
    await wrapper.get('#vulnerableOnly').setValue(true)
    const filter = wrapper.get('select[aria-label="Filter by licence category"]')
    await filter.setValue('PERMISSIVE')
    expect(wrapper.get('tbody').text()).toContain('GHSA-test')
    expect(wrapper.get('tbody').text()).toContain('MIT')
    await filter.setValue('STRONG_COPYLEFT')
    expect(wrapper.get('tbody').text()).not.toContain('GHSA-test')
  })

  it('explains each licence source without inventing unknown provenance', async () => {
    const sources = ['CycloneDX SBOM', 'Maven POM', 'Adjacent Maven POM', 'JAR manifest', 'Other']
    const item = {
      ...dependency('org.example:library', '1.0', [], 'NONE'),
      license: {
        entries: sources.map((source) => ({value: 'MIT', spdxId: 'MIT', category: 'PERMISSIVE', source})),
        incomplete: false
      }
    }
    const {wrapper} = await mountWithReports([report([item], 0, 'NOT_SCANNED')])
    const details = wrapper.findAll('.license-source')
    const descriptions = [
      "Declared in the dependency's licenses field in the application's embedded CycloneDX SBOM.",
      'Declared in META-INF/maven/<group>/<artifact>/pom.xml inside the dependency JAR.',
      'Declared in a local POM next to the dependency JAR, after matching group, artifact, and version.',
      'Declared in a Bundle-License or Implementation-License header in the dependency JAR manifest.',
      'Further source details are unavailable.'
    ]

    expect(details).toHaveLength(sources.length)
    for (const [index, detail] of details.entries()) {
      expect(detail.get('summary').attributes('title')).toBe(descriptions[index])
      expect(detail.get('.license-source__detail').text()).toBe(descriptions[index])
    }
  })

  it('does not change vulnerability scoring when a licence has network-copyleft risk', async () => {
    const baseline = dependency('org.example:library', '1.0', [vulnerability('GHSA-example', 'HIGH')], 'HIGH')
    const counts = [{severity: 'HIGH', count: 1}]
    const withoutLicence = await mountWithReports([report([baseline], 1, 'SCANNED', {severityCounts: counts})])
    const score = withoutLicence.wrapper.get('.advisor-score-card').text()
    withoutLicence.wrapper.unmount()
    vi.unstubAllGlobals()

    const withLicence = {
      ...baseline,
      license: {
        entries: [{value: 'AGPL-3.0-only', spdxId: 'AGPL-3.0-only', category: 'NETWORK_COPYLEFT', source: 'Maven POM'}],
        incomplete: false
      }
    }
    const result = await mountWithReports([report([withLicence], 1, 'SCANNED', {severityCounts: counts})])

    expect(result.wrapper.text()).toContain('Network copyleft')
    expect(result.wrapper.get('.advisor-score-card').text()).toBe(score)
  })

  it.each(['INCOMPLETE', 'UNAVAILABLE', undefined])(
    'withholds scores without evidence for %s inventory coverage',
    async (status) => {
      const {wrapper} = await mountWithReports([
        report([], 0, 'SCANNED', {coverage: status ? coverage({status}) : null, evidence: undefined})
      ])
      expect(wrapper.find('.advisor-summary__score').exists()).toBe(false)
      expect(wrapper.find('.advisor-score-card').text()).toContain('Not scored')
      expect(wrapper.find('.advisor-score-card').text()).toContain('coverage')
    }
  )

  it('keeps UNKNOWN-only unscored after dismissal and restore', async () => {
    const unknown = vulnerability('GHSA-unknown', 'UNKNOWN')
    const active = report([dependency('org.example:sample', '1.0', [unknown], 'UNKNOWN')], 1, 'SCANNED', {
      evidence: {
        usable: false,
        coverageComplete: false,
        limitations: ['Findings with unknown severity are excluded from score penalties.']
      },
      severityCounts: [
        {severity: 'UNKNOWN', count: 1},
        {severity: 'NONE', count: 1}
      ]
    })
    const dismissed = report(
      [dependency('org.example:sample', '1.0', [{...unknown, dismissed: true}], 'NONE')],
      0,
      'SCANNED',
      {
        evidence: active.evidence,
        severityCounts: [
          {severity: 'UNKNOWN', count: 0},
          {severity: 'NONE', count: 1}
        ]
      }
    )
    const {wrapper, fetchMock} = await mountWithReports([active, dismissed, active])
    expect(wrapper.find('.advisor-summary__score').exists()).toBe(false)
    expect(wrapper.text()).toContain('Findings with unknown severity')
    await saveDecision(wrapper, 'FALSE_POSITIVE')
    expect(wrapper.find('.advisor-summary__score').exists()).toBe(false)
    const editor = await openTriage(wrapper)
    await editor
      .findAll('button')
      .find((button) => button.text() === 'Clear triage')
      .trigger('click')
    await flushPromises()
    expect(wrapper.find('.advisor-summary__score').exists()).toBe(false)
    expect(wrapper.text()).toContain('GHSA-unknown')
    expect(fetchMock.mock.calls.some(([url]) => url.includes('/scan'))).toBe(false)
  })

  it('keeps the draft and allows retry after a failed triage write', async () => {
    document.cookie = 'XSRF-TOKEN=test-token; path=/'
    const current = dependency('org.example:sample', '1.0', [vulnerability('GHSA-test', 'HIGH')], 'HIGH')
    const {wrapper, fetchMock} = await mountWithReports([report([current])])
    const editor = await openTriage(wrapper)
    await editor.get('select').setValue('ACCEPTED_RISK')
    fetchMock.mockRejectedValueOnce(new TypeError('Failed to fetch'))
    await editor.trigger('submit')
    await flushPromises()
    expect(editor.get('[role="alert"]').text()).toContain('Server unreachable')
    expect(editor.get('select').element.value).toBe('ACCEPTED_RISK')
    expect(wrapper.text()).toContain('org.example:sample')
    await editor.trigger('submit')
    await flushPromises()
    expect(wrapper.find('form.triage-editor').exists()).toBe(false)
    expect(
      fetchMock.mock.calls.filter(([url, init]) => url === 'api/vulnerabilities/triage' && init?.method === 'POST')
    ).toHaveLength(2)
  })

  it('explains where triage decisions are read and stored before opening the editor', async () => {
    const current = dependency('org.example:sample', '1.0', [vulnerability('GHSA-test', 'HIGH')], 'HIGH')
    const {wrapper} = await mountWithReports([report([current])])
    expect(wrapper.text()).toContain('Triage storage.')
    expect(wrapper.text()).toContain(
      'BootUI reads saved decisions from and writes changes to the CycloneDX 1.6 VEX file'
    )
    expect(wrapper.text()).toContain('bootui-vex.cdx.json')
    expect(wrapper.text()).toContain('bootui.vulnerabilities.vex-file')

    const editor = await openTriage(wrapper)
    expect(editor.find('textarea').exists()).toBe(false)
  })

  it('retains dependency results and shows a warning when an OSV scan is already active', async () => {
    const existing = report([dependency('org.example:sample', '1.0.0', [], 'NONE')])
    const busy = {
      error: 'BootUI action already in progress',
      operation: 'vulnerabilities.scan',
      activeOperation: 'vulnerabilities.scan',
      message: "Operation 'vulnerabilities.scan' cannot start while 'vulnerabilities.scan' is in progress."
    }
    document.cookie = 'XSRF-TOKEN=test-token; path=/'
    const fetchMock = vi.fn((input, init) => {
      if ((init?.method || 'GET') === 'POST') {
        return Promise.resolve(
          new Response(JSON.stringify(busy), {status: 409, headers: {'Content-Type': 'application/json'}})
        )
      }
      return Promise.resolve(new Response(JSON.stringify(existing), {status: 200}))
    })
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = mount(Dependencies)
    await flushPromises()

    await wrapper
      .findAll('button')
      .find((button) => button.text().includes('Scan dependencies with OSV.dev'))
      .trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('org.example:sample')
    expect(wrapper.text()).toContain(busy.message)
    expect(wrapper.find('[role="status"]').exists()).toBe(true)
    expect(wrapper.text()).not.toContain('Unable to scan dependencies')
  })

  it('shows "None found" only when a dependency has no vulnerabilities at all', async () => {
    const clean = dependency('org.example:clean', '1.0.0', [], 'NONE')
    const {wrapper} = await mountWithReports([report([clean])])

    expect(wrapper.text()).toContain('None found')
  })

  it('keeps query-only candidates discoverable without a severity, finding count, or score', async () => {
    const candidate = {
      ...dependency('org.example:candidate', '1', [], 'NONE'),
      assessment: {
        queryComplete: true,
        detailAssessmentComplete: false,
        unassessedAdvisoryIds: ['MAL-UNFETCHED', 'CVE-2026-1234'],
        unassessedAdvisoryCount: 3
      }
    }
    const {wrapper, fetchMock} = await mountWithReports([
      report([dependency('org.example:assessed', '1', [], 'NONE'), candidate], 0, 'PARTIAL', {
        evidence: {usable: false, coverageComplete: false, limitations: ['Details unavailable']}
      })
    ])
    await wrapper.get('#vulnerableOnly').setValue(true)
    const row = wrapper.get('tbody tr')
    expect(row.text()).toContain('org.example:candidate')
    expect(row.text()).toContain('Not assessed')
    expect(row.find('.text-bg-success').exists()).toBe(false)
    expect(row.text()).toContain('Unassessed candidates: 3')
    expect(row.text()).toContain('2 of 3 candidate IDs shown')
    expect(row.text()).not.toContain('None found')
    expect(row.text()).not.toContain('No fixed version')
    expect(row.text()).not.toContain('Malicious package')
    expect(row.findAll('button')).toHaveLength(0)
    expect(wrapper.find('.advisor-summary__score').exists()).toBe(false)
    expect(
      wrapper
        .findAll('.advisor-summary__metric')
        .find((metric) => metric.text().includes('Vulnerable'))
        .text()
    ).toContain('0')
    await wrapper.get('input[aria-label="Filter runtime dependencies"]').setValue('CVE-2026-1234')
    expect(wrapper.get('tbody tr').text()).toContain('org.example:candidate')
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it('retains known severity and candidate evidence after dismissing a parsed finding', async () => {
    const known = dependency('org.example:mixed', '1', [vulnerability('GHSA-known', 'HIGH')], 'HIGH')
    known.assessment = {
      queryComplete: true,
      detailAssessmentComplete: false,
      unassessedAdvisoryIds: ['UNFETCHED'],
      unassessedAdvisoryCount: 1
    }
    const dismissed = {
      ...known,
      vulnerabilities: [vulnerability('GHSA-known', 'HIGH', true)],
      vulnerabilityCount: 0,
      highestSeverity: 'NONE'
    }
    const evidence = {usable: true, coverageComplete: false, limitations: ['Details unavailable']}
    const {wrapper} = await mountWithReports([
      report([known], 1, 'PARTIAL', {evidence, severityCounts: [{severity: 'HIGH', count: 1}]}),
      report([dismissed], 0, 'PARTIAL', {evidence, severityCounts: [{severity: 'HIGH', count: 0}]})
    ])
    expect(wrapper.get('tbody tr td:nth-child(3)').text()).toBe('HIGH')
    await wrapper.get('#vulnerableOnly').setValue(true)
    await saveDecision(wrapper, 'FALSE_POSITIVE')
    expect(wrapper.get('tbody tr').text()).toContain('UNFETCHED')
    expect(wrapper.get('tbody tr td:nth-child(3)').text()).toBe('Not assessed')
    expect(wrapper.find('.advisor-summary__score').exists()).toBe(true)
  })

  it('scores known partial evidence while unknown severities and missing query details stay visible', async () => {
    const known = dependency(
      'org.example:known',
      '1',
      [vulnerability('GHSA-high', 'HIGH'), vulnerability('GHSA-unknown', 'UNKNOWN')],
      'HIGH'
    )
    known.assessment = {queryComplete: true, detailAssessmentComplete: false}
    const missing = {...dependency('org.example:missing', '1', [], 'NONE'), assessment: undefined}
    const {wrapper} = await mountWithReports([
      report([known, missing], 1, 'PARTIAL', {
        severityCounts: [
          {severity: 'HIGH', count: 1},
          {severity: 'UNKNOWN', count: 1}
        ],
        coverage: coverage({status: 'INCOMPLETE'}),
        evidence: {
          usable: true,
          coverageComplete: false,
          limitations: ['Details unavailable.']
        }
      })
    ])
    expect(wrapper.find('.advisor-summary__value').text()).toBe('90')
    expect(wrapper.find('.advisor-summary__score').attributes('aria-label')).toContain('Scan notes available')
    const notes = wrapper.get('details.advisor-summary__notes')
    expect(notes.element.open).toBe(false)
    expect(notes.get('summary').text()).toBe('Scan notes')
    expect(notes.text()).toContain('Details unavailable.')
    expect(wrapper.text()).toContain('GHSA-unknown')
    expect(wrapper.text()).toContain('Unknown (assessment incomplete)')
    expect(wrapper.text()).not.toContain('None found')
    const knownRow = wrapper.findAll('tbody tr').find((row) => row.text().includes('org.example:known'))
    expect(knownRow.get('td:nth-child(3)').text()).toBe('HIGH')
    expect(knownRow.get('td:nth-child(3) .badge').classes()).toContain('text-bg-warning')
  })

  it('keeps UNKNOWN risk distinct from unassessed NONE during incomplete assessment', async () => {
    const unknown = dependency(
      'org.example:unknown-risk',
      '1',
      [vulnerability('GHSA-row-unknown', 'UNKNOWN')],
      'UNKNOWN'
    )
    unknown.assessment = {queryComplete: true, detailAssessmentComplete: false}
    const {wrapper} = await mountWithReports([
      report([unknown], 1, 'PARTIAL', {
        severityCounts: [{severity: 'UNKNOWN', count: 1}],
        evidence: {usable: true, coverageComplete: false, limitations: ['Details unavailable.']}
      })
    ])
    const risk = wrapper.get('tbody tr td:nth-child(3)')
    expect(risk.text()).toBe('UNKNOWN')
    expect(risk.text()).not.toBe('Not assessed')
    expect(risk.get('.badge').classes()).not.toContain('text-bg-success')
  })

  it('distinguishes proven empty dependency evidence from an unavailable assessment in the same report', async () => {
    const proven = dependency('org.example:proven', '1', [], 'NONE')
    const missing = {...dependency('org.example:missing', '1', [], 'NONE'), assessment: undefined}
    const {wrapper} = await mountWithReports([
      report([proven, missing], 0, 'PARTIAL', {
        evidence: {
          usable: true,
          coverageComplete: false,
          limitations: ['Query unavailable.']
        }
      })
    ])
    expect(wrapper.find('.advisor-summary__value').text()).toBe('100')
    expect(wrapper.text()).toContain('None found in the assessed evidence')
    expect(wrapper.text()).toContain('Unknown (assessment incomplete)')
    expect(wrapper.get('details.advisor-summary__notes').text()).toContain('Query unavailable.')
    const rows = wrapper.findAll('tbody tr')
    const provenRisk = rows.find((row) => row.text().includes('org.example:proven')).get('td:nth-child(3)')
    const missingRisk = rows.find((row) => row.text().includes('org.example:missing')).get('td:nth-child(3)')
    expect(provenRisk.text()).toBe('NONE')
    expect(provenRisk.get('.badge').classes()).toContain('text-bg-success')
    expect(missingRisk.text()).toBe('Not assessed')
    expect(missingRisk.get('.badge').classes()).not.toContain('text-bg-success')
  })

  it.each([
    {label: 'not scanned', status: 'NOT_SCANNED', assessment: {queryComplete: false, detailAssessmentComplete: false}},
    {label: 'disabled', status: 'DISABLED', assessment: {queryComplete: false, detailAssessmentComplete: false}},
    {
      label: 'failed even with stale completed flags',
      status: 'ERROR',
      assessment: {queryComplete: true, detailAssessmentComplete: true}
    },
    {label: 'missing details', status: 'PARTIAL', assessment: {queryComplete: true, detailAssessmentComplete: false}},
    {label: 'missing assessment flags', status: 'PARTIAL', assessment: undefined}
  ])('does not render a green NONE risk for $label evidence', async ({status, assessment}) => {
    const unassessed = {...dependency('org.example:unassessed', '1', [], 'NONE'), assessment}
    const {wrapper} = await mountWithReports([
      report([unassessed], 0, status, {
        evidence: {usable: false, coverageComplete: false, limitations: ['Assessment unavailable.']}
      })
    ])
    const risk = wrapper.get('tbody tr td:nth-child(3)')
    expect(risk.text()).toBe('Not assessed')
    expect(risk.get('.badge').classes()).toContain('text-bg-light')
    expect(risk.get('.badge').classes()).not.toContain('text-bg-success')
  })

  it('retains a completed NONE risk for a nonempty valid zero-score advisory', async () => {
    const zero = dependency('org.example:zero', '1', [vulnerability('GHSA-zero', 'NONE', false, {score: 0})], 'NONE')
    const {wrapper} = await mountWithReports([
      report([zero], 1, 'SCANNED', {severityCounts: [{severity: 'NONE', count: 1}]})
    ])
    const risk = wrapper.get('tbody tr td:nth-child(3)')
    expect(risk.text()).toBe('NONE')
    expect(risk.get('.badge').classes()).toContain('text-bg-success')
    expect(wrapper.text()).toContain('GHSA-zero')
    expect(wrapper.find('.advisor-summary__value').text()).toBe('100')
  })

  it('does not claim a dependency is clean before or during an incomplete scan', async () => {
    const dependencyWithoutFindings = dependency('org.example:unknown', '1.0.0', [], 'NONE')
    dependencyWithoutFindings.assessment = {queryComplete: true, detailAssessmentComplete: false}
    const {wrapper: notScanned} = await mountWithReports([report([dependencyWithoutFindings], 0, 'NOT_SCANNED')])

    expect(notScanned.text()).toContain('Not scanned')
    expect(notScanned.text()).not.toContain('None found')

    const {wrapper: partial} = await mountWithReports([report([dependencyWithoutFindings], 0, 'PARTIAL')])
    expect(partial.text()).toContain('Unknown (assessment incomplete)')
    expect(partial.text()).not.toContain('None found')
  })

  it('keeps a dismissed-only dependency out of "None found" so it can still be restored', async () => {
    // Regression guard: vulnerabilityCount excludes dismissed findings (server-side), so the
    // template must key "None found" off vulnerabilities.length, not vulnerabilityCount.
    const dismissedOnly = dependency(
      'org.example:legacy',
      '1.0.0',
      [vulnerability('GHSA-dismissed', 'HIGH', true)],
      'NONE'
    )
    const {wrapper} = await mountWithReports([report([dismissedOnly])])

    expect(wrapper.text()).not.toContain('None found')
    expect(wrapper.text()).toContain('Dismissed')
    expect(wrapper.text()).toContain('Edit triage')
  })

  it('sinks a dismissed vulnerability below active ones regardless of severity', async () => {
    const mixed = dependency(
      'org.example:mixed',
      '1.0.0',
      [vulnerability('GHSA-dismissed-critical', 'CRITICAL', true), vulnerability('GHSA-active-low', 'LOW', false)],
      'LOW'
    )
    const {wrapper} = await mountWithReports([report([mixed])])

    const ids = wrapper.findAll('.vulnerability-list a, .vulnerability-list span.fw-semibold').map((n) => n.text())
    expect(ids.indexOf('GHSA-active-low')).toBeLessThan(ids.indexOf('GHSA-dismissed-critical'))

    const buttons = wrapper.findAll('.vulnerability-list button')
    expect(buttons.map((b) => b.text().trim())).toEqual(['Triage', 'Edit triage'])
  })

  it('saves an explicit decision and keeps it visible with the findings filter enabled', async () => {
    const beforeDismiss = dependency(
      'org.example:sample',
      '1.0.0',
      [vulnerability('GHSA-active-0001', 'CRITICAL', false)],
      'CRITICAL'
    )
    const afterDismiss = dependency(
      'org.example:sample',
      '1.0.0',
      [
        vulnerability('GHSA-active-0001', 'CRITICAL', true, {triage: {state: 'ACCEPTED_RISK', vexState: 'exploitable'}})
      ],
      'NONE'
    )
    const {wrapper, fetchMock} = await mountWithReports([report([beforeDismiss]), report([afterDismiss], 0)])

    await wrapper.get('#vulnerableOnly').setValue(true)
    expect(fetchMock.mock.calls.some(([url]) => url.startsWith('api/vulnerabilities/triage'))).toBe(false)
    const editor = await openTriage(wrapper)
    await editor.get('select').setValue('ACCEPTED_RISK')
    await editor.trigger('submit')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      'api/vulnerabilities/triage',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({
          key: 'GHSA-active-0001::org.example:sample',
          state: 'ACCEPTED_RISK',
          justification: null
        })
      })
    )
    expect(wrapper.get('tbody tr').text()).toContain('Accepted risk')
    expect(wrapper.get('#vulnerableOnly').element.checked).toBe(true)
  })

  it('keeps the previous findings-filter behavior for legacy dismissals', async () => {
    const dismissed = dependency(
      'org.example:sample',
      '1.0.0',
      [vulnerability('GHSA-legacy', 'HIGH', true, {triage: {state: 'DISMISSED'}})],
      'NONE'
    )
    const {wrapper} = await mountWithReports([report([dismissed])])
    expect(wrapper.text()).toContain('Dismissed')
    await wrapper.get('#vulnerableOnly').setValue(true)
    expect(wrapper.text()).not.toContain('GHSA-legacy')
    await wrapper.get('#vulnerableOnly').setValue(false)
    expect(wrapper.text()).toContain('Dismissed')
  })

  it('clears a legacy dismissal with the same composite key and reloads', async () => {
    const dismissed = dependency(
      'org.example:sample',
      '1.0.0',
      [vulnerability('GHSA-active-0001', 'CRITICAL', true)],
      'NONE'
    )
    const restored = dependency(
      'org.example:sample',
      '1.0.0',
      [vulnerability('GHSA-active-0001', 'CRITICAL', false)],
      'CRITICAL'
    )
    const {wrapper, fetchMock} = await mountWithReports([report([dismissed], 0), report([restored])])

    const editor = await openTriage(wrapper)
    await editor
      .findAll('button')
      .find((button) => button.text() === 'Clear triage')
      .trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      'api/vulnerabilities/triage',
      expect.objectContaining({
        method: 'DELETE',
        body: JSON.stringify({key: 'GHSA-active-0001::org.example:sample'})
      })
    )
    expect(wrapper.text()).toContain('Triage')
  })

  it('requires an explicit VEX justification and treats runtime reach as a hint only', async () => {
    const finding = vulnerability('GHSA-test', 'HIGH', false, {runtimeReach: {status: 'NOT_LOADED'}})
    const current = dependency('org.example:sample', '1.0', [finding], 'HIGH')
    const {wrapper, fetchMock} = await mountWithReports([
      report([current], 1, 'SCANNED', {runtimeReach: {available: true}})
    ])
    const editor = await openTriage(wrapper)
    expect(editor.get('select').element.value).toBe('')
    await editor.get('select').setValue('NOT_AFFECTED')
    expect(editor.text()).toContain('load evidence alone does not prove it')
    expect(editor.get('abbr').attributes('title')).toContain('Vulnerability Exploitability eXchange')
    expect(editor.get('.vex-explanation').text()).toContain('whether a known vulnerability affects a product and why')
    expect(editor.findAll('select')[1].element.value).toBe('')
    expect(editor.get('button[type="submit"]').element.disabled).toBe(true)
    await editor.findAll('select')[1].setValue('code_not_reachable')
    await editor.trigger('submit')
    await flushPromises()
    const request = fetchMock.mock.calls.find(
      ([url, init]) => url === 'api/vulnerabilities/triage' && init?.method === 'POST'
    )
    expect(JSON.parse(request[1].body).justification).toBe('code_not_reachable')
  })

  it('highlights a confirmed finding without suppressing it', async () => {
    const confirmed = vulnerability('GHSA-confirmed', 'HIGH', false, {
      triage: {state: 'CONFIRMED', vexState: 'exploitable'}
    })
    const {wrapper} = await mountWithReports([report([dependency('org.example:sample', '1.0', [confirmed], 'HIGH')])])
    expect(wrapper.get('.vulnerability-list .text-bg-danger').text()).toBe('Confirmed')
    expect(wrapper.text()).toContain('Edit triage')
    expect(wrapper.find('.vulnerability-list .opacity-50').exists()).toBe(false)
  })

  it('disables vulnerability triage when the panel is read-only', async () => {
    const active = dependency(
      'org.example:sample',
      '1.0.0',
      [vulnerability('GHSA-active-0001', 'CRITICAL', false)],
      'CRITICAL'
    )
    const {wrapper, fetchMock} = await mountWithReports([report([active])], {
      panel: {readOnly: true, readOnlyReason: 'Disabled by policy.'}
    })

    const triageButton = wrapper.get('.vulnerability-list button')
    expect(triageButton.attributes('disabled')).toBeDefined()
    expect(fetchMock.mock.calls.filter(([url]) => String(url).startsWith('api/vulnerabilities/triage'))).toHaveLength(0)
  })

  it('renders the numeric CVSS base score next to the severity badge', async () => {
    const scored = dependency(
      'org.example:scored',
      '1.0.0',
      [vulnerability('GHSA-scored-0001', 'HIGH', false, {score: 8.1})],
      'HIGH'
    )
    const {wrapper} = await mountWithReports([report([scored])])

    expect(wrapper.text()).toContain('HIGH · 8.1')
    expect(wrapper.text()).not.toContain('CVSS v')
  })

  it('surfaces the selected CVSS version and tooltip when cvssVersion is present without noise when absent', async () => {
    const advisories = dependency(
      'org.example:cvss-versions',
      '1.0.0',
      [
        vulnerability('GHSA-v4-0001', 'MEDIUM', false, {score: 6.3, cvssVersion: '4.0'}),
        vulnerability('GHSA-v31-0002', 'HIGH', false, {score: 8.1, cvssVersion: '3.1'}),
        vulnerability('GHSA-v30-0003', 'LOW', false, {score: 3.7, cvssVersion: '3.0'}),
        vulnerability('MAL-2026-0004', 'CRITICAL', false, {score: null, cvssVersion: null})
      ],
      'CRITICAL'
    )
    const {wrapper} = await mountWithReports([report([advisories])])

    const badges = wrapper.findAll('.vulnerability-list .badge')
    const v4Badge = badges.find((badge) => badge.text().includes('6.3'))
    const v31Badge = badges.find((badge) => badge.text().includes('8.1'))
    const v30Badge = badges.find((badge) => badge.text().includes('3.7'))
    const malBadge = badges.find((badge) => badge.text().trim() === 'CRITICAL')

    expect(v4Badge.text()).toContain('MEDIUM · 6.3 · CVSS v4.0')
    expect(v4Badge.attributes('title')).toBe('Scored from CVSS v4.0 vector (6.3).')
    expect(v31Badge.text()).toContain('HIGH · 8.1 · CVSS v3.1')
    expect(v31Badge.attributes('title')).toBe('Scored from CVSS v3.1 Base vector (8.1).')
    expect(v30Badge.text()).toContain('LOW · 3.7 · CVSS v3.0')
    expect(v30Badge.attributes('title')).toBe('Scored from CVSS v3.0 Base vector (3.7).')
    expect(malBadge.attributes('title')).toBeUndefined()
  })

  it('omits the CVSS score suffix when the advisory carries no score', async () => {
    const unscored = dependency(
      'org.example:unscored',
      '1.0.0',
      [vulnerability('GHSA-unscored-0001', 'HIGH', false, {score: null})],
      'HIGH'
    )
    const {wrapper} = await mountWithReports([report([unscored])])

    expect(wrapper.text()).not.toContain('·')
  })

  it('renders an EPSS badge with likelihood-of-exploitation when epssScore is present', async () => {
    const withEpss = dependency(
      'org.example:epss',
      '1.0.0',
      [
        vulnerability('CVE-2021-44228', 'CRITICAL', false, {
          score: 10.0,
          aliases: ['CVE-2021-44228'],
          epssScore: 0.023,
          epssPercentile: 0.92
        })
      ],
      'CRITICAL'
    )
    const {wrapper} = await mountWithReports([report([withEpss])])

    expect(wrapper.text()).toContain('2.3% EPSS')
    const badge = wrapper.findAll('.badge').find((b) => b.text().includes('EPSS'))
    expect(badge.attributes('title')).toContain('92nd percentile')
    expect(badge.attributes('title')).toContain('Highest available CVE EPSS: 2.3%')
    expect(badge.attributes('title')).toContain('not a combined probability for this advisory')
  })

  it('keeps a zero EPSS score distinct from missing data without requiring a percentile', async () => {
    const zero = dependency(
      'org.example:zero-epss',
      '1.0.0',
      [vulnerability('CVE-2026-1234', 'HIGH', false, {epssScore: 0, epssPercentile: null})],
      'HIGH'
    )
    const {wrapper} = await mountWithReports([report([zero])])
    const badge = wrapper.findAll('.badge').find((b) => b.text().includes('EPSS'))
    expect(badge.text()).toBe('0.0% EPSS')
    expect(badge.attributes('title')).toContain('Highest available CVE EPSS: 0.0%')
    expect(badge.attributes('title')).toContain('not a combined probability')
    expect(badge.attributes('title')).not.toContain('percentile')
  })

  it('omits the EPSS badge entirely when epssScore is null', async () => {
    const noEpss = dependency(
      'org.example:no-epss',
      '1.0.0',
      [vulnerability('GHSA-no-epss-0001', 'HIGH', false, {epssScore: null})],
      'HIGH'
    )
    const {wrapper} = await mountWithReports([report([noEpss])])

    expect(wrapper.text()).not.toContain('EPSS')
  })

  it('does not claim that no fix exists when OSV reports no fixed event', async () => {
    const noFix = dependency(
      'org.example:no-fix',
      '1.0.0',
      [vulnerability('GHSA-no-fix-0001', 'HIGH', false, {fixedVersions: [], fixAvailable: false})],
      'HIGH'
    )
    const {wrapper} = await mountWithReports([report([noFix])])

    expect(wrapper.text()).toContain('No fixed version reported by OSV')
  })

  it('surfaces malicious-package removal guidance instead of saying no fixed version was reported', async () => {
    const malicious = dependency(
      'org.mvnpm:posthog-node',
      '4.18.1',
      [
        vulnerability('MAL-2025-191470', 'CRITICAL', false, {
          summary:
            'Known malicious package: remove this dependency rather than upgrading it, and treat any machine that installed or ran it, and the credentials available there, as compromised. Malicious code in org.mvnpm:posthog-node (Maven)',
          details:
            'Known malicious package: remove this dependency rather than upgrading it.\n\nThis package contains malware.',
          fixedVersions: [],
          fixAvailable: false
        })
      ],
      'CRITICAL'
    )
    const {wrapper} = await mountWithReports([report([malicious])])

    expect(wrapper.text()).toContain('Malicious package — remove dependency; do not upgrade')
    expect(wrapper.text()).toContain('Known malicious package: remove this dependency rather than upgrading it')
    expect(wrapper.text()).not.toContain('No fixed version reported by OSV')
  })

  it('shows the upgrade target when a newer fixed version is available', async () => {
    const fixable = dependency(
      'org.example:fixable',
      '1.0.0',
      [vulnerability('GHSA-fixable-0001', 'HIGH', false, {fixedVersions: ['1.2.0'], fixAvailable: true})],
      'HIGH'
    )
    const {wrapper} = await mountWithReports([report([fixable])])

    expect(wrapper.text()).toContain('fixed in 1.2.0')
    expect(wrapper.text()).not.toContain('No fixed version reported by OSV')
  })

  it('does not claim the installed dependency is fixed when OSV still matched it as vulnerable', async () => {
    const alreadyFixed = dependency(
      'org.example:already-fixed',
      '2.0.0',
      [vulnerability('GHSA-already-fixed-0001', 'HIGH', false, {fixedVersions: ['1.5.0'], fixAvailable: false})],
      'HIGH'
    )
    const {wrapper} = await mountWithReports([report([alreadyFixed])])

    expect(wrapper.text()).toContain('No newer fixed version reported by OSV (reported: 1.5.0)')
    expect(wrapper.text()).not.toContain('already on a fixed version')
    expect(wrapper.text()).not.toContain('No fixed version reported by OSV')
  })

  it('warns that unidentified JARs were not scanned instead of presenting a clean result', async () => {
    const clean = dependency('org.example:clean', '1.0.0', [], 'NONE')
    const {wrapper} = await mountWithReports([
      report([clean], 0, 'SCANNED', {
        coverage: coverage({
          status: 'INCOMPLETE',
          archivesFound: 325,
          archivesIdentified: 186,
          archivesUnidentified: 139,
          unidentifiedArchives: ['spring-core-7.0.9.jar', 'tomcat-embed-core-11.0.24.jar']
        })
      })
    ])

    expect(wrapper.text()).toContain('139 of 325 JARs could not be identified and were not scanned')
    expect(wrapper.text()).toContain('Unidentified JARs')
    expect(wrapper.text()).toContain('cyclonedx-maven-plugin')
    // The jar names stay collapsed until asked for, and out of the scannable dependency table.
    expect(wrapper.text()).not.toContain('spring-core-7.0.9.jar')

    await wrapper
      .findAll('button')
      .find((button) => button.text().includes('Show unidentified JARs'))
      .trigger('click')

    expect(wrapper.text()).toContain('spring-core-7.0.9.jar')
    expect(wrapper.text()).toContain('tomcat-embed-core-11.0.24.jar')
    expect(wrapper.findAll('table tbody tr').map((row) => row.text())).not.toContain('spring-core-7.0.9.jar')
  })

  it('lists first-party module JARs without reporting them as a coverage gap', async () => {
    const clean = dependency('org.example:clean', '1.0.0', [], 'NONE')
    const {wrapper} = await mountWithReports([
      report([clean], 0, 'SCANNED', {
        coverage: coverage({
          status: 'COMPLETE',
          archivesFound: 333,
          archivesIdentified: 316,
          archivesUnidentified: 0,
          archivesFirstParty: 17,
          firstPartyArchives: ['cart.jar', 'order.jar'],
          firstPartyArchivesTruncated: true
        })
      })
    ])

    expect(wrapper.text()).toContain('17 application module JARs contain only this application')
    expect(wrapper.text()).toContain('17 application module JARs recognized as first-party.')
    expect(wrapper.text()).not.toContain('could not be identified and were not scanned')
    expect(wrapper.text()).not.toContain('cart.jar')

    const toggle = wrapper.findAll('button').find((button) => button.text().includes('Show first-party JARs'))
    expect(toggle.attributes('aria-expanded')).toBe('false')
    await toggle.trigger('click')

    expect(wrapper.text()).toContain('cart.jar')
    expect(wrapper.text()).toContain('order.jar')
    expect(wrapper.text()).toContain('Only the first 2 names are listed.')
    expect(wrapper.findAll('table tbody tr').map((row) => row.text())).not.toContain('cart.jar')
  })

  it('says first-party JAR names were omitted when the report carries none of them', async () => {
    const {wrapper} = await mountWithReports([
      report([], 0, 'SCANNED', {
        coverage: coverage({
          status: 'COMPLETE',
          archivesFound: 17,
          archivesIdentified: 0,
          archivesUnidentified: 0,
          archivesFirstParty: 17,
          firstPartyArchives: [],
          firstPartyArchivesTruncated: true
        })
      })
    ])

    expect(wrapper.text()).toContain('Their names were omitted from this response.')
    expect(wrapper.findAll('button').some((button) => button.text().includes('Show first-party JARs'))).toBe(false)
  })

  it('says the unidentified JAR list is bounded when the report truncated it', async () => {
    const {wrapper} = await mountWithReports([
      report([], 0, 'SCANNED', {
        coverage: coverage({
          status: 'INCOMPLETE',
          archivesFound: 400,
          archivesIdentified: 0,
          archivesUnidentified: 400,
          unidentifiedArchives: ['mystery-1.0.0.jar'],
          unidentifiedArchivesTruncated: true
        })
      })
    ])

    await wrapper
      .findAll('button')
      .find((button) => button.text().includes('Show unidentified JARs'))
      .trigger('click')

    expect(wrapper.text()).toContain('Only the first 1 names are listed.')
  })

  it('does not claim coverage it could not determine', async () => {
    const clean = dependency('org.example:clean', '1.0.0', [], 'NONE')
    const {wrapper} = await mountWithReports([
      report([clean], 0, 'SCANNED', {coverage: coverage({status: 'UNAVAILABLE'})})
    ])

    expect(wrapper.text()).toContain("could not enumerate this application's JARs")
    expect(wrapper.text()).not.toContain('could not be identified and were not scanned')
  })

  it('stays silent about coverage when every JAR was identified', async () => {
    const clean = dependency('org.example:clean', '1.0.0', [], 'NONE')
    const {wrapper} = await mountWithReports([report([clean])])

    expect(wrapper.text()).not.toContain('could not be identified and were not scanned')
    expect(wrapper.text()).not.toContain("could not enumerate this application's JARs")
  })

  it('renders without a coverage block, for a report produced before coverage existed', async () => {
    const clean = dependency('org.example:clean', '1.0.0', [], 'NONE')
    const legacy = report([clean])
    delete legacy.coverage
    const {wrapper} = await mountWithReports([legacy])

    expect(wrapper.text()).toContain('org.example:clean')
    expect(wrapper.text()).not.toContain('Unidentified JARs')
  })

  it('warns when the max-packages limit stopped some packages from being scanned', async () => {
    const clean = dependency('org.example:clean', '1.0.0', [], 'NONE')
    const {wrapper} = await mountWithReports([report([clean], 0, 'PARTIAL', {scan: {packagesSkipped: 75}})])

    expect(wrapper.text()).toContain('75 packages were not sent to OSV.dev')
    expect(wrapper.text()).toContain('bootui.vulnerabilities.max-packages')
  })

  it('links a CVE alias to NVD and a GHSA alias to GitHub Advisories', async () => {
    const aliased = dependency(
      'org.example:aliased',
      '1.0.0',
      [
        vulnerability('GHSA-aliased-0001', 'CRITICAL', false, {
          aliases: ['CVE-2021-44228', 'GHSA-aliased-0001']
        })
      ],
      'CRITICAL'
    )
    const {wrapper} = await mountWithReports([report([aliased])])

    const cveLink = wrapper.findAll('a').find((a) => a.text() === 'CVE-2021-44228')
    const ghsaLink = wrapper.findAll('a').find((a) => a.text() === 'GHSA-aliased-0001')
    expect(cveLink.attributes('href')).toBe('https://nvd.nist.gov/vuln/detail/CVE-2021-44228')
    expect(ghsaLink.attributes('href')).toBe('https://github.com/advisories/GHSA-aliased-0001')
  })

  describe('runtime reach', () => {
    function reach(status, overrides = {}) {
      return {
        status,
        reason: null,
        classesLoaded: 0,
        classesLoadedTotal: 0,
        loadedThisRun: false,
        firstRoute: null,
        loadedClasses: [],
        ...overrides
      }
    }

    const available = {
      available: true,
      unavailableReason: null,
      generation: 3,
      note: 'Runtime reach never changes a severity, score, or Scorecard penalty.'
    }

    function reachedDependencies() {
      const named = dependency(
        'org.yaml:snakeyaml',
        '1.26',
        [
          vulnerability('GHSA-named', 'HIGH', false, {
            advisorySymbols: ['org.yaml.snakeyaml.Yaml'],
            advisorySymbolSource: 'ADVISORY_TEXT',
            runtimeReach: reach('AFFECTED_CLASS_LOADED', {
              classesLoaded: 12,
              classesLoadedTotal: 12,
              loadedThisRun: true,
              loadedClasses: ['org.yaml.snakeyaml.Yaml']
            })
          })
        ],
        'HIGH'
      )
      named.runtimeReach = reach('AFFECTED_CLASS_LOADED', {
        classesLoaded: 12,
        classesLoadedTotal: 12,
        loadedThisRun: true,
        firstRoute: '/owners',
        loadedClasses: ['org.yaml.snakeyaml.Yaml']
      })
      const idle = dependency(
        'org.apache.commons:commons-text',
        '1.9',
        [vulnerability('GHSA-idle', 'CRITICAL')],
        'CRITICAL'
      )
      idle.runtimeReach = reach('NOT_LOADED')
      idle.vulnerabilities[0].runtimeReach = reach('NOT_LOADED')
      const unknown = dependency('org.webjars:jquery', '3.4.0', [vulnerability('GHSA-web', 'MEDIUM')], 'MEDIUM')
      unknown.runtimeReach = reach('UNKNOWN', {reason: 'A web-resource jar: its use is serving files.'})
      unknown.vulnerabilities[0].runtimeReach = unknown.runtimeReach
      return [named, idle, unknown]
    }

    it('shows a runtime reach column, its evidence, and a filter when the agent provides it', async () => {
      const {wrapper} = await mountWithReports([report(reachedDependencies(), 3, 'SCANNED', {runtimeReach: available})])

      expect(wrapper.findAll('th').map((th) => th.text())).toContain('Runtime reach')
      expect(wrapper.text()).toContain(available.note)
      const cells = wrapper.findAll('td.runtime-reach').map((td) => td.text())
      expect(cells).toHaveLength(3)
      expect(cells.join('|')).toContain('Named class loaded')
      expect(cells.join('|')).toContain('12 classes this run')
      expect(cells.join('|')).toContain('/owners')
      expect(cells.join('|')).toContain('Not loaded yet')
      expect(cells.join('|')).toContain('A web-resource jar')
      expect(wrapper.find('.runtime-reach__named').text()).toContain('Yaml')
      expect(wrapper.find('.runtime-reach__named').text()).toContain('from the advisory text')

      const filter = wrapper.find('select[aria-label="Filter by runtime reach"]')
      await filter.setValue('NOT_LOADED')
      expect(wrapper.findAll('td.runtime-reach').map((td) => td.text())).toEqual(['Not loaded yet'])
      await filter.setValue('LOADED_ANY')
      expect(wrapper.text()).toContain('org.yaml:snakeyaml')
      expect(wrapper.text()).not.toContain('org.apache.commons:commons-text')
      await filter.setValue('UNKNOWN')
      expect(wrapper.text()).toContain('org.webjars:jquery')
      expect(wrapper.text()).not.toContain('org.yaml:snakeyaml')
    })

    it('says once why no dependency can be shown as not loaded, and uses it for unknown rows', async () => {
      const dependencies = reachedDependencies()
      dependencies[1].runtimeReach = reach('UNKNOWN')
      dependencies[1].vulnerabilities[0].runtimeReach = reach('UNKNOWN')
      const {wrapper} = await mountWithReports([
        report(dependencies, 3, 'SCANNED', {
          runtimeReach: {...available, incompleteReason: 'The recorder is not running.'}
        })
      ])

      expect(wrapper.find('.runtime-reach-incomplete').text()).toContain(
        'No dependency can be shown as not loaded yet: The recorder is not running.'
      )
      const cells = wrapper.findAll('td.runtime-reach')
      const idle = cells.find((cell) => cell.text().startsWith('Unknown') && cell.text().includes('recorder'))
      expect(idle).toBeDefined()
    })

    it('hides the column and says why when rows carry no reach', async () => {
      const {wrapper} = await mountWithReports([
        report(reachedDependencies(), 3, 'SCANNED', {
          runtimeReach: {
            available: false,
            unavailableReason: 'Requires the BootUI agent: not attached.',
            generation: null,
            note: null
          }
        })
      ])

      expect(wrapper.findAll('th').map((th) => th.text())).not.toContain('Runtime reach')
      expect(wrapper.find('select[aria-label="Filter by runtime reach"]').exists()).toBe(false)
      expect(wrapper.find('.runtime-reach__named').exists()).toBe(false)
      expect(wrapper.text()).toContain('Runtime reach is not shown: Requires the BootUI agent: not attached.')
    })

    it('renders a report from a server without runtime reach unchanged', async () => {
      const {wrapper} = await mountWithReports([report(reachedDependencies(), 3)])

      expect(wrapper.findAll('th').map((th) => th.text())).not.toContain('Runtime reach')
      expect(wrapper.find('.runtime-reach-note').exists()).toBe(false)
    })

    it('scores the same report identically with and without runtime reach', async () => {
      const counts = [
        {severity: 'CRITICAL', count: 1},
        {severity: 'HIGH', count: 1},
        {severity: 'MEDIUM', count: 1},
        {severity: 'LOW', count: 0}
      ]
      const withReach = await mountWithReports([
        report(reachedDependencies(), 3, 'SCANNED', {runtimeReach: available, severityCounts: counts})
      ])
      const withReachScore = withReach.wrapper.find('.advisor-score-card').text()
      vi.unstubAllGlobals()
      const stripped = reachedDependencies().map((dependency) => ({
        ...dependency,
        runtimeReach: undefined,
        vulnerabilities: dependency.vulnerabilities.map((vulnerability) => ({
          ...vulnerability,
          runtimeReach: undefined
        }))
      }))
      const withoutReach = await mountWithReports([report(stripped, 3, 'SCANNED', {severityCounts: counts})])

      expect(withReach.wrapper.find('.advisor-summary__score').exists()).toBe(true)
      expect(withoutReach.wrapper.find('.advisor-score-card').text()).toBe(withReachScore)
    })
  })

  it('adapts button, privacy, truncation, candidate, and fix copy to a non-OSV scanner name', async () => {
    const dep = {
      ...dependency(
        'org.example:nexus-lib',
        '1.0.0',
        [vulnerability('sonatype-2026-0001', 'HIGH', false, {fixedVersions: [], fixAvailable: false})],
        'HIGH'
      ),
      assessment: {
        queryComplete: true,
        detailAssessmentComplete: false,
        unassessedAdvisoryIds: ['sonatype-2026-0002'],
        unassessedAdvisoryCount: 1
      }
    }
    const {wrapper} = await mountWithReports([
      report([dep], 1, 'PARTIAL', {
        scan: {
          scanner: 'Sonatype Nexus IQ',
          message: 'Scan completed against Sonatype Nexus IQ.',
          packagesSkipped: 2
        }
      })
    ])

    expect(wrapper.findAll('button').some((b) => b.text().includes('Scan dependencies with Sonatype Nexus IQ'))).toBe(
      true
    )
    expect(wrapper.text()).toContain(
      'BootUI only sends dependency package names and versions to Sonatype Nexus IQ when you click Scan.'
    )
    expect(wrapper.text()).toContain('2 packages were not sent to Sonatype Nexus IQ')
    expect(wrapper.text()).toContain('No fixed version reported by Sonatype Nexus IQ')
    expect(wrapper.text()).toContain('Sonatype Nexus IQ returned these IDs, but their details were not assessed.')
    expect(wrapper.text()).not.toContain('OSV')
  })

  it('toggles the scanning provider setup guide, switches provider tabs, and copies snippets', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', {
      value: {writeText},
      configurable: true
    })
    const {wrapper} = await mountWithReports([
      report([dependency('org.example:sample', '1.0.0', [], 'NONE')], 0, 'NOT_SCANNED')
    ])

    expect(wrapper.text()).toContain('Scanning provider: OSV.dev (default).')
    expect(wrapper.find('.alert-info p.mb-0.mt-2 code').text()).toBe('bootui.vulnerabilities.provider')
    expect(wrapper.text()).toContain('Providers are mutually exclusive')
    expect(wrapper.find('#vulnerability-provider-guide').exists()).toBe(false)

    const toggle = wrapper.findAll('button').find((b) => b.text() === 'Configure scanning provider')
    expect(toggle.attributes('aria-expanded')).toBe('false')
    await toggle.trigger('click')

    const guide = wrapper.get('#vulnerability-provider-guide')
    expect(toggle.attributes('aria-expanded')).toBe('true')
    const tabs = guide.findAll('[role="tab"]')
    expect(tabs.map((t) => t.text())).toEqual([
      'OSV.dev (default)',
      'Sonatype Nexus IQ',
      'OWASP Dependency-Track',
      'Snyk',
      'Custom SPI bean'
    ])
    expect(guide.text()).toContain('bootui.vulnerabilities.provider=osv')

    await tabs.find((tab) => tab.text().includes('OWASP Dependency-Track')).trigger('click')
    expect(guide.text()).toContain('bootui.vulnerabilities.provider=dependency-track')

    await guide
      .findAll('button')
      .find((b) => b.text().includes('Copy snippet'))
      .trigger('click')
    await flushPromises()
    expect(writeText).toHaveBeenCalledWith(expect.stringContaining('bootui.vulnerabilities.provider=dependency-track'))

    await guide.trigger('keydown', {key: 'Escape'})
    expect(wrapper.find('#vulnerability-provider-guide').exists()).toBe(false)
  })

  it('auto-opens the matching provider setup tab and surfaces the missing property when misconfigured', async () => {
    const {wrapper} = await mountWithReports([
      report([dependency('org.example:sample', '1.0.0', [], 'NONE')], 0, 'NOT_SCANNED', {
        scanningEnabled: false,
        scan: {
          scanner: 'Snyk',
          status: 'NOT_SCANNED',
          message:
            'Snyk scanning requires bootui.vulnerabilities.snyk.token (note: Snyk REST API access requires a Snyk Enterprise plan).'
        }
      })
    ])

    expect(wrapper.text()).toContain('Scanning is disabled by configuration.')
    expect(wrapper.text()).toContain('Snyk scanning requires bootui.vulnerabilities.snyk.token')
    const guide = wrapper.get('#vulnerability-provider-guide')
    expect(guide.get('[role="tab"][aria-selected="true"]').text()).toBe('Snyk')
    expect(guide.text()).toContain('bootui.vulnerabilities.snyk.org-id=')
  })
})
