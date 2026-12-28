import {isPanelEnabled} from './panelNavigation.js'

const NOT_APPLICABLE_REASON = /\bnot applicable\b/i

export const availableOnlyPanels = new Set([
  'postgresql',
  'mysql',
  'oracle',
  'flyway',
  'liquibase',
  'data',
  'hibernate',
  'hibernate-statistics',
  'transactions',
  'kafka',
  'rabbitmq',
  'jms',
  'email',
  'websockets',
  'rest-client-trace',
  'cache',
  'scheduled',
  'fault-tolerance',
  'ai',
  'http-sessions',
  'spring-security',
  'devtools',
  'dev-services'
])

export function isPanelNotApplicable(panel) {
  return panel?.available === false && NOT_APPLICABLE_REASON.test(panel.unavailableReason ?? '')
}

export function isVisibleHomePanel(name, panelLookup) {
  const panel = panelLookup.get(name)
  if (name === 'build' || name === 'build-advisor') return isPanelEnabled(panel)
  if (isPanelNotApplicable(panel)) return false
  return !availableOnlyPanels.has(name) || panel?.available === true
}

export const homeGuide = [
  {
    id: 'understand',
    title: 'Understand this application',
    description: 'Explore how your application is configured, connected and put together.',
    icon: 'bi-sliders',
    topics: [
      {
        id: 'wiring',
        title: 'Configuration and wiring',
        description: 'Find effective settings, logger levels and created components.',
        panels: ['config', 'profile-diff', 'loggers', 'beans', 'conditions']
      },
      {
        id: 'web',
        title: 'HTTP routes and access rules',
        description: 'Find endpoints and see how access is configured.',
        panels: ['mappings', 'websockets', 'spring-security', 'security']
      },
      {
        id: 'data',
        title: 'Database setup and persistence',
        description: 'Explore connections, schema, repositories, entity mappings and migrations.',
        panels: [
          'database-connection-pools',
          'postgresql',
          'mysql',
          'oracle',
          'data',
          'hibernate',
          'flyway',
          'liquibase',
          'database-advisor'
        ]
      },
      {
        id: 'memory',
        title: 'Memory and JVM',
        description: 'Understand JVM sizing, inspect heap usage or choose a memory assessment.',
        panels: ['jvm-tuning', 'live-memory', 'memory']
      },
      {
        id: 'services',
        title: 'Application services',
        description: 'Discover health checks, clients, messaging, caching, scheduled work, resilience and AI.',
        panels: [
          'health',
          'rest-client-trace',
          'cache',
          'scheduled',
          'fault-tolerance',
          'websockets',
          'email',
          'kafka',
          'rabbitmq',
          'jms',
          'ai'
        ]
      },
      {
        id: 'local',
        title: 'Local development environment',
        description: 'Inspect development services, restart behavior and runtime instrumentation.',
        panels: ['dev-services', 'devtools', 'java-agent']
      },
      {
        id: 'tools',
        title: 'Explore without the browser',
        description: 'Use the same diagnostics from a terminal or a coding agent.',
        panels: ['cli', 'mcp-server']
      }
    ]
  },
  {
    id: 'behavior',
    title: 'Follow its behavior',
    description: 'Follow requests, investigate errors and understand what happens at runtime.',
    icon: 'bi-activity',
    topics: [
      {
        id: 'start',
        title: 'Where should I investigate first?',
        description: 'Start with recorded observations, recent activity, logs, exceptions or a health check.',
        panels: ['runtime-insights', 'activity', 'log-tail', 'exceptions', 'health']
      },
      {
        id: 'http',
        title: 'A request or downstream call',
        description: 'Follow incoming traffic, outgoing calls and their timing.',
        panels: [
          'http-exchanges',
          'activity',
          'traces',
          'rest-client-trace',
          'fault-tolerance',
          'http-probe',
          'mappings',
          'http-sessions',
          'websockets'
        ]
      },
      {
        id: 'errors',
        title: 'Errors or access failures',
        description: 'Find captured failures, logs and resilience behavior.',
        panels: ['exceptions', 'log-tail', 'loggers', 'security-logs', 'fault-tolerance']
      },
      {
        id: 'memory',
        title: 'Memory, CPU or concurrency',
        description: 'Inspect JVM resources or explicitly collect deeper evidence.',
        panels: ['live-memory', 'threads', 'heap-dump', 'metrics', 'jvm-tuning']
      },
      {
        id: 'database',
        title: 'Queries, transactions or database health',
        description: 'Follow recorded SQL and investigate database-specific behavior.',
        panels: [
          'sql-trace',
          'transactions',
          'hibernate-statistics',
          'postgresql',
          'mysql',
          'oracle',
          'database-connection-pools'
        ]
      },
      {
        id: 'messages',
        title: 'Messages or background work',
        description: 'Explore messaging, scheduled tasks, caches and AI activity.',
        panels: ['activity', 'email', 'kafka', 'rabbitmq', 'jms', 'websockets', 'scheduled', 'cache', 'ai']
      },
      {
        id: 'code',
        title: 'Startup or executed code',
        description: 'Find startup costs and, with the Java agent, the code that actually ran.',
        panels: ['startup', 'java-agent', 'code-paths', 'code-inventory', 'side-effects']
      }
    ]
  },
  {
    id: 'tune',
    title: 'Tune its performance',
    description: 'Speed up start-up and requests, right-size memory and compare runs.',
    icon: 'bi-graph-up-arrow',
    topics: [
      {
        id: 'startup',
        title: 'Start-up time',
        description: 'Find slow start-up steps and launch options that could start faster.',
        panels: ['jvm-tuning', 'startup', 'crac', 'graalvm']
      },
      {
        id: 'memory',
        title: 'Memory and garbage collection',
        description: 'Size the heap, choose a collector and find what retains memory.',
        panels: ['jvm-tuning', 'live-memory', 'memory', 'heap-dump']
      },
      {
        id: 'slow',
        title: 'Slow requests and hot code',
        description: 'Find where requests spend their time and which methods are hot.',
        panels: [
          'runtime-insights',
          'http-exchanges',
          'traces',
          'rest-client-trace',
          'cache',
          'ai',
          'code-paths',
          'threads',
          'metrics'
        ]
      },
      {
        id: 'database',
        title: 'Database throughput',
        description: 'Size connection pools and find costly queries and transactions.',
        panels: [
          'database-connection-pools',
          'sql-trace',
          'hibernate-statistics',
          'transactions',
          'postgresql',
          'mysql',
          'oracle',
          'database-advisor',
          'hibernate'
        ]
      },
      {
        id: 'compare',
        title: 'Before and after a change',
        description: 'Compare a baseline with a later run to confirm a gain or find a regression.',
        panels: ['code-paths', 'jvm-tuning', 'runtime-insights']
      }
    ]
  },
  {
    id: 'security',
    title: 'Test its security',
    description: 'Run penetration tests, review security configuration and check dependency risks.',
    icon: 'bi-shield-check',
    topics: [
      {
        id: 'probe',
        title: 'Penetration testing',
        description: 'Review the scope, then explicitly send bounded requests to this application only.',
        panels: ['pentesting', 'http-probe']
      },
      {
        id: 'posture',
        title: 'Security configuration and access rules',
        description: 'Review security findings, filter chains and recorded access events.',
        panels: [
          'security',
          'pentesting',
          'spring-security',
          'http-sessions',
          'security-logs',
          'tailscale-access',
          'side-effects'
        ]
      },
      {
        id: 'dependencies',
        title: 'Dependency risks',
        description: 'Check dependencies for known advisories; external lookups require an explicit action.',
        panels: ['vulnerabilities']
      }
    ]
  },
  {
    id: 'review',
    title: 'Review its code',
    description: 'Choose an assessment to find improvements in your code and configuration.',
    icon: 'bi-diagram-2',
    topics: [
      {
        id: 'start',
        title: 'Which assessment should I review?',
        description: 'Compare retained findings and see which assessments have run.',
        panels: ['overview']
      },
      {
        id: 'design',
        title: 'Architecture and API design',
        description: 'Review structure, HTTP contracts and framework practices.',
        panels: ['architecture', 'rest-api', 'spring']
      },
      {
        id: 'data',
        title: 'Persistence and memory practices',
        description: 'Review ORM mappings, database structure and memory findings.',
        panels: ['hibernate', 'database-advisor', 'memory']
      },
      {
        id: 'security',
        title: 'Security and dependency risks',
        description: 'Review security configuration findings and dependency advisories.',
        panels: ['security', 'vulnerabilities']
      },
      {
        id: 'deployment',
        title: 'Native images or checkpoint readiness',
        description: 'Review readiness for native compilation or checkpoint and restore.',
        panels: ['graalvm', 'crac']
      },
      {
        id: 'execution',
        title: 'Did my change run?',
        description: 'Use retained Java-agent evidence to explore execution and call paths.',
        panels: ['code-inventory', 'code-paths', 'side-effects']
      },
      {
        id: 'tools',
        title: 'Use the CLI or a coding assistant',
        description: 'Bring the investigation into your existing development workflow.',
        panels: ['cli', 'mcp-server']
      }
    ]
  },
  {
    id: 'build',
    title: 'Improve its build',
    description: 'Review Maven configuration and find where builds spend time.',
    icon: 'bi-hammer',
    panels: ['build-advisor', 'build']
  }
]

export const homeAgentGuide = {
  id: 'agents',
  title: 'Let your agent help',
  icon: 'bi-robot',
  description: 'Offload an investigation to your coding agent, with BootUI skills and step-by-step guides.',
  panels: ['mcp-server', 'cli'],
  resources: [
    {
      id: 'agent-skill',
      title: 'Give your agent the BootUI skill',
      description: 'Teach your agent to inspect the running application, propose focused fixes and verify the result.',
      paragraphs: [
        'Review the skill instructions before installing. Choose one of these methods; the skill installer detects supported coding assistants. Cursor and Claude Code users can also use their BootUI plugin.'
      ],
      commands: [
        {
          label: 'Install with the skill installer',
          text: 'npx skills add https://github.com/jdubois/boot-ui/tree/main/skills/bootui'
        },
        {
          label: 'Or use GitHub CLI 2.90 or later',
          text: 'gh skill preview jdubois/boot-ui skills/bootui\ngh skill install jdubois/boot-ui skills/bootui'
        }
      ],
      items: [],
      note: 'Use the MCP Server or Command Line panel to connect your workflow, or use plain HTTP. Agree on the permitted work: installing a skill does not authorize scans, external lookups or code changes.',
      documentationLabel: 'Skill installation documentation',
      href: 'https://www.julien-dubois.com/boot-ui/ai-agents#install-the-bootui-agent-skill'
    },
    {
      id: 'agent-playbooks',
      title: 'Choose an investigation guide',
      description:
        'Eight playbooks cover application checkups, databases, slow routes, errors, changed code, JVM performance, start-up time and security reviews.',
      paragraphs: [
        'Give your agent a concrete goal and ask it to start with existing evidence. The playbooks guide an investigation and propose a plan; agree on the scope before allowing new scans, reproductions or code changes.'
      ],
      commands: [],
      items: [
        {title: 'Application checkup', description: 'Find the most useful improvements.'},
        {title: 'Database efficiency', description: 'Investigate repeated SQL or transaction problems.'},
        {title: 'Slow endpoint', description: 'Explain a slow route.'},
        {
          title: 'Errors and hidden failures',
          description: 'Diagnose exceptions or errors behind successful responses.'
        },
        {title: 'Verify my changes', description: 'Check that changed code ran and had the intended effect.'},
        {title: 'JVM performance and memory', description: 'Investigate CPU, GC, retention, hangs or thread growth.'},
        {title: 'Start-up performance', description: 'Make start-up faster and measure the gain.'},
        {
          title: 'Security review',
          description: 'Review security findings, verify authorization/sink boundaries and confirm fixes.'
        }
      ],
      note: null,
      documentationLabel: 'Investigation playbook documentation',
      href: 'https://www.julien-dubois.com/boot-ui/ai-agents#application-improvement-playbooks'
    }
  ]
}

export const homePanelDescriptions = {
  overview: 'Compare cached advisor scores, findings and assessment coverage.',
  activity: 'Browse recent recorded work across the application.',
  'runtime-insights': 'Find useful observations, compare profiles and open the recorded evidence behind them.',
  architecture: 'Assess code structure, dependencies and architecture rules.',
  'rest-api': 'Review API design, endpoint contracts and error handling.',
  spring: 'Review framework-specific application practices.',
  'database-advisor': 'Assess database structure and schema practices.',
  'build-advisor': 'Run offline checks and review suggested Maven changes.',
  build: 'Explore recorded Maven timelines, tests and downloads.',
  hibernate: 'Review entity mappings, fetching and persistence practices.',
  memory: 'Review memory findings and their supporting evidence.',
  security: 'Assess the application security configuration.',
  pentesting: 'Review the attack surface and authorization matrix, then explicitly start bounded probes.',
  vulnerabilities: 'Inspect dependency advisories; external lookups require an explicit action.',
  health: 'Open health contributors and run their checks; some may contact dependencies.',
  'http-sessions': 'Inspect active server-side HTTP sessions.',
  metrics: 'Explore available measurements, counters and gauges.',
  'live-memory': 'Inspect current heap, non-heap and memory-pool usage.',
  'jvm-tuning': 'Get evidence-based heap, collector, start-up and container recommendations, and compare runs.',
  'heap-dump': 'Explicitly capture or inspect heap evidence when you need deeper analysis.',
  threads: 'Inspect thread states and explicitly acquire thread-stack evidence.',
  startup: 'Find which startup steps took time.',
  graalvm: 'Assess native-image readiness and review suggested artifacts.',
  crac: 'Assess checkpoint-and-restore readiness.',
  config: 'Inspect effective properties and their sources, with existing masking.',
  'profile-diff': 'Compare configuration across profiles.',
  loggers: 'Inspect loggers and, when permitted, adjust their levels.',
  beans: 'Explore registered components and their dependencies.',
  conditions: 'Understand why auto-configuration matched or did not match.',
  mappings: 'Find HTTP routes and their handlers.',
  'database-connection-pools': 'Inspect JDBC pools, their live usage and pool sizing guidance.',
  postgresql: 'Explicitly inspect PostgreSQL operational evidence.',
  mysql: 'Explicitly inspect MySQL operational evidence.',
  oracle: 'Explicitly inspect pack-free Oracle operational evidence.',
  'sql-trace': 'Inspect recorded JDBC statements and their timing.',
  transactions: 'Follow recorded transaction boundaries, commits and rollbacks.',
  'hibernate-statistics': 'Inspect ORM statistics when collection is enabled.',
  data: 'Explore Spring Data repositories and query methods.',
  flyway: 'Inspect migration history; migration actions remain explicit.',
  liquibase: 'Inspect changesets; update actions remain explicit.',
  'spring-security': 'Inspect filter chains and configured access rules.',
  'security-logs': 'Inspect recorded authentication and access events.',
  scheduled: 'Explore scheduled jobs and their recorded executions.',
  'rest-client-trace': 'Inspect recorded outgoing HTTP calls.',
  'fault-tolerance': 'Inspect retries, circuit breakers and resilience configuration.',
  websockets: 'Explore WebSocket connections and supported messaging activity.',
  ai: 'Inspect supported AI framework configuration and recorded activity.',
  cache: 'Inspect configured caches and available statistics.',
  email: 'Inspect captured development email and mail integration.',
  kafka: 'Explore Kafka integration and recorded messaging activity.',
  rabbitmq: 'Explore RabbitMQ integration and recorded messaging activity.',
  jms: 'Explore JMS integration and recorded messaging activity.',
  traces: 'Follow recorded spans and request timing.',
  'log-tail': 'Read captured application log output.',
  exceptions: 'Explore captured exception groups and occurrences.',
  'http-exchanges': 'Inspect retained incoming HTTP requests and responses.',
  'http-probe': 'Compose and explicitly send a bounded HTTP request.',
  'java-agent': 'Inspect agent setup and control permitted runtime sensors.',
  'code-paths': 'Explore and compare recorded method paths and their timing; requires the Java agent.',
  'code-inventory': 'See observed execution and change evidence; requires the Java agent.',
  'side-effects': 'Inspect recorded side effects; requires the Java agent.',
  'mcp-server': 'Connect a coding agent to the local, opt-in diagnostic tools.',
  cli: 'Use BootUI diagnostics from the command line.',
  'tailscale-access': 'Check how requests reach BootUI and review the Tailscale identity guard.',
  devtools: 'Inspect Spring Boot DevTools restart, classpath watcher and property defaults.',
  'dev-services': 'Inspect local development-service integrations.'
}
