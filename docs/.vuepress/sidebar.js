import fs from 'node:fs'
import path from 'node:path'
import {fileURLToPath} from 'node:url'
import {isRepositoryOnly, toDocLink} from './doc-links.js'

const docsRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
/* JVM-TUNING-CHECKS.md is excluded from the build in config.js, so it must not fall through to the
   "Additional docs" catch-all group either. PRIVACY.md is a site-legal page pinned to the bottom of
   the sidebar by hand, so it must not be picked up by the catch-all as well. */
const hiddenDocs = ['README.md', 'JVM-TUNING-CHECKS.md', 'PRIVACY.md']

/* Sidebar labels only. Page titles stay long-form; the group heading already supplies the context
   these labels would otherwise repeat. */
const sidebarLabels = {
  'guides/README.md': 'All guides',
  'guides/spring-boot-auto-configuration.md': 'Missing beans',
  'guides/spring-cacheable.md': 'Cache misses',
  'guides/spring-boot-startup.md': 'Spring Boot startup',
  'guides/errors-behind-http-200.md': 'Errors behind HTTP 200',
  'guides/transactional-event-listener.md': 'Skipped event listeners',
  'guides/work-after-response.md': 'Work after the response',
  'guides/webflux-blocking-calls.md': 'Blocking calls in WebFlux',
  'guides/hibernate-lazy-loading.md': 'Lazy loading and OSIV',
  'guides/hibernate-batching.md': 'Hibernate batching',
  'guides/java-memory-usage.md': 'High memory usage',
  'guides/java-thread-contention.md': 'Contention and deadlocks',
  'guides/java-side-effects.md': 'Unexpected side effects',
  'guides/verify-ai-code-changes.md': 'Verify AI code changes',
  'guides/performance-regressions-ci.md': 'Query budgets in CI',
  'guides/faster-maven-builds.md': 'Faster Maven builds',
  'guides/hibernate-n-plus-one.md': 'Hibernate N+1 queries',
  'guides/spring-boot-properties.md': 'Property precedence',
  'guides/spring-transactional.md': 'Transaction boundaries',
  'guides/understand-spring-boot.md': 'Explore an unfamiliar app',
  'guides/slow-rest-endpoints.md': 'Slow REST endpoints',
  'guides/java-ai-agents.md': 'AI agents and runtime data',
  'guides/jvm-tuning.md': 'JVM tuning',
  'guides/connection-pool-tuning.md': 'Connection pool tuning',
  'guides/spring-security-best-practices.md': 'Spring Security best practices',
  'guides/spring-security-pitfalls.md': 'Spring Security pitfalls',
  'workshop/README.md': 'Workshop overview',
  'workshop/00-runtime-understanding.md': '00 - Runtime understanding',
  'workshop/01-setup-and-tooling.md': '01 - Setup and tooling',
  'workshop/02-configuration-and-wiring.md': '02 - Configuration and wiring',
  'workshop/03-runtime-journal.md': '03 - Runtime journal',
  'workshop/04-runtime-insights.md': '04 - Runtime Insights',
  'workshop/05-java-instrumentation.md': '05 - Java instrumentation',
  'workshop/06-assessment-and-impact.md': '06 - Assessment and impact',
  'workshop/07-agent-change-loop.md': '07 - Agent change loop',
  'workshop/08-going-further.md': '08 - Going further',
  'workshop/participant-worksheet.md': 'Participant worksheet',
  'workshop/appendix-a-prompts.md': 'A - Prompts',
  'workshop/appendix-b-troubleshooting.md': 'B - Troubleshooting',
  'workshop/appendix-c-frameworks.md': 'C - Frameworks',
  'workshop/appendix-d-extensions.md': 'D - Extensions',
  'features/README.md': 'All features',
  'setup/webflux.md': 'Spring WebFlux',
  'setup/quarkus.md': 'Quarkus',
  'setup/standalone.md': 'Plain Java',
  'setup/java-agent.md': 'Java agent',
  'setup/build-tools.md': 'Maven and Gradle',
  'QUARKUS-SUPPORT.md': 'Quarkus design notes',
  'WEBFLUX-SUPPORT.md': 'WebFlux design notes',
  'SPECIFICATION.md': 'Specification',
  'PLAN.md': 'Roadmap',
  'PLAN-v2.md': '2.0 design record',
  'PROPERTIES.md': 'Properties',
  'REPOSITORY.md': 'Repository',
  'WORKS-WITH.md': 'BootUI family',
  'CLI.md': 'Command line',
  'CI.md': 'GitHub Actions and GitLab CI',
  'ci/framework-tests.md': 'Framework-managed CI tests',
  'ci/reference.md': 'CI reference',
  'V2-EARLY-ADOPTERS.md': '2.0 early-adopter record',
  'V2-VALIDATION-REPORT.md': 'v2 validation report',
  'RUNTIME-INSIGHTS-VALIDATION.md': 'Runtime Insights validation',
  'V2-RELEASE.md': 'Releasing 2.0',
  'KNOWN-LIMITATIONS.md': 'Known limitations'
}

const featureDocs = [
  'features/README.md',
  'features/scorecard.md',
  'features/live-activity.md',
  'features/runtime-insights.md',
  'features/advisors.md',
  'features/runtime.md',
  'features/configuration.md',
  'features/database.md',
  'features/security.md',
  'features/services.md',
  'features/diagnostics.md',
  'features/java-agent.md',
  'features/developer-tools.md'
]

const groups = [
  {
    text: 'Get started',
    docs: [
      'TRY-SAMPLE-APP.md',
      'SETUP.md',
      'setup/webflux.md',
      'setup/quarkus.md',
      'setup/standalone.md',
      'CI.md',
      'setup/java-agent.md',
      'setup/build-tools.md',
      'setup/activation.md',
      'setup/environments.md',
      'setup/troubleshooting.md'
    ]
  },
  {
    text: 'Features',
    docs: featureDocs
  },
  {
    text: 'Workshop',
    docs: [
      'workshop/README.md',
      'workshop/00-runtime-understanding.md',
      'workshop/01-setup-and-tooling.md',
      'workshop/02-configuration-and-wiring.md',
      'workshop/03-runtime-journal.md',
      'workshop/04-runtime-insights.md',
      'workshop/05-java-instrumentation.md',
      'workshop/06-assessment-and-impact.md',
      'workshop/07-agent-change-loop.md',
      'workshop/08-going-further.md',
      'workshop/participant-worksheet.md',
      'workshop/appendix-a-prompts.md',
      'workshop/appendix-b-troubleshooting.md',
      'workshop/appendix-c-frameworks.md',
      'workshop/appendix-d-extensions.md'
    ]
  },
  {
    text: 'Guides',
    docs: [
      'guides/README.md',
      'guides/understand-spring-boot.md',
      'guides/spring-boot-properties.md',
      'guides/spring-boot-auto-configuration.md',
      'guides/spring-cacheable.md',
      'guides/spring-boot-startup.md',
      'guides/slow-rest-endpoints.md',
      'guides/errors-behind-http-200.md',
      'guides/transactional-event-listener.md',
      'guides/work-after-response.md',
      'guides/webflux-blocking-calls.md',
      'guides/hibernate-n-plus-one.md',
      'guides/hibernate-lazy-loading.md',
      'guides/hibernate-batching.md',
      'guides/spring-transactional.md',
      'guides/connection-pool-tuning.md',
      'guides/java-memory-usage.md',
      'guides/jvm-tuning.md',
      'guides/java-thread-contention.md',
      'guides/java-side-effects.md',
      'guides/spring-security-best-practices.md',
      'guides/spring-security-pitfalls.md',
      'guides/java-ai-agents.md',
      'guides/verify-ai-code-changes.md',
      'guides/performance-regressions-ci.md',
      'guides/faster-maven-builds.md'
    ]
  },
  {
    text: 'Reference',
    docs: [
      'PROPERTIES.md',
      'FRAMEWORK-SUPPORT.md',
      'AI-AGENTS.md',
      'CLI.md',
      'ci/framework-tests.md',
      'ci/reference.md',
      'WORKS-WITH.md',
      'KNOWN-LIMITATIONS.md'
    ]
  },
  {
    text: 'Diagnostic checks',
    collapsed: true,
    trimChecksSuffix: true,
    docs: [
      'ARCHITECTURE-CHECKS.md',
      'REST-API-CHECKS.md',
      'SPRING-CHECKS.md',
      'HIBERNATE-CHECKS.md',
      'DATABASE-ADVISOR-CHECKS.md',
      'SECURITY-CHECKS.md',
      'VULNERABILITIES-CHECKS.md',
      'MEMORY-CHECKS.md',
      'BUILD-CHECKS.md',
      'PENTEST-CHECKS.md',
      'GRAALVM-READINESS-CHECKS.md',
      'CRAC-READINESS-CHECKS.md',
      'QUARKUS-ADVISOR-CHECKS.md',
      'QUARKUS-CHECKS.md'
    ]
  },
  {
    text: 'Contributing',
    collapsed: true,
    docs: [
      'REPOSITORY.md',
      'SPECIFICATION.md',
      'PLAN.md',
      'PLAN-v2.md',
      'V2-EARLY-ADOPTERS.md',
      'V2-VALIDATION-REPORT.md',
      'RUNTIME-INSIGHTS-VALIDATION.md',
      'V2-RELEASE.md',
      'QUARKUS-SUPPORT.md',
      'WEBFLUX-SUPPORT.md'
    ]
  }
]

export function createDocsSidebar() {
  const markdownFiles = listMarkdownFiles(docsRoot)
  const routedDocs = new Set(groups.flatMap((group) => group.docs))
  const remainingDocs = markdownFiles.filter(
    (file) => !hiddenDocs.includes(file) && !routedDocs.has(file) && !isRepositoryOnly(file)
  )

  return [
    ...groups.map((group) => ({
      text: group.text,
      collapsible: true,
      ...(group.collapsed ? {collapsed: true} : {}),
      children: group.docs
        .filter((file) => markdownFiles.includes(file))
        .map((file) => toSidebarItem(file, group.trimChecksSuffix))
    })),
    ...(remainingDocs.length
      ? [
          {
            text: 'Additional docs',
            collapsible: true,
            children: remainingDocs.map((file) => toSidebarItem(file))
          }
        ]
      : []),
    // Consent stays withdrawable once the banner is gone, so the privacy page keeps a permanent
    // entry point. It sits last, on its own, because it is site-legal rather than documentation.
    toSidebarItem('PRIVACY.md')
  ]
}

function listMarkdownFiles(root, directory = '') {
  return fs
    .readdirSync(path.join(root, directory), {withFileTypes: true})
    .flatMap((entry) => {
      if (entry.name === '.vuepress' || entry.name === 'node_modules') {
        return []
      }

      const relativePath = directory ? `${directory}/${entry.name}` : entry.name
      if (entry.isDirectory()) {
        return listMarkdownFiles(root, relativePath)
      }

      return entry.isFile() && entry.name.endsWith('.md') ? [relativePath] : []
    })
    .sort((left, right) => left.localeCompare(right))
}

function toSidebarItem(file, trimChecksSuffix = false) {
  const text = sidebarLabels[file] ?? readTitle(file)
  return {
    text: trimChecksSuffix ? text.replace(/\s+checks$/i, '') : text,
    link: toDocLink(file)
  }
}

function readTitle(file) {
  const content = fs.readFileSync(path.join(docsRoot, file), 'utf8')
  // Frontmatter comments are also `#`-prefixed lines, so the title has to be looked for after the
  // frontmatter block rather than from the top of the file.
  const heading = stripFrontmatter(content).match(/^#\s+(.+)$/m)
  return heading ? heading[1].trim() : file.replace(/\.md$/, '').replaceAll('-', ' ')
}

function stripFrontmatter(content) {
  const match = content.match(/^---\r?\n[\s\S]*?\r?\n---\r?\n/)
  return match ? content.slice(match[0].length) : content
}
