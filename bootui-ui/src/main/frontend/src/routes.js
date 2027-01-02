import Home from './views/Home.vue'

const Overview = () => import('./views/Overview.vue')
const Beans = () => import('./views/Beans.vue')
const Conditions = () => import('./views/Conditions.vue')
const Config = () => import('./views/Config.vue')
const Mappings = () => import('./views/Mappings.vue')
const Health = () => import('./views/Health.vue')
const HttpSessions = () => import('./views/HttpSessions.vue')
const Loggers = () => import('./views/Loggers.vue')
const DatabaseConnectionPools = () => import('./views/DatabaseConnectionPools.vue')
const DatabaseAdvisor = () => import('./views/DatabaseAdvisor.vue')
const BuildAdvisor = () => import('./views/BuildAdvisor.vue')
const Build = () => import('./views/Build.vue')
const PostgreSql = () => import('./views/PostgreSql.vue')
const MySql = () => import('./views/MySql.vue')
const Oracle = () => import('./views/Oracle.vue')
const SqlTrace = () => import('./views/SqlTrace.vue')
const Transactions = () => import('./views/Transactions.vue')
const RestClientTrace = () => import('./views/RestClientTrace.vue')
const WebSockets = () => import('./views/WebSockets.vue')
const Data = () => import('./views/Data.vue')
const Hibernate = () => import('./views/Hibernate.vue')
const HibernateStatistics = () => import('./views/HibernateStatistics.vue')
const Flyway = () => import('./views/Flyway.vue')
const Liquibase = () => import('./views/Liquibase.vue')
const Startup = () => import('./views/Startup.vue')
const FaultTolerance = () => import('./views/FaultTolerance.vue')
const Scheduled = () => import('./views/Scheduled.vue')
const HttpProbe = () => import('./views/HttpProbe.vue')
const Pentesting = () => import('./views/Pentesting.vue')
const Architecture = () => import('./views/Architecture.vue')
const RestApi = () => import('./views/RestApi.vue')
const GraalVm = () => import('./views/GraalVm.vue')
const Crac = () => import('./views/Crac.vue')
const LogTail = () => import('./views/LogTail.vue')
const Exceptions = () => import('./views/Exceptions.vue')
const HttpExchanges = () => import('./views/HttpExchanges.vue')
const ProfileDiff = () => import('./views/ProfileDiff.vue')
const SpringCache = () => import('./views/SpringCache.vue')
const SpringSecurity = () => import('./views/SpringSecurity.vue')
const Spring = () => import('./views/Spring.vue')
const Security = () => import('./views/Security.vue')
const SecurityLogs = () => import('./views/SecurityLogs.vue')
const LiveMemory = () => import('./views/LiveMemory.vue')
const JvmTuning = () => import('./views/JvmTuning.vue')
const HeapDump = () => import('./views/HeapDump.vue')
const Threads = () => import('./views/Threads.vue')
const Memory = () => import('./views/Memory.vue')
const Metrics = () => import('./views/Metrics.vue')
const Dependencies = () => import('./views/Dependencies.vue')
const DevServices = () => import('./views/DevServices.vue')
const DevTools = () => import('./views/DevTools.vue')
const Traces = () => import('./views/Traces.vue')
const Ai = () => import('./views/Ai.vue')
const McpServer = () => import('./views/McpServer.vue')
const TailscaleAccess = () => import('./views/TailscaleAccess.vue')
const Cli = () => import('./views/Cli.vue')
const JavaAgent = () => import('./views/JavaAgent.vue')
const CodeInventory = () => import('./views/CodeInventory.vue')
const CodePaths = () => import('./views/CodePaths.vue')
const SideEffects = () => import('./views/SideEffects.vue')
const LiveActivity = () => import('./views/LiveActivity.vue')
const RuntimeInsights = () => import('./views/RuntimeInsights.vue')
const Email = () => import('./views/Email.vue')
const Kafka = () => import('./views/Kafka.vue')
const RabbitMQ = () => import('./views/RabbitMQ.vue')
const Jms = () => import('./views/Jms.vue')
const NotFound = () => import('./views/NotFound.vue')

export const groups = {
  home: 'home',
  advisors: 'advisors',
  runtime: 'runtime',
  configuration: 'configuration',
  database: 'database',
  security: 'security',
  services: 'services',
  diagnostics: 'diagnostics',
  agent: 'agent',
  developerTools: 'developer-tools'
}

/** @type {import('vue-router').RouteRecordRaw[]} */
export const routes = [
  {path: '/', redirect: '/home'},
  {
    path: '/home',
    name: 'home',
    component: Home,
    meta: {
      group: groups.home,
      icon: 'bi-house',
      title: 'Home',
      uiOnly: true,
      shortcut: 'ho',
      keywords: ['start', 'guide', 'explore', 'help', 'understand', 'find a panel']
    }
  },
  {
    path: '/scorecard',
    name: 'overview',
    component: Overview,
    meta: {
      group: groups.home,
      icon: 'bi-speedometer2',
      title: 'Scorecard',
      shortcut: 'sco',
      keywords: ['overview', 'dashboard', 'summary', 'score', 'findings', 'advisors']
    }
  },
  {
    path: '/activity',
    name: 'activity',
    component: LiveActivity,
    meta: {
      group: groups.home,
      icon: 'bi-broadcast',
      title: 'Live Activity',
      shortcut: 'la',
      keywords: ['realtime', 'live', 'stream', 'feed', 'events', 'recent', 'async', 'executor', 'handoff']
    }
  },
  {
    path: '/runtime-insights',
    name: 'runtime-insights',
    component: RuntimeInsights,
    meta: {
      group: groups.home,
      icon: 'bi-lightbulb',
      title: 'Runtime Insights',
      shortcut: 'ri',
      keywords: [
        'insights',
        'why slow',
        'slow',
        'new exceptions',
        'what changed',
        'impact',
        'compare',
        'blocking',
        'tokens',
        'open session',
        'connections',
        'n+1',
        'observations',
        'auto-flush',
        'persistence context'
      ]
    }
  },
  {
    path: '/architecture',
    name: 'architecture',
    component: Architecture,
    meta: {
      group: groups.advisors,
      icon: 'bi-diagram-2',
      title: 'Architecture',
      shortcut: 'ar',
      keywords: [
        'archunit',
        'layers',
        'layering',
        'packages',
        'cycles',
        'coupling',
        'dependencies',
        'structure',
        'design',
        'hygiene'
      ]
    }
  },
  {
    path: '/rest-api',
    name: 'rest-api',
    component: RestApi,
    meta: {
      group: groups.advisors,
      icon: 'bi-signpost-split',
      title: 'REST API',
      shortcut: 'ra',
      keywords: [
        'rest',
        'controllers',
        'endpoints',
        'routes',
        'openapi',
        'swagger',
        'springdoc',
        'dto',
        'pagination',
        'versioning',
        'status codes',
        'api design'
      ]
    }
  },
  {
    path: '/spring',
    name: 'spring',
    component: Spring,
    meta: {
      group: groups.advisors,
      icon: 'bi-boxes',
      title: 'Spring',
      titleByPlatform: {quarkus: 'Quarkus'},
      shortcut: 'sr',
      keywords: [
        'context',
        'beans',
        'wiring',
        'environment',
        'profiles',
        'virtual threads',
        'actuator',
        'framework',
        'runtime'
      ]
    }
  },
  {
    path: '/database-advisor',
    name: 'database-advisor',
    component: DatabaseAdvisor,
    meta: {
      group: groups.advisors,
      icon: 'bi-hdd-rack',
      title: 'Database',
      shortcut: 'da',
      keywords: [
        'schema',
        'indexes',
        'index',
        'foreign key',
        'primary key',
        'postgres',
        'mysql',
        'oracle',
        'discrepancy',
        'jdbc metadata'
      ]
    }
  },
  {
    path: '/hibernate',
    name: 'hibernate',
    component: Hibernate,
    meta: {
      group: groups.advisors,
      icon: 'bi-database-gear',
      title: 'Hibernate',
      shortcut: 'hb',
      keywords: [
        'jpa',
        'orm',
        'entities',
        'persistence',
        'n+1',
        'fetch',
        'lazy',
        'eager',
        'ddl-auto',
        'cascade',
        'repositories',
        'mapping'
      ]
    }
  },
  {
    path: '/memory',
    name: 'memory',
    component: Memory,
    meta: {
      group: groups.advisors,
      icon: 'bi-clipboard2-pulse',
      title: 'Memory',
      shortcut: 'mm',
      keywords: [
        'heap',
        'gc',
        'garbage collection',
        'metaspace',
        'oom',
        'out of memory',
        'leak',
        'deadlock',
        'pools',
        'footprint'
      ]
    }
  },
  {
    path: '/security',
    name: 'security',
    component: Security,
    meta: {
      group: groups.advisors,
      icon: 'bi-shield-check',
      title: 'Security',
      shortcut: 'sc',
      keywords: [
        'auth',
        'authentication',
        'authorization',
        'csrf',
        'cors',
        'jwt',
        'oauth',
        'oauth2',
        'headers',
        'hardening',
        'password',
        'filter chain',
        'owasp',
        'top 10'
      ]
    }
  },
  {
    path: '/dependencies',
    name: 'vulnerabilities',
    component: Dependencies,
    meta: {
      group: groups.advisors,
      icon: 'bi-stack',
      title: 'Dependencies',
      shortcut: 'de',
      keywords: ['cve', 'osv', 'dependencies', 'deps', 'supply chain', 'advisories', 'sca', 'known vulnerabilities']
    }
  },
  {
    path: '/build-advisor',
    name: 'build-advisor',
    component: BuildAdvisor,
    meta: {
      group: groups.advisors,
      icon: 'bi-wrench-adjustable',
      title: 'Maven Build',
      shortcut: 'ba',
      keywords: ['build checks', 'plugins', 'build cache'],
      keywordsByTitle: {
        'Maven Build': ['pom.xml', 'mvnw'],
        'Gradle Build': ['build.gradle.kts', 'settings.gradle.kts', 'gradle.properties', 'gradlew']
      }
    }
  },
  {
    path: '/jvm-tuning',
    name: 'jvm-tuning',
    component: JvmTuning,
    meta: {
      group: groups.runtime,
      icon: 'bi-sliders2-vertical',
      title: 'JVM Tuning',
      shortcut: 'jv',
      keywords: [
        'jvm args',
        'flags',
        'xmx',
        'xms',
        'sizing',
        'kubernetes',
        'container',
        'virtual threads',
        'ram percentage',
        'java options',
        'tuning',
        'startup',
        'aot',
        'cds'
      ]
    }
  },
  {
    path: '/health',
    name: 'health',
    component: Health,
    meta: {
      group: groups.runtime,
      icon: 'bi-heart-pulse',
      title: 'Health',
      shortcut: 'hl',
      keywords: ['actuator', 'status', 'liveness', 'readiness', 'up', 'down', 'indicators', 'checks']
    }
  },
  {
    path: '/http-sessions',
    name: 'http-sessions',
    component: HttpSessions,
    meta: {
      group: groups.runtime,
      icon: 'bi-cookie',
      title: 'HTTP Sessions',
      shortcut: 'hs',
      keywords: ['sessions', 'tomcat', 'cookies', 'jsessionid', 'attributes']
    }
  },
  {
    path: '/metrics',
    name: 'metrics',
    component: Metrics,
    meta: {
      group: groups.runtime,
      icon: 'bi-activity',
      title: 'Metrics',
      shortcut: 'mt',
      keywords: ['micrometer', 'meters', 'gauges', 'counters', 'measurements', 'charts', 'telemetry']
    }
  },
  {
    path: '/live-memory',
    name: 'live-memory',
    component: LiveMemory,
    meta: {
      group: groups.runtime,
      icon: 'bi-memory',
      title: 'Live Memory',
      shortcut: 'lm',
      keywords: ['heap', 'non-heap', 'pools', 'usage', 'ram', 'memory usage']
    }
  },
  {
    path: '/heap-dump',
    name: 'heap-dump',
    component: HeapDump,
    meta: {
      group: groups.runtime,
      icon: 'bi-file-earmark-binary',
      title: 'Heap Dump',
      shortcut: 'hd',
      keywords: ['hprof', 'dump', 'memory leak', 'retention', 'histogram']
    }
  },
  {
    path: '/threads',
    name: 'threads',
    component: Threads,
    meta: {
      group: groups.runtime,
      icon: 'bi-list-task',
      title: 'Threads',
      shortcut: 'th',
      keywords: ['thread dump', 'stack trace', 'deadlock', 'blocked', 'runnable', 'virtual threads']
    }
  },
  {
    path: '/startup',
    name: 'startup',
    component: Startup,
    meta: {
      group: groups.runtime,
      icon: 'bi-bar-chart-steps',
      title: 'Startup Timeline',
      shortcut: 'su',
      keywords: ['startup', 'boot time', 'slow startup', 'bean init', 'timeline', 'cold start']
    }
  },
  {
    path: '/graalvm',
    name: 'graalvm',
    component: GraalVm,
    meta: {
      group: groups.runtime,
      icon: 'bi-rocket-takeoff',
      title: 'GraalVM',
      shortcut: 'gv',
      keywords: ['native image', 'aot', 'reachability', 'reflection', 'native', 'distroless', 'dockerfile', 'graal']
    }
  },
  {
    path: '/crac',
    name: 'crac',
    component: Crac,
    meta: {
      group: groups.runtime,
      icon: 'bi-camera',
      title: 'CRaC',
      shortcut: 'cr',
      keywords: ['checkpoint', 'restore', 'coordinated restore', 'fast startup', 'snapshot']
    }
  },
  {
    path: '/config',
    name: 'config',
    component: Config,
    meta: {
      group: groups.configuration,
      icon: 'bi-sliders',
      title: 'Configuration',
      shortcut: 'cf',
      keywords: [
        'config',
        'properties',
        'env',
        'environment',
        'yaml',
        'application.properties',
        'overrides',
        'settings',
        'values'
      ]
    }
  },
  {
    path: '/profile-diff',
    name: 'profile-diff',
    component: ProfileDiff,
    meta: {
      group: groups.configuration,
      icon: 'bi-layers',
      title: 'Profile Diff',
      shortcut: 'pd',
      keywords: ['profiles', 'compare', 'diff', 'environment diff']
    }
  },
  {
    path: '/loggers',
    name: 'loggers',
    component: Loggers,
    meta: {
      group: groups.configuration,
      icon: 'bi-journal-text',
      title: 'Loggers',
      shortcut: 'lg',
      keywords: ['log level', 'logging', 'levels', 'debug', 'logback', 'slf4j']
    }
  },
  {
    path: '/beans',
    name: 'beans',
    component: Beans,
    meta: {
      group: groups.configuration,
      icon: 'bi-diagram-3',
      title: 'Beans',
      shortcut: 'bn',
      keywords: ['spring beans', 'components', 'context', 'dependency injection', 'wiring']
    }
  },
  {
    path: '/conditions',
    name: 'conditions',
    component: Conditions,
    meta: {
      group: groups.configuration,
      icon: 'bi-check2-circle',
      title: 'Conditions',
      shortcut: 'cd',
      keywords: ['auto-configuration', 'autoconfig', 'conditional', 'matches', 'condition evaluation', 'why']
    }
  },
  {
    path: '/mappings',
    name: 'mappings',
    component: Mappings,
    meta: {
      group: groups.configuration,
      icon: 'bi-signpost-2',
      title: 'Mappings',
      shortcut: 'mp',
      keywords: ['routes', 'endpoints', 'url mappings', 'request mappings', 'handlers', 'web surface']
    }
  },
  {
    path: '/database-connection-pools',
    name: 'database-connection-pools',
    component: DatabaseConnectionPools,
    meta: {
      group: groups.database,
      icon: 'bi-hdd-network',
      title: 'Connection Pools',
      shortcut: 'cp',
      keywords: ['hikari', 'hikaricp', 'datasource', 'connection pool', 'database', 'jdbc', 'connections', 'dc']
    }
  },
  {
    path: '/postgresql',
    name: 'postgresql',
    component: PostgreSql,
    meta: {
      group: groups.database,
      icon: 'bi-database-fill-check',
      title: 'PostgreSQL',
      shortcut: 'pg',
      keywords: [
        'postgres',
        'postgresql',
        'pg_stat',
        'pg_catalog',
        'vital signs',
        'vacuum',
        'autovacuum',
        'bloat',
        'cache hit',
        'wraparound',
        'replication',
        'connections',
        'indexes'
      ]
    }
  },
  {
    path: '/mysql',
    name: 'mysql',
    component: MySql,
    meta: {
      group: groups.database,
      icon: 'bi-database-check',
      title: 'MySQL',
      shortcut: 'my',
      keywords: ['mysql', 'innodb', 'performance schema', 'sessions', 'locks', 'replication', 'jdbc']
    }
  },
  {
    path: '/oracle',
    name: 'oracle',
    component: Oracle,
    meta: {
      group: groups.database,
      icon: 'bi-database-fill',
      title: 'Oracle',
      shortcut: 'or',
      keywords: [
        'oracle',
        'ojdbc',
        'pdb',
        'tablespace',
        'undo',
        'open cursors',
        'v$session',
        'v$sqlstats',
        'sessions',
        'locks',
        'waits',
        'jdbc'
      ]
    }
  },
  {
    path: '/sql-trace',
    name: 'sql-trace',
    component: SqlTrace,
    meta: {
      group: groups.database,
      icon: 'bi-stopwatch',
      title: 'SQL Trace',
      shortcut: 'sq',
      keywords: ['sql', 'queries', 'slow queries', 'slow query', 'n+1', 'jdbc', 'statements', 'select', 'query log']
    }
  },
  {
    path: '/transactions',
    name: 'transactions',
    component: Transactions,
    meta: {
      group: groups.database,
      icon: 'bi-diagram-3-fill',
      title: 'Transactions',
      shortcut: 'tx',
      keywords: [
        'transaction',
        'transactional',
        'propagation',
        'isolation',
        'commit',
        'rollback',
        'platformtransactionmanager',
        'transaction boundaries',
        'nested transactions'
      ]
    }
  },
  {
    path: '/hibernate-statistics',
    name: 'hibernate-statistics',
    component: HibernateStatistics,
    meta: {
      group: groups.database,
      icon: 'bi-graph-up',
      title: 'Hibernate Statistics',
      shortcut: 'hg',
      keywords: [
        'hibernate',
        'session factory',
        'statistics',
        'generate_statistics',
        'query cache',
        'second-level cache',
        'entities',
        'collections',
        'sessions',
        'monitoring'
      ]
    }
  },
  {
    path: '/data',
    name: 'data',
    component: Data,
    meta: {
      group: groups.database,
      icon: 'bi-database',
      title: 'Spring Data',
      shortcut: 'sd',
      keywords: ['repositories', 'jpa repositories', 'crud', 'query methods', 'domain']
    }
  },
  {
    path: '/flyway',
    name: 'flyway',
    component: Flyway,
    meta: {
      group: groups.database,
      icon: 'bi-database-up',
      title: 'Flyway',
      shortcut: 'fw',
      keywords: ['migrations', 'schema', 'migrate', 'db migration', 'versioned']
    }
  },
  {
    path: '/liquibase',
    name: 'liquibase',
    component: Liquibase,
    meta: {
      group: groups.database,
      icon: 'bi-droplet',
      title: 'Liquibase',
      shortcut: 'lb',
      keywords: ['migrations', 'changelog', 'changesets', 'schema', 'db migration']
    }
  },
  {
    path: '/pentesting',
    name: 'pentesting',
    component: Pentesting,
    meta: {
      group: groups.security,
      icon: 'bi-shield-exclamation',
      title: 'Pentesting',
      shortcut: 'pt',
      keywords: [
        'pentest',
        'penetration',
        'attack surface',
        'bola',
        'idor',
        'personas',
        'active security',
        'exploit',
        'owasp'
      ]
    }
  },
  {
    path: '/spring-security',
    name: 'spring-security',
    component: SpringSecurity,
    meta: {
      group: groups.security,
      icon: 'bi-person-lock',
      title: 'Spring Security',
      shortcut: 'ss',
      keywords: ['filter chain', 'filterchain', 'securityfilterchain', 'endpoint rules', 'auth', 'authorization']
    }
  },
  {
    path: '/security-logs',
    name: 'security-logs',
    component: SecurityLogs,
    meta: {
      group: groups.security,
      icon: 'bi-shield-lock',
      title: 'Security Logs',
      shortcut: 'sl',
      keywords: [
        'audit',
        'audit events',
        'login',
        'logins',
        'failed login',
        'sign in',
        'authentication failures',
        'access denied',
        'denials'
      ]
    }
  },
  {
    path: '/scheduled',
    name: 'scheduled',
    component: Scheduled,
    meta: {
      group: groups.services,
      icon: 'bi-clock-history',
      title: 'Scheduled Tasks',
      shortcut: 'sk',
      keywords: ['cron', 'jobs', 'scheduling', 'background tasks', 'fixed rate', 'triggers']
    }
  },
  {
    path: '/rest-client-trace',
    name: 'rest-client-trace',
    component: RestClientTrace,
    meta: {
      group: groups.services,
      icon: 'bi-globe2',
      title: 'REST Client',
      shortcut: 'rc',
      keywords: [
        'restclient',
        'resttemplate',
        'webclient',
        'outbound',
        'outbound calls',
        'http client',
        'downstream',
        'chatty calls'
      ]
    }
  },
  {
    path: '/fault-tolerance',
    name: 'fault-tolerance',
    component: FaultTolerance,
    meta: {
      group: groups.services,
      icon: 'bi-life-preserver',
      title: 'Fault Tolerance',
      shortcut: 'ft',
      keywords: [
        'resilience4j',
        'spring retry',
        'fault tolerance',
        'circuit breaker',
        'retry',
        'rate limiter',
        'bulkhead',
        'time limiter',
        'timeout',
        'fallback'
      ]
    }
  },
  {
    path: '/websockets',
    name: 'websockets',
    component: WebSockets,
    meta: {
      group: groups.services,
      icon: 'bi-broadcast-pin',
      title: 'WebSockets',
      shortcut: 'ws',
      keywords: [
        'websocket',
        'stomp',
        'sockjs',
        'realtime',
        'real time',
        'push',
        'socket',
        'subscriptions',
        'broker',
        'frames',
        'connections'
      ]
    }
  },
  {
    path: '/ai',
    name: 'ai',
    component: Ai,
    meta: {
      group: groups.services,
      icon: 'bi-cpu',
      title: 'AI Framework',
      shortcut: 'ai',
      keywords: [
        'llm',
        'spring ai',
        'langchain4j',
        'tokens',
        'gpt',
        'openai',
        'chat model',
        'genai',
        'embeddings',
        'prompts'
      ]
    }
  },
  {
    path: '/cache',
    name: 'cache',
    component: SpringCache,
    meta: {
      group: groups.services,
      icon: 'bi-hdd-stack',
      title: 'Cache',
      shortcut: 'ca',
      keywords: ['caching', 'cacheable', 'cache manager', 'cacheput', 'cacheevict', 'caches']
    }
  },
  {
    path: '/email',
    name: 'email',
    component: Email,
    meta: {
      group: groups.services,
      icon: 'bi-envelope',
      title: 'Email',
      shortcut: 'em',
      keywords: ['mail', 'javamailsender', 'outgoing email', 'mail trap', 'dev trap', 'smtp']
    }
  },
  {
    path: '/kafka',
    name: 'kafka',
    component: Kafka,
    meta: {
      group: groups.services,
      icon: 'bi-inboxes',
      title: 'Kafka',
      shortcut: 'ka',
      keywords: [
        'messaging',
        'kafkatemplate',
        'kafkalistener',
        'producer',
        'consumer',
        'topic',
        'partition',
        'broker',
        'reactive messaging',
        'smallrye'
      ]
    }
  },
  {
    path: '/rabbitmq',
    name: 'rabbitmq',
    component: RabbitMQ,
    meta: {
      group: groups.services,
      icon: 'bi-envelope-paper',
      title: 'RabbitMQ',
      shortcut: 'rb',
      keywords: [
        'messaging',
        'amqp',
        'rabbitmq',
        'exchange',
        'routing key',
        'queue',
        'publisher',
        'consumer',
        'reactive messaging',
        'smallrye'
      ]
    }
  },
  {
    path: '/jms',
    name: 'jms',
    component: Jms,
    meta: {
      group: groups.services,
      icon: 'bi-mailbox',
      title: 'JMS',
      shortcut: 'jm',
      keywords: [
        'messaging',
        'jakarta messaging',
        'jms',
        'jmstemplate',
        'jmslistener',
        'queue',
        'topic',
        'producer',
        'consumer'
      ]
    }
  },
  {
    path: '/traces',
    name: 'traces',
    component: Traces,
    meta: {
      group: groups.diagnostics,
      icon: 'bi-bezier2',
      title: 'Traces',
      shortcut: 'tr',
      keywords: ['tracing', 'distributed tracing', 'spans', 'otlp', 'opentelemetry', 'waterfall', 'latency']
    }
  },
  {
    path: '/log-tail',
    name: 'log-tail',
    component: LogTail,
    meta: {
      group: groups.diagnostics,
      icon: 'bi-terminal',
      title: 'Log Tail',
      shortcut: 'lt',
      keywords: ['logs', 'log stream', 'console', 'tail', 'application logs']
    }
  },
  {
    path: '/exceptions',
    name: 'exceptions',
    component: Exceptions,
    meta: {
      group: groups.diagnostics,
      icon: 'bi-exclamation-octagon',
      title: 'Exceptions',
      shortcut: 'ex',
      keywords: ['errors', 'stack traces', 'failures', 'throwables', 'crashes', 'error grouping']
    }
  },
  {
    path: '/http-exchanges',
    name: 'http-exchanges',
    component: HttpExchanges,
    meta: {
      group: groups.diagnostics,
      icon: 'bi-arrow-left-right',
      title: 'HTTP Exchanges',
      shortcut: 'hx',
      keywords: ['requests', 'http traffic', 'request log', 'inbound requests', 'response']
    }
  },
  {
    path: '/http-probe',
    name: 'http-probe',
    component: HttpProbe,
    meta: {
      group: groups.diagnostics,
      icon: 'bi-send',
      title: 'HTTP Probe',
      shortcut: 'hp',
      keywords: ['curl', 'request', 'api test', 'send request', 'http client', 'ping']
    }
  },
  {
    path: '/java-agent',
    name: 'java-agent',
    component: JavaAgent,
    meta: {
      group: groups.agent,
      icon: 'bi-plug-fill',
      title: 'Java Agent',
      shortcut: 'ja',
      keywords: [
        'agent',
        'javaagent',
        'instrumentation',
        '-javaagent',
        'byte buddy',
        'bootui-agent',
        'executors',
        'propagation',
        'thread pool'
      ]
    }
  },
  {
    path: '/code-paths',
    name: 'code-paths',
    component: CodePaths,
    meta: {
      group: groups.agent,
      requiresAgent: true,
      icon: 'bi-hourglass-split',
      title: 'Code Paths',
      shortcut: 'co',
      keywords: [
        'call tree',
        'slow route',
        'handler time',
        'self time',
        'which method is slow',
        'bean calls',
        'callers',
        'hot path',
        'agent'
      ]
    }
  },
  {
    path: '/code-inventory',
    name: 'code-inventory',
    component: CodeInventory,
    meta: {
      group: groups.agent,
      requiresAgent: true,
      icon: 'bi-list-check',
      title: 'Code Inventory',
      shortcut: 'ci',
      keywords: [
        'executed',
        'never executed',
        'dead code',
        'coverage',
        'changed methods',
        'did my change run',
        'dependencies',
        'unused jars',
        'not loaded',
        'agent'
      ]
    }
  },
  {
    path: '/side-effects',
    name: 'side-effects',
    component: SideEffects,
    meta: {
      group: groups.agent,
      requiresAgent: true,
      icon: 'bi-box-arrow-up-right',
      title: 'Side Effects',
      shortcut: 'se',
      keywords: [
        'side effects',
        'processes',
        'process builder',
        'runtime exec',
        'files',
        'network',
        'environment',
        'thread locals',
        'blocking',
        'security sinks',
        'agent'
      ]
    }
  },
  {
    path: '/mcp-server',
    name: 'mcp-server',
    component: McpServer,
    meta: {
      group: groups.developerTools,
      icon: 'bi-plug',
      title: 'MCP Server',
      shortcut: 'mc',
      keywords: ['model context protocol', 'mcp', 'ai agent', 'copilot', 'claude', 'tools', 'json-rpc', 'agent']
    }
  },
  {
    path: '/cli',
    name: 'cli',
    component: Cli,
    meta: {
      group: groups.developerTools,
      icon: 'bi-terminal-fill',
      title: 'Command Line',
      shortcut: 'cl',
      keywords: ['cli', 'command line', 'terminal', 'shell', 'bootui cli', 'ci', 'scripting', 'jbang']
    }
  },
  {
    path: '/tailscale-access',
    name: 'tailscale-access',
    component: TailscaleAccess,
    meta: {
      group: groups.developerTools,
      icon: 'bi-router',
      title: 'Tailscale Access',
      shortcut: 'ts',
      keywords: ['tailnet', 'serve', 'funnel', 'proxy', 'allowed users', 'MagicDNS', 'access log', 'refusals']
    }
  },
  {
    path: '/build',
    name: 'build',
    component: Build,
    meta: {
      group: groups.developerTools,
      icon: 'bi-hammer',
      title: 'Maven Dashboard',
      shortcut: 'bu',
      keywords: ['maven', 'build history', 'timeline', 'modules', 'goals', 'cache', 'downloads', 'tests']
    }
  },
  {
    path: '/devtools',
    name: 'devtools',
    component: DevTools,
    meta: {
      group: groups.developerTools,
      icon: 'bi-lightning-charge',
      title: 'Spring DevTools',
      shortcut: 'dt',
      keywords: [
        'devtools',
        'spring devtools',
        'spring-boot-devtools',
        'restart',
        'hot reload',
        'auto restart',
        'classpath watcher',
        'property defaults'
      ]
    }
  },
  {
    path: '/dev-services',
    name: 'dev-services',
    component: DevServices,
    meta: {
      group: groups.developerTools,
      icon: 'bi-box-seam',
      title: 'Dev Services',
      shortcut: 'ds',
      keywords: ['docker compose', 'testcontainers', 'containers', 'service connections', 'compose']
    }
  },
  {path: '/overview', redirect: '/scorecard'},
  {path: '/tuning-advisor', redirect: '/jvm-tuning'},
  {path: '/pentest', redirect: '/pentesting'},
  {path: '/vulnerabilities', redirect: '/dependencies'},
  {path: '/rest-advisor', redirect: '/rest-api'},
  {path: '/spring-advisor', redirect: '/spring'},
  {path: '/hibernate-advisor', redirect: '/hibernate'},
  {path: '/memory-advisor', redirect: '/memory'},
  {path: '/security-advisor', redirect: '/security'},
  {path: '/profiles', redirect: '/profile-diff'},
  {path: '/spring-cache', redirect: '/cache'},
  {
    path: '/:pathMatch(.*)*',
    component: NotFound,
    meta: {title: 'Not Found'}
  }
]
