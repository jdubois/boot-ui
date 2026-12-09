import {flushPromises, mount} from '@vue/test-utils'
import {afterEach, describe, expect, it, vi} from 'vitest'
import {ref} from 'vue'

import Security from './Security.vue'

function ruleResult(id, name, severity, status, violationCount = 0) {
  return {
    id,
    name,
    category: 'Authorization',
    severity,
    description: `${name} description.`,
    status,
    violationCount,
    sampleViolations: violationCount > 0 ? [`${id} detail`] : [],
    recommendation: `${name} recommendation.`,
    learnMoreUrl: 'https://example.com/security-check'
  }
}

function advisorReport(results, violationsFound = results.filter((result) => result.status === 'VIOLATION').length) {
  return {
    localOnly: true,
    evidence: {usable: true, coverageComplete: true, limitations: []},
    disclaimer: 'Security disclaimer.',
    filterChains: ['any request'],
    filterChainsAnalyzed: 1,
    rulesEvaluated: 37,
    violationsFound,
    severityCounts: [
      {severity: 'HIGH', count: severityCount(results, 'HIGH')},
      {severity: 'MEDIUM', count: severityCount(results, 'MEDIUM')},
      {severity: 'LOW', count: severityCount(results, 'LOW')},
      {severity: 'INFO', count: severityCount(results, 'INFO')}
    ],
    scan: {
      analyzer: 'BootUI Spring Security Advisor',
      status: 'SCANNED',
      message: 'Security Advisor completed.',
      scannedAt: 1_700_000_000_000,
      rulesEvaluated: 37,
      filterChainsAnalyzed: 1,
      violationsFound
    },
    results
  }
}

function severityCount(results, severity) {
  return results
    .filter((result) => result.status === 'VIOLATION' && result.severity === severity)
    .reduce((total, result) => total + result.violationCount, 0)
}

const RouterLinkStub = {
  props: ['to'],
  template: '<a :href="typeof to === \'string\' ? to : JSON.stringify(to)"><slot /></a>'
}

async function mountWithReport(report, {platform, panelsList} = {}) {
  vi.stubGlobal(
    'fetch',
    vi.fn(() => Promise.resolve(new Response(JSON.stringify(report), {status: 200})))
  )

  const global = {
    stubs: {RouterLink: RouterLinkStub},
    ...(platform || panelsList
      ? {provide: {panels: ref({platform: platform || 'spring-boot', panels: panelsList || []})}}
      : {})
  }
  const wrapper = mount(Security, {global})
  await flushPromises()
  return wrapper
}

describe('Security', () => {
  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it.each([true, false])(
    'keeps score 91 and forwards scan notes independently of scan status (%s)',
    async (incomplete) => {
      const report = advisorReport([ruleResult('SEC-1', 'Retained finding', 'MEDIUM', 'VIOLATION', 3)])
      report.evidence.coverageComplete = !incomplete
      report.evidence.limitations = incomplete ? ['Metadata unavailable.'] : []
      const wrapper = await mountWithReport(report)

      expect(wrapper.get('.advisor-summary__value').text()).toBe('91')
      expect(wrapper.get('.advisor-summary__metric--status .badge').text()).toBe('Results available')
      expect(wrapper.find('.advisor-summary__assessment').exists()).toBe(false)
      expect(wrapper.find('details.advisor-summary__notes').exists()).toBe(incomplete)
      if (incomplete) {
        expect(wrapper.get('details.advisor-summary__notes').element.open).toBe(false)
        expect(wrapper.get('details.advisor-summary__notes p').text()).toContain('Metadata unavailable.')
      }
    }
  )

  it('shows only advisor findings sorted by importance', async () => {
    const wrapper = await mountWithReport(
      advisorReport([
        ruleResult('SEC-AUTHZ-004', 'Informational ordering finding', 'INFO', 'VIOLATION', 2),
        ruleResult('SEC-HEAD-003', 'Passing header rule', 'LOW', 'PASS'),
        ruleResult('SEC-CSRF-002', 'Medium severity finding', 'MEDIUM', 'VIOLATION', 1),
        ruleResult('SEC-AUTHZ-002', 'High severity finding', 'HIGH', 'VIOLATION', 1)
      ])
    )

    expect(wrapper.text()).toContain('Results available')
    expect(wrapper.text()).toContain('3 violating rules, sorted by importance')
    expect(wrapper.text()).toContain('What happened:')
    expect(wrapper.text()).toContain('2 findings found for this rule.')
    expect(wrapper.text()).toContain('Learn more')
    expect(wrapper.text()).toContain('Filter chains analysed')
    expect(wrapper.text()).not.toContain('Passing header rule')
    expect(wrapper.findAll('.advisor-rule-title').map((title) => title.text())).toEqual([
      'High severity finding',
      'Medium severity finding',
      'Informational ordering finding'
    ])
  })

  it('shows an empty findings state when every evaluated rule passes', async () => {
    const wrapper = await mountWithReport(
      advisorReport([ruleResult('SEC-HEAD-003', 'Passing header rule', 'LOW', 'PASS')], 0)
    )

    expect(wrapper.text()).toContain('No Security Advisor findings')
    expect(wrapper.text()).not.toContain('Passing header rule')
  })

  it('renders Quarkus permission-policy copy when the platform is quarkus', async () => {
    const wrapper = await mountWithReport(
      advisorReport([ruleResult('SEC-AUTHZ-002', 'High severity finding', 'HIGH', 'VIOLATION', 1)]),
      {platform: 'quarkus'}
    )

    expect(wrapper.text()).toContain('Permission policies')
    expect(wrapper.text()).toContain('Heuristic Quarkus rules.')
    expect(wrapper.text()).not.toContain('Filter chains analysed')
    expect(wrapper.text()).not.toContain('Heuristic Spring Security rules.')
  })

  it('explains that a static-only report does not assess runtime security', async () => {
    const report = advisorReport([
      ruleResult('SEC-STATIC-001', 'No local static security analysis declared', 'INFO', 'VIOLATION', 1)
    ])
    report.scan = {
      ...report.scan,
      analyzer: 'BootUI Static Security Advisor',
      status: 'PARTIAL',
      message: 'Static analyzer configuration was not found. Runtime security was not assessed.'
    }
    report.evidence = {usable: false, coverageComplete: false, limitations: ['Runtime security was not assessed.']}
    report.filterChains = []
    report.filterChainsAnalyzed = 0
    report.rulesEvaluated = 1

    const wrapper = await mountWithReport(report)

    expect(wrapper.text()).toContain('Limited security declaration checks.')
    expect(wrapper.text()).toContain('Runtime security was not assessed.')
    expect(wrapper.text()).toContain('No local static security analysis declared')
    expect(wrapper.find('.advisor-summary__value').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('Heuristic Spring Security rules.')
  })

  it('counts endpoint-level INFO findings in the fallback without inventing unknown-policy evidence', async () => {
    const report = advisorReport([
      ruleResult('SEC-WS-001', 'Review declared WebSocket wildcard origins', 'INFO', 'VIOLATION', 3)
    ])
    report.scan.analyzer = 'BootUI Static Security Advisor'
    report.scan.status = 'PARTIAL'
    report.evidence = {usable: true, coverageComplete: false, limitations: ['WebSocket origin policy is unavailable.']}
    report.filterChains = []
    report.filterChainsAnalyzed = 0
    report.rulesEvaluated = 1
    const wrapper = await mountWithReport(report)
    expect(wrapper.text()).toContain('Limited security declaration checks.')
    expect(wrapper.get('.advisor-summary__value').text()).toBe('100')
    expect(wrapper.text()).toContain('3 findings found for this rule.')
    expect(wrapper.get('details.advisor-summary__notes p').text()).toContain('WebSocket origin policy is unavailable.')
    expect(report.violationsFound).toBe(1)
  })

  it('links to Pentesting in the info banner when available and hides the link when disabled', async () => {
    const enabledWrapper = await mountWithReport(advisorReport([]), {
      panelsList: [{id: 'pentesting', available: true, enabled: true}]
    })
    expect(enabledWrapper.get('a[href="/pentesting"]').text()).toContain('Open Pentesting')
    expect(enabledWrapper.text()).toContain('BOLA/BFLA')

    const disabledWrapper = await mountWithReport(advisorReport([]), {
      panelsList: [{id: 'pentesting', available: true, enabled: false}]
    })
    expect(disabledWrapper.find('a[href="/pentesting"]').exists()).toBe(false)
  })
})
