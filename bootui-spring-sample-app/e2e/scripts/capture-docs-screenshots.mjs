import {chromium, expect} from '@playwright/test'
import {spawn} from 'node:child_process'
import fs from 'node:fs/promises'
import path from 'node:path'
import {fileURLToPath} from 'node:url'
import sharp from 'sharp'
import {mysqlReport} from '../scenarios/mysql-fixture.js'
import {oracleReport} from '../scenarios/oracle-fixture.js'
import {createWorkshopFixtures, selectScreenshotServer} from './workshop-screenshots.mjs'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const e2eDir = path.resolve(__dirname, '..')
const repoRoot = path.resolve(e2eDir, '..', '..')
const frontendDir = process.env.BOOTUI_SCREENSHOT_FRONTEND_DIR
  ? path.resolve(process.env.BOOTUI_SCREENSHOT_FRONTEND_DIR)
  : path.join(repoRoot, 'bootui-ui', 'src', 'main', 'frontend')
const imagesDir = path.join(repoRoot, 'docs', 'images')
const isWorkshopPlatform = process.env.BOOTUI_SCREENSHOT_PLATFORM === 'workshop'
selectScreenshotServer({
  workshop: isWorkshopPlatform,
  frontendOverride: process.env.BOOTUI_SCREENSHOT_FRONTEND_DIR,
  baseUrlOverride: process.env.BOOTUI_SCREENSHOT_BASE_URL
})
const metadataRoot = isWorkshopPlatform ? path.resolve(frontendDir, '../../../..') : repoRoot
const e2ePackagePath = path.join(metadataRoot, 'bootui-spring-sample-app', 'e2e', 'package.json')
const e2ePackage = JSON.parse(await fs.readFile(e2ePackagePath, 'utf8'))
const rootPomPath = path.join(metadataRoot, 'pom.xml')
const rootPom = await fs.readFile(rootPomPath, 'utf8')
const bootUiVersion =
  process.env.BOOTUI_SCREENSHOT_VERSION || requiredValue(e2ePackage.version, 'version', e2ePackagePath)
const springBootVersion = requiredMatch(
  rootPom,
  /<spring-boot\.version>([^<]+)<\/spring-boot\.version>/,
  'spring-boot.version',
  rootPomPath
)
const quarkusVersion = requiredMatch(
  rootPom,
  /<quarkus\.platform\.version>([^<]+)<\/quarkus\.platform\.version>/,
  'quarkus.platform.version',
  rootPomPath
)

const port = Number(process.env.BOOTUI_SCREENSHOT_PORT || (isWorkshopPlatform ? 18113 : 5173))
const baseUrl = process.env.BOOTUI_SCREENSHOT_BASE_URL || `http://127.0.0.1:${port}`
const viewport = {width: 1600, height: 900}
const nowMillis = Date.now()
const nowNanos = nowMillis * 1_000_000
const traceId = '0123456789abcdef0123456789abcdef'
const aiSpanId = '1111111111111111'

// Optional Quarkus capture mode: BOOTUI_SCREENSHOT_PLATFORM=quarkus flips the mocked
// /api/panels manifest to platform:'quarkus' (so the shared UI relabels the advisor menu
// item / header to "Quarkus" and shows the Quarkus-flavoured copy), swaps the advisor and
// security reports for their Quarkus rulesets, and captures only the two Quarkus docs images.
// Optional Workshop capture mode: BOOTUI_SCREENSHOT_PLATFORM=workshop captures only the
// story-specific workshop reference screenshots (docs/images/workshop-*.webp) on port 18113.
// The default (spring-boot) path is byte-identical to before.
const isQuarkusPlatform = process.env.BOOTUI_SCREENSHOT_PLATFORM === 'quarkus'
// Panels with no Quarkus equivalent (rendered in the sidebar "Disabled / unavailable" group).
const quarkusUnavailablePanels = new Set([
  'graalvm',
  'crac',
  'conditions',
  'startup',
  'http-sessions',
  'data',
  'spring-security',
  'devtools',
  'jms',
  'transactions'
])

const panelManifest = JSON.parse(
  await fs.readFile(
    path.join(
      metadataRoot,
      'bootui-conformance/src/main/resources/io/github/jdubois/bootui/conformance/expected-panels-spring.json'
    ),
    'utf8'
  )
)
const agentRequirements = {
  'code-paths': "Requires the BootUI agent's code-paths sensor",
  'code-inventory': "Requires the BootUI agent's inventory sensor",
  'side-effects': 'Requires the BootUI agent'
}
const panels = panelManifest.panels.map((panel) => {
  const agentRequired = agentRequirements[panel.id]
  const unavailable = isQuarkusPlatform && quarkusUnavailablePanels.has(panel.id)
  return {
    ...panel,
    enabled: true,
    available: !agentRequired && !unavailable,
    readOnly: isQuarkusPlatform && panel.id === 'config',
    readOnlyReason:
      isQuarkusPlatform && panel.id === 'config' ? 'Runtime overrides are not supported on Quarkus.' : null,
    unavailableReason: agentRequired
      ? `${agentRequired}: this JVM runs without the BootUI agent.`
      : unavailable
        ? panel.id === 'jms'
          ? 'Not yet available on Quarkus'
          : 'Not applicable on Quarkus'
        : null
  }
})

const overview = {
  bootUiVersion,
  applicationName: 'bootui-sample',
  frameworkName: 'Spring Boot',
  frameworkVersion: springBootVersion,
  // The illustrative run includes virtual threads and JFR pinning evidence (JDK 21+).
  javaVersion: '21',
  javaVendor: 'Eclipse Temurin',
  activeProfiles: ['dev', 'local'],
  defaultProfiles: ['default'],
  webApplicationType: 'SERVLET',
  serverPort: 8080,
  managementPort: null,
  contextPath: '',
  startupTimeMillis: 1280,
  activation: {
    enabled: true,
    localhostOnly: true,
    reason: 'Active dev profile matched bootui.enabled-profiles',
    warnings: []
  },
  openApiUrl: '/swagger-ui/index.html'
}

const quarkusOverview = {
  bootUiVersion,
  applicationName: 'bootui-quarkus-sample',
  frameworkName: 'Quarkus',
  frameworkVersion: quarkusVersion,
  javaVersion: '21',
  javaVendor: 'Eclipse Temurin',
  activeProfiles: ['dev'],
  defaultProfiles: [],
  webApplicationType: null,
  serverPort: 8080,
  managementPort: null,
  contextPath: '',
  startupTimeMillis: 940,
  activation: {
    enabled: true,
    localhostOnly: true,
    reason: 'Dev mode (quarkus:dev) — BootUI is wired for LaunchMode.DEVELOPMENT',
    warnings: []
  },
  openApiUrl: '/q/swagger-ui'
}

const startup = {
  steps: [
    {
      id: 1,
      parentId: null,
      name: 'spring.boot.application.starting',
      durationMs: 24,
      tags: [{key: 'mainApplicationClass', value: 'BootUiSampleApplication'}]
    },
    {
      id: 2,
      parentId: null,
      name: 'spring.context.refresh',
      durationMs: 860,
      tags: [{key: 'context', value: 'bootui-sample'}]
    },
    {
      id: 3,
      parentId: 2,
      name: 'spring.beans.instantiate',
      durationMs: 380,
      tags: [{key: 'beanName', value: 'sampleCatalog'}]
    },
    {
      id: 4,
      parentId: 2,
      name: 'spring.data.repositories.bootstrap',
      durationMs: 145,
      tags: [{key: 'store', value: 'jpa'}]
    },
    {
      id: 5,
      parentId: 2,
      name: 'spring.cache.redis.initialize',
      durationMs: 210,
      tags: [{key: 'cacheManager', value: 'redisCacheManager'}]
    },
    {
      id: 6,
      parentId: null,
      name: 'spring.boot.application.ready',
      durationMs: 18,
      tags: [{key: 'profiles', value: 'dev,local'}]
    }
  ]
}

const MB = 1024 * 1024
const memory = {
  calculation: {
    totalMemoryBytes: 768 * MB,
    threadCount: 64,
    liveThreadCount: 39,
    headRoomPercent: 5,
    valid: true,
    error: null,
    heapBytes: 438 * MB,
    metaspaceBytes: 94 * MB,
    codeCacheBytes: 96 * MB,
    directMemoryBytes: 64 * MB,
    stackBytesTotal: 64 * MB,
    headRoomBytes: 38 * MB,
    liveLoadedClassCount: 14872,
    loadedClasses: 18590
  },
  suggestedJvmOptions:
    '-Xms438m -Xmx438m -XX:MaxMetaspaceSize=94m -XX:ReservedCodeCacheSize=96m -XX:MaxDirectMemorySize=64m -XX:+UseG1GC',
  heap: {usedBytes: 172 * MB, committedBytes: 256 * MB, maxBytes: 438 * MB, usedPercent: 39},
  nonHeap: {usedBytes: 116 * MB, committedBytes: 148 * MB, maxBytes: -1, usedPercent: 78},
  pools: [
    {name: 'G1 Eden Space', usedBytes: 56 * MB, committedBytes: 96 * MB, maxBytes: -1, usedPercent: 58},
    {name: 'G1 Old Gen', usedBytes: 108 * MB, committedBytes: 150 * MB, maxBytes: 438 * MB, usedPercent: 25},
    {name: 'Metaspace', usedBytes: 82 * MB, committedBytes: 94 * MB, maxBytes: 94 * MB, usedPercent: 87},
    {name: 'CodeCache', usedBytes: 34 * MB, committedBytes: 48 * MB, maxBytes: 96 * MB, usedPercent: 35}
  ],
  jvmInputArguments: ['-Dspring.profiles.active=dev,local', '-XX:+UseG1GC'],
  kubernetes: {
    requestMemoryBytes: 768 * MB,
    limitMemoryBytes: 768 * MB,
    burstableRequestMemoryBytes: 576 * MB,
    currentSnapshotBytes: 404 * MB,
    detectedContainerLimitBytes: 2048 * MB,
    requestMemory: '768Mi',
    limitMemory: '768Mi',
    burstableRequestMemory: '576Mi',
    currentSnapshotMemory: '404Mi',
    detectedContainerLimitMemory: '2048Mi',
    qosClass: 'Depends on CPU',
    confidence: 'Medium',
    warnings: [],
    yaml: 'resources:\n  requests:\n    memory: "768Mi"\n  limits:\n    memory: "768Mi"',
    maxRamPercentage: 57.031,
    initialRamPercentage: 57.031,
    javaToolOptions: '-XX:MaxRAMPercentage=57.031 -XX:MinRAMPercentage=57.031 -XX:InitialRAMPercentage=57.031',
    burstableEnabled: false,
    healthProbesEnabled: true
  }
}

const health = {
  name: 'application',
  status: 'UP',
  details: {uptime: '23m', region: 'local'},
  components: [
    {name: 'db', status: 'UP', details: {database: 'PostgreSQL', validationQuery: 'isValid()'}, components: []},
    {name: 'redis', status: 'UP', details: {version: '8.0', mode: 'standalone'}, components: []},
    {name: 'diskSpace', status: 'UP', details: {total: '494 GB', free: '128 GB', threshold: '10 MB'}, components: []}
  ]
}

const httpSessions = {
  available: true,
  unavailableReason: null,
  totalSessions: 3,
  returnedSessions: 3,
  limit: 50,
  limited: false,
  actionEnabled: true,
  valueExposure: 'MASKED',
  sessions: [
    {
      sessionKey: 'session-key-alice',
      id: 'session-a1b2...',
      idMasked: true,
      current: true,
      creationTime: new Date(nowMillis - 42 * 60 * 1000).toISOString(),
      lastAccessedTime: new Date(nowMillis - 12_000).toISOString(),
      idleSeconds: 12,
      maxInactiveIntervalSeconds: 1800,
      attributeCount: 3,
      attributes: [
        httpSessionAttribute(
          'SPRING_SECURITY_CONTEXT',
          'org.springframework.security.core.context.SecurityContextImpl'
        ),
        httpSessionAttribute('csrfToken', 'org.springframework.security.web.csrf.DefaultCsrfToken'),
        httpSessionAttribute('cartSize', 'java.lang.Integer')
      ]
    },
    {
      sessionKey: 'session-key-bob',
      id: 'session-c3d4...',
      idMasked: true,
      current: false,
      creationTime: new Date(nowMillis - 3 * 3600 * 1000).toISOString(),
      lastAccessedTime: new Date(nowMillis - 8 * 60 * 1000).toISOString(),
      idleSeconds: 480,
      maxInactiveIntervalSeconds: 1800,
      attributeCount: 2,
      attributes: [
        httpSessionAttribute('apiToken', 'java.lang.String'),
        httpSessionAttribute('samplePreferences', 'io.github.jdubois.bootui.sample.SampleAppPreferences')
      ]
    },
    {
      sessionKey: 'session-key-guest',
      id: 'session-e5f6...',
      idMasked: true,
      current: false,
      creationTime: new Date(nowMillis - 11 * 60 * 1000).toISOString(),
      lastAccessedTime: new Date(nowMillis - 2 * 60 * 1000).toISOString(),
      idleSeconds: 120,
      maxInactiveIntervalSeconds: 1800,
      attributeCount: 1,
      attributes: [httpSessionAttribute('sampleGreeting', 'java.lang.String')]
    }
  ]
}

let metricSample = 0
const metrics = {
  metricsAvailable: true,
  total: 5,
  meters: [
    {name: 'jvm.memory.used', type: 'GAUGE', description: 'The amount of used memory'},
    {name: 'http.server.requests', type: 'TIMER', description: 'HTTP server request latency'},
    {name: 'cache.gets', type: 'FUNCTION_COUNTER', description: 'Cache lookup count'},
    {name: 'process.uptime', type: 'TIME_GAUGE', description: 'The uptime of the Java virtual machine'},
    {name: 'spring.ai.chat.client', type: 'TIMER', description: 'Spring AI chat client latency'}
  ]
}

function metricDetail(name) {
  metricSample += 1
  const value = name === 'process.uptime' ? 1420 + metricSample : 183_500_000 + metricSample * 2_000_000
  return {
    name,
    description: metrics.meters.find((meter) => meter.name === name)?.description || 'Sample metric',
    type: metrics.meters.find((meter) => meter.name === name)?.type || 'GAUGE',
    baseUnit: name.includes('memory') ? 'bytes' : null,
    measurements: [{statistic: 'VALUE', value}],
    availableTags: [
      {key: 'area', values: ['heap', 'nonheap'], truncated: false},
      {key: 'id', values: ['G1 Old Gen', 'Metaspace'], truncated: false}
    ],
    samples: [
      {
        tags: [
          {key: 'area', value: 'heap'},
          {key: 'id', value: 'G1 Old Gen'}
        ],
        measurements: [{statistic: 'VALUE', value}]
      },
      {
        tags: [
          {key: 'area', value: 'nonheap'},
          {key: 'id', value: 'Metaspace'}
        ],
        measurements: [{statistic: 'VALUE', value: 86_200_000}]
      }
    ]
  }
}

const conditions = {
  positiveMatches: [
    {
      autoConfigurationClass: 'BootUiAutoConfiguration',
      condition: 'BootUiActivationCondition',
      outcome: 'matched',
      message: 'Active profile dev enables BootUI in AUTO mode'
    },
    {
      autoConfigurationClass: 'CacheAutoConfiguration',
      condition: 'CacheCondition',
      outcome: 'matched',
      message: 'RedisCacheManager bean is available'
    },
    {
      autoConfigurationClass: 'DataSourceAutoConfiguration',
      condition: 'OnClassCondition',
      outcome: 'matched',
      message: 'DataSource and PostgreSQL driver classes were found'
    }
  ],
  negativeMatches: [
    {
      autoConfigurationClass: 'ReactiveWebServerFactoryAutoConfiguration',
      condition: 'OnWebApplicationCondition',
      outcome: 'did not match',
      message: 'Application is a servlet web application'
    }
  ]
}

const beans = {
  total: 12,
  beans: [
    {
      name: 'sampleController',
      type: 'io.github.jdubois.bootui.sample.BootUiSampleApplication$SampleController',
      scope: 'singleton',
      classification: 'APPLICATION',
      dependencies: ['sampleSettings', 'sampleCatalog', 'orderService', 'greetingService', 'auditService']
    },
    {
      name: 'adminController',
      type: 'io.github.jdubois.bootui.sample.AdminController',
      scope: 'singleton',
      classification: 'APPLICATION',
      dependencies: ['sampleController']
    },
    {
      name: 'sampleApi',
      type: 'io.github.jdubois.bootui.sample.SampleApiController',
      scope: 'singleton',
      classification: 'APPLICATION',
      dependencies: ['sampleController']
    },
    {
      name: 'sampleCatalog',
      type: 'io.github.jdubois.bootui.sample.BootUiSampleApplication$SampleCatalog',
      scope: 'singleton',
      classification: 'APPLICATION',
      dependencies: []
    },
    {
      name: 'productRepository',
      type: 'io.github.jdubois.bootui.sample.ProductRepository',
      scope: 'singleton',
      classification: 'APPLICATION',
      dependencies: ['jpaSharedEM_entityManagerFactory']
    },
    {
      name: 'orderService',
      type: 'io.github.jdubois.bootui.sample.OrderService',
      scope: 'singleton',
      classification: 'APPLICATION',
      dependencies: ['auditService']
    },
    {
      name: 'greetingService',
      type: 'io.github.jdubois.bootui.sample.GreetingService',
      scope: 'singleton',
      classification: 'APPLICATION',
      dependencies: ['sampleSettings']
    },
    {
      name: 'auditService',
      type: 'io.github.jdubois.bootui.sample.AuditService',
      scope: 'singleton',
      classification: 'APPLICATION',
      dependencies: []
    },
    {
      name: 'sampleSettings',
      type: 'io.github.jdubois.bootui.sample.SampleSettings',
      scope: 'singleton',
      classification: 'APPLICATION',
      dependencies: []
    },
    {
      name: 'bootUiAutoConfiguration',
      type: 'io.github.jdubois.bootui.autoconfigure.BootUiAutoConfiguration',
      scope: 'singleton',
      classification: 'BOOTUI',
      dependencies: []
    },
    {
      name: 'redisCacheManager',
      type: 'org.springframework.data.redis.cache.RedisCacheManager',
      scope: 'singleton',
      classification: 'FRAMEWORK',
      dependencies: ['redisConnectionFactory']
    },
    {
      name: 'dispatcherServlet',
      type: 'org.springframework.web.servlet.DispatcherServlet',
      scope: 'singleton',
      classification: 'FRAMEWORK',
      dependencies: []
    }
  ]
}

const mappings = {
  contexts: {
    'bootui-sample': {
      mappings: {
        dispatcherServlets: {
          dispatcherServlet: [
            mapping('GET', '/api/sample/hello', 'SampleController#hello()'),
            mapping('GET', '/api/sample/products', 'SampleController#products()'),
            mapping('POST', '/api/chat', 'ChatController#chat(ChatRequest)'),
            mapping('GET', '/admin', 'AdminController#admin()'),
            mapping('GET', '/bootui/api/cache', 'SpringCacheController#springCache()')
          ]
        }
      }
    }
  }
}

const flatMappings = [
  {method: 'GET', pattern: '/api/sample/hello', handler: 'SampleController#hello()', produces: null, consumes: null},
  {
    method: 'GET',
    pattern: '/api/sample/products',
    handler: 'SampleController#products()',
    produces: null,
    consumes: null
  },
  {method: 'POST', pattern: '/api/chat', handler: 'ChatController#chat(ChatRequest)', produces: null, consumes: null},
  {method: 'GET', pattern: '/admin', handler: 'AdminController#admin()', produces: null, consumes: null},
  {
    method: 'GET',
    pattern: '/bootui/api/cache',
    handler: 'SpringCacheController#springCache()',
    produces: null,
    consumes: null
  }
]

const configuration = {
  activeProfiles: ['dev', 'local'],
  sources: [
    'applicationConfig: [classpath:/application.properties]',
    '.bootui/application-bootui.properties',
    'systemProperties'
  ],
  propertySuggestions: [
    {name: 'server.port', type: 'java.lang.Integer', defaultValue: 8080, description: 'Server HTTP port.'},
    {
      name: 'bootui.expose-values',
      type: 'ExposeValues',
      defaultValue: 'MASKED',
      description: 'Controls browser-visible configuration values.'
    },
    {name: 'spring.cache.type', type: 'CacheType', defaultValue: null, description: 'Cache provider to use.'}
  ],
  properties: [
    {
      name: 'spring.application.name',
      value: 'bootui-sample',
      masked: false,
      source: 'applicationConfig: [classpath:/application.properties]',
      description: 'Application name.',
      defaultValue: null,
      override: false
    },
    {
      name: 'server.port',
      value: '8080',
      masked: false,
      source: 'applicationConfig: [classpath:/application.properties]',
      description: 'Server HTTP port.',
      defaultValue: '8080',
      override: false
    },
    {
      name: 'sample.greeting',
      value: 'Bonjour',
      masked: false,
      source: '.bootui/application-bootui.properties',
      description: 'Greeting prefix used by the sample app.',
      defaultValue: 'Hello',
      override: true
    },
    {
      name: 'spring.datasource.password',
      value: '******',
      masked: true,
      source: 'systemProperties',
      description: 'Database password.',
      defaultValue: null,
      override: false
    },
    {
      name: 'spring.cache.type',
      value: 'redis',
      masked: false,
      source: 'applicationConfig: [classpath:/application.properties]',
      description: 'Cache provider to use.',
      defaultValue: null,
      override: false
    }
  ]
}

const profileDiff = {
  activeProfiles: ['dev', 'local'],
  profileSources: [
    {
      profile: 'dev',
      sourceName: 'classpath:/application-dev.properties',
      properties: [
        {name: 'logging.level.io.github.jdubois.bootui', value: 'DEBUG', masked: false},
        {name: 'sample.retries', value: '3', masked: false},
        {name: 'spring.datasource.password', value: '******', masked: true}
      ]
    },
    {
      profile: 'local',
      sourceName: 'file:.bootui/application-bootui.properties',
      properties: [
        {name: 'sample.greeting', value: 'Bonjour', masked: false},
        {name: 'bootui.cache.clear-enabled', value: 'true', masked: false}
      ]
    }
  ]
}

const loggers = {
  availableLevels: ['TRACE', 'DEBUG', 'INFO', 'WARN', 'ERROR', 'OFF'],
  loggers: [
    {name: 'ROOT', configuredLevel: 'INFO', effectiveLevel: 'INFO'},
    {name: 'io.github.jdubois.bootui', configuredLevel: 'DEBUG', effectiveLevel: 'DEBUG'},
    {name: 'io.github.jdubois.bootui.sample', configuredLevel: 'INFO', effectiveLevel: 'INFO'},
    {name: 'org.springframework.web', configuredLevel: null, effectiveLevel: 'INFO'},
    {name: 'org.hibernate.SQL', configuredLevel: 'DEBUG', effectiveLevel: 'DEBUG'}
  ]
}

const traceReport = {
  enabled: true,
  retained: 2,
  capacity: 500,
  traces: [
    {
      traceId,
      rootSpanName: 'POST /api/chat',
      httpPath: '/api/chat',
      services: ['bootui-sample', 'ollama', 'redis'],
      startEpochNanos: nowNanos - 45_000_000_000,
      endEpochNanos: nowNanos - 43_780_000_000,
      durationNanos: 1_220_000_000,
      spanCount: 5,
      hasError: false,
      hasAi: true
    },
    {
      traceId: 'fedcba9876543210fedcba9876543210',
      rootSpanName: 'GET /api/sample/products',
      httpPath: '/api/sample/products',
      services: ['bootui-sample', 'postgres'],
      startEpochNanos: nowNanos - 23_000_000_000,
      endEpochNanos: nowNanos - 22_870_000_000,
      durationNanos: 130_000_000,
      spanCount: 3,
      hasError: false,
      hasAi: false
    }
  ]
}

const traceDetail = {
  traceId,
  spans: [
    span(traceId, 'aaaaaaaaaaaaaaaa', null, 'POST /api/chat', 'SERVER', 'bootui-sample', 0, 1_220_000_000),
    span(
      traceId,
      'bbbbbbbbbbbbbbbb',
      'aaaaaaaaaaaaaaaa',
      'ChatClient call',
      'CLIENT',
      'bootui-sample',
      80_000_000,
      980_000_000
    ),
    span(
      traceId,
      'cccccccccccccccc',
      'bbbbbbbbbbbbbbbb',
      'POST /api/generate',
      'CLIENT',
      'ollama',
      130_000_000,
      760_000_000
    ),
    span(
      traceId,
      'dddddddddddddddd',
      'aaaaaaaaaaaaaaaa',
      'GET sample-greetings',
      'CLIENT',
      'redis',
      40_000_000,
      30_000_000
    ),
    span(
      traceId,
      'eeeeeeeeeeeeeeee',
      'aaaaaaaaaaaaaaaa',
      'INSERT chat_audit',
      'CLIENT',
      'postgres',
      1_060_000_000,
      90_000_000
    )
  ]
}

const aiOverview = {
  enabled: true,
  springAiDetected: true,
  langChain4jDetected: false,
  totalChats: 8,
  totalInputTokens: 2674,
  totalOutputTokens: 812,
  tokensByModel: {'qwen2.5:0.5b': 2386, 'llama3.2:1b': 1100},
  callsByModel: {'qwen2.5:0.5b': 6, 'llama3.2:1b': 2},
  toolCallCount: 5,
  vectorOperationCount: 3,
  embeddingCount: 2,
  recent: [
    aiChat(aiSpanId, 'ollama', 'qwen2.5:0.5b', 412, 96, 640_000_000, 'stop'),
    aiChat('2222222222222222', 'ollama', 'qwen2.5:0.5b', 305, 141, 820_000_000, 'stop'),
    aiChat('3333333333333333', 'ollama', 'llama3.2:1b', 288, 205, 1_120_000_000, 'length')
  ],
  contentBanner:
    'Prompt and completion text is hidden by default. Enable Spring AI content observations to inspect message snippets locally.'
}

const aiTokens = {
  minutes: 60,
  buckets: [
    {epochMinute: 100, inputTokens: 0, outputTokens: 0, callCount: 0},
    {epochMinute: 101, inputTokens: 220, outputTokens: 75, callCount: 1},
    {epochMinute: 102, inputTokens: 180, outputTokens: 64, callCount: 1},
    {epochMinute: 103, inputTokens: 420, outputTokens: 130, callCount: 2},
    {epochMinute: 104, inputTokens: 310, outputTokens: 91, callCount: 1},
    {epochMinute: 105, inputTokens: 560, outputTokens: 182, callCount: 2},
    {epochMinute: 106, inputTokens: 250, outputTokens: 88, callCount: 1}
  ]
}

const aiDetail = {
  summary: aiOverview.recent[0],
  toolCalls: [
    {
      spanId: '4444444444444444',
      name: 'lookupProductCatalog',
      startEpochNanos: nowNanos,
      durationNanos: 42_000_000,
      statusCode: 'OK'
    },
    {
      spanId: '5555555555555555',
      name: 'summarizeCacheStats',
      startEpochNanos: nowNanos,
      durationNanos: 28_000_000,
      statusCode: 'OK'
    }
  ],
  vectorOperations: [
    {
      spanId: '6666666666666666',
      operation: 'query',
      collectionName: 'bootui-docs',
      startEpochNanos: nowNanos,
      durationNanos: 35_000_000,
      statusCode: 'OK'
    }
  ],
  attributes: [
    {key: 'gen_ai.system', type: 'string', value: 'ollama'},
    {key: 'gen_ai.request.model', type: 'string', value: 'qwen2.5:0.5b'}
  ],
  events: [],
  contentCaptured: false,
  contentBanner: 'Message content is not captured on this span.'
}

const devTools = {
  devToolsPresent: true,
  restartAvailable: true,
  restartUnavailableReason: null,
  restartPending: false,
  automaticRestartEnabled: true,
  automaticRestartReason: null,
  watchedClasspathEntries: 3,
  pollIntervalMillis: 1000,
  quietPeriodMillis: 400,
  triggerFile: null,
  triggerFileOmitted: false,
  logConditionEvaluationDelta: true,
  propertyDefaultsActive: true,
  propertyDefaultsReason: null,
  valuesOmitted: false,
  propertyDefaults: [
    {name: 'logging.level.sql', value: 'DEBUG', masked: false, effective: false},
    {name: 'logging.level.web', value: 'DEBUG', masked: false, effective: true},
    {name: 'server.error.include-binding-errors', value: 'ALWAYS', masked: false, effective: true},
    {name: 'server.error.include-message', value: 'ALWAYS', masked: false, effective: true},
    {name: 'server.error.include-stacktrace', value: 'ALWAYS', masked: false, effective: false},
    {name: 'spring.h2.console.enabled', value: 'true', masked: false, effective: true},
    {name: 'spring.thymeleaf.cache', value: 'false', masked: false, effective: true},
    {name: 'spring.web.resources.cache.period', value: '0', masked: false, effective: true}
  ]
}

const mcpTool = (name, description, panel, action) => ({
  name,
  description,
  panel,
  action,
  panelEnabled: true,
  panelReadOnly: panels.find((candidate) => candidate.id === panel)?.readOnly === true
})

const cliManifestPath = path.join(metadataRoot, 'bootui-cli', 'src', 'main', 'resources', 'bootui-tools.json')
const cliManifest = JSON.parse(await fs.readFile(cliManifestPath, 'utf8'))
const catalogStack = isQuarkusPlatform ? 'QUARKUS' : 'SPRING_MVC'
const mcpServerTools = cliManifest.tools
  .filter(
    (tool) => tool.stacks.includes(catalogStack) && panels.some((panel) => panel.id === tool.panel && panel.available)
  )
  .map((tool) => mcpTool(tool.name, tool.summary, tool.panel, tool.action))

const tailscaleAccess = {
  applicationProtected: false,
  applicationOnlyUserCount: 0,
  applicationOnlyUserNames: [],
  enabled: true,
  configuredMode: 'OFF',
  overridden: true,
  locked: false,
  vetoed: false,
  canToggle: true,
  request: {origin: 'DIRECT', login: null},
  allowedUserCount: 1,
  allowedUsers: ['******'],
  allowedUserNames: ['Alex Example'],
  configuredHostname: null,
  temporaryUser: true,
  lastCheck: {
    checkedAt: Date.UTC(2026, 11, 28, 10, 32, 10),
    source: 'LocalAPI',
    connection: 'CONNECTED',
    login: '******',
    displayName: 'Alex Example',
    hostname: 'dev.example.ts.net',
    hostAllowed: true,
    temporaryHost: true,
    magicDns: true,
    serve: true,
    httpsPort: 8443,
    funnel: false,
    message: null,
    checkId: null
  },
  readiness: [
    {
      id: 'token',
      severity: 'INFO',
      message: 'Tailscale Serve uses your Tailscale identity, not a BootUI token.',
      fix: 'Direct remote access is separate. See Setup and cleanup for token instructions.'
    }
  ],
  accessLog: {
    allowed: 1,
    denied: 1,
    byReason: {TAILNET_USER_NOT_ALLOWED: 1},
    recent: [
      {
        time: Date.UTC(2026, 11, 28, 10, 32, 30),
        method: 'GET',
        path: '/bootui/api/panels',
        login: '******',
        displayName: 'Alex Example',
        allowed: true,
        reason: null
      },
      {
        time: Date.UTC(2026, 11, 28, 10, 32, 21),
        method: 'GET',
        path: '/bootui/',
        login: '******',
        displayName: 'sam',
        allowed: false,
        reason: 'TAILNET_USER_NOT_ALLOWED'
      }
    ]
  },
  port: 8080,
  apiPath: '/bootui/api'
}
const mcpServer = {
  enabled: true,
  configuredMode: 'ON',
  overridden: false,
  serverName: 'bootui',
  serverVersion: bootUiVersion,
  transport: 'http',
  endpoint: '/bootui/api/mcp',
  protocolVersion: '2026-07-28',
  supportedProtocolVersions: ['2026-07-28', '2025-06-18'],
  maxResults: 200,
  callCount: 42,
  totalLatencyMillis: 9180,
  capacityRefusals: 0,
  timeouts: 0,
  responseLimitRefusals: 0,
  cancellations: 1,
  toolCount: mcpServerTools.length,
  tools: mcpServerTools
}

// The CLI facade is the same registry projected onto subcommands, so the mock derives every command
// spelling from the manifest the CLI and the engine actually share. A screenshot cannot then show a
// command the product does not have, and a renamed command fails this capture instead of going stale.
const cliManifestTools = new Map(cliManifest.tools.map((tool) => [tool.name, tool]))
const cliSchemaArguments = {
  NONE: [],
  ID: ['id'],
  OPTIONAL_ID: ['id'],
  LIMIT: ['limit'],
  QUERY: ['query'],
  QUERY_LIMIT: ['query', 'limit'],
  RULE_VIOLATIONS: ['id', 'scanId', 'offset', 'limit']
}

const cliTools = mcpServerTools.map((tool) => {
  const entry = cliManifestTools.get(tool.name)
  if (!entry) {
    throw new Error(`Could not resolve the CLI command for ${tool.name} from ${cliManifestPath}`)
  }
  const args = cliSchemaArguments[entry.schema]
  if (!args) {
    throw new Error(`Unknown CLI argument schema ${entry.schema} for ${tool.name} in ${cliManifestPath}`)
  }
  return {
    name: tool.name,
    command: requiredValue(entry.command, `${tool.name} command`, cliManifestPath),
    description: tool.description,
    panel: tool.panel,
    action: tool.action,
    schema: entry.schema,
    arguments: args,
    panelEnabled: tool.panelEnabled,
    panelReadOnly: tool.panelReadOnly
  }
})

const cli = {
  enabled: true,
  serverName: 'bootui',
  serverVersion: bootUiVersion,
  endpoint: '/bootui/api/cli',
  maxResults: 200,
  callCount: 128,
  totalLatencyMillis: 3968,
  capacityRefusals: 0,
  timeouts: 0,
  toolCount: cliTools.length,
  tools: cliTools
}

const devServices = {
  dockerComposePresent: true,
  testcontainersPresent: true,
  snapshotTimestamp: nowMillis,
  total: 3,
  services: [
    {
      id: 'compose:postgres',
      name: 'postgres',
      type: 'PostgreSQL',
      source: 'Docker Compose',
      image: 'postgres:18-alpine',
      status: 'READY_AT_STARTUP',
      host: 'localhost',
      ports: [{containerPort: 5432, hostPort: 15432, protocol: 'tcp'}],
      connectionDetails: {database: 'bootui_sample', username: 'bootui', password: 'masked'},
      restartable: false,
      logsAvailable: false,
      note: 'Docker Compose status is a startup snapshot.'
    },
    {
      id: 'compose:redis',
      name: 'redis',
      type: 'Redis',
      source: 'Docker Compose',
      image: 'redis:8-alpine',
      status: 'READY_AT_STARTUP',
      host: 'localhost',
      ports: [{containerPort: 6379, hostPort: 16379, protocol: 'tcp'}],
      connectionDetails: {cacheNames: 'sample-products,sample-greetings'},
      restartable: false,
      logsAvailable: true,
      note: 'Bounded logs are available for supported local services.'
    },
    {
      id: 'compose:ollama',
      name: 'ollama',
      type: 'Ollama',
      source: 'Docker Compose',
      image: 'ollama/ollama:latest',
      status: 'READY_AT_STARTUP',
      host: 'localhost',
      ports: [{containerPort: 11434, hostPort: 11434, protocol: 'tcp'}],
      connectionDetails: {model: 'qwen2.5:0.5b'},
      restartable: false,
      logsAvailable: true,
      note: 'Spring AI uses this local model endpoint.'
    }
  ]
}

const scheduled = {
  schedulingPresent: true,
  total: 3,
  tasks: [
    {
      runnable: 'EchoScheduler.echo',
      triggerType: 'FIXED_RATE',
      expression: '300000',
      initialDelayMs: 0,
      timeUnit: 'ms'
    },
    {
      runnable: 'ProductWarmup.refreshCatalog',
      triggerType: 'CRON',
      expression: '0 */5 * * * *',
      initialDelayMs: null,
      timeUnit: 'ms'
    },
    {
      runnable: 'AiUsageRollup.aggregateMinute',
      triggerType: 'FIXED_DELAY',
      expression: '60000',
      initialDelayMs: 10000,
      timeUnit: 'ms'
    }
  ]
}

const dataReport = {
  total: 2,
  repositories: [
    {
      beanName: 'productRepository',
      repositoryInterface: 'io.github.jdubois.bootui.sample.ProductRepository',
      domainType: 'io.github.jdubois.bootui.sample.Product',
      idType: 'java.lang.Long',
      storeModule: 'JPA',
      queryMethodCount: 3,
      fragmentCount: 0
    },
    {
      beanName: 'chatAuditRepository',
      repositoryInterface: 'io.github.jdubois.bootui.sample.ChatAuditRepository',
      domainType: 'io.github.jdubois.bootui.sample.ChatAudit',
      idType: 'java.util.UUID',
      storeModule: 'JPA',
      queryMethodCount: 2,
      fragmentCount: 1
    }
  ]
}

const databaseConnectionPoolsReport = {
  available: true,
  unavailableReason: null,
  pools: [
    {
      beanName: 'dataSource',
      poolName: 'HikariPool-1',
      implementation: 'HikariCP',
      available: true,
      unavailableReason: null,
      jdbcUrl: 'jdbc:postgresql://localhost:5432/bootui_sample',
      username: 'bootui',
      driverClassName: 'org.postgresql.Driver',
      minimumIdle: 5,
      maximumPoolSize: 20,
      connectionTimeoutMs: 30000,
      validationTimeoutMs: 5000,
      idleTimeoutMs: 600000,
      maxLifetimeMs: 1800000,
      keepaliveTimeMs: 120000,
      readOnly: false,
      autoCommit: true
    },
    {
      beanName: 'readReplicaDataSource',
      poolName: 'HikariPool-read',
      implementation: 'HikariCP',
      available: true,
      unavailableReason: null,
      jdbcUrl: 'jdbc:postgresql://replica:5432/bootui_sample',
      username: 'bootui_ro',
      driverClassName: 'org.postgresql.Driver',
      minimumIdle: 2,
      maximumPoolSize: 8,
      connectionTimeoutMs: 30000,
      validationTimeoutMs: 5000,
      idleTimeoutMs: 600000,
      maxLifetimeMs: 1800000,
      keepaliveTimeMs: 0,
      readOnly: true,
      autoCommit: true
    }
  ]
}

const databaseConnectionPoolSnapshotSeries = {
  'HikariPool-1': [
    {active: 8, idle: 12, total: 20, pending: 0},
    {active: 14, idle: 6, total: 20, pending: 0},
    {active: 20, idle: 0, total: 20, pending: 3},
    {active: 18, idle: 2, total: 20, pending: 1}
  ],
  'HikariPool-read': [
    {active: 2, idle: 6, total: 8, pending: 0},
    {active: 3, idle: 5, total: 8, pending: 0}
  ]
}
const databaseConnectionPoolSnapshotCounters = {}

function databaseConnectionPoolSnapshot(poolName) {
  const series = databaseConnectionPoolSnapshotSeries[poolName] || [{active: 0, idle: 0, total: 0, pending: 0}]
  const index = databaseConnectionPoolSnapshotCounters[poolName] || 0
  databaseConnectionPoolSnapshotCounters[poolName] = index + 1
  const base = series[index % series.length]
  return {poolName, ...base}
}

const databaseConnectionPoolSizingReport = {
  poolLibraryPresent: true,
  framework: 'spring-boot',
  runtimeInsightsAvailable: true,
  total: 2,
  pools: [
    {
      beanName: 'dataSource',
      poolName: 'HikariPool-1',
      canonicalDataSource: 'default',
      implementation: 'HikariCP',
      currentMaximumPoolSize: 20,
      currentMinimumIdle: 5,
      connectionTimeoutMs: 30000,
      status: 'CANDIDATE_EXPERIMENT',
      candidateMaximumPoolSize: 24,
      candidateIsLowerBound: false,
      headline: 'Current maximum: 20 · Candidate experiment: 24 connections for this recorded workload.',
      explanation:
        '2 checkouts timed out at full capacity (20/20 active, p99 queue wait 86 ms); FIFO arrival replay needed 24 connections to keep 99% of queueing waits under 50 ms.',
      runtimeInsightsObservationId: 'pool-demand:default',
      observed: {
        captureActive: true,
        staleOrIncomplete: false,
        completedCheckouts: 312,
        inFlightCheckouts: 6,
        poolTimeoutFailures: 2,
        connectionErrors: 0,
        unclassifiedFailures: 0,
        peakActiveConnections: 20,
        p99ActiveConnections: 20,
        meanActiveConnections: 13.4,
        peakQueuedWaiters: 4,
        p99QueueWaitMs: 86,
        maxTimeoutWaitMs: 30002,
        nonSqlHoldPercent: 9,
        outboundCallHoldPercent: 0,
        maxConcurrentConnectionsPerRequest: 1
      },
      simulated: {
        model: 'FIFO arrival replay',
        targetQueueWaitP99Ms: 50,
        estimatedConnectionsForTarget: 24,
        targetMet: true,
        lowerBound: false
      },
      configuration: {
        framework: 'spring-boot',
        mappingVerified: true,
        propertyKey: 'spring.datasource.hikari.maximum-pool-size',
        snippet: '# Spring Boot: default Hikari datasource\nspring.datasource.hikari.maximum-pool-size=24',
        mappingNote:
          'Verified @ConfigurationProperties(prefix = "spring.datasource.hikari") binding on Hikari bean \'dataSource\'.',
        reloadRequirement:
          'Requires an application restart (or Spring DevTools restart) for the updated pool size to take effect.'
      },
      limitations: [
        'Local development traffic may not match production concurrency, query mix, or network latency; treat any candidate as a bounded experiment.',
        'Check total connection budget across all application replicas and external poolers against the database server max_connections (DB-POOL-002).'
      ],
      validationSteps: [
        'Verify replicas * 24 stays safely below the database server max_connections (DB-POOL-002 in Database Advisor).',
        'Propose updating only spring.datasource.hikari.maximum-pool-size=24 with explicit user authorization, restart, and compare steady-state p99 wait.'
      ]
    },
    {
      beanName: 'readReplicaDataSource',
      poolName: 'HikariPool-read',
      canonicalDataSource: 'readreplicadatasource',
      implementation: 'HikariCP',
      currentMaximumPoolSize: 8,
      currentMinimumIdle: 2,
      connectionTimeoutMs: 30000,
      status: 'NO_RESIZE_NEEDED',
      candidateMaximumPoolSize: null,
      candidateIsLowerBound: false,
      headline: 'Current maximum: 8 · No resize needed under observed traffic.',
      explanation: '148 checkouts completed without timeouts or sustained queueing.',
      runtimeInsightsObservationId: null,
      observed: {
        captureActive: true,
        staleOrIncomplete: false,
        completedCheckouts: 148,
        inFlightCheckouts: 2,
        poolTimeoutFailures: 0,
        connectionErrors: 0,
        unclassifiedFailures: 0,
        peakActiveConnections: 4,
        p99ActiveConnections: 3,
        meanActiveConnections: 1.6,
        peakQueuedWaiters: 0,
        p99QueueWaitMs: 0,
        maxTimeoutWaitMs: null,
        nonSqlHoldPercent: 4,
        outboundCallHoldPercent: 0,
        maxConcurrentConnectionsPerRequest: 1
      },
      simulated: null,
      configuration: {
        framework: 'spring-boot',
        mappingVerified: true,
        propertyKey: 'app.read-replica.hikari.maximum-pool-size',
        snippet: null,
        mappingNote: 'Verified.',
        reloadRequirement: 'Requires an application restart.'
      },
      limitations: ['Local development traffic may not match production concurrency.'],
      validationSteps: []
    }
  ]
}

const flyway = {
  total: 4,
  databases: [
    {
      name: 'flyway',
      currentVersion: '2',
      applied: 2,
      pending: 2,
      migrateEnabled: true,
      migrateDisabledReason: null,
      cleanEnabled: false,
      cleanDisabledReason: 'Flyway clean is disabled by spring.flyway.clean-disabled=true.',
      migrations: [
        flywayMigration('1', 'create catalog', 'SQL', 'SUCCESS', 'V1__create_catalog.sql', 34),
        flywayMigration('2', 'seed catalog', 'SQL', 'SUCCESS', 'V2__seed_catalog.sql', 18),
        flywayMigration('3', 'add catalog tags', 'SQL', 'PENDING', 'V3__add_catalog_tags.sql', null),
        flywayMigration('4', 'classify catalog books', 'SQL', 'PENDING', 'V4__classify_catalog_books.sql', null)
      ]
    }
  ]
}

const liquibase = {
  total: 4,
  databases: [
    {
      name: 'liquibase',
      applied: 2,
      pending: 2,
      updateEnabled: true,
      updateDisabledReason: null,
      changeSets: [
        liquibaseChangeSet(
          '001-create-inventory',
          'bootui',
          'db/changelog/db.changelog-base.xml',
          'Create inventory table',
          'EXECUTED',
          1
        ),
        liquibaseChangeSet(
          '002-seed-inventory',
          'bootui',
          'db/changelog/db.changelog-base.xml',
          'Seed inventory rows',
          'EXECUTED',
          2
        ),
        liquibaseChangeSet(
          '003-add-location',
          'bootui',
          'db/changelog/db.changelog-master.xml',
          'Add warehouse location',
          'PENDING',
          null
        ),
        liquibaseChangeSet(
          '004-add-restock-threshold',
          'bootui',
          'db/changelog/db.changelog-master.xml',
          'Add restock threshold',
          'PENDING',
          null
        )
      ]
    }
  ]
}

const heapDump = {
  hotspotAvailable: true,
  captureEnabled: true,
  rawDownloadEnabled: false,
  outputDirectory: '/tmp/bootui-heap-dumps',
  liveHeapUsedBytes: 184 * MB,
  freeDiskBytes: 128 * 1024 * MB,
  dumpCount: 1,
  maxDumps: 3,
  histogramTotalInstances: 1_842_517,
  histogramTotalBytes: 172 * MB,
  capture: {
    status: 'ANALYZED',
    message: null,
    capturedAtEpochMs: nowMillis - 45 * 1000
  },
  topClasses: [
    {rank: 1, className: 'byte[]', instances: 412_904, bytes: 58 * MB},
    {rank: 2, className: 'java.lang.String', instances: 388_211, bytes: 24 * MB},
    {rank: 3, className: 'java.util.HashMap$Node', instances: 196_540, bytes: 18 * MB},
    {rank: 4, className: 'java.lang.Object[]', instances: 84_320, bytes: 14 * MB},
    {rank: 5, className: 'io.github.jdubois.bootui.sample.Product', instances: 62_104, bytes: 11 * MB},
    {rank: 6, className: 'java.util.concurrent.ConcurrentHashMap$Node', instances: 51_882, bytes: 9 * MB},
    {rank: 7, className: 'char[]', instances: 47_219, bytes: 7 * MB},
    {rank: 8, className: 'java.lang.Long', instances: 40_511, bytes: 5 * MB},
    {rank: 9, className: 'java.util.ArrayList', instances: 28_640, bytes: 4 * MB},
    {rank: 10, className: 'java.lang.Integer', instances: 21_004, bytes: 3 * MB}
  ],
  dumps: [
    {
      name: 'heapdump-20260531-100245.hprof',
      sizeBytes: 196 * MB,
      live: true,
      createdAtEpochMs: nowMillis - 45 * 1000
    }
  ]
}

const threads = {
  available: true,
  unavailableReason: null,
  capturedAt: nowMillis - 1500,
  total: 6,
  daemonThreads: 3,
  peakThreads: 42,
  deadlockDetected: false,
  deadlockedThreadIds: [],
  virtualThreadsSupported: false,
  hiddenBootUiThreads: 0,
  quality: {
    provider: 'ThreadMXBean',
    threadKinds: ['PLATFORM'],
    enumeratedThreads: 6,
    capturedThreads: 6,
    vanishedThreads: 0,
    omittedThreads: 0,
    maxStackDepth: 128,
    populationComplete: true,
    stacksComplete: true,
    monitorsRead: true,
    synchronizersRead: false,
    limitations: []
  },
  stateCounts: [
    {state: 'RUNNABLE', count: 2},
    {state: 'WAITING', count: 2},
    {state: 'TIMED_WAITING', count: 1},
    {state: 'BLOCKED', count: 1}
  ],
  threads: [
    thread(42, 'http-nio-8080-exec-1', 'RUNNABLE', false, 180, [
      'org.springframework.web.servlet.DispatcherServlet.doDispatch(DispatcherServlet.java:1088)',
      'io.github.jdubois.bootui.sample.SampleController.products(SampleController.java:82)'
    ]),
    thread(43, 'http-nio-8080-exec-2', 'WAITING', false, 92, [
      'java.base/jdk.internal.misc.Unsafe.park(Native Method)',
      'java.base/java.util.concurrent.locks.LockSupport.park(LockSupport.java:371)'
    ]),
    thread(21, 'boundedElastic-1', 'TIMED_WAITING', true, 43, [
      'java.base/java.lang.Thread.sleep(Native Method)',
      'io.github.jdubois.bootui.sample.AiUsageRollup.aggregateMinute(AiUsageRollup.java:47)'
    ]),
    thread(55, 'order-processor-1', 'RUNNABLE', true, 17, [
      'io.github.jdubois.bootui.sample.ChatController.chat(ChatController.java:61)'
    ]),
    thread(14, 'DestroyJavaVM', 'WAITING', false, null, []),
    thread(16, 'HikariPool-1 housekeeper', 'BLOCKED', true, 8, [
      'com.zaxxer.hikari.pool.HikariPool.getConnection(HikariPool.java:192)'
    ])
  ]
}

const threadCaptures = {
  available: true,
  lowFootprint: false,
  retainedBytes: 0,
  captureLimit: 6,
  retainedByteLimit: 16 * 1024 * 1024,
  observationSamples: 3,
  maxObservationSamples: 3,
  observationIntervalMillis: 5000,
  captureDeadlineMillis: 2000,
  observationId: null,
  captures: [],
  page: {total: 0, matched: 0, offset: 0, limit: 25, returned: 0, hasMore: false}
}

const dataDetail = {
  repositoryInterface: 'io.github.jdubois.bootui.sample.ProductRepository',
  domainType: 'io.github.jdubois.bootui.sample.Product',
  idType: 'java.lang.Long',
  beanName: 'productRepository',
  storeModule: 'JPA',
  customImplementation: 'org.springframework.data.jpa.repository.support.SimpleJpaRepository',
  methods: [
    {
      origin: 'DERIVED',
      signature: 'List<Product> findByActiveTrueOrderByNameAsc()',
      query: null,
      namedQuery: null,
      nativeQuery: false
    },
    {
      origin: 'QUERY',
      signature: 'List<Product> findFeaturedProducts()',
      query: 'select p from Product p where p.active = true and p.category = :category',
      namedQuery: null,
      nativeQuery: false
    },
    {
      origin: 'CRUD',
      signature: 'Optional<Product> findById(Long id)',
      query: null,
      namedQuery: null,
      nativeQuery: false
    }
  ]
}

const cache = {
  cacheAvailable: true,
  clearEnabled: true,
  managerCount: 1,
  cacheCount: 3,
  tierCount: 3,
  operationCount: 4,
  warnings: [],
  managers: [
    {
      name: 'redisCacheManager',
      type: 'org.springframework.data.redis.cache.RedisCacheManager',
      composition: 'SIMPLE',
      dynamicCaches: 'YES',
      delegateTypes: [],
      noOp: false,
      caches: [
        cacheEntry('redisCacheManager', 'sample-products', 42, 512, 48),
        cacheEntry('redisCacheManager', 'sample-greetings', 26, 210, 19),
        cacheEntry('redisCacheManager', 'ai-response-snippets', 30, 94, 37)
      ]
    }
  ],
  operations: [
    {
      operation: '@Cacheable',
      beanName: 'sampleCatalog',
      targetType: 'io.github.jdubois.bootui.sample.SampleCatalog',
      method: 'activeProducts()',
      caches: ['sample-products'],
      key: "'active'",
      condition: null,
      unless: '#result.isEmpty()',
      allEntries: false,
      beforeInvocation: false
    },
    {
      operation: '@Cacheable',
      beanName: 'sampleCatalog',
      targetType: 'io.github.jdubois.bootui.sample.SampleCatalog',
      method: 'greeting(String,int)',
      caches: ['sample-greetings'],
      key: '#greeting + ":" + #retries',
      condition: null,
      unless: null,
      allEntries: false,
      beforeInvocation: false
    },
    {
      operation: '@CacheEvict',
      beanName: 'sampleCatalog',
      targetType: 'io.github.jdubois.bootui.sample.SampleCatalog',
      method: 'evictProducts()',
      caches: ['sample-products'],
      key: null,
      condition: null,
      unless: null,
      allEntries: true,
      beforeInvocation: false
    },
    {
      operation: '@CachePut',
      beanName: 'aiUsageService',
      targetType: 'io.github.jdubois.bootui.sample.AiUsageService',
      method: 'rememberSnippet(String)',
      caches: ['ai-response-snippets'],
      key: '#conversationId',
      condition: null,
      unless: null,
      allEntries: false,
      beforeInvocation: false
    }
  ]
}

const springSecurity = {
  springSecurityPresent: true,
  chains: [
    {
      order: 0,
      requestMatcher: '/admin/** or /api/secure/**',
      requestMatcherType: 'MvcRequestMatcher',
      csrfEnabled: false,
      corsEnabled: true,
      sessionManagementPresent: false,
      filters: [
        'DisableEncodeUrlFilter',
        'WebAsyncManagerIntegrationFilter',
        'HeaderWriterFilter',
        'CorsFilter',
        'AuthorizationFilter'
      ]
    },
    {
      order: 1,
      requestMatcher: 'any request',
      requestMatcherType: 'AnyRequestMatcher',
      csrfEnabled: true,
      corsEnabled: true,
      sessionManagementPresent: true,
      filters: [
        'SecurityContextHolderFilter',
        'CsrfFilter',
        'LogoutFilter',
        'UsernamePasswordAuthenticationFilter',
        'BasicAuthenticationFilter',
        'AuthorizationFilter'
      ]
    }
  ],
  auth: {
    authenticationProviderTypes: ['org.springframework.security.authentication.dao.DaoAuthenticationProvider'],
    userDetailsServiceTypes: ['org.springframework.security.provisioning.InMemoryUserDetailsManager'],
    configuredUsername: 'user'
  }
}

const securityEndpoints = {
  handlerMappingAvailable: true,
  total: 5,
  endpoints: [
    {
      method: 'GET',
      pattern: '/bootui/**',
      handler: 'BootUiForwardingController',
      chainIndex: 0,
      rule: 'permitAll',
      roles: [],
      bestEffort: false,
      description: 'LocalhostOnlyFilter enforces loopback access before security.'
    },
    {
      method: 'GET',
      pattern: '/api/sample/hello',
      handler: 'SampleController#hello',
      chainIndex: 1,
      rule: 'permitAll',
      roles: [],
      bestEffort: false,
      description: 'Public sample endpoint.'
    },
    {
      method: 'GET',
      pattern: '/admin',
      handler: 'AdminController#admin',
      chainIndex: 1,
      rule: 'hasRole',
      roles: ['ADMIN'],
      bestEffort: false,
      description: 'Admin-only sample route.'
    },
    {
      method: 'POST',
      pattern: '/api/chat',
      handler: 'ChatController#chat',
      chainIndex: 1,
      rule: 'authenticated',
      roles: [],
      bestEffort: true,
      description: 'Requires authenticated local user.'
    },
    {
      method: 'GET',
      pattern: '/api/secure',
      handler: 'HelloController#secure',
      chainIndex: 1,
      rule: 'authenticated',
      roles: [],
      bestEffort: false,
      description: 'Protected sample endpoint.'
    },
    {
      method: 'GET',
      pattern: '/api/secure/products',
      handler: 'HelloController#secureProducts',
      chainIndex: 1,
      rule: 'authenticated',
      roles: [],
      bestEffort: false,
      description: 'Secured, SQL-backed sample endpoint.'
    }
  ]
}

const pentesting = {
  localOnly: true,
  checksRun: 63,
  findingsFound: 4,
  disclaimer:
    'Heuristic local checks only against the host application; BootUI /bootui paths are excluded. ' +
    'An explicit scan sends at most one GET and one OPTIONS request directly to 127.0.0.1. ' +
    'This panel does not replace a manual security review or a full pentesting.',
  scan: {
    status: 'SCANNED',
    scanner: 'BootUI local OWASP hygiene',
    message:
      'Local OWASP hygiene checks completed against bounded host-application metadata and two direct loopback requests outside BootUI.',
    scannedAt: nowMillis - 45_000,
    checksRun: 63,
    findingsFound: 4
  },
  severityCounts: [
    {severity: 'HIGH', count: 1},
    {severity: 'MEDIUM', count: 1},
    {severity: 'LOW', count: 1},
    {severity: 'INFO', count: 1}
  ],
  coverage: [
    {
      category: 'A01:2025',
      title: 'Broken Access Control',
      description:
        'Use the Security panel to review CSRF and route authorization (SEC-CSRF-*, SEC-AUTHZ-*, SEC-RXF-*, QS-*); CORS preflight and header checks with A01 overlap are reported under A02.',
      status: 'HANDOFF'
    },
    {
      category: 'A02:2025',
      title: 'Security Misconfiguration',
      description: 'Synthetic responses, Spring configuration, and MVC mappings produced findings that require review.',
      status: 'REVIEW'
    },
    {
      category: 'A03:2025',
      title: 'Software Supply Chain Failures',
      description: 'Use the Dependencies advisor for explicit OSV dependency scanning.',
      status: 'HANDOFF'
    },
    {
      category: 'A04:2025',
      title: 'Cryptographic Failures',
      description: 'Cookie and transport signals were evaluated, but the deployed HTTPS edge still requires review.',
      status: 'REVIEW'
    },
    {
      category: 'A05:2025',
      title: 'Injection',
      description:
        'Injection probing is outside the passive scan. See Verified Proofs in the Pentesting panel for active coverage.',
      status: 'SKIPPED'
    },
    {
      category: 'A06:2025',
      title: 'Insecure Design',
      description: 'Threat modeling and business-logic abuse cases require manual review.',
      status: 'SKIPPED'
    },
    {
      category: 'A07:2025',
      title: 'Authentication Failures',
      description: 'Authentication metadata produced no finding; runtime login policy still requires review.',
      status: 'INFO'
    },
    {
      category: 'A08:2025',
      title: 'Software or Data Integrity Failures',
      description:
        'No findings were produced by the evaluated Jackson default-typing and JVM ObjectInputFilter checks. Custom deserializers, update integrity, and trusted artifact boundaries still require manual review.',
      status: 'INFO'
    },
    {
      category: 'A09:2025',
      title: 'Security Logging and Alerting Failures',
      description: 'Operational logging and alerting coverage require manual review.',
      status: 'SKIPPED'
    },
    {
      category: 'A10:2025',
      title: 'Mishandling of Exceptional Conditions',
      description: 'The bounded error response produced an implementation-detail finding.',
      status: 'REVIEW'
    }
  ],
  findings: [
    {
      id: 'PT-A05-007',
      severity: 'HIGH',
      confidence: 'High',
      title: 'CORS allows credentialed cross-origin requests',
      target: 'OPTIONS /__bootui_pentesting__/missing-resource',
      owaspCategory: 'A02:2025 Security Misconfiguration',
      evidence: 'Preflight reflected https://evil.example and allowed credentials.',
      recommendation: 'Allow credentials only for an explicit set of trusted origins.'
    },
    {
      id: 'PT-A05-006',
      severity: 'MEDIUM',
      confidence: 'High',
      title: 'Error response appears to expose implementation details',
      target: 'GET /__bootui_pentesting__/missing-resource',
      owaspCategory: 'A10:2025 Mishandling of Exceptional Conditions',
      evidence: 'Synthetic error response matched a Java source-line marker.',
      recommendation: 'Return a generic error response without stack traces or implementation details.'
    },
    {
      id: 'PT-A05-010',
      severity: 'LOW',
      confidence: 'Medium',
      title: 'Missing Content-Security-Policy header',
      target: 'GET /__bootui_pentesting__/missing-resource',
      owaspCategory: 'A02:2025 Security Misconfiguration',
      evidence: 'Synthetic browser-document response did not include Content-Security-Policy.',
      recommendation: 'Define a Content-Security-Policy to constrain script and content sources.'
    },
    {
      id: 'PT-A05-063',
      severity: 'INFO',
      confidence: 'Low',
      title: 'Local HTTP response advertises weak HSTS',
      target: 'GET /__bootui_pentesting__/missing-resource',
      owaspCategory: 'A04:2025 Cryptographic Failures',
      evidence:
        'The plaintext loopback response advertised HSTS without includeSubDomains; verify the deployed HTTPS edge.',
      recommendation: 'Use at least a one-year max-age with includeSubDomains on deployed HTTPS responses.'
    }
  ]
}

const architecture = {
  localOnly: true,
  disclaimer:
    "Heuristic, project-agnostic architecture rules run against the host application's own classes only. " +
    'These checks complement, but do not replace, a project-specific ArchUnit test suite or an architecture review.',
  basePackages: ['io.github.jdubois.bootui.sample'],
  classesAnalyzed: 42,
  rulesEvaluated: 44,
  violationsFound: 4,
  severityCounts: [
    {severity: 'HIGH', count: 1},
    {severity: 'MEDIUM', count: 2},
    {severity: 'LOW', count: 1},
    {severity: 'INFO', count: 0}
  ],
  scan: {
    analyzer: 'BootUI ArchUnit hygiene',
    status: 'SCANNED',
    message: 'Architecture rules completed against 42 application class(es) under the detected base package(s).',
    scannedAt: nowMillis - 35_000,
    rulesEvaluated: 44,
    classesAnalyzed: 42,
    violationsFound: 4
  },
  results: [
    architectureResult(
      'ARCH-SPRING-004',
      'Beans should not self-invoke their own proxied methods',
      'Spring stereotypes',
      'HIGH',
      'Detects direct self-invocation of @Transactional, @Async, or @Cacheable methods, which bypasses the Spring proxy and silently disables the behaviour.',
      'VIOLATION',
      1,
      ['io.github.jdubois.bootui.sample.order.OrderService.placeOrder() self-invokes @Transactional method confirm()'],
      'Move the proxied method to a collaborating bean or inject a self-reference so the Spring proxy is applied.'
    ),
    architectureResult(
      'ARCH-SPRING-001',
      'Classes should not use field injection',
      'Spring stereotypes',
      'MEDIUM',
      'Detects @Autowired or @Value on fields instead of constructor injection.',
      'VIOLATION',
      3,
      [
        'Field io.github.jdubois.bootui.sample.catalog.CatalogService.repository is annotated with @Autowired',
        'Field io.github.jdubois.bootui.sample.order.OrderController.orderService is annotated with @Autowired',
        'Field io.github.jdubois.bootui.sample.web.GreetingController.greeter is annotated with @Value'
      ],
      'Inject collaborators through the constructor instead of annotating fields.'
    ),
    architectureResult(
      'ARCH-PKG-001',
      'Packages should be free of cycles',
      'Package structure',
      'MEDIUM',
      'Detects cyclic dependencies between the top-level package slices under the application base package.',
      'VIOLATION',
      2,
      [
        'Cycle between slices: io.github.jdubois.bootui.sample.catalog -> io.github.jdubois.bootui.sample.order',
        'Cycle between slices: io.github.jdubois.bootui.sample.order -> io.github.jdubois.bootui.sample.catalog'
      ],
      'Break the dependency cycle by extracting shared types or inverting one of the dependencies so packages form a directed acyclic graph.'
    ),
    architectureResult(
      'ARCH-CODE-001',
      'Classes should not access standard streams',
      'Coding practices',
      'LOW',
      'Detects direct use of System.out or System.err instead of a logging framework.',
      'VIOLATION',
      1,
      [
        'Method <io.github.jdubois.bootui.sample.order.OrderService.process()> calls method <java.lang.Throwable.printStackTrace()> in (OrderService.java:58)'
      ],
      'Replace System.out / System.err calls with a logger (e.g. SLF4J) so output is structured and configurable.'
    )
  ]
}

const errorContractEntry = (
  id,
  exceptionType,
  component,
  method,
  scope,
  scopeTarget,
  precedence,
  status,
  bodyCategory,
  bodyType
) => ({
  id,
  exceptionType,
  exceptionSimpleName: exceptionType.substring(exceptionType.lastIndexOf('.') + 1),
  component,
  componentSimpleName: component.substring(component.lastIndexOf('.') + 1),
  method,
  source: 'EXCEPTION_HANDLER',
  scope,
  scopeTarget,
  precedence,
  precedenceSource: scope === 'GLOBAL' ? 'ORDER_ANNOTATION' : 'CONTROLLER_LOCAL',
  status,
  statusSource: 'RESPONSE_STATUS',
  bodyCategory,
  bodyType,
  produces: ['application/problem+json']
})

const restApiErrorContract = {
  available: true,
  unavailableReason: null,
  total: 5,
  handlerCount: 5,
  componentCount: 2,
  exceptionTypeCount: 5,
  truncated: false,
  maxEntries: 200,
  entries: [
    errorContractEntry(
      'ec-1',
      'io.github.jdubois.bootui.sample.ProductNotFoundException',
      'io.github.jdubois.bootui.sample.SampleExceptionHandler',
      'handleProductNotFound',
      'GLOBAL',
      '@RestControllerAdvice',
      0,
      '404 NOT_FOUND',
      'PROBLEM_DETAIL',
      'org.springframework.http.ProblemDetail'
    ),
    errorContractEntry(
      'ec-2',
      'jakarta.validation.ConstraintViolationException',
      'io.github.jdubois.bootui.sample.SampleExceptionHandler',
      'handleConstraintViolation',
      'GLOBAL',
      '@RestControllerAdvice',
      0,
      '400 BAD_REQUEST',
      'PROBLEM_DETAIL',
      'org.springframework.http.ProblemDetail'
    ),
    errorContractEntry(
      'ec-3',
      'org.springframework.web.bind.MethodArgumentNotValidException',
      'io.github.jdubois.bootui.sample.SampleExceptionHandler',
      'handleValidationErrors',
      'GLOBAL',
      '@RestControllerAdvice',
      0,
      '400 BAD_REQUEST',
      'CUSTOM_BODY',
      'io.github.jdubois.bootui.sample.ValidationErrorResponse'
    ),
    errorContractEntry(
      'ec-4',
      'java.lang.IllegalStateException',
      'io.github.jdubois.bootui.sample.SampleExceptionHandler',
      'handleIllegalState',
      'GLOBAL',
      '@RestControllerAdvice',
      0,
      '409 CONFLICT',
      'PROBLEM_DETAIL',
      'org.springframework.http.ProblemDetail'
    ),
    errorContractEntry(
      'ec-5',
      'io.github.jdubois.bootui.sample.OrderRejectedException',
      'io.github.jdubois.bootui.sample.OrderController',
      'handleOrderRejected',
      'CONTROLLER',
      'OrderController',
      -1,
      '422 UNPROCESSABLE_ENTITY',
      'PROBLEM_DETAIL',
      'org.springframework.http.ProblemDetail'
    )
  ],
  page: {
    total: 5,
    matched: 5,
    offset: 0,
    limit: 50,
    returned: 5,
    hasMore: false
  }
}

const restApi = {
  localOnly: true,
  disclaimer:
    "Heuristic, project-agnostic REST API design rules run against the host application's own controllers only. " +
    'These checks complement, but do not replace, an API design review or contract testing. ' +
    'Security concerns (CORS, authentication, authorization) are covered by the Security Advisor.',
  basePackages: ['io.github.jdubois.bootui.sample'],
  controllersAnalyzed: 6,
  handlersAnalyzed: 18,
  rulesEvaluated: 53,
  violationsFound: 4,
  severityCounts: [
    {severity: 'HIGH', count: 1},
    {severity: 'MEDIUM', count: 2},
    {severity: 'LOW', count: 1},
    {severity: 'INFO', count: 0}
  ],
  scan: {
    analyzer: 'BootUI REST API Advisor',
    status: 'SCANNED',
    message:
      'REST API rules completed against 6 controller(s) and 18 handler method(s) under the detected base package(s).',
    scannedAt: nowMillis - 30_000,
    rulesEvaluated: 53,
    controllersAnalyzed: 6,
    handlersAnalyzed: 18,
    violationsFound: 4
  },
  exposure: {
    status: 'AVAILABLE',
    source: 'LIVE',
    message: 'Evaluated 18 runtime handler mappings against OpenAPI operations and security filter chains.',
    undocumentedCount: 1,
    unauthenticatedMutationCount: 1,
    unclassifiedRoutes: 0,
    truncated: false,
    endpoints: [
      {
        method: 'POST',
        path: '/api/orders',
        documentation: 'UNDOCUMENTED',
        authentication: 'PUBLIC',
        undocumented: true,
        unauthenticatedMutation: true
      },
      {
        method: 'GET',
        path: '/api/orders/{id}',
        documentation: 'DOCUMENTED',
        authentication: 'RESTRICTED',
        undocumented: false,
        unauthenticatedMutation: false
      }
    ]
  },
  results: [
    restApiResult(
      'RAPI-DTO-001',
      "Don't expose JPA entities in responses",
      'DTO & payload contracts',
      'HIGH',
      'Returning a JPA @Entity couples the API to the persistence model and can leak lazy associations or internal fields and trigger serialization-time queries.',
      'VIOLATION',
      2,
      [
        'io.github.jdubois.bootui.sample.order.OrderController.getOrder() returns entity Order',
        'io.github.jdubois.bootui.sample.order.OrderController.listOrders() returns a collection of entity Order'
      ],
      'Map entities to a response DTO/record and return that instead.',
      'https://www.rfc-editor.org/rfc/rfc9110.html'
    ),
    restApiResult(
      'RAPI-NAME-001',
      'Resource paths are nouns, not verbs',
      'Naming & resource design',
      'MEDIUM',
      'Verb-based path segments such as /getUser or /createOrder duplicate the HTTP method and break the resource-oriented REST model.',
      'VIOLATION',
      1,
      ['GET /api/orders/getOrder uses a verb segment "getOrder"'],
      'Model resources as nouns (/users, /orders) and express the action with the HTTP method.',
      'https://www.rfc-editor.org/rfc/rfc9110.html'
    ),
    restApiResult(
      'RAPI-VALID-001',
      '@RequestBody is validated',
      'Input validation & binding',
      'MEDIUM',
      'A @RequestBody parameter without @Valid/@Validated is bound without bean-validation, so malformed payloads reach the business logic unchecked.',
      'VIOLATION',
      1,
      ['POST /api/orders binds @RequestBody CreateOrderRequest without @Valid'],
      'Annotate the @RequestBody parameter with @Valid (or @Validated) so payloads are validated.',
      'https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-controller/ann-validation.html'
    ),
    restApiResult(
      'RAPI-MAP-005',
      'Consistent path style (no trailing slash)',
      'Routing & HTTP method mapping',
      'LOW',
      'Trailing slashes and doubled slashes in mapping paths create inconsistent URLs; trailing-slash matching is also disabled by default in Spring 6+.',
      'VIOLATION',
      1,
      ['GET /api/orders/ declares a trailing slash'],
      'Declare mapping paths without trailing slashes and without empty segments.',
      'https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-controller.html'
    )
  ]
}

const hibernate = {
  localOnly: true,
  disclaimer:
    "Heuristic Hibernate/JPA mapping rules run against the host application's mapped entities only. " +
    "These checks are review prompts, not verdicts, and should be validated against the application's data access patterns.",
  entityPackages: ['io.github.jdubois.bootui.sample'],
  entitiesAnalyzed: 6,
  rulesEvaluated: 80,
  violationsFound: 5,
  severityCounts: [
    {severity: 'HIGH', count: 1},
    {severity: 'MEDIUM', count: 4},
    {severity: 'LOW', count: 0},
    {severity: 'INFO', count: 3}
  ],
  scan: {
    analyzer: 'BootUI Hibernate Advisor',
    status: 'PARTIAL',
    message:
      'Hibernate Advisor inspected 6 entity mappings across 1 persistence units. Attempted 80 distinct rules ' +
      '(80 unit/application evaluations); failed 0, required evidence unavailable 3, otherwise skipped 9. ' +
      'See diagnostics for 3 entries naming each affected rule and unit.',
    scannedAt: nowMillis - 28_000,
    rulesEvaluated: 80,
    entitiesAnalyzed: 6,
    violationsFound: 5
  },
  results: [
    hibernateResult(
      'HIB-FETCH-001',
      'Review eager to-one fetch plans',
      'Fetching',
      'MEDIUM',
      "Reviews @ManyToOne and @OneToOne mappings with FetchType.EAGER, including JPA's default. The declaration alone does not establish query counts or unbounded loading.",
      2,
      [
        'io.github.jdubois.bootui.sample.order.Order#customer is mapped as FetchType.EAGER.',
        'io.github.jdubois.bootui.sample.invoice.Invoice#order is mapped as FetchType.EAGER.'
      ],
      'Review whether each use case needs the to-one association. Consider LAZY mappings with explicit fetch joins, entity graphs, or DTO queries; verify the actual query plan.'
    ),
    hibernateResult(
      'HIB-FETCH-010',
      'Eager collection fetching should stay bounded',
      'Fetching',
      'HIGH',
      'Detects @OneToMany, @ManyToMany, and @ElementCollection mappings with FetchType.EAGER. Loading all collection members can amplify the fetched graph and payload.',
      1,
      [
        'io.github.jdubois.bootui.sample.preferences.Preferences#enabledFeatures is an @ElementCollection mapped as FetchType.EAGER.'
      ],
      'Prefer LAZY collections and fetch required members explicitly with targeted queries, fetch joins, entity graphs, or DTO queries. Bound collection loading to the use case.'
    ),
    hibernateResult(
      'HIB-ID-001',
      'Generated identifiers should avoid GenerationType.IDENTITY',
      'Identifiers',
      'MEDIUM',
      'Detects identifiers using GenerationType.IDENTITY, which prevents JDBC batch inserts.',
      1,
      ['io.github.jdubois.bootui.sample.Product#id uses GenerationType.IDENTITY.'],
      "Prefer SEQUENCE with allocationSize and Hibernate's pooled optimizer when the database supports sequences."
    ),
    hibernateResult(
      'HIB-MAP-023',
      'Set element collections of embeddables need equals and hashCode',
      'Mapping',
      'MEDIUM',
      'Detects @ElementCollection Set attributes whose @Embeddable element class does not override both equals and hashCode.',
      1,
      [
        'io.github.jdubois.bootui.sample.Product#dimensions is a Set of @Embeddable Dimension, which does not override equals and hashCode; Hibernate rewrites the whole collection table when the owner is flushed.'
      ],
      "Implement equals and hashCode over the embeddable's value state, or use a record."
    ),
    hibernateResult(
      'HIB-FETCH-002',
      'Batch fetching should cover lazy secondary-select associations',
      'Fetching',
      'INFO',
      'Detects lazy to-one and collection associations that can initialize through secondary selects without hibernate.default_batch_fetch_size or an applicable @BatchSize.',
      3,
      [
        'io.github.jdubois.bootui.sample.SampleOrder#tags can initialize through secondary selects without a global batch-fetch size or applicable @BatchSize.',
        'io.github.jdubois.bootui.sample.SampleOrder#invoices can initialize through secondary selects without a global batch-fetch size or applicable @BatchSize.',
        'io.github.jdubois.bootui.sample.SampleCustomer#invoices can initialize through secondary selects without a global batch-fetch size or applicable @BatchSize.'
      ],
      'Set a bounded hibernate.default_batch_fetch_size or targeted @BatchSize for associations traversed across multiple owner rows; use explicit fetch plans or paged queries for a single oversized collection.'
    )
  ],
  diagnostics: [
    {
      source: 'HIB-QUERY-005',
      unit: 'default',
      level: 'WARNING',
      message:
        'No conclusion reached. Required evidence unavailable: 2 × repository query method(s) whose query provenance ' +
        'is unverified (named query, query rewriter, or unverified method) (SampleOrderRepository#findRecent, ' +
        'SampleOrderRepository#findByTag).'
    },
    {
      source: 'HIB-CONFIG-004',
      unit: 'default',
      level: 'WARNING',
      message:
        'No conclusion reached. Required evidence unavailable: 1 × effective persistence-unit setting(s) unavailable.'
    },
    {
      source: 'HIB-CONFIG-008',
      unit: 'default',
      level: 'INFO',
      message:
        'No conclusion reached. Required evidence unavailable: 1 × pool auto-commit and resource-local guarantees, ' +
        'which this advisor does not observe by design.'
    }
  ]
}

const security = {
  localOnly: true,
  disclaimer:
    "Heuristic Spring Security rules run against the host application's registered filter chains and security beans only. " +
    "These checks are review prompts, not verdicts, and should be validated against the application's threat model.",
  filterChains: [
    'Or [PathPattern [/admin/**], PathPattern [/api/secure], PathPattern [/api/secure/**]]',
    'any request'
  ],
  filterChainsAnalyzed: 2,
  rulesEvaluated: 54,
  violationsFound: 5,
  severityCounts: [
    {severity: 'HIGH', count: 2},
    {severity: 'MEDIUM', count: 2},
    {severity: 'LOW', count: 0},
    {severity: 'INFO', count: 1}
  ],
  scan: {
    analyzer: 'BootUI Spring Security Advisor',
    status: 'SCANNED',
    message: 'Security Advisor completed against 2 application filter chains.',
    scannedAt: nowMillis - 36_000,
    rulesEvaluated: 54,
    filterChainsAnalyzed: 2,
    violationsFound: 5
  },
  results: [
    securityResult(
      'SEC-ACT-002',
      'Sensitive actuator endpoints should not be exposed',
      'Actuator exposure',
      'HIGH',
      'Detects high-value actuator endpoints (env, beans, configprops, heapdump, threaddump, shutdown) in the web exposure list.',
      3,
      [
        "Actuator endpoint 'env' is web-exposed.",
        "Actuator endpoint 'configprops' is web-exposed.",
        "Actuator endpoint 'mappings' is web-exposed."
      ],
      'Remove sensitive endpoints from management.endpoints.web.exposure.include or protect them with authentication.'
    ),
    securityResult(
      'SEC-AUTHZ-002',
      'Avoid blanket permitAll authorization',
      'Authorization',
      'HIGH',
      'Detects a chain whose authorization grants every request to anonymous callers.',
      1,
      ['Chain #1 (any request) permits every request anonymously even though it configures authentication.'],
      'Restrict sensitive paths and finish with anyRequest().authenticated(); keep permitAll only for public endpoints.'
    ),
    securityResult(
      'SEC-ACT-003',
      'Exposed actuator endpoints should be protected by a security chain',
      'Actuator exposure',
      'MEDIUM',
      'Detects web-exposed actuator endpoints an anonymous caller can reach.',
      1,
      ['Actuator endpoints are exposed at /actuator but Chain #1 (any request) permits anonymous access to that path.'],
      'Require authentication for the actuator base path, in the chain that matches it or a dedicated one.'
    ),
    securityResult(
      'SEC-AUTH-008',
      'hideUserNotFoundExceptions should stay enabled',
      'Authentication',
      'MEDIUM',
      'An active supported DAO provider retains distinct internal unknown-user exceptions. Response handlers and externally visible errors are not observed.',
      1,
      ['An active provider sets hideUserNotFoundExceptions=false; review externally visible failure handling.'],
      'Prefer hideUserNotFoundExceptions=true and verify that failure handlers do not disclose account existence.'
    ),
    securityResult(
      'SEC-ACT-006',
      'Sensitive actuator endpoints should use an isolated management port',
      'Actuator exposure',
      'INFO',
      'Notes that sensitive actuator endpoints are exposed on the main application port.',
      1,
      ['Sensitive actuator endpoints are exposed but management.server.port is unset.'],
      'Set management.server.port to a separate, network-restricted port.'
    )
  ]
}

const spring = {
  localOnly: true,
  disclaimer:
    'Heuristic, project-agnostic Spring rules run against the running application context and Environment only. ' +
    'These checks are review prompts, not verdicts, and should be validated against the application design and tests.',
  rulesEvaluated: 46,
  violationsFound: 4,
  componentsAnalyzed: 168,
  inspected: [
    'Active profiles: dev',
    'JSON mapper beans of the same type: primaryMapper, auditMapper',
    'RestTemplate beans: restTemplate',
    'spring.application.name: (unset)',
    'debug flag: true',
    'spring-boot-devtools: present on classpath'
  ],
  severityCounts: [
    {severity: 'HIGH', count: 0},
    {severity: 'MEDIUM', count: 1},
    {severity: 'LOW', count: 1},
    {severity: 'INFO', count: 2}
  ],
  scan: {
    analyzer: 'BootUI Spring Advisor',
    status: 'SCANNED',
    message: 'Spring Advisor evaluated 46 rules against bounded, non-eager application metadata.',
    scannedAt: nowMillis - 28_000,
    rulesEvaluated: 46,
    componentsAnalyzed: 168,
    violationsFound: 4
  },
  results: [
    restApiResult(
      'SPRING-WIRING-001',
      'Review bean definition overriding permission',
      'Bean wiring',
      'MEDIUM',
      'The observed bean factory permits replacement of same-name definitions; this does not prove an override occurred.',
      'VIOLATION',
      1,
      ['The current bean factory permits bean definition overriding; no actual replacement was inferred.'],
      'Keep overriding disabled unless replacement is deliberate. Review effective factory configuration, not only spring.main properties.',
      'https://docs.spring.io/spring-boot/reference/features/spring-application.html'
    ),
    restApiResult(
      'SPRING-WIRING-003',
      'Review default JSON mapper selection',
      'Bean wiring',
      'INFO',
      'Checks Jackson 2 ObjectMapper and Jackson 3 JsonMapper groups independently for unresolved default candidate metadata.',
      'VIOLATION',
      1,
      [
        'Same-type JSON mapper default candidate metadata is unresolved: primaryMapper, auditMapper. Qualified injection may be intentional.'
      ],
      'Review qualifiers, aliases, primary/default/fallback flags and intended mapper use. Multiple mappers can be legitimate.',
      'https://docs.spring.io/spring-boot/reference/features/json.html'
    ),
    restApiResult(
      'SPRING-WIRING-007',
      'Review RestTemplate migration',
      'Bean wiring',
      'LOW',
      'A RestTemplate bean is declared, not necessarily used. Review actual call sites before migration.',
      'VIOLATION',
      1,
      ['RestTemplate bean: restTemplate'],
      "When migrating active call sites, inject Boot's RestClient.Builder to retain shared customizations. Keep dependency-required RestTemplate usage deliberate.",
      'https://docs.spring.io/spring-framework/reference/integration/rest-clients.html'
    ),
    restApiResult(
      'SPRING-CONFIG-002',
      'Review broad verbose logging configuration',
      'Configuration',
      'INFO',
      'Configured debug/trace intent may increase output and expose internals. It does not establish current runtime logger levels.',
      'VIOLATION',
      1,
      ["debug is configured for selected diagnostic loggers, not every logger's effective level."],
      'Review the diagnostic need and configure targeted logger levels. Runtime logging changes require separate observation.',
      'https://docs.spring.io/spring-boot/reference/features/logging.html'
    )
  ]
}

const quarkusAdvisor = {
  localOnly: true,
  disclaimer:
    'Heuristic, project-agnostic Quarkus rules run against the running application and its MicroProfile Config only. ' +
    'These checks are review prompts, not verdicts, and should be validated against the application design and tests.',
  rulesEvaluated: 23,
  violationsFound: 4,
  componentsAnalyzed: 54,
  inspected: [
    'Active profiles: dev',
    'CDI beans: 54 (@ApplicationScoped, @RequestScoped, @Singleton)',
    'Config injection: @ConfigProperty ×6, @ConfigMapping ×0',
    'JAX-RS resources: 7',
    'Hibernate %prod schema strategy: drop-and-create',
    'Hibernate %prod SQL logging: enabled'
  ],
  severityCounts: [
    {severity: 'HIGH', count: 1},
    {severity: 'MEDIUM', count: 2},
    {severity: 'LOW', count: 0},
    {severity: 'INFO', count: 1}
  ],
  scan: {
    analyzer: 'BootUI Quarkus Advisor',
    status: 'SCANNED',
    message: 'Quarkus Advisor evaluated 23 rules against the running application.',
    scannedAt: nowMillis - 28_000,
    rulesEvaluated: 23,
    componentsAnalyzed: 54,
    violationsFound: 4
  },
  results: [
    restApiResult(
      'QA-PROD-002',
      'Automatic schema changes in observed production configuration',
      'Production',
      'HIGH',
      'Observed production configuration requests drop-and-create. These declarations do not prove a future deployment’s effective configuration.',
      'VIOLATION',
      1,
      ['%prod quarkus.hibernate-orm.schema-management.strategy = drop-and-create'],
      'Review schema creation and alteration before production use; prefer reviewed migrations where appropriate.',
      'https://quarkus.io/guides/hibernate-orm#schema-generation'
    ),
    restApiResult(
      'QA-CDI-004',
      'Public field on a normal-scoped bean',
      'CDI',
      'MEDIUM',
      'Direct public-field access through a normal-scoped client proxy does not reach the contextual instance. Field accesses have not been observed.',
      'VIOLATION',
      1,
      ['CatalogService.requestCount is a public non-static field on a resolved @ApplicationScoped bean.'],
      'Make the field private and access it through methods that delegate to the current contextual instance.',
      'https://quarkus.io/guides/cdi-reference'
    ),
    restApiResult(
      'QA-CFG-002',
      'SQL logging in observed production configuration',
      'Configuration',
      'MEDIUM',
      'Observed production configuration enables SQL logging. This does not establish bind-parameter logging or prove a deployed setting.',
      'VIOLATION',
      1,
      ['%prod quarkus.hibernate-orm.log.sql = true'],
      'Review whether SQL logging is appropriate for production and its log handling requirements.',
      'https://quarkus.io/guides/hibernate-orm#logging-sql'
    ),
    restApiResult(
      'QA-WEB-004',
      'HTTP request draining is not configured',
      'Web',
      'INFO',
      'The configured zero shutdown timeout disables waiting for in-flight HTTP requests; zero does not mean waiting without limit.',
      'VIOLATION',
      1,
      ['quarkus.shutdown.timeout=0s disables HTTP request draining.'],
      'Set a positive duration if HTTP request draining is needed. Removing the override does not enable draining.',
      'https://quarkus.io/guides/http-reference'
    )
  ]
}

const quarkusSecurity = {
  localOnly: true,
  disclaimer:
    "Heuristic Quarkus Security rules run against the host application's HTTP permission policies, MicroProfile Config, and " +
    "role-annotated endpoints only. These checks are review prompts, not verdicts, and should be validated against the application's threat model.",
  filterChains: [
    'quarkus.http.auth.permission.public → paths=/*, policy=permit',
    'quarkus.http.auth.permission.admin → paths=/admin/*, policy=roles [ADMIN]',
    '@RolesAllowed → SecureResource#secured [USER]'
  ],
  filterChainsAnalyzed: 3,
  rulesEvaluated: 51,
  violationsFound: 5,
  severityCounts: [
    {severity: 'CRITICAL', count: 1},
    {severity: 'HIGH', count: 2},
    {severity: 'MEDIUM', count: 0},
    {severity: 'LOW', count: 2}
  ],
  scan: {
    analyzer: 'BootUI Quarkus Security Advisor',
    status: 'SCANNED',
    message: 'Security Advisor completed against 3 permission policies.',
    scannedAt: nowMillis - 36_000,
    rulesEvaluated: 51,
    filterChainsAnalyzed: 3,
    violationsFound: 5
  },
  results: [
    quarkusSecurityResult(
      'QS-CORS-002',
      'CORS wildcard origin combined with credentials',
      'CORS',
      'CRITICAL',
      'CORS is configured with a wildcard origin while quarkus.http.cors.access-control-allow-credentials=true. Browsers will send credentials (cookies, Authorization headers) to any origin, enabling cross-site credential theft.',
      1,
      ['quarkus.http.cors.origins = * with access-control-allow-credentials = true'],
      'Never combine a wildcard origin with credentials. List explicit trusted origins in quarkus.http.cors.origins.'
    ),
    quarkusSecurityResult(
      'QS-AUTH-002',
      'Basic authentication without enforced TLS',
      'Authentication',
      'HIGH',
      'HTTP Basic authentication is enabled without an enforced TLS policy. Basic credentials are Base64-encoded, not encrypted, so they are exposed on plaintext connections.',
      1,
      ['quarkus.http.auth.basic = true with no quarkus.http.insecure-requests policy.'],
      'Require TLS (quarkus.http.insecure-requests=redirect or disabled) or switch to a token-based mechanism such as OIDC.'
    ),
    quarkusSecurityResult(
      'QS-AUTHZ-002',
      'Permission policy permits all paths',
      'Authorization',
      'HIGH',
      'An HTTP permission policy permits all paths (paths=/*, policy=permit), granting anonymous access to every endpoint including any intended to be protected.',
      1,
      ['quarkus.http.auth.permission.public: paths=/*, policy=permit'],
      'Scope permit policies to genuinely public paths and protect the rest with a roles-based or authenticated policy.'
    ),
    quarkusSecurityResult(
      'QS-CORS-001',
      'CORS allows any origin',
      'CORS',
      'LOW',
      'CORS is configured to allow any origin, so any website can call the API from a browser.',
      1,
      ['quarkus.http.cors.origins = *'],
      'Restrict quarkus.http.cors.origins to the explicit set of trusted front-end origins.'
    ),
    quarkusSecurityResult(
      'QS-HDR-001',
      'No security response headers configured',
      'Security headers',
      'LOW',
      'No security response headers (Content-Security-Policy, X-Frame-Options, X-Content-Type-Options, Strict-Transport-Security) are configured via quarkus.http.header.* or a response filter.',
      1,
      ['No quarkus.http.header.* entries and no @ServerResponseFilter adding security headers.'],
      'Add baseline security headers (X-Content-Type-Options=nosniff, X-Frame-Options=DENY, a Content-Security-Policy, and HSTS on TLS).'
    )
  ]
}

const buildFinding = {
  id: 'BUILD-TEST-003',
  name: 'Failsafe has no verification goal',
  category: 'Verification',
  severity: 'HIGH',
  status: 'VIOLATION',
  violationCount: 1,
  sampleViolations: ['orders/pom.xml: Failsafe integration-test without verify'],
  description:
    'Failsafe defers reporting integration test failures until verify. A binding to integration-test alone is not a gate.',
  recommendation: 'In the Failsafe execution bind both goals to their default phases, then invoke verify.',
  learnMoreUrl: 'https://maven.apache.org/surefire/maven-failsafe-plugin/',
  dismissed: false,
  snippet: '<goals>\n  <goal>integration-test</goal>\n  <goal>verify</goal>\n</goals>',
  followUpSnippets: {}
}
const buildWorkspace = {
  pom: '../pom.xml',
  checkoutId: 'e8bd3aa29cc7',
  historyId: '91a31eb47cab',
  command: './mvnw',
  notice: null
}
const buildAdvisor = {
  localOnly: true,
  disclaimer: 'Local Maven declarations only. No Maven execution, user settings or remote resolution.',
  workspace: buildWorkspace,
  scan: {
    analyzer: 'Maven',
    status: 'SCANNED',
    message: 'Maven projects checked: 1',
    scannedAt: nowMillis,
    rulesEvaluated: 12,
    violationsFound: 1
  },
  evidence: {usable: true, coverageComplete: true, limitations: []},
  violationDetails: {
    scanId: 'build-checks-1',
    total: 1,
    retained: 1,
    retentionLimit: 10000,
    truncated: false,
    locationNotes: [],
    changes: null
  },
  severityCounts: [{severity: 'HIGH', count: 1}],
  rulesEvaluated: 12,
  violationsFound: 1,
  results: [buildFinding],
  analysisErrors: [],
  rules: [
    buildFinding,
    {
      id: 'BUILD-REACTOR-001',
      status: 'TIP',
      name: 'Build only the affected modules',
      description: 'Verify one module and its dependencies instead of the whole reactor.'
    },
    {
      id: 'BUILD-SPEED-003',
      status: 'TIP',
      name: 'Benchmark Maven Daemon (mvnd)',
      description: 'Reuse a warm JVM between local builds.'
    },
    {
      id: 'BUILD-CACHE-005',
      status: 'TIP',
      name: 'Try the Apache Maven Build Cache Extension',
      description: 'Reuse outputs of unchanged modules across builds.'
    }
  ]
}
const buildRun = {
  id: 'orders',
  startedAt: nowMillis - 60000,
  durationMs: 18400,
  requestedWorkers: 2,
  parallelism: {
    workerCapacity: 2,
    peakModules: 2,
    averageModules: 20100 / 17300,
    utilizationPercent: (20100 / 34600) * 100,
    readyWhileFullMs: 0,
    underfilledMs: 14500,
    underfilledCount: 2,
    underfilledPeriods: [
      {startMs: 800, durationMs: 3800},
      {startMs: 7400, durationMs: 10700}
    ],
    guidance:
      'No independent work was waiting while all slots were occupied. Check the critical path before adding workers.'
  },
  status: 'SUCCESS',
  mavenVersion: '3.10.3',
  javaVersion: '21',
  goals: ['verify'],
  modules: [
    {name: 'order-model', startMs: 800, durationMs: 3800, status: 'SUCCESS', dependencies: []},
    {name: 'order-store', startMs: 4600, durationMs: 5100, status: 'SUCCESS', dependencies: ['order-model']},
    {name: 'order-client', startMs: 4600, durationMs: 2800, status: 'SUCCESS', dependencies: ['order-model']},
    {name: 'orders', startMs: 9700, durationMs: 8400, status: 'SUCCESS', dependencies: ['order-store', 'order-client']}
  ],
  executions: [
    {module: 'order-model', plugin: 'compiler', goal: 'compile', startMs: 1000, durationMs: 1200, status: 'SUCCESS'},
    {module: 'order-model', plugin: 'surefire', goal: 'test', startMs: 2400, durationMs: 2100, status: 'SUCCESS'},
    {module: 'order-store', plugin: 'compiler', goal: 'compile', startMs: 4800, durationMs: 1100, status: 'SUCCESS'},
    {module: 'order-store', plugin: 'surefire', goal: 'test', startMs: 6100, durationMs: 3400, status: 'SUCCESS'},
    {module: 'order-client', plugin: 'compiler', goal: 'compile', startMs: 4800, durationMs: 2200, status: 'SUCCESS'},
    {module: 'orders', plugin: 'compiler', goal: 'compile', startMs: 9800, durationMs: 2800, status: 'SUCCESS'},
    {module: 'orders', plugin: 'surefire', goal: 'test', startMs: 12800, durationMs: 4900, status: 'SUCCESS'}
  ],
  criticalPath: ['order-model', 'order-store', 'orders'],
  downloads: [],
  downloadSummary: {attempts: 0, failed: 0, mirrored: null, rateLimited: null},
  cache: [],
  tests: {run: 182, failed: 0, errors: 0, skipped: 1},
  limitations: ['No cache decisions were reported. Skipped work is not a cache hit.']
}

const memoryAdvisor = {
  localOnly: true,
  disclaimer:
    'Heuristic JVM memory, GC, and thread rules run against the live management beans only. ' +
    'Findings are review prompts; validate against the application workload and a profiler before acting.',
  rulesEvaluated: 33,
  violationsFound: 3,
  summary: {
    heapUsedPercent: 82,
    heapUsedBytes: 1_476_395_008,
    heapMaxBytes: 1_797_357_568,
    liveThreads: 48,
    peakThreads: 61,
    loadedClasses: 18_342,
    deadlockDetected: false,
    histogramAvailable: true
  },
  severityCounts: [
    {severity: 'CRITICAL', count: 0},
    {severity: 'HIGH', count: 0},
    {severity: 'MEDIUM', count: 3},
    {severity: 'LOW', count: 0},
    {severity: 'INFO', count: 0}
  ],
  scan: {
    analyzer: 'BootUI Memory Advisor',
    includeHistogram: true,
    status: 'SCANNED',
    message: 'Memory Advisor evaluated 33 rules against the live management beans.',
    scannedAt: nowMillis - 24_000,
    rulesEvaluated: 33,
    violationsFound: 3
  },
  results: [
    restApiResult(
      'MEM-HEAP-002',
      'Old generation is near its maximum',
      'Heap pressure',
      'MEDIUM',
      'The tenured/old generation pool is nearly full, a common precursor to full GCs and promotion failures.',
      'VIOLATION',
      1,
      ['G1 Old Gen: 1.30 GiB used of 1.40 GiB max (93%).'],
      'Investigate long-lived object retention; consider raising the heap size or tuning the young/old ratio.',
      'https://docs.oracle.com/en/java/javase/21/gctuning/garbage-first-g1-garbage-collector1.html'
    ),
    restApiResult(
      'MEM-POOL-001',
      'Metaspace is close to its maximum',
      'Memory pools',
      'MEDIUM',
      'The Metaspace pool is nearly full, which can cause OutOfMemoryError: Metaspace, often from classloader leaks or excessive dynamic class generation.',
      'VIOLATION',
      1,
      ['Metaspace: 246 MiB used of 256 MiB max (96%).'],
      'Raise -XX:MaxMetaspaceSize, or investigate classloader leaks and runtime class generation (proxies, scripting).',
      'https://docs.oracle.com/en/java/javase/21/vm/class-metadata.html'
    ),
    restApiResult(
      'MEM-GC-002',
      'Cumulative GC time is a large share of uptime',
      'GC configuration',
      'MEDIUM',
      'Compares total time spent in garbage collection since JVM start against the JVM uptime. A high lifetime ratio is a classic sign of an undersized heap or an excessive allocation rate.',
      'VIOLATION',
      1,
      ['GC has consumed 12.4% of JVM uptime since start.'],
      'Increase the heap (-Xmx/-XX:MaxRAMPercentage), reduce the allocation rate, or review the collector choice if GC consistently consumes this much time.',
      'https://docs.oracle.com/en/java/javase/21/gctuning/factors-affecting-garbage-collection-performance.html'
    )
  ]
}

const graalVm = {
  localOnly: true,
  disclaimer:
    'Heuristic native-image readiness checks run against the host application and generated metadata must be reviewed.',
  basePackages: ['io.github.jdubois.bootui.sample'],
  includeDependencies: true,
  classesAnalyzed: 42,
  checksRun: 30,
  findingsFound: 3,
  dependenciesAnalyzed: 17,
  dependenciesWithoutMetadata: 12,
  warnings: [],
  scan: {
    scanner: 'BootUI GraalVM readiness',
    status: 'SCANNED',
    message: 'Readiness checks completed against 42 application class(es).',
    scannedAt: new Date(nowMillis - 55_000).toISOString()
  },
  severityCounts: [
    {severity: 'HIGH', count: 0},
    {severity: 'MEDIUM', count: 1},
    {severity: 'LOW', count: 1},
    {severity: 'INFO', count: 1}
  ],
  metadata: {
    reflectionEntries: 4,
    serializationEntries: 1,
    resourceEntries: 3
  },
  dependencies: [
    {name: 'org.springframework.boot:spring-boot-autoconfigure', shipsMetadata: true, note: 'Ships native hints.'},
    {name: 'org.postgresql:postgresql', shipsMetadata: true, note: 'JDBC driver metadata detected.'},
    {name: 'com.example:local-sdk', shipsMetadata: false, note: 'No META-INF/native-image metadata found.'}
  ],
  findings: [
    graalVmFinding(
      'GRAAL-REFLECT-001',
      'Reflective API usage may need reflection metadata',
      'Reflection',
      'MEDIUM',
      'SampleService reflectively creates a plugin class.',
      2,
      [
        'io.github.jdubois.bootui.sample.PluginLoader uses Class.forName("com.example.LocalPlugin")',
        'io.github.jdubois.bootui.sample.PluginLoader calls getDeclaredConstructor()'
      ],
      'Review whether the target type needs reflection metadata or can be registered through Spring AOT.'
    ),
    graalVmFinding(
      'GRAAL-SER-001',
      'Serializable types may need serialization metadata',
      'Serialization',
      'INFO',
      'A Serializable type is visible in application code.',
      1,
      ['io.github.jdubois.bootui.sample.ChatAudit implements java.io.Serializable'],
      'Register serialization metadata only if the type is serialized at runtime.'
    ),
    graalVmFinding(
      'GRAAL-RES-001',
      'Runtime resource lookup detected',
      'Resources',
      'LOW',
      'Application code loads classpath resources dynamically.',
      1,
      ['io.github.jdubois.bootui.sample.SampleCatalog loads classpath:/sample-data/products.json'],
      'Confirm the resource pattern is included in reachability-metadata.json.'
    )
  ]
}

const crac = {
  localOnly: true,
  disclaimer:
    'Heuristic checkpoint/restore readiness checks run against the host application only and complement, but do not replace, an actual checkpoint/restore run on a CRaC-enabled JDK.',
  runtime: {
    cracApiPresent: true,
    cracCapableJvm: false,
    jvmName: 'OpenJDK 64-Bit Server VM',
    checkpointOnRefresh: false,
    checkpointTo: null,
    restoreFrom: null,
    cracJvmArgs: [],
    summary:
      'The org.crac API is on the classpath; this JVM reports no CRaC implementation or checkpoint configuration. Readiness findings are review prompts, not proof of a working checkpoint.'
  },
  basePackages: ['io.github.jdubois.bootui.sample'],
  classesAnalyzed: 42,
  checksRun: 19,
  findingsFound: 3,
  warnings: [],
  scan: {
    scanner: 'BootUI CRaC readiness',
    status: 'SCANNED',
    message: 'Readiness checks completed against 42 application class(es).',
    scannedAt: new Date(nowMillis - 42_000).toISOString()
  },
  severityCounts: [
    {severity: 'HIGH', count: 1},
    {severity: 'MEDIUM', count: 1},
    {severity: 'LOW', count: 0},
    {severity: 'INFO', count: 1}
  ],
  findings: [
    cracFinding(
      'CRAC-RES-001',
      'Open resources held in fields must be released at checkpoint',
      'Resources',
      'HIGH',
      'A field holds an OS resource on a class that does not implement org.crac.Resource or a Spring Lifecycle.',
      1,
      ['io.github.jdubois.bootui.sample.LegacyExporter holds a java.io.RandomAccessFile field'],
      'Implement org.crac.Resource and close the resource in beforeCheckpoint(), re-opening it in afterRestore().'
    ),
    cracFinding(
      'CRAC-RANDOM-002',
      'SecureRandom restore behavior depends on construction and provider',
      'Randomness',
      'INFO',
      'A SecureRandom field is present, but its constructor, algorithm and security provider are not known. Restore behavior must be verified on the deployed runtime.',
      1,
      ['io.github.jdubois.bootui.sample.TokenFactory declares a static java.security.SecureRandom'],
      'Keep security generators unseeded unless the application deliberately owns reseeding, and test the exact JDK, algorithm and provider.'
    ),
    cracFinding(
      'CRAC-THREAD-001',
      'Threads or executor pools created outside the Spring lifecycle',
      'Threads',
      'MEDIUM',
      'A background executor is created directly and is snapshotted while running.',
      2,
      [
        'io.github.jdubois.bootui.sample.BackgroundWorker calls Executors.newFixedThreadPool(4)',
        'io.github.jdubois.bootui.sample.BackgroundWorker starts a new Thread'
      ],
      'Drive background work through Spring (TaskExecutor/@Async) or quiesce the pool in an org.crac.Resource.'
    )
  ],
  generatedFiles: [
    {
      name: 'Dockerfile-crac',
      installable: true,
      installPath: 'Dockerfile-crac',
      content: [
        '# Multi-stage Dockerfile for a CRaC (Coordinated Restore at Checkpoint) image of bootui-spring-sample-app.',
        '#',
        '# This scaffold was generated by BootUI for the application the starter is installed in.',
        '# It assumes a single-module Spring Boot application built with the Maven Wrapper.',
        '',
        '# Build stage (a plain JDK is enough; CRaC only matters at runtime).',
        'FROM eclipse-temurin:21-jdk-noble AS build',
        'WORKDIR /app',
        'COPY . .',
        'RUN chmod +x mvnw',
        'RUN ./mvnw -DskipTests clean package',
        '',
        '# Runtime stage with a CRaC-enabled JDK (BellSoft Liberica with CRaC support).',
        'FROM bellsoft/liberica-runtime-container:jdk-21-crac-slim-glibc',
        'WORKDIR /app',
        'ENV CRAC_CHECKPOINT_DIR=/opt/crac/checkpoint',
        'ENV APP_JAR=/app/app.jar',
        'COPY --from=build /app/app.jar ${APP_JAR}',
        'COPY --from=build /app/checkpoint-and-run.sh /app/checkpoint-and-run.sh',
        'EXPOSE 8080',
        'ENTRYPOINT ["/app/checkpoint-and-run.sh"]',
        ''
      ].join('\n')
    },
    {
      name: 'checkpoint-and-run.sh',
      installable: true,
      installPath: 'checkpoint-and-run.sh',
      content: [
        '#!/bin/sh',
        '# CRaC (Coordinated Restore at Checkpoint) entrypoint generated by BootUI.',
        'set -eu',
        '',
        'CRAC_CHECKPOINT_DIR="${CRAC_CHECKPOINT_DIR:-/opt/crac/checkpoint}"',
        'APP_JAR="${APP_JAR:-/app/app.jar}"',
        '',
        '# Restore immediately when a previous checkpoint is present.',
        'if [ -n "$(ls -A "$CRAC_CHECKPOINT_DIR" 2>/dev/null)" ]; then',
        '  exec java -XX:CRaCRestoreFrom="$CRAC_CHECKPOINT_DIR"',
        'fi',
        '',
        'java -XX:CRaCCheckpointTo="$CRAC_CHECKPOINT_DIR" -Dspring.context.checkpoint=onRefresh -jar "$APP_JAR"',
        'exec java -XX:CRaCRestoreFrom="$CRAC_CHECKPOINT_DIR"',
        ''
      ].join('\n')
    }
  ]
}

const dependencies = {
  total: 6,
  vulnerable: 2,
  scanningEnabled: true,
  scan: {
    status: 'SCANNED',
    scanner: 'OSV.dev',
    message: 'Scan completed with 3 advisories across 2 dependencies.',
    scannedAt: new Date(nowMillis - 90_000).toISOString()
  },
  severityCounts: [
    {severity: 'CRITICAL', count: 0},
    {severity: 'HIGH', count: 1},
    {severity: 'MEDIUM', count: 2},
    {severity: 'LOW', count: 0},
    {severity: 'UNKNOWN', count: 0}
  ],
  dependencies: [
    dependency('pkg:maven/org.springframework.boot/spring-boot-starter-web', '4.0.6', 'NONE', [], 'Apache-2.0'),
    dependency('pkg:maven/com.fasterxml.jackson.core/jackson-databind', '2.20.1', 'NONE', [], 'Apache-2.0'),
    dependency(
      'pkg:maven/org.postgresql/postgresql',
      '42.2.19',
      'HIGH',
      [
        vulnerability(
          'GHSA-example-001',
          'HIGH',
          'Sample advisory showing why local dependency scans are useful.',
          ['CVE-2026-0001'],
          ['42.7.4'],
          true
        )
      ],
      'BSD-2-Clause'
    ),
    dependency(
      'pkg:maven/io.netty/netty-handler',
      '4.1.95.Final',
      'MEDIUM',
      [
        vulnerability(
          'GHSA-example-002',
          'MEDIUM',
          'Sample TLS handling advisory in a transitive dependency.',
          ['CVE-2026-0002'],
          ['4.1.118.Final']
        ),
        vulnerability('GHSA-example-003', 'MEDIUM', 'Sample denial-of-service advisory.', [], ['4.1.119.Final'])
      ],
      'Apache-2.0'
    ),
    dependency('pkg:maven/org.springframework.ai/spring-ai-core', '2.0.0-M7', 'NONE', [], 'Apache-2.0'),
    dependency('pkg:maven/org.testcontainers/testcontainers', '2.0.3', 'NONE', [])
  ]
}

const securityLogs = {
  auditEventsPresent: true,
  unavailableReason: null,
  maxLogs: 500,
  typeSummaries: [
    {type: 'AUTHENTICATION_SUCCESS', count: 8},
    {type: 'AUTHENTICATION_FAILURE', count: 2},
    {type: 'AUTHORIZATION_DENIED', count: 1}
  ],
  events: [
    securityEvent('alice', 'AUTHENTICATION_SUCCESS', nowMillis - 12_000, [
      {name: 'remoteAddress', value: '127.0.0.1', masked: false, truncated: false},
      {name: 'sessionId', value: '******', masked: true, truncated: false}
    ]),
    securityEvent('bob', 'AUTHENTICATION_FAILURE', nowMillis - 10_000, [
      {name: 'reason', value: 'Bad credentials', masked: false, truncated: false},
      {name: 'remoteAddress', value: '******', masked: true, truncated: false}
    ]),
    securityEvent('alice', 'AUTHORIZATION_DENIED', nowMillis - 7_000, [
      {name: 'requestUrl', value: '/admin', masked: false, truncated: false},
      {name: 'requiredRole', value: 'ROLE_ADMIN', masked: false, truncated: false}
    ])
  ],
  page: {
    total: 11,
    matched: 3,
    offset: 0,
    limit: 50,
    returned: 3,
    hasMore: false
  }
}

const httpExchanges = [
  httpExchange('ex-1', 'GET', '/api/sample/products', 'category=tools', 200, 34, 1864, traceId, [
    {name: 'accept', values: ['application/json'], masked: false}
  ]),
  httpExchange(
    'ex-4',
    'GET',
    '/api/sample/orders/1042',
    null,
    200,
    27,
    932,
    null,
    [{name: 'accept', values: ['application/json'], masked: false}],
    '/api/sample/orders/{id}'
  ),
  httpExchange('ex-2', 'POST', '/api/chat', null, 200, 812, 452, traceId, [
    {name: 'authorization', values: [], masked: true},
    {name: 'content-type', values: ['application/json'], masked: false}
  ]),
  httpExchange('ex-3', 'GET', '/admin', null, 403, 12, 0, null, [{name: 'cookie', values: [], masked: true}])
]

// A complete retained page for the route-drawer illustration, matching its 44-request summary:
// 41 successes, 3 client errors, 1,201 ms total, p50 22 ms, p95 64 ms, max 91 ms.
const orderRouteExchanges = [27, ...Array(23).fill(22), ...Array(15).fill(26), 25, 34, 64, 64, 91].map(
  (duration, index) => ({
    ...httpExchange(
      `order-${index}`,
      'GET',
      `/api/sample/orders/${1042 + index}`,
      null,
      index < 41 ? 200 : 404,
      duration,
      index < 41 ? 932 : 0,
      null,
      [{name: 'accept', values: ['application/json'], masked: false}],
      '/api/sample/orders/{id}'
    ),
    timestamp: new Date(nowMillis - (index + 1) * 2_000).toISOString()
  })
)

function httpRoute(id, source, counts, durations) {
  const [method, route] = id.split(' ')
  const [status2xx, status3xx, status4xx, status5xx] = counts
  const requests = status2xx + status3xx + status4xx + status5xx
  const [avg, p50, p95, p99, max, total, share] = durations
  return {
    id,
    method,
    route,
    routeSource: source,
    requests,
    status2xx,
    status3xx,
    status4xx,
    status5xx,
    statusOther: 0,
    errorCount: status4xx + status5xx,
    timedRequests: requests,
    totalDurationMs: total,
    avgDurationMs: avg,
    p50DurationMs: p50,
    p95DurationMs: p95,
    p99DurationMs: p99,
    maxDurationMs: max,
    shareOfRetainedTimePercent: share,
    topFor: ['REQUESTS', 'TOTAL_DURATION', 'P95_DURATION', 'MAX_DURATION']
  }
}

const httpRoutes = {
  available: true,
  unavailableReason: null,
  window: {
    retainedExchanges: 143,
    bufferSize: 200,
    evicted: 0,
    hiddenSelfExchanges: 0,
    summarizedExchanges: 143,
    timedExchanges: 143,
    oldestTimestamp: nowMillis - 18 * 60 * 1000,
    newestTimestamp: nowMillis - 2_000,
    totalDurationMs: 19_842
  },
  routes: [
    httpRoute(
      'GET /api/sample/products',
      'FRAMEWORK_TEMPLATE',
      [58, 0, 0, 2],
      [48.7, 31, 212, 1240, 1240, 2922, 14.73]
    ),
    httpRoute('GET /api/sample/orders/{id}', 'FRAMEWORK_TEMPLATE', [41, 0, 3, 0], [27.3, 22, 64, 91, 91, 1201, 6.05]),
    httpRoute('POST /api/chat', 'FRAMEWORK_TEMPLATE', [18, 0, 1, 0], [812.4, 780, 1490, 1612, 1612, 15_436, 77.79]),
    httpRoute('GET /admin', 'FRAMEWORK_TEMPLATE', [0, 0, 12, 0], [11.9, 12, 18, 21, 21, 143, 0.72]),
    httpRoute('GET /files/{value}', 'MASKED_PATH', [7, 1, 0, 0], [17.5, 15, 33, 33, 33, 140, 0.71])
  ],
  topPerCriterion: 25,
  routesTruncated: false,
  distinctRoutes: 5,
  notes: [
    'Every figure covers only the 143 retained, visible exchanges. These are diagnostic evidence for this window, not lifetime or service-level metrics, and a route with few requests has few samples behind its percentiles.',
    'Routes use the template the framework matched, then the single best route the application declares, then the path with every value-like segment masked. Query strings and path-parameter values are never used.'
  ]
}

const emailMessages = [
  {
    id: 'email-1',
    timestamp: nowMillis - 4 * 60 * 1000,
    from: 'orders@bootui-sample.example',
    to: ['customer@example.com'],
    cc: [],
    bcc: [],
    subject: 'Your order has shipped',
    textBody: 'Hi there,\n\nYour order #1042 has shipped and is on its way.\n\nThanks for shopping with us!',
    htmlBody:
      '<p>Hi there,</p><p>Your order <strong>#1042</strong> has shipped and is on its way.</p><p>Thanks for shopping with us!</p>',
    attachments: [{filename: 'invoice-10042.pdf', contentType: 'application/pdf', sizeBytes: 48213}],
    sent: true
  },
  {
    id: 'email-2',
    timestamp: nowMillis - 32 * 60 * 1000,
    from: 'noreply@bootui-sample.example',
    to: ['new.user@example.com'],
    cc: [],
    bcc: [],
    subject: 'Welcome to BootUI Sample',
    textBody: 'Welcome! Confirm your account to get started.',
    htmlBody: '<p>Welcome! Confirm your account to get started.</p>',
    attachments: [],
    sent: true
  }
]

const email = {
  available: true,
  unavailableReason: null,
  devTrapEnabled: true,
  maxEntries: 100,
  total: emailMessages.length,
  messages: emailMessages
}

const kafkaMessages = [
  {
    id: 1042,
    timestamp: nowMillis - 90 * 1000,
    direction: 'CONSUME',
    topic: 'orders.created',
    partition: 0,
    offset: 1041,
    key: 'e3b0c44298fc1c14',
    durationMillis: 8,
    success: true,
    errorMessage: null,
    groupId: 'order-processing',
    listenerId: 'kafkaListenerContainerFactory'
  },
  {
    id: 1041,
    timestamp: nowMillis - 95 * 1000,
    direction: 'PRODUCE',
    topic: 'orders.created',
    partition: 0,
    offset: null,
    key: 'e3b0c44298fc1c14',
    durationMillis: null,
    success: true,
    errorMessage: null,
    groupId: null,
    listenerId: null
  },
  {
    id: 1040,
    timestamp: nowMillis - 4 * 60 * 1000,
    direction: 'PRODUCE',
    topic: 'shipment.dispatched',
    partition: 1,
    offset: null,
    key: 'a1fe923c8d002187',
    durationMillis: null,
    success: true,
    errorMessage: null,
    groupId: null,
    listenerId: null
  },
  {
    id: 1039,
    timestamp: nowMillis - 5.5 * 60 * 1000,
    direction: 'CONSUME',
    topic: 'inventory.updated',
    partition: 2,
    offset: 884,
    key: '5f4dcc3b5aa765d6',
    durationMillis: 14,
    success: false,
    errorMessage: 'Message processing failed',
    groupId: 'inventory-sync',
    listenerId: 'kafkaListenerContainerFactory'
  },
  {
    id: 1038,
    timestamp: nowMillis - 6 * 60 * 1000,
    direction: 'PRODUCE',
    topic: 'inventory.updated',
    partition: 2,
    offset: null,
    key: '5f4dcc3b5aa765d6',
    durationMillis: null,
    success: true,
    errorMessage: null,
    groupId: null,
    listenerId: null
  }
]

const kafka = {
  available: true,
  unavailableReason: null,
  capturing: true,
  captureKeyEnabled: true,
  maxEntries: 200,
  totalCaptured: 5123,
  total: kafkaMessages.length,
  messages: kafkaMessages
}

const rabbitMessages = [
  {
    id: 2054,
    timestamp: nowMillis - 75 * 1000,
    direction: 'CONSUME',
    exchange: 'orders',
    routingKey: 'orders.created',
    queue: 'fulfillment.orders',
    durationMillis: 11,
    success: true,
    errorMessage: null,
    correlationId: '8b7dcf11a43190de'
  },
  {
    id: 2053,
    timestamp: nowMillis - 82 * 1000,
    direction: 'PUBLISH',
    exchange: 'orders',
    routingKey: 'orders.created',
    queue: null,
    durationMillis: null,
    success: true,
    errorMessage: null,
    correlationId: '8b7dcf11a43190de'
  },
  {
    id: 2052,
    timestamp: nowMillis - 3.5 * 60 * 1000,
    direction: 'PUBLISH',
    exchange: 'shipping',
    routingKey: 'shipment.dispatched',
    queue: null,
    durationMillis: null,
    success: true,
    errorMessage: null,
    correlationId: 'c03a1d74e58f2469'
  },
  {
    id: 2051,
    timestamp: nowMillis - 5 * 60 * 1000,
    direction: 'CONSUME',
    exchange: 'inventory',
    routingKey: 'inventory.reserved',
    queue: 'warehouse.inventory',
    durationMillis: 19,
    success: false,
    errorMessage: 'Message processing failed',
    correlationId: '197d3b608aee4f21'
  },
  {
    id: 2050,
    timestamp: nowMillis - 5.5 * 60 * 1000,
    direction: 'PUBLISH',
    exchange: 'inventory',
    routingKey: 'inventory.reserved',
    queue: null,
    durationMillis: null,
    success: true,
    errorMessage: null,
    correlationId: '197d3b608aee4f21'
  }
]

const rabbit = {
  available: true,
  unavailableReason: null,
  capturing: true,
  captureCorrelationIdEnabled: true,
  maxEntries: 200,
  totalCaptured: 3841,
  total: rabbitMessages.length,
  messages: rabbitMessages
}

const jmsMessages = [
  {
    id: 3059,
    timestamp: nowMillis - 60 * 1000,
    direction: 'CONSUME',
    destination: 'orders.created',
    messageId: '9bf31c2402b4ef1d',
    durationMillis: 6,
    success: true,
    failureType: null,
    subscriptionName: 'fulfillment',
    listenerId: 'orderCreatedListener'
  },
  {
    id: 3058,
    timestamp: nowMillis - 68 * 1000,
    direction: 'PRODUCE',
    destination: 'orders.created',
    messageId: null,
    durationMillis: 3,
    success: true,
    failureType: null,
    subscriptionName: null,
    listenerId: null
  },
  {
    id: 3057,
    timestamp: nowMillis - 3 * 60 * 1000,
    direction: 'CONSUME',
    destination: 'shipping.events',
    messageId: '4e8f5175bf62a3c9',
    durationMillis: 18,
    success: true,
    failureType: null,
    subscriptionName: 'shipping-status',
    listenerId: 'shipmentStatusListener'
  },
  {
    id: 3056,
    timestamp: nowMillis - 4.5 * 60 * 1000,
    direction: 'CONSUME',
    destination: 'inventory.reservations',
    messageId: '18e79a4cd382d0b7',
    durationMillis: 24,
    success: false,
    failureType: 'JMSException',
    subscriptionName: 'warehouse',
    listenerId: 'inventoryReservationListener'
  },
  {
    id: 3055,
    timestamp: nowMillis - 5 * 60 * 1000,
    direction: 'PRODUCE',
    destination: 'inventory.reservations',
    messageId: null,
    durationMillis: 2,
    success: true,
    failureType: null,
    subscriptionName: null,
    listenerId: null
  }
]

const jms = {
  available: true,
  unavailableReason: null,
  capturing: true,
  captureMessageIdEnabled: true,
  maxEntries: 200,
  totalCaptured: 2934,
  total: jmsMessages.length,
  messages: jmsMessages
}

const restClientTraceEntries = [
  {
    id: 42,
    timestamp: nowMillis - 1435,
    method: 'GET',
    uri: 'https://inventory.internal/api/stock/42',
    host: 'inventory.internal',
    path: '/api/stock/42',
    status: 200,
    durationMillis: 45,
    success: true,
    errorMessage: null,
    slow: false,
    clientType: 'RestClient',
    requestHeaders: {},
    traceId,
    thread: 'http-nio-8080-exec-3',
    callSite: 'SampleProductClient.checkStock(SampleProductClient.java:28)'
  },
  {
    id: 41,
    timestamp: nowMillis - 9400,
    method: 'POST',
    uri: 'https://payments.internal/api/charge',
    host: 'payments.internal',
    path: '/api/charge',
    status: null,
    durationMillis: 3002,
    success: false,
    errorMessage: 'Connection refused: payments.internal:8443',
    slow: true,
    clientType: 'WebClient',
    requestHeaders: {},
    traceId: null,
    thread: 'http-nio-8080-exec-2',
    callSite: 'SamplePaymentClient.charge(SamplePaymentClient.java:51)'
  },
  {
    id: 40,
    timestamp: nowMillis - 65000,
    method: 'GET',
    uri: 'https://inventory.internal/api/stock/17',
    host: 'inventory.internal',
    path: '/api/stock/17',
    status: 200,
    durationMillis: 38,
    success: true,
    errorMessage: null,
    slow: false,
    clientType: 'RestClient',
    requestHeaders: {},
    traceId: null,
    thread: 'http-nio-8080-exec-1',
    callSite: 'SampleProductClient.checkStock(SampleProductClient.java:28)'
  }
]

const restClientTrace = {
  available: true,
  unavailableReason: null,
  capturing: true,
  captureHeaders: false,
  bufferSize: 500,
  totalCaptured: 128,
  slowCallThresholdMillis: 1000,
  clientTypes: ['RestClient', 'WebClient'],
  stats: {
    totalCalls: restClientTraceEntries.length,
    totalDurationMillis: 3085,
    maxDurationMillis: 3002,
    avgDurationMillis: 1028.3,
    slowCalls: 1,
    failedCalls: 1,
    errorStatusCalls: 0,
    getCount: 2,
    postCount: 1,
    putCount: 0,
    deleteCount: 0,
    otherCount: 0,
    evicted: 0
  },
  entries: restClientTraceEntries,
  topCalls: [
    {
      method: 'GET',
      host: 'inventory.internal',
      path: '/api/stock/{id}',
      executions: 2,
      totalDurationMillis: 83,
      maxDurationMillis: 45,
      chatty: false,
      callSites: ['SampleProductClient.checkStock(SampleProductClient.java:28)']
    },
    {
      method: 'POST',
      host: 'payments.internal',
      path: '/api/charge',
      executions: 1,
      totalDurationMillis: 3002,
      maxDurationMillis: 3002,
      chatty: false,
      callSites: ['SamplePaymentClient.charge(SamplePaymentClient.java:51)']
    }
  ],
  warnings: [],
  retention: {
    applicationManaged: false,
    capacity: 500,
    reservedCapacity: 125,
    retained: restClientTraceEntries.length,
    reserved: 2,
    evicted: 0,
    slowThresholdMillis: 1000
  }
}

const exceptions = {
  available: true,
  unavailableReason: null,
  maxGroups: 100,
  totalExceptions: 11,
  groups: [
    {
      id: 'a1b2c3d4e5f60718',
      exceptionClassName: 'java.lang.IllegalStateException',
      message: 'Unable to process order ORD-4815 (apiToken=******)',
      count: 7,
      firstSeen: nowMillis - 9 * 60 * 1000,
      lastSeen: nowMillis - 18 * 1000,
      location: 'io.github.jdubois.bootui.sample.OrderService.process(OrderService.java:64)',
      applicationException: true,
      lastThread: 'http-nio-8080-exec-6',
      lastRequestMethod: 'POST',
      lastRequestPath: '/api/sample/boom',
      lastHandler: 'SampleController#boom()',
      lastSource: 'web',
      lastTraceId: null,
      status: 'RESOLVED',
      regressionCount: 2
    },
    {
      id: 'b2c3d4e5f6071829',
      exceptionClassName: 'org.springframework.dao.DataIntegrityViolationException',
      message: 'could not execute statement [Unique index or primary key violation: PUBLIC.ORDERS(REFERENCE)]',
      count: 3,
      firstSeen: nowMillis - 26 * 60 * 1000,
      lastSeen: nowMillis - 4 * 60 * 1000,
      location: 'io.github.jdubois.bootui.sample.ReportingJob.run(ReportingJob.java:58)',
      applicationException: true,
      lastThread: 'scheduling-1',
      lastRequestMethod: null,
      lastRequestPath: null,
      lastHandler: null,
      lastSource: 'log',
      lastTraceId: null,
      status: 'ACKNOWLEDGED',
      regressionCount: 0
    },
    {
      id: 'c3d4e5f607182930',
      exceptionClassName: 'org.springframework.web.method.annotation.MethodArgumentTypeMismatchException',
      message:
        "Failed to convert value of type 'String' to required type 'int'; nested exception is NumberFormatException",
      count: 1,
      firstSeen: nowMillis - 12 * 60 * 1000,
      lastSeen: nowMillis - 12 * 60 * 1000,
      location:
        'org.springframework.web.method.annotation.AbstractNamedValueMethodArgumentResolver.resolveArgument(AbstractNamedValueMethodArgumentResolver.java:120)',
      applicationException: false,
      lastThread: 'http-nio-8080-exec-2',
      lastRequestMethod: 'GET',
      lastRequestPath: '/api/sample/products',
      lastHandler: 'ProductController#list()',
      lastSource: 'web',
      lastTraceId: null,
      status: 'OPEN',
      regressionCount: 0
    }
  ]
}

const exceptionDetails = {
  a1b2c3d4e5f60718: {
    group: exceptions.groups[0],
    frames: [
      {
        declaringClass: 'io.github.jdubois.bootui.sample.OrderService',
        methodName: 'process',
        fileName: 'OrderService.java',
        lineNumber: 64,
        applicationFrame: true
      },
      {
        declaringClass: 'io.github.jdubois.bootui.sample.SampleController',
        methodName: 'boom',
        fileName: 'SampleController.java',
        lineNumber: 142,
        applicationFrame: true
      },
      {
        declaringClass: 'jdk.internal.reflect.DirectMethodHandleAccessor',
        methodName: 'invoke',
        fileName: 'DirectMethodHandleAccessor.java',
        lineNumber: 103,
        applicationFrame: false
      },
      {
        declaringClass: 'org.springframework.web.method.support.InvocableHandlerMethod',
        methodName: 'invokeForRequest',
        fileName: 'InvocableHandlerMethod.java',
        lineNumber: 255,
        applicationFrame: false
      }
    ],
    causes: [
      {
        exceptionClassName: 'java.lang.NumberFormatException',
        message: 'For input string: "twelve"',
        frames: [
          {
            declaringClass: 'java.lang.Integer',
            methodName: 'parseInt',
            fileName: 'Integer.java',
            lineNumber: 668,
            applicationFrame: false
          },
          {
            declaringClass: 'io.github.jdubois.bootui.sample.OrderService',
            methodName: 'process',
            fileName: 'OrderService.java',
            lineNumber: 61,
            applicationFrame: true
          }
        ],
        commonFrames: 12
      }
    ],
    occurrences: [
      {
        timestamp: nowMillis - 18 * 1000,
        thread: 'http-nio-8080-exec-6',
        requestMethod: 'POST',
        requestPath: '/api/sample/boom',
        handler: 'SampleController#boom()',
        source: 'web'
      },
      {
        timestamp: nowMillis - 95 * 1000,
        thread: 'http-nio-8080-exec-3',
        requestMethod: 'POST',
        requestPath: '/api/sample/boom',
        handler: 'SampleController#boom()',
        source: 'web'
      },
      {
        timestamp: nowMillis - 220 * 1000,
        thread: 'http-nio-8080-exec-1',
        requestMethod: 'POST',
        requestPath: '/api/sample/boom',
        handler: 'SampleController#boom()',
        source: 'web'
      }
    ]
  },
  c3d4e5f607182930: {
    group: exceptions.groups[2],
    frames: [
      {
        declaringClass: 'org.springframework.web.method.annotation.AbstractNamedValueMethodArgumentResolver',
        methodName: 'resolveArgument',
        fileName: 'AbstractNamedValueMethodArgumentResolver.java',
        lineNumber: 120,
        applicationFrame: false
      },
      {
        declaringClass: 'org.springframework.web.method.support.InvocableHandlerMethod',
        methodName: 'getMethodArgumentValues',
        fileName: 'InvocableHandlerMethod.java',
        lineNumber: 219,
        applicationFrame: false
      }
    ],
    causes: [
      {
        exceptionClassName: 'java.lang.NumberFormatException',
        message: 'For input string: "******"',
        frames: [
          {
            declaringClass: 'java.lang.Integer',
            methodName: 'parseInt',
            fileName: 'Integer.java',
            lineNumber: 668,
            applicationFrame: false
          }
        ],
        commonFrames: 0
      }
    ],
    occurrences: [
      {
        timestamp: nowMillis - 12 * 60 * 1000,
        thread: 'http-nio-8080-exec-2',
        requestMethod: 'GET',
        requestPath: '/api/sample/products',
        handler: 'ProductController#list()',
        source: 'web',
        requestId: 'req-binding-01',
        bindingDiagnostics: [{targetType: 'ProductController#list()', fieldPath: 'limit', reason: 'Integer'}],
        bindingDiagnosticsTruncated: false
      }
    ]
  }
}

function exceptionDetail(id) {
  if (exceptionDetails[id]) return exceptionDetails[id]
  const group = exceptions.groups.find((g) => g.id === id) || null
  return {group, frames: [], causes: [], occurrences: []}
}

const sqlSelectProductsActive =
  'select p1_0.id,p1_0.active,p1_0.category,p1_0.name,p1_0.price from products p1_0 where p1_0.active=?'
const sqlSelectProductById =
  'select p1_0.id,p1_0.active,p1_0.category,p1_0.name,p1_0.price from products p1_0 where p1_0.id=?'
const sqlSelectOrderItems =
  'select oi1_0.order_id,oi1_0.id,oi1_0.product_id,oi1_0.quantity from order_items oi1_0 where oi1_0.order_id=?'
const sqlInsertOrder = 'insert into orders (customer,reference,total,id) values (?,?,?,?)'

const callSiteProductsActive = 'io.github.jdubois.bootui.sample.ProductController.list(ProductController.java:34)'
const callSiteProductById = 'io.github.jdubois.bootui.sample.ProductController.get(ProductController.java:52)'
const callSiteOrderItems = 'io.github.jdubois.bootui.sample.OrderService.enrichOrderItems(OrderService.java:91)'
const callSiteInsertOrder = 'io.github.jdubois.bootui.sample.OrderService.process(OrderService.java:70)'
const callSiteUpdatePrice =
  'io.github.jdubois.bootui.sample.ProductAdminService.updatePrice(ProductAdminService.java:41)'
const callSiteDeleteCart = 'io.github.jdubois.bootui.sample.CartService.removeExpiredItems(CartService.java:112)'

const sqlTrace = {
  available: true,
  unavailableReason: null,
  capturing: true,
  captureParameters: false,
  bufferSize: 200,
  totalCaptured: 14,
  slowQueryThresholdMillis: 100,
  dataSources: ['dataSource'],
  stats: {
    totalQueries: 14,
    totalDurationMillis: 254,
    maxDurationMillis: 142,
    avgDurationMillis: 18.1,
    slowQueries: 1,
    failedQueries: 1,
    batchExecutions: 0,
    selectCount: 9,
    insertCount: 3,
    updateCount: 1,
    deleteCount: 1,
    otherCount: 0,
    evicted: 0
  },
  topStatements: [
    {
      sql: sqlSelectOrderItems,
      category: 'SELECT',
      executions: 6,
      totalDurationMillis: 61,
      maxDurationMillis: 14,
      potentialNPlusOne: true,
      callSites: [callSiteOrderItems]
    },
    {
      sql: sqlInsertOrder,
      category: 'INSERT',
      executions: 3,
      totalDurationMillis: 18,
      maxDurationMillis: 9,
      potentialNPlusOne: false,
      callSites: [callSiteInsertOrder]
    },
    {
      sql: sqlSelectProductsActive,
      category: 'SELECT',
      executions: 2,
      totalDurationMillis: 160,
      maxDurationMillis: 142,
      potentialNPlusOne: false,
      callSites: [callSiteProductsActive]
    }
  ],
  entries: [
    sqlTraceEntry(14, 2, sqlSelectProductsActive, 'SELECT', 142, true, null, 'conn-2', 4, null, callSiteProductsActive),
    sqlTraceEntry(13, 8, sqlSelectOrderItems, 'SELECT', 14, true, null, 'conn-2', 4, null, callSiteOrderItems),
    sqlTraceEntry(12, 8, sqlSelectOrderItems, 'SELECT', 12, true, null, 'conn-2', 4, null, callSiteOrderItems),
    sqlTraceEntry(11, 9, sqlSelectOrderItems, 'SELECT', 11, true, null, 'conn-2', 4, null, callSiteOrderItems),
    sqlTraceEntry(10, 9, sqlSelectOrderItems, 'SELECT', 9, true, null, 'conn-2', 4, null, callSiteOrderItems),
    sqlTraceEntry(9, 9, sqlSelectOrderItems, 'SELECT', 8, true, null, 'conn-2', 4, null, callSiteOrderItems),
    sqlTraceEntry(8, 10, sqlSelectOrderItems, 'SELECT', 7, true, null, 'conn-2', 4, null, callSiteOrderItems),
    sqlTraceEntry(7, 24, sqlInsertOrder, 'INSERT', 9, true, 1, 'conn-5', 6, null, callSiteInsertOrder),
    sqlTraceEntry(
      6,
      26,
      sqlInsertOrder,
      'INSERT',
      3,
      false,
      null,
      'conn-5',
      6,
      'could not execute statement [Unique index or primary key violation: PUBLIC.ORDERS(REFERENCE)]',
      callSiteInsertOrder
    ),
    sqlTraceEntry(5, 41, sqlInsertOrder, 'INSERT', 6, true, 1, 'conn-5', 6, null, callSiteInsertOrder),
    sqlTraceEntry(
      4,
      58,
      'update products set price=? where id=?',
      'UPDATE',
      5,
      true,
      1,
      'conn-3',
      2,
      null,
      callSiteUpdatePrice
    ),
    sqlTraceEntry(
      3,
      72,
      'delete from cart_items where cart_id=?',
      'DELETE',
      4,
      true,
      1,
      'conn-3',
      2,
      null,
      callSiteDeleteCart
    ),
    sqlTraceEntry(2, 90, sqlSelectProductsActive, 'SELECT', 18, true, null, 'conn-1', 2, null, callSiteProductsActive),
    sqlTraceEntry(1, 96, sqlSelectProductById, 'SELECT', 6, true, null, 'conn-1', 2, null, callSiteProductById)
  ],
  warnings: [],
  retention: {
    applicationManaged: false,
    capacity: 200,
    reservedCapacity: 50,
    retained: 14,
    reserved: 2,
    evicted: 0,
    slowThresholdMillis: 100
  }
}

const sqlStatementRanking = (
  id,
  sql,
  category,
  executions,
  totalDurationMillis,
  maxDurationMillis,
  avgDurationMillis,
  errorCount,
  p50DurationMillis,
  p95DurationMillis,
  p99DurationMillis,
  shareOfRetainedTimePercent,
  potentialNPlusOne,
  callSites,
  entryIds,
  topFor,
  entryIdsTruncated
) => ({
  id,
  sql,
  category,
  executions,
  totalDurationMillis,
  maxDurationMillis,
  avgDurationMillis,
  errorCount,
  p50DurationMillis,
  p95DurationMillis,
  p99DurationMillis,
  shareOfRetainedTimePercent,
  potentialNPlusOne,
  callSites,
  entryIds,
  topFor,
  entryIdsTruncated
})

const sqlTraceInsights = {
  available: true,
  unavailableReason: null,
  capturing: true,
  window: {
    retainedStatements: 14,
    bufferSize: 200,
    evicted: 0,
    totalCaptured: 14,
    oldestTimestamp: nowMillis - 96 * 1000,
    newestTimestamp: nowMillis - 2 * 1000,
    totalDurationMillis: 254
  },
  statements: [
    sqlStatementRanking(
      'stmt-products-active',
      sqlSelectProductsActive,
      'SELECT',
      2,
      160,
      142,
      80.0,
      0,
      18,
      142,
      142,
      62.99,
      false,
      [callSiteProductsActive],
      [14, 2],
      ['TOTAL_DURATION', 'MAX_DURATION', 'P95_DURATION', 'P99_DURATION'],
      false
    ),
    sqlStatementRanking(
      'stmt-order-items',
      sqlSelectOrderItems,
      'SELECT',
      6,
      61,
      14,
      10.17,
      0,
      11,
      14,
      14,
      24.02,
      true,
      [callSiteOrderItems],
      [13, 12, 11, 10, 9, 8],
      ['EXECUTIONS'],
      false
    ),
    sqlStatementRanking(
      'stmt-insert-order',
      sqlInsertOrder,
      'INSERT',
      3,
      18,
      9,
      6.0,
      1,
      6,
      9,
      9,
      7.09,
      false,
      [callSiteInsertOrder],
      [7, 6, 5],
      ['ERROR_COUNT'],
      false
    ),
    sqlStatementRanking(
      'stmt-product-by-id',
      sqlSelectProductById,
      'SELECT',
      1,
      6,
      6,
      6.0,
      0,
      6,
      6,
      6,
      2.36,
      false,
      [callSiteProductById],
      [1],
      ['AVG_DURATION'],
      false
    ),
    sqlStatementRanking(
      'stmt-update-price',
      'update products set price=? where id=?',
      'UPDATE',
      1,
      5,
      5,
      5.0,
      0,
      5,
      5,
      5,
      1.97,
      false,
      [callSiteUpdatePrice],
      [4],
      ['TOTAL_DURATION'],
      false
    ),
    sqlStatementRanking(
      'stmt-delete-cart',
      'delete from cart_items where cart_id=?',
      'DELETE',
      1,
      4,
      4,
      4.0,
      0,
      4,
      4,
      4,
      1.57,
      false,
      [callSiteDeleteCart],
      [3],
      ['TOTAL_DURATION'],
      false
    )
  ],
  topPerCriterion: 10,
  statementsTruncated: false,
  distinctStatements: 6,
  attribution: {
    available: true,
    unavailableReason: null,
    supportedCorrelations: ['TRACE_ID', 'SERVING_THREAD', 'TIME_WINDOW'],
    requestsConsidered: 6,
    routes: [
      {
        id: 'route-products',
        method: 'GET',
        route: '/api/sample/products',
        routeSource: 'ROUTE_TEMPLATE',
        requests: 2,
        executions: 3,
        totalDurationMillis: 166,
        maxDurationMillis: 142,
        avgDurationMillis: 55.33,
        errorCount: 0,
        distinctStatements: 2,
        shareOfRetainedTimePercent: 65.35,
        traceCorrelated: 3,
        threadCorrelated: 0,
        timeWindowCorrelated: 0,
        topStatements: [
          {
            statementId: 'stmt-products-active',
            sql: sqlSelectProductsActive,
            category: 'SELECT',
            executions: 2,
            totalDurationMillis: 160,
            maxDurationMillis: 142,
            errorCount: 0
          },
          {
            statementId: 'stmt-product-by-id',
            sql: sqlSelectProductById,
            category: 'SELECT',
            executions: 1,
            totalDurationMillis: 6,
            maxDurationMillis: 6,
            errorCount: 0
          }
        ],
        topStatementsTruncated: false,
        entryIds: [14, 2, 1]
      },
      {
        id: 'route-order-detail',
        method: 'GET',
        route: '/api/sample/orders/{id}',
        routeSource: 'ROUTE_TEMPLATE',
        requests: 1,
        executions: 6,
        totalDurationMillis: 61,
        maxDurationMillis: 14,
        avgDurationMillis: 10.17,
        errorCount: 0,
        distinctStatements: 1,
        shareOfRetainedTimePercent: 24.02,
        traceCorrelated: 0,
        threadCorrelated: 6,
        timeWindowCorrelated: 0,
        topStatements: [
          {
            statementId: 'stmt-order-items',
            sql: sqlSelectOrderItems,
            category: 'SELECT',
            executions: 6,
            totalDurationMillis: 61,
            maxDurationMillis: 14,
            errorCount: 0
          }
        ],
        topStatementsTruncated: false,
        entryIds: [13, 12, 11, 10, 9, 8]
      },
      {
        id: 'route-orders-create',
        method: 'POST',
        route: '/api/sample/orders',
        routeSource: 'ROUTE_TEMPLATE',
        requests: 3,
        executions: 3,
        totalDurationMillis: 18,
        maxDurationMillis: 9,
        avgDurationMillis: 6.0,
        errorCount: 1,
        distinctStatements: 1,
        shareOfRetainedTimePercent: 7.09,
        traceCorrelated: 3,
        threadCorrelated: 0,
        timeWindowCorrelated: 0,
        topStatements: [
          {
            statementId: 'stmt-insert-order',
            sql: sqlInsertOrder,
            category: 'INSERT',
            executions: 3,
            totalDurationMillis: 18,
            maxDurationMillis: 9,
            errorCount: 1
          }
        ],
        topStatementsTruncated: false,
        entryIds: [7, 6, 5]
      }
    ],
    routesTruncated: false,
    distinctRoutes: 3,
    attributedExecutions: 12,
    unattributed: {
      executions: 2,
      totalDurationMillis: 9,
      errorCount: 0,
      shareOfRetainedTimePercent: 3.54,
      reason: 'No inbound request could be correlated; typically background, scheduled or startup work.'
    },
    ambiguous: {
      executions: 0,
      totalDurationMillis: 0,
      errorCount: 0,
      shareOfRetainedTimePercent: 0.0,
      reason: 'More than one inbound request was an equally good match, so no route was claimed.'
    },
    notes: []
  },
  notes: ['Rankings cover the 14 statements retained in the capture buffer, not the lifetime of the application.']
}

const activityRequestId = 'act-req-1'

const insightCheck = (kind, title, eligibleRequests, findings, status = 'EVALUATED', reason = null) => ({
  kind,
  title,
  status,
  eligibleRequests,
  findings,
  reason
})

const runtimeInsightsReport = {
  available: true,
  unavailableReason: null,
  window: {
    runId: 'run-5',
    firstEventAt: nowMillis - 9 * 60_000,
    lastEventAt: nowMillis - 4_000,
    retainedEvents: 18412,
    requests: 1240,
    evictedEvents: 0,
    droppedEvents: 0
  },
  coverage: [
    {source: 'sql', events: 9620, byRequestId: 9410, byExecutionId: 160, byTraceId: 0, unlinked: 50, dropped: 0},
    {source: 'connection', events: 2480, byRequestId: 2440, byExecutionId: 32, byTraceId: 0, unlinked: 8, dropped: 0},
    {source: 'http', events: 1240, byRequestId: 1240, byExecutionId: 0, byTraceId: 0, unlinked: 0, dropped: 0},
    {source: 'transaction', events: 1180, byRequestId: 1150, byExecutionId: 30, byTraceId: 0, unlinked: 0, dropped: 0},
    {source: 'rest-client', events: 310, byRequestId: 304, byExecutionId: 6, byTraceId: 0, unlinked: 0, dropped: 0},
    {source: 'ai', events: 96, byRequestId: 0, byExecutionId: 0, byTraceId: 96, unlinked: 0, dropped: 0},
    {source: 'log', events: 42, byRequestId: 31, byExecutionId: 2, byTraceId: 0, unlinked: 9, dropped: 0}
  ],
  checks: [
    insightCheck('route-time-breakdown', 'Route time breakdown', 1220, 9),
    insightCheck('route-latency-outliers', 'Slow route outliers vs. baseline', 1220, 1),
    insightCheck('exception-hotspots', 'Exception hotspots', 1240, 2),
    insightCheck('errors-behind-2xx', 'Errors behind 2xx responses', 1108, 1),
    insightCheck('repeated-selects', 'Repeated SELECTs', 1240, 1),
    insightCheck('connections-per-request', 'Connections per request', 1240, 1),
    insightCheck('safe-method-dml', 'Writes in GET requests', 980, 0),
    insightCheck('split-transaction-writes', 'Write atomicity to verify', 210, 0),
    insightCheck('transaction-across-remote-call', 'Transactions open across remote calls', 96, 1),
    insightCheck('lazy-sql-after-handler', 'SQL after the handler returned', 1240, 0),
    insightCheck(
      'event-loop-blocking',
      'Blocking on event loops',
      0,
      0,
      'NOT_APPLICABLE',
      'Spring MVC serves requests on worker threads, not on event loops.'
    ),
    insightCheck('ai-usage-by-route', 'AI usage by route', 1240, 1),
    insightCheck('framework-warnings-by-route', 'Framework warnings by route', 1240, 1)
  ],
  observations: [
    {
      id: 'route-time-breakdown:4c1f9a20b7',
      kind: 'route-time-breakdown',
      listed: false,
      unlistedReason: 'Shown in the request profile in Live Activity.',
      subject: 'GET /api/secure/products',
      status: 'OBSERVED',
      sentence:
        '`GET /api/secure/products`: warm median 101 ms over 30 requests; Authentication 95 %, SQL 3 %, Response write 1 %. First request 412 ms (cold).',
      eligible: 30,
      affected: 30,
      minimumTier: 'REQUEST_ID',
      whatToCheck: [
        'Most of the time is authentication: check how credentials are verified.',
        'Open the slowest exemplar request in Live Activity to see its timeline.'
      ],
      exemplarRequestIds: ['8f2c4be19d7a3e61', '1a77c0de5b9f2e30', 'c4e9a1f0b7d26853'],
      evidenceRows: 5,
      limitations: []
    },
    {
      id: 'route-time-breakdown:0b9e7d1c55',
      kind: 'route-time-breakdown',
      listed: false,
      unlistedReason: 'Shown in the request profile in Live Activity.',
      subject: 'GET /api/sample/products',
      status: 'OBSERVED',
      sentence: '`GET /api/sample/products`: warm median 11 ms over 412 requests; SQL 61 %, Handler, other work 24 %.',
      eligible: 412,
      affected: 412,
      minimumTier: 'REQUEST_ID',
      whatToCheck: ['Most of the time is SQL: compare its statements in SQL Trace, and see Repeated SELECTs.'],
      exemplarRequestIds: ['5d0e8c2a91f7b436'],
      evidenceRows: 6,
      limitations: []
    },
    {
      id: 'repeated-selects:7ec8a0575e',
      kind: 'repeated-selects',
      listed: false,
      unlistedReason: 'Reached with Show all routes, a search, or a query naming the kind.',
      subject: 'GET /api/owners/{id}',
      status: 'OBSERVED',
      sentence:
        '`GET /api/owners/{id}` ran `select * from pet where owner_id = ?` 5 or more times after another statement in 18 of 24 requests, up to 40 times in one.',
      eligible: 24,
      affected: 18,
      minimumTier: 'REQUEST_ID',
      whatToCheck: ['If each row loads its own children, fetch them with the parent in one query.'],
      exemplarRequestIds: ['9b3d1e7f24a0c865'],
      evidenceRows: 18,
      limitations: []
    },
    {
      id: 'connections-per-request:2d8f61a9c3',
      kind: 'connections-per-request',
      listed: false,
      unlistedReason: 'Shown in Connection Pools.',
      subject: 'POST /api/orders',
      status: 'OBSERVED',
      sentence: '`POST /api/orders` held 2 connections of `dataSource` at the same time in 12 of 40 requests.',
      eligible: 40,
      affected: 12,
      minimumTier: 'REQUEST_ID',
      whatToCheck: ['If a nested transaction opens its own connection, check that the pool can hold both per request.'],
      exemplarRequestIds: ['e1f04c7b9a2d6538'],
      evidenceRows: 12,
      limitations: []
    },
    {
      id: 'transaction-across-remote-call:ae2379168d',
      kind: 'transaction-across-remote-call',
      listed: true,
      unlistedReason: null,
      subject: 'POST /api/orders',
      status: 'OBSERVED',
      sentence: '`POST /api/orders` kept a transaction open while calling `inventory.internal`; median call 96 ms.',
      eligible: 40,
      affected: 12,
      minimumTier: 'REQUEST_ID',
      whatToCheck: [
        'Check whether the remote call can run before or after the transaction without changing correctness.'
      ],
      exemplarRequestIds: ['e1f04c7b9a2d6538'],
      evidenceRows: 12,
      limitations: []
    },
    {
      id: 'ai-usage-by-route:6a2e0f9b14',
      kind: 'ai-usage-by-route',
      listed: false,
      unlistedReason: 'Shown in the AI Framework panel.',
      subject: 'POST /api/chat',
      status: 'OBSERVED',
      sentence:
        '`POST /api/chat` made 96 AI operations in 24 of 24 requests: 72 model calls, up to 5 in one request, a median 840 ms each.',
      eligible: 24,
      affected: 24,
      minimumTier: 'TRACE_ID',
      whatToCheck: [
        'Several model calls in one request suggest an agent or tool loop: check that it ends and caps its iterations.'
      ],
      exemplarRequestIds: ['7a19c3e0f5b2d846'],
      evidenceRows: 20,
      limitations: []
    },
    {
      id: 'route-latency-outliers:1d8e4b90c2',
      kind: 'route-latency-outliers',
      listed: true,
      unlistedReason: null,
      subject: 'GET /api/sample/products',
      status: 'OBSERVED',
      sentence:
        'On `GET /api/sample/products`, slowest request `req-outlier-01` took 1,240 ms against 98.0 ms in warm baseline `req-warm-04` (warm median 101 ms across 63 warm 2xx requests): +5 SQL executions (+42.0 ms), +1 cache miss, +1 REST client call (+410 ms), +2 auto-flushes.',
      eligible: 63,
      affected: 1,
      minimumTier: 'REQUEST_ID',
      whatToCheck: [
        'Open the outlier request in Live Activity to inspect its timeline and the Compared with baseline request card.',
        'Compare the distinguishing SQL shapes, cache misses, and outbound calls between the outlier and the baseline request.'
      ],
      exemplarRequestIds: ['req-outlier-01', 'req-warm-04'],
      evidenceRows: 7,
      limitations: []
    }
  ],
  limitations: [],
  notExercised: ['DELETE /api/orders/{id}', 'PUT /api/owners/{id}', 'POST /api/sample/mail'],
  notExercisedOmitted: 0
}

const runtimeRunComparison = {
  status: 'COMPARED',
  reason: null,
  current: {runId: 'run-5', ordinal: 5, startedAt: nowMillis - 240_000, endedAt: null, requests: 64, source: 'CURRENT'},
  previous: {
    runId: 'run-4',
    ordinal: 4,
    startedAt: nowMillis - 900_000,
    endedAt: nowMillis - 250_000,
    requests: 58,
    source: 'MEMORY'
  },
  runs: [
    {
      runId: 'run-4',
      ordinal: 4,
      startedAt: nowMillis - 900_000,
      endedAt: nowMillis - 250_000,
      requests: 58,
      source: 'MEMORY'
    },
    {
      runId: 'run-3',
      ordinal: 3,
      startedAt: nowMillis - 1_800_000,
      endedAt: nowMillis - 910_000,
      requests: 41,
      source: 'MEMORY'
    }
  ],
  notComparableReasons: [],
  behavior: [
    {
      kind: 'new-statement',
      subject: 'GET /api/sample/products',
      detail: 'select p.id, p.name from sample_product_review p where p.product_id = ?',
      change: 'ADDED',
      before: null,
      after: 12,
      beforeSamples: 12,
      afterSamples: 12,
      sentence:
        '`GET /api/sample/products` ran `select p.id, p.name from sample_product_review p where p.product_id = ?` 12 times, which its 12 requests in run 4 never ran.'
    },
    {
      kind: 'statements-per-request',
      subject: 'GET /api/sample/products',
      detail: null,
      change: 'INCREASED',
      before: 1,
      after: 2,
      beforeSamples: 12,
      afterSamples: 12,
      sentence: '`GET /api/sample/products` ran 2.0 statements per request, up from 1.0 in run 4 (12 and 12 requests).'
    }
  ],
  edges: [
    {
      kind: 'edge',
      subject: 'GET /api/sample/products',
      detail: 'READS TABLE sample_product_review',
      change: 'ADDED',
      before: null,
      after: 12,
      beforeSamples: 0,
      afterSamples: 12,
      sentence: '`GET /api/sample/products` reads table `sample_product_review`, 12 times, and not in run 4.'
    }
  ],
  restartCost: {
    status: 'COMPARED',
    reason: null,
    readyMsBefore: 2140,
    readyMsAfter: 1870,
    beans: []
  },
  latency: [],
  limitations: []
}

const runtimeResourceProfile = {
  state: 'COMPLETED',
  reason: null,
  sampler: 'jdk.ExecutionSample',
  startedAt: nowMillis - 95_000,
  endsAt: nowMillis - 65_000,
  finishedAt: nowMillis - 65_000,
  maxDurationSeconds: 30,
  cpuSamples: 1840,
  outsideSamples: 410,
  requests: 96,
  virtualThreadPinningSupported: true,
  pinnedEvents: 4,
  outsidePinnedEvents: 1,
  pinnedDurationMicros: 18_400,
  routes: [
    {
      route: 'GET /api/sample/products',
      requests: 64,
      cpuSamples: 1012,
      allocatedBytes: 186_400_000,
      virtualThreads: true,
      hotFrames: [
        {frame: 'io.github.jdubois.bootui.sample.ProductService.findAll:58', samples: 604},
        {frame: 'io.github.jdubois.bootui.sample.ProductController.list:41', samples: 211}
      ],
      pinnedEvents: 3,
      pinnedDurationMicros: 14_200,
      pinnedFrames: [
        {frame: 'io.github.jdubois.bootui.sample.ProductService.legacyCatalogSync:94', samples: 2},
        {frame: 'io.github.jdubois.bootui.sample.NativePricingBridge.quote:37', samples: 1}
      ]
    },
    {
      route: 'GET /api/secure/products',
      requests: 30,
      cpuSamples: 398,
      allocatedBytes: 41_200_000,
      virtualThreads: true,
      hotFrames: [{frame: 'io.github.jdubois.bootui.sample.SecurityConfig.passwordEncoder:33', samples: 352}],
      pinnedEvents: 0,
      pinnedDurationMicros: 0,
      pinnedFrames: []
    },
    {
      route: 'POST /api/orders',
      requests: 2,
      cpuSamples: 20,
      allocatedBytes: 2_100_000,
      virtualThreads: false,
      hotFrames: [],
      pinnedEvents: 0,
      pinnedDurationMicros: 0,
      pinnedFrames: []
    }
  ],
  routesOmitted: 0,
  limitations: [
    'CPU is counted in samples of running threads every 10 ms (jdk.ExecutionSample), not as a measured time; JFR samples a bounded number of threads each time.',
    "Allocated bytes are JFR's estimate from its allocation samples.",
    'Work a request ran on a thread no BootUI scope covers, such as a raw executor, counts as outside requests.',
    'On JDK 24 and later (JEP 491), synchronized blocks no longer pin virtual threads; jdk.VirtualThreadPinned records only native frames and class initializers.'
  ]
}

const runtimeOutlierInsightDetail = {
  available: true,
  unavailableReason: null,
  observation: runtimeInsightsReport.observations[runtimeInsightsReport.observations.length - 1],
  columns: ['Dimension', 'Outlier', 'Baseline', 'Delta'],
  rows: [
    {cells: ['Request', 'req-outlier-01 (200)', 'req-warm-04 (200)', '+1,142 ms']},
    {cells: ['Duration (ms)', '1,240', '98.0 (warm p50 101)', '+1,142']},
    {cells: ['SQL executions', '6 (48.0 ms)', '1 (6.0 ms)', '+5 (+42.0 ms)']},
    {cells: ['Distinguishing SQL', 'select * from product_reviews where product_id = ?', '0 execution(s)', '+5']},
    {cells: ['Connection wait (ms)', '1.1', '0.2', '+0.9']},
    {cells: ['Cache (misses / hits)', '1 / 0', '0 / 1', '+1 misses, -1 hits']},
    {cells: ['REST client calls', '1 (410 ms)', '0 (0.0 ms)', '+1 (+410 ms)']},
    {cells: ['Hibernate (flushes / auto-flushes)', '1 / 2', '0 / 0', '+1 flushes, +2 auto-flushes']}
  ],
  truncated: 0
}
const runtimeInsightDetail = {
  available: true,
  unavailableReason: null,
  observation: runtimeInsightsReport.observations[0],
  columns: ['Phase', 'Total (ms)', 'Share', 'Median per request (ms)'],
  rows: [
    {cells: ['Authentication', '2878', '95 %', '96']},
    {cells: ['Other filters', '18', '1 %', '0.6']},
    {cells: ['Connection wait', '3.0', '0 %', '0.1']},
    {cells: ['SQL', '91', '3 %', '3.0']},
    {cells: ['Response write', '30', '1 %', '1.0']}
  ],
  truncated: 0
}

const activityReport = {
  available: true,
  entries: [
    {
      id: activityRequestId,
      type: 'REQUEST',
      timestamp: nowMillis - 700,
      severity: 'SLOW',
      summary: 'GET /api/sample/products → 200',
      detail: null,
      durationMs: 1240,
      correlationId: traceId,
      method: 'GET',
      path: '/api/sample/products',
      status: 200,
      thread: 'http-nio-8080-exec-3',
      profileable: true,
      securedPrincipal: 'alice',
      sqlNPlusOneSuspected: true
    },
    {
      id: 'act-sql-1',
      type: 'SQL',
      timestamp: nowMillis - 650,
      severity: 'OK',
      summary: 'select * from products where active = ?',
      detail: null,
      durationMs: 18,
      correlationId: null,
      method: null,
      path: null,
      status: null,
      thread: 'http-nio-8080-exec-3',
      profileable: false,
      parentId: activityRequestId
    },
    {
      id: 'act-sec-prod',
      type: 'SECURITY',
      timestamp: nowMillis - 600,
      severity: 'OK',
      summary: 'AUTHENTICATION_SUCCESS · alice',
      detail: null,
      durationMs: null,
      correlationId: null,
      method: null,
      path: null,
      status: null,
      thread: 'http-nio-8080-exec-3',
      profileable: false,
      parentId: activityRequestId
    },
    {
      id: 'act-req-4',
      type: 'REQUEST',
      timestamp: nowMillis - 1500,
      severity: 'OK',
      summary: 'GET /api/sample/search → 200',
      detail: null,
      durationMs: 340,
      correlationId: null,
      method: 'GET',
      path: '/api/sample/search',
      status: 200,
      thread: 'http-nio-8080-exec-4',
      profileable: true
    },
    {
      id: 'act-cache-2',
      type: 'CACHE',
      timestamp: nowMillis - 1450,
      severity: 'OK',
      summary: 'HIT sample-catalog',
      detail: 'key 4d8e1f22…',
      durationMs: null,
      correlationId: null,
      method: null,
      path: null,
      status: null,
      thread: 'http-nio-8080-exec-4',
      profileable: false,
      parentId: 'act-req-4'
    },
    {
      id: 'act-rest-1',
      type: 'REST_CLIENT',
      timestamp: nowMillis - 1400,
      severity: 'OK',
      summary: 'GET inventory.internal/api/stock/42 → 200',
      detail: 'RestClient',
      durationMs: 45,
      correlationId: null,
      method: 'GET',
      path: '/api/stock/42',
      status: 200,
      thread: 'http-nio-8080-exec-4',
      profileable: false,
      parentId: 'act-req-4'
    },
    {
      id: 'act-kafka-2',
      type: 'MESSAGING',
      timestamp: nowMillis - 2200,
      severity: 'OK',
      summary: '← orders.created [0]',
      detail: 'key 8b5f2d31… · offset 1041',
      durationMs: 8,
      correlationId: null,
      method: null,
      path: null,
      status: null,
      thread: null,
      profileable: false
    },
    {
      id: 'act-kafka-1',
      type: 'MESSAGING',
      timestamp: nowMillis - 2300,
      severity: 'OK',
      summary: '→ orders.created [0]',
      detail: 'key 8b5f2d31…',
      durationMs: null,
      correlationId: null,
      method: null,
      path: null,
      status: null,
      thread: null,
      profileable: false
    },
    {
      id: 'act-exc-1',
      type: 'EXCEPTION',
      timestamp: nowMillis - 2700,
      severity: 'ERROR',
      summary: 'java.lang.IllegalStateException: Sample failure for the BootUI Exceptions panel demo',
      detail: 'SampleController.java:63 ×3',
      durationMs: null,
      correlationId: null,
      method: 'GET',
      path: '/api/sample/boom',
      status: null,
      thread: 'http-nio-8080-exec-2',
      profileable: false,
      parentId: 'act-req-2'
    },
    {
      id: 'act-req-2',
      type: 'REQUEST',
      timestamp: nowMillis - 2800,
      severity: 'ERROR',
      summary: 'GET /api/sample/boom → 500',
      detail: null,
      durationMs: 22,
      correlationId: null,
      method: 'GET',
      path: '/api/sample/boom',
      status: 500,
      thread: 'http-nio-8080-exec-2',
      profileable: true
    },
    {
      id: 'act-cache-1',
      type: 'CACHE',
      timestamp: nowMillis - 3200,
      severity: 'WARN',
      summary: 'MISS sample-products',
      detail: 'key 7f9a2b3c…',
      durationMs: null,
      correlationId: null,
      method: null,
      path: null,
      status: null,
      thread: 'http-nio-8080-exec-3',
      profileable: false
    },
    {
      id: 'act-cache-3',
      type: 'CACHE',
      timestamp: nowMillis - 3600,
      severity: 'OK',
      summary: 'HIT sample-products',
      detail: 'key 7f9a2b3c…',
      durationMs: null,
      correlationId: null,
      method: null,
      path: null,
      status: null,
      thread: 'http-nio-8080-exec-1',
      profileable: false
    },
    {
      id: 'act-sec-1',
      type: 'SECURITY',
      timestamp: nowMillis - 4000,
      severity: 'WARN',
      summary: 'AUTHENTICATION_FAILURE · bob',
      detail: null,
      durationMs: null,
      correlationId: null,
      method: null,
      path: null,
      status: null,
      thread: null,
      profileable: false
    },
    {
      id: 'act-cache-4',
      type: 'CACHE',
      timestamp: nowMillis - 4500,
      severity: 'OK',
      summary: 'HIT sample-catalog',
      detail: 'key 4d8e1f22…',
      durationMs: null,
      correlationId: null,
      method: null,
      path: null,
      status: null,
      thread: 'http-nio-8080-exec-2',
      profileable: false
    },
    {
      id: 'act-req-3',
      type: 'REQUEST',
      timestamp: nowMillis - 5000,
      severity: 'OK',
      summary: 'GET /api/sample/hello → 200',
      detail: null,
      durationMs: 8,
      correlationId: null,
      method: 'GET',
      path: '/api/sample/hello',
      status: 200,
      thread: 'http-nio-8080-exec-1',
      profileable: true
    },
    {
      id: 'act-rest-2',
      type: 'REST_CLIENT',
      timestamp: nowMillis - 9400,
      severity: 'ERROR',
      summary: 'POST payments.internal/api/charge → failed',
      detail: 'Connection refused: payments.internal:8443',
      durationMs: 3002,
      correlationId: null,
      method: 'POST',
      path: '/api/charge',
      status: null,
      thread: 'http-nio-8080-exec-2',
      profileable: false
    },
    {
      id: 'act-sched-1',
      type: 'SCHEDULED',
      timestamp: nowMillis - 30000,
      severity: 'OK',
      summary: 'EchoScheduler.echo',
      detail: null,
      durationMs: 3,
      correlationId: null,
      method: null,
      path: null,
      status: null,
      thread: 'scheduling-1',
      profileable: false
    },
    {
      id: 'act-sched-2',
      type: 'SCHEDULED',
      timestamp: nowMillis - 95000,
      severity: 'ERROR',
      summary: 'InventorySyncScheduler.sync',
      detail: 'IllegalStateException: sync backlog too large',
      durationMs: 640,
      correlationId: null,
      method: null,
      path: null,
      status: null,
      thread: 'scheduling-2',
      profileable: false
    },
    {
      id: 'email-1',
      type: 'MAIL',
      timestamp: nowMillis - 4 * 60 * 1000,
      severity: 'OK',
      summary: 'Your order has shipped',
      detail: 'to customer@example.com',
      durationMs: null,
      correlationId: null,
      method: null,
      path: null,
      status: null,
      thread: null,
      profileable: false
    }
  ],
  typeCounts: {
    REQUEST: 4,
    SQL: 1,
    EXCEPTION: 1,
    SECURITY: 2,
    CACHE: 4,
    REST_CLIENT: 2,
    MAIL: 1,
    SCHEDULED: 2,
    MESSAGING: 2
  },
  kpis: {
    requestsPerMinute: 42.5,
    // Consistent with the HTTP Exchanges route-rankings fixture, which covers the same 143 retained requests.
    errorRatePercent: 12.59,
    p50LatencyMs: 24,
    p95LatencyMs: 1240,
    slowestEndpoint: '/api/chat',
    slowestEndpointMs: 1612,
    latencySampleCount: 143,
    slowestEndpointRoute: '/api/chat',
    slowestEndpointRouteId: 'POST /api/chat',
    slowestEndpointRouteSource: 'FRAMEWORK_TEMPLATE',
    activeExceptionCount: 2,
    sqlPerMinute: 18.0,
    slowestQueryMs: 18,
    healthStatus: 'UP',
    heapUsedBytes: 268_435_456,
    heapMaxBytes: 1_073_741_824,
    cacheHitRatioPercent: 75.0,
    scheduledTaskFailureCount: 1,
    restCallErrorRatePercent: 50.0,
    restCallP95LatencyMs: 3002
  },
  sources: ['Runtime journal'],
  warnings: []
}

const activityServiceMap = {
  available: true,
  unavailableReason: null,
  generatedAt: nowMillis,
  application: {
    id: 'app',
    kind: 'APPLICATION',
    protocol: 'APPLICATION',
    label: 'This application',
    configured: true,
    observed: true,
    interactions: 31,
    failures: 1,
    outcome: 'RETAINED_FAILURES'
  },
  nodes: [
    serviceMapNode({
      id: 'inbound:http',
      kind: 'INBOUND',
      protocol: 'HTTP_INBOUND',
      label: 'Local HTTP clients',
      detail: 'Completed inbound requests',
      interactions: 12,
      distinctOperations: 4,
      sourcePanelId: 'http-exchanges',
      sourceRoute: '/http-exchanges',
      sourceLabel: 'HTTP Exchanges'
    }),
    serviceMapNode({
      id: 'jdbc:pool:dataSource',
      protocol: 'JDBC',
      label: 'PostgreSQL · bootui_sample',
      detail: 'jdbc:postgresql://localhost:5432/bootui_sample',
      configured: true,
      interactions: 8,
      distinctOperations: 5,
      sourcePanelId: 'database-connection-pools',
      sourceRoute: '/database-connection-pools',
      sourceLabel: 'Connection Pools'
    }),
    serviceMapNode({
      id: 'http:https://inventory.internal',
      protocol: 'HTTP',
      label: 'https://inventory.internal',
      detail: 'Outbound REST client',
      interactions: 4,
      failures: 1,
      distinctOperations: 2,
      outcome: 'RETAINED_FAILURES',
      sourcePanelId: 'rest-client-trace',
      sourceRoute: '/rest-client-trace',
      sourceLabel: 'REST Client'
    }),
    serviceMapNode({
      id: 'cache:sample-products',
      protocol: 'CACHE',
      label: 'sample-products',
      detail: 'Spring Cache',
      configured: true,
      interactions: 5,
      distinctOperations: 2,
      sourcePanelId: 'cache',
      sourceRoute: '/cache',
      sourceLabel: 'Cache'
    }),
    serviceMapNode({
      id: 'kafka:topic:orders.created',
      protocol: 'KAFKA',
      label: 'orders.created',
      detail: 'Kafka topic',
      configured: true,
      interactions: 2,
      distinctOperations: 1,
      sourcePanelId: 'kafka',
      sourceRoute: '/kafka',
      sourceLabel: 'Kafka'
    })
  ],
  edges: [
    serviceMapEdge({
      id: 'inbound:http->app',
      fromId: 'inbound:http',
      toId: 'app',
      protocol: 'HTTP_INBOUND',
      direction: 'INBOUND',
      interactions: 12,
      operation: 'GET /api/sample/products'
    }),
    serviceMapEdge({
      id: 'app->jdbc:pool:dataSource',
      toId: 'jdbc:pool:dataSource',
      protocol: 'JDBC',
      interactions: 8,
      operation: 'SELECT products'
    }),
    serviceMapEdge({
      id: 'app->http:https://inventory.internal',
      toId: 'http:https://inventory.internal',
      protocol: 'HTTP',
      interactions: 4,
      failures: 1,
      outcome: 'RETAINED_FAILURES',
      operation: 'GET'
    }),
    serviceMapEdge({
      id: 'app->cache:sample-products',
      toId: 'cache:sample-products',
      protocol: 'CACHE',
      interactions: 5,
      operation: 'HIT'
    }),
    serviceMapEdge({
      id: 'app->kafka:topic:orders.created',
      toId: 'kafka:topic:orders.created',
      protocol: 'KAFKA',
      interactions: 2,
      operation: 'PUBLISH'
    })
  ],
  truncation: {
    truncated: false,
    dependencyLimit: 28,
    dependenciesShown: 5,
    dependenciesOmitted: 0,
    interactionLimit: 6
  },
  sources: ['HTTP Exchanges', 'Connection Pools', 'REST Client', 'Cache', 'Kafka'],
  warnings: []
}

const activityJournalProfile = {
  available: true,
  requestId: 'req-outlier-01',
  route: 'GET /api/sample/products',
  durationMicros: 1240000,
  timeline: [
    {
      source: 'AUTHORIZATION',
      label: 'Request authorization granted',
      detail: 'AUTHENTICATED (1 authority) · hasAnyAuthority(ROLE_USER)',
      offsetMillis: 1,
      durationMicros: 160
    },
    {source: 'SQL', label: 'select … from products', detail: '6 statements', offsetMillis: 12, durationMicros: 48000},
    {source: 'CACHE', label: 'sample-products', detail: 'miss', offsetMillis: 70, durationMicros: null},
    {source: 'REST', label: 'inventory.internal', detail: '200', offsetMillis: 130, durationMicros: 410000}
  ],
  resources: {availability: 'AVAILABLE', cpuNanos: 310000000, allocatedBytes: 18400000, gcPauses: 1, segments: 3},
  routeComparison: {requests: 64, p50Micros: 101000, p95Micros: 480000, minimumRequests: 20, standing: 'ABOVE_P95'},
  authorizations: [
    {
      target: 'REQUEST',
      subject: null,
      authentication: 'AUTHENTICATED',
      authorities: 1,
      rule: 'hasAnyAuthority(ROLE_USER)',
      granted: true,
      durationMicros: 160
    }
  ],
  baselineComparison: {
    baselineRequestId: 'req-warm-04',
    baselineDurationMicros: 98000,
    routeP50Micros: 101000,
    durationDeltaMicros: 1142000,
    sqlExecutionsDelta: 5,
    sqlDurationMicrosDelta: 42000,
    connectionWaitMicrosDelta: 850,
    cacheHitsDelta: -1,
    cacheMissesDelta: 1,
    restClientCallsDelta: 1,
    restClientDurationMicrosDelta: 410000,
    ormFlushesDelta: 1,
    ormAutoFlushesDelta: 2,
    ormMaxEntitiesDelta: 28,
    gcPausesTarget: 1,
    gcPausesBaseline: 0,
    distinctSqlShapesOnlyInTarget: ['select * from product_reviews where product_id = ?'],
    candidates: [
      {requestId: 'req-warm-04', startedAt: nowMillis - 9000, durationMicros: 98000, status: 200},
      {requestId: 'req-warm-03', startedAt: nowMillis - 14000, durationMicros: 105000, status: 200}
    ]
  },
  touched: {tables: ['products'], caches: ['sample-products'], restCalls: ['inventory.internal']},
  notes: []
}

const activityProfile = {
  available: true,
  unavailableReason: null,
  request: {
    id: activityRequestId,
    timestamp: new Date(nowMillis - 1500).toISOString(),
    method: 'GET',
    path: '/api/sample/products',
    query: 'category=tools',
    uri: '/api/sample/products?category=tools',
    status: 200,
    statusFamily: '2xx',
    durationMs: 1240,
    responseSizeBytes: 1864,
    remoteAddress: '127.0.0.1',
    principal: 'alice',
    sessionId: 'session-a1b2',
    traceId,
    requestHeaders: [],
    responseHeaders: []
  },
  sql: [
    sqlTraceEntry(11, 5, sqlSelectProductsActive, 'SELECT', 18, true, null, 'conn-1', 2),
    sqlTraceEntry(12, 30, sqlSelectProductById, 'SELECT', 6, true, null, 'conn-1', 2),
    sqlTraceEntry(13, 60, sqlSelectProductById, 'SELECT', 6, true, null, 'conn-1', 2),
    sqlTraceEntry(14, 90, sqlSelectProductById, 'SELECT', 6, true, null, 'conn-1', 2),
    sqlTraceEntry(15, 120, sqlSelectProductById, 'SELECT', 6, true, null, 'conn-1', 2),
    sqlTraceEntry(16, 150, sqlSelectProductById, 'SELECT', 6, true, null, 'conn-1', 2)
  ],
  sqlGroups: [
    {
      sql: sqlSelectProductById,
      category: 'SELECT',
      executions: 5,
      totalDurationMillis: 30,
      maxDurationMillis: 6,
      potentialNPlusOne: true
    },
    {
      sql: sqlSelectProductsActive,
      category: 'SELECT',
      executions: 1,
      totalDurationMillis: 18,
      maxDurationMillis: 18,
      potentialNPlusOne: false
    }
  ],
  sqlCorrelationApproximate: true,
  exceptions: [],
  trace: traceDetail,
  timing: {totalMs: 1240, sqlMs: 48, sqlCount: 6, sqlPercent: 3.87},
  notes: [
    'SQL is correlated by time window only (statements carry no trace id), so it may include or miss statements under concurrent requests.',
    `Trace matched by id ${traceId}.`
  ]
}

const databaseAdvisor = {
  localOnly: true,
  disclaimer:
    'Database checks inspect schema metadata only. Review findings against your application workload before changing indexes or mappings.',
  dataSourceNames: ['dataSource (HikariPool-1)'],
  tablesAnalyzed: 14,
  rulesEvaluated: 59,
  violationsFound: 3,
  severityCounts: [
    {severity: 'HIGH', count: 0},
    {severity: 'MEDIUM', count: 2},
    {severity: 'LOW', count: 1},
    {severity: 'INFO', count: 0}
  ],
  scan: {
    analyzer: 'BootUI Database Advisor',
    status: 'SCANNED',
    message: 'Database Advisor completed.',
    scannedAt: nowMillis - 42_000,
    rulesEvaluated: 59,
    entitiesAnalyzed: 14,
    violationsFound: 3
  },
  results: [
    {
      id: 'DB-SCHEMA-002',
      name: 'Foreign-key access-path review',
      category: 'Physical schema',
      severity: 'MEDIUM',
      description: 'Identifies foreign keys with no observed ordinary index leading on the full child column set.',
      status: 'VIOLATION',
      violationCount: 1,
      sampleViolations: [
        'Foreign key FK_ORDER_ITEMS_ORDER on ORDER_ITEMS has no observed ordinary leading access path.'
      ],
      recommendation:
        'Review parent-key updates/deletes and representative query plans before adding an index; no table scan is proven.',
      learnMoreUrl: 'https://www.postgresql.org/docs/current/ddl-constraints.html#DDL-CONSTRAINTS-FK'
    },
    {
      id: 'DB-SCHEMA-001',
      name: 'Tables without a primary key',
      category: 'Physical schema',
      severity: 'MEDIUM',
      description: 'Detects tables reported by JDBC metadata with no primary key columns.',
      status: 'VIOLATION',
      violationCount: 2,
      sampleViolations: [
        'dataSource: table PUBLIC.SAMPLE_ADVISOR_ORDERS_TAGS has no primary key.',
        'dataSource: table PUBLIC.SAMPLE_APP_PREFERENCES_ENABLED_FEATURES has no primary key.'
      ],
      recommendation: 'Declare a natural or surrogate primary key on every table.',
      learnMoreUrl: 'https://en.wikipedia.org/wiki/Primary_key'
    },
    {
      id: 'DB-SCHEMA-003',
      name: 'Exact duplicate index candidates',
      category: 'Physical schema',
      severity: 'LOW',
      description: 'Compares fully known ordinary index keys, payload, ordering, collation, method and state.',
      status: 'VIOLATION',
      violationCount: 1,
      sampleViolations: [
        'Indexes IDX_PRODUCTS_SKU and IDX_PRODUCTS_SKU_COPY have identical observed ordinary definitions.'
      ],
      recommendation:
        'Review both definitions, constraint dependencies, index hints and workload before considering removal.',
      learnMoreUrl: 'https://use-the-index-luke.com/sql/dml'
    }
  ]
}

const hibernateStatistics = {
  available: true,
  enableAvailable: false,
  unavailableReason: null,
  statistics: {
    sessionOpenCount: 48,
    sessionCloseCount: 48,
    flushCount: 31,
    connectCount: 44,
    transactionCount: 37,
    successfulTransactionCount: 35,
    entityLoadCount: 286,
    entityFetchCount: 18,
    entityInsertCount: 12,
    entityUpdateCount: 9,
    entityDeleteCount: 2,
    collectionLoadCount: 73,
    collectionFetchCount: 11,
    collectionRecreateCount: 6,
    collectionUpdateCount: 4,
    collectionRemoveCount: 1,
    queryExecutionCount: 164,
    queryExecutionMaxTime: 86,
    queryExecutionMaxTimeQueryString:
      'select p from Product p left join fetch p.tags where p.active = true order by p.name',
    queryCacheEnabled: true,
    queryCacheHitCount: 42,
    queryCacheMissCount: 8,
    queryCachePutCount: 8,
    secondLevelCacheEnabled: true,
    secondLevelCacheHitCount: 91,
    secondLevelCacheMissCount: 14,
    secondLevelCachePutCount: 14,
    secondLevelCacheRegions: [
      {regionName: 'io.github.jdubois.bootui.sample.domain.Product', hitCount: 68, missCount: 9, putCount: 9},
      {regionName: 'io.github.jdubois.bootui.sample.domain.Category', hitCount: 23, missCount: 5, putCount: 5}
    ]
  }
}

const transactions = {
  available: true,
  unavailableReason: null,
  capturing: true,
  bufferSize: 200,
  totalCaptured: 37,
  slowTransactionThresholdMillis: 200,
  connectionHoldThresholdMillis: 500,
  stats: {
    totalTransactions: 4,
    totalDurationMillis: 644,
    maxDurationMillis: 428,
    avgDurationMillis: 161,
    slowTransactions: 1,
    connectionHeldTransactions: 0,
    committedCount: 3,
    rolledBackCount: 1,
    unknownCount: 0,
    nestedCount: 1,
    evicted: 0
  },
  entries: [
    {
      id: 404,
      methodName: 'SampleTransactionScenarios.rollBack',
      propagation: 'NEW',
      isolation: 'READ_COMMITTED',
      status: 'ROLLED_BACK',
      startTimestamp: nowMillis - 18_000,
      endTimestamp: nowMillis - 17_884,
      durationMillis: 116,
      parentId: null,
      thread: 'http-nio-8080-exec-7',
      traceId,
      sqlStatementCount: 2,
      connectionCount: 1,
      readOnly: false,
      slow: false,
      connectionHeld: false,
      errorMessage: 'Sample rollback requested'
    },
    {
      id: 403,
      methodName: 'SampleTransactionScenarios.slowCommit',
      propagation: 'NEW',
      isolation: 'READ_COMMITTED',
      status: 'COMMITTED',
      startTimestamp: nowMillis - 31_000,
      endTimestamp: nowMillis - 30_572,
      durationMillis: 428,
      parentId: null,
      thread: 'http-nio-8080-exec-5',
      traceId: 'fedcba9876543210fedcba9876543210',
      sqlStatementCount: 4,
      connectionCount: 1,
      readOnly: false,
      slow: true,
      connectionHeld: false,
      errorMessage: null
    },
    {
      id: 402,
      methodName: 'SampleTransactionScenarios.nestedCommit',
      propagation: 'NEW',
      isolation: 'READ_COMMITTED',
      status: 'COMMITTED',
      startTimestamp: nowMillis - 45_000,
      endTimestamp: nowMillis - 44_912,
      durationMillis: 88,
      parentId: null,
      thread: 'http-nio-8080-exec-3',
      traceId: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
      sqlStatementCount: 3,
      connectionCount: 1,
      readOnly: false,
      slow: false,
      connectionHeld: false,
      errorMessage: null
    },
    {
      id: 401,
      methodName: 'SampleCatalog.updateInventory',
      propagation: 'REQUIRES_NEW',
      isolation: 'READ_COMMITTED',
      status: 'COMMITTED',
      startTimestamp: nowMillis - 44_980,
      endTimestamp: nowMillis - 44_968,
      durationMillis: 12,
      parentId: 402,
      thread: 'http-nio-8080-exec-3',
      traceId: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
      sqlStatementCount: 1,
      connectionCount: 1,
      readOnly: false,
      slow: false,
      connectionHeld: false,
      errorMessage: null
    }
  ],
  warnings: []
}

const faultTolerance = {
  faultTolerancePresent: true,
  unavailableReason: null,
  captureEnabled: true,
  providers: ['resilience4j', 'spring-retry'],
  totalPolicies: 6,
  policyCountsByType: {
    CIRCUIT_BREAKER: 1,
    RETRY: 2,
    RATE_LIMITER: 1,
    BULKHEAD: 1,
    TIME_LIMITER: 1
  },
  policies: [
    {
      name: 'inventory-service',
      type: 'CIRCUIT_BREAKER',
      provider: 'resilience4j',
      source: 'CircuitBreakerRegistry',
      target: 'InventoryClient.fetchStock(String)',
      state: 'HALF_OPEN',
      settings: [
        {name: 'failureRateThreshold', value: '50%', provenance: 'CONFIGURED'},
        {name: 'slidingWindowSize', value: '8', provenance: 'CONFIGURED'},
        {name: 'minimumNumberOfCalls', value: '4', provenance: 'CONFIGURED'},
        {name: 'waitDurationInOpenState', value: 'PT10S', provenance: 'CONFIGURED'},
        {name: 'permittedCallsInHalfOpenState', value: '10', provenance: 'DEFAULT'}
      ],
      metrics: {
        successfulCalls: 412,
        failedCalls: 37,
        retriedCalls: null,
        rejectedCalls: null,
        timeoutCalls: null,
        shortCircuitedCalls: 6,
        failureRatePercent: 51.4,
        bufferedCalls: 8
      }
    },
    {
      name: 'inventory-service',
      type: 'RETRY',
      provider: 'resilience4j',
      source: 'RetryRegistry',
      target: 'InventoryClient.fetchStock(String)',
      state: null,
      settings: [
        {name: 'maxAttempts', value: '3', provenance: 'CONFIGURED'},
        {name: 'waitDuration', value: 'PT0.05S', provenance: 'CONFIGURED'}
      ],
      metrics: {
        successfulCalls: 389,
        failedCalls: 11,
        retriedCalls: 46,
        rejectedCalls: null,
        timeoutCalls: null,
        shortCircuitedCalls: null,
        failureRatePercent: null,
        bufferedCalls: null
      }
    },
    {
      name: 'FlakyInventoryClient.refresh',
      type: 'RETRY',
      provider: 'spring-retry',
      source: '@Retryable',
      target: 'FlakyInventoryClient.refresh()',
      state: null,
      settings: [
        {name: 'maxAttempts', value: '3', provenance: 'CONFIGURED'},
        {name: 'retryFor', value: 'java.lang.IllegalStateException', provenance: 'CONFIGURED'},
        {name: 'backoff.delay', value: 'PT0.05S', provenance: 'CONFIGURED'},
        {name: 'backoff.multiplier', value: '1.0', provenance: 'DEFAULT'}
      ],
      metrics: {
        successfulCalls: null,
        failedCalls: null,
        retriedCalls: null,
        rejectedCalls: null,
        timeoutCalls: null,
        shortCircuitedCalls: null,
        failureRatePercent: null,
        bufferedCalls: null
      }
    },
    {
      name: 'catalog-api',
      type: 'RATE_LIMITER',
      provider: 'resilience4j',
      source: 'RateLimiterRegistry',
      target: 'CatalogApiClient.search(String)',
      state: null,
      settings: [
        {name: 'limitForPeriod', value: '20', provenance: 'CONFIGURED'},
        {name: 'limitRefreshPeriod', value: 'PT1S', provenance: 'CONFIGURED'},
        {name: 'timeoutDuration', value: 'PT0.25S', provenance: 'CONFIGURED'}
      ],
      metrics: {
        successfulCalls: 1284,
        failedCalls: null,
        retriedCalls: null,
        rejectedCalls: 9,
        timeoutCalls: null,
        shortCircuitedCalls: null,
        failureRatePercent: null,
        bufferedCalls: null
      }
    },
    {
      name: 'report-export',
      type: 'BULKHEAD',
      provider: 'resilience4j',
      source: 'BulkheadRegistry',
      target: 'ReportExportService.export(ReportRequest)',
      state: null,
      settings: [
        {name: 'maxConcurrentCalls', value: '4', provenance: 'CONFIGURED'},
        {name: 'maxWaitDuration', value: 'PT0.01S', provenance: 'CONFIGURED'}
      ],
      metrics: {
        successfulCalls: 96,
        failedCalls: null,
        retriedCalls: null,
        rejectedCalls: 3,
        timeoutCalls: null,
        shortCircuitedCalls: null,
        failureRatePercent: null,
        bufferedCalls: null
      }
    },
    {
      name: 'slow-backend',
      type: 'TIME_LIMITER',
      provider: 'resilience4j',
      source: 'TimeLimiterRegistry',
      target: 'SlowBackendClient.call()',
      state: null,
      settings: [
        {name: 'timeoutDuration', value: 'PT2S', provenance: 'CONFIGURED'},
        {name: 'cancelRunningFuture', value: 'true', provenance: 'DEFAULT'}
      ],
      metrics: {
        successfulCalls: 58,
        failedCalls: 2,
        retriedCalls: null,
        rejectedCalls: null,
        timeoutCalls: 4,
        shortCircuitedCalls: null,
        failureRatePercent: null,
        bufferedCalls: null
      }
    }
  ],
  maxEvents: 200,
  events: [
    {
      id: 'ft-1',
      timestamp: nowMillis - 4 * 1000,
      policyName: 'inventory-service',
      policyType: 'CIRCUIT_BREAKER',
      provider: 'resilience4j',
      target: 'InventoryClient.fetchStock(String)',
      outcome: 'STATE_TRANSITION',
      attempt: null,
      durationMillis: null,
      failureCategory: null,
      state: 'HALF_OPEN',
      traceId
    },
    {
      id: 'ft-2',
      timestamp: nowMillis - 11 * 1000,
      policyName: 'inventory-service',
      policyType: 'CIRCUIT_BREAKER',
      provider: 'resilience4j',
      target: 'InventoryClient.fetchStock(String)',
      outcome: 'SHORT_CIRCUITED',
      attempt: null,
      durationMillis: 0,
      failureCategory: 'CallNotPermittedException',
      state: null,
      traceId
    },
    {
      id: 'ft-3',
      timestamp: nowMillis - 26 * 1000,
      policyName: 'FlakyInventoryClient.refresh',
      policyType: 'RETRY',
      provider: 'spring-retry',
      target: 'FlakyInventoryClient.refresh()',
      outcome: 'RETRY',
      attempt: 2,
      durationMillis: 63,
      failureCategory: 'IllegalStateException',
      state: null,
      traceId
    },
    {
      id: 'ft-4',
      timestamp: nowMillis - 31 * 1000,
      policyName: 'slow-backend',
      policyType: 'TIME_LIMITER',
      provider: 'resilience4j',
      target: 'SlowBackendClient.call()',
      outcome: 'TIMEOUT',
      attempt: null,
      durationMillis: 2000,
      failureCategory: 'TimeoutException',
      state: null,
      traceId
    },
    {
      id: 'ft-5',
      timestamp: nowMillis - 48 * 1000,
      policyName: 'catalog-api',
      policyType: 'RATE_LIMITER',
      provider: 'resilience4j',
      target: 'CatalogApiClient.search(String)',
      outcome: 'REJECTED',
      attempt: null,
      durationMillis: 250,
      failureCategory: 'RequestNotPermitted',
      state: null,
      traceId
    },
    {
      id: 'ft-6',
      timestamp: nowMillis - 63 * 1000,
      policyName: 'inventory-service',
      policyType: 'RETRY',
      provider: 'resilience4j',
      target: 'InventoryClient.fetchStock(String)',
      outcome: 'RETRY_EXHAUSTED',
      attempt: 3,
      durationMillis: 214,
      failureCategory: 'ConnectException',
      state: null,
      traceId
    },
    {
      id: 'ft-7',
      timestamp: nowMillis - 74 * 1000,
      policyName: 'report-export',
      policyType: 'BULKHEAD',
      provider: 'resilience4j',
      target: 'ReportExportService.export(ReportRequest)',
      outcome: 'REJECTED',
      attempt: null,
      durationMillis: 10,
      failureCategory: 'BulkheadFullException',
      state: null,
      traceId
    },
    {
      id: 'ft-8',
      timestamp: nowMillis - 96 * 1000,
      policyName: 'inventory-service',
      policyType: 'CIRCUIT_BREAKER',
      provider: 'resilience4j',
      target: 'InventoryClient.fetchStock(String)',
      outcome: 'STATE_TRANSITION',
      attempt: null,
      durationMillis: null,
      failureCategory: null,
      state: 'OPEN',
      traceId
    }
  ],
  warnings: []
}

const webSockets = {
  available: true,
  unavailableReason: null,
  framework: 'Spring WebSocket + STOMP',
  capturing: true,
  frameCaptureSupported: true,
  frameCaptureUnavailableReason: null,
  sessionTrackingSupported: true,
  sessionTrackingUnavailableReason: null,
  brokerPrefixes: ['/topic', '/queue'],
  applicationDestinationPrefixes: ['/app'],
  userDestinationPrefix: '/user',
  maxEndpoints: 200,
  maxSessions: 200,
  maxSubscriptions: 500,
  maxActivityEntries: 500,
  endpointsTruncated: false,
  sessionsTruncated: false,
  subscriptionsTruncated: false,
  endpoints: [
    {
      id: 'stomp-ws',
      path: '/ws',
      kind: 'STOMP',
      handlerClass: 'org.springframework.web.socket.messaging.SubProtocolWebSocketHandler',
      subprotocols: ['v12.stomp', 'v11.stomp', 'v10.stomp'],
      sockJs: true,
      allowedOrigins: ['http://localhost:*'],
      interceptors: ['HttpSessionHandshakeInterceptor'],
      callbacks: [
        {
          type: 'MESSAGE_MAPPING',
          destination: '/app/chat',
          declaringClass: 'io.github.jdubois.bootui.sample.websocket.SampleChatController',
          method: 'echo',
          messageType: 'SampleChatMessage'
        },
        {
          type: 'SEND_TO',
          destination: '/topic/chat',
          declaringClass: 'io.github.jdubois.bootui.sample.websocket.SampleChatController',
          method: 'echo',
          messageType: 'SampleChatMessage'
        }
      ],
      openSessions: 2,
      inboundProcessingMode: 'CLIENT_INBOUND_CHANNEL',
      captureInstalled: true
    },
    {
      id: 'raw-echo',
      path: '/echo',
      kind: 'RAW',
      handlerClass: 'io.github.jdubois.bootui.sample.websocket.SampleEchoWebSocketHandler',
      subprotocols: [],
      sockJs: false,
      allowedOrigins: ['http://localhost:*'],
      interceptors: [],
      callbacks: [],
      openSessions: 1,
      inboundProcessingMode: 'HANDLER',
      captureInstalled: true
    }
  ],
  sessions: [
    {
      id: 'a41f0c',
      endpointId: 'stomp-ws',
      path: '/ws',
      open: true,
      openedAt: nowMillis - 8 * 60 * 1000,
      lastActivityAt: nowMillis - 3 * 1000,
      subprotocol: 'v12.stomp',
      remoteAddress: '127.0.0.1',
      localAddress: '127.0.0.1:8080',
      messagesIn: 148,
      messagesOut: 152,
      bytesIn: 21_480,
      bytesOut: 24_960,
      closeStatus: null
    },
    {
      id: 'b7d219',
      endpointId: 'stomp-ws',
      path: '/ws',
      open: true,
      openedAt: nowMillis - 4 * 60 * 1000,
      lastActivityAt: nowMillis - 9 * 1000,
      subprotocol: 'v12.stomp',
      remoteAddress: '127.0.0.1',
      localAddress: '127.0.0.1:8080',
      messagesIn: 61,
      messagesOut: 64,
      bytesIn: 8_930,
      bytesOut: 10_240,
      closeStatus: null
    },
    {
      id: 'c93a4e',
      endpointId: 'raw-echo',
      path: '/echo',
      open: true,
      openedAt: nowMillis - 2 * 60 * 1000,
      lastActivityAt: nowMillis - 21 * 1000,
      subprotocol: null,
      remoteAddress: '127.0.0.1',
      localAddress: '127.0.0.1:8080',
      messagesIn: 24,
      messagesOut: 24,
      bytesIn: 1_920,
      bytesOut: 1_920,
      closeStatus: null
    },
    {
      id: 'd10b77',
      endpointId: 'stomp-ws',
      path: '/ws',
      open: false,
      openedAt: nowMillis - 26 * 60 * 1000,
      lastActivityAt: nowMillis - 12 * 60 * 1000,
      subprotocol: 'v12.stomp',
      remoteAddress: '127.0.0.1',
      localAddress: '127.0.0.1:8080',
      messagesIn: 302,
      messagesOut: 311,
      bytesIn: 44_120,
      bytesOut: 47_360,
      closeStatus: 1000
    }
  ],
  subscriptions: [
    {
      id: 'sub-1',
      endpointId: 'stomp-ws',
      sessionId: 'a41f0c',
      destination: '/topic/chat',
      subscribedAt: nowMillis - 8 * 60 * 1000 + 400
    },
    {
      id: 'sub-2',
      endpointId: 'stomp-ws',
      sessionId: 'a41f0c',
      destination: '/user/queue/notifications',
      subscribedAt: nowMillis - 8 * 60 * 1000 + 900
    },
    {
      id: 'sub-3',
      endpointId: 'stomp-ws',
      sessionId: 'b7d219',
      destination: '/topic/chat',
      subscribedAt: nowMillis - 4 * 60 * 1000 + 300
    },
    {
      id: 'sub-4',
      endpointId: 'stomp-ws',
      sessionId: 'b7d219',
      destination: '/topic/inventory',
      subscribedAt: nowMillis - 4 * 60 * 1000 + 700
    }
  ],
  activity: [
    {
      id: 9,
      timestamp: nowMillis - 3 * 1000,
      endpointId: 'stomp-ws',
      sessionId: 'a41f0c',
      direction: 'OUTBOUND',
      frameType: 'MESSAGE',
      destination: '/topic/chat',
      payloadBytes: 164,
      durationMillis: 1,
      success: true,
      errorCategory: null
    },
    {
      id: 8,
      timestamp: nowMillis - 3 * 1000 - 40,
      endpointId: 'stomp-ws',
      sessionId: 'a41f0c',
      direction: 'INBOUND',
      frameType: 'SEND',
      destination: '/app/chat',
      payloadBytes: 148,
      durationMillis: 2,
      success: true,
      errorCategory: null
    },
    {
      id: 7,
      timestamp: nowMillis - 9 * 1000,
      endpointId: 'stomp-ws',
      sessionId: 'b7d219',
      direction: 'OUTBOUND',
      frameType: 'MESSAGE',
      destination: '/topic/inventory',
      payloadBytes: 96,
      durationMillis: 1,
      success: true,
      errorCategory: null
    },
    {
      id: 6,
      timestamp: nowMillis - 21 * 1000,
      endpointId: 'raw-echo',
      sessionId: 'c93a4e',
      direction: 'INBOUND',
      frameType: 'TEXT',
      destination: null,
      payloadBytes: 80,
      durationMillis: 1,
      success: true,
      errorCategory: null
    },
    {
      id: 5,
      timestamp: nowMillis - 21 * 1000 - 60,
      endpointId: 'raw-echo',
      sessionId: 'c93a4e',
      direction: 'OUTBOUND',
      frameType: 'TEXT',
      destination: null,
      payloadBytes: 80,
      durationMillis: 1,
      success: true,
      errorCategory: null
    },
    {
      id: 4,
      timestamp: nowMillis - 34 * 1000,
      endpointId: 'stomp-ws',
      sessionId: 'b7d219',
      direction: 'INBOUND',
      frameType: 'SUBSCRIBE',
      destination: '/topic/inventory',
      payloadBytes: 0,
      durationMillis: 1,
      success: true,
      errorCategory: null
    },
    {
      id: 3,
      timestamp: nowMillis - 52 * 1000,
      endpointId: 'stomp-ws',
      sessionId: 'a41f0c',
      direction: 'INBOUND',
      frameType: 'SEND',
      destination: '/app/chat',
      payloadBytes: 132,
      durationMillis: 3,
      success: false,
      errorCategory: 'MessageDeliveryException'
    },
    {
      id: 2,
      timestamp: nowMillis - 61 * 1000,
      endpointId: 'stomp-ws',
      sessionId: 'a41f0c',
      direction: 'INBOUND',
      frameType: 'SUBSCRIBE',
      destination: '/user/queue/notifications',
      payloadBytes: 0,
      durationMillis: 1,
      success: true,
      errorCategory: null
    },
    {
      id: 1,
      timestamp: nowMillis - 74 * 1000,
      endpointId: 'stomp-ws',
      sessionId: 'a41f0c',
      direction: 'INBOUND',
      frameType: 'CONNECT',
      destination: null,
      payloadBytes: 0,
      durationMillis: 4,
      success: true,
      errorCategory: null
    }
  ],
  stats: {
    endpoints: 2,
    openSessions: 3,
    closedSessions: 1,
    subscriptions: 4,
    inboundFrames: 535,
    outboundFrames: 551,
    inboundBytes: 76_450,
    outboundBytes: 84_480,
    failedFrames: 1,
    capturedActivity: 1086,
    evictedActivity: 586
  },
  warnings: []
}

// These deterministic screenshot reports each include assessed applicable checks.
for (const report of [
  architecture,
  memoryAdvisor,
  restApi,
  spring,
  databaseAdvisor,
  hibernate,
  security,
  pentesting,
  dependencies,
  quarkusAdvisor,
  quarkusSecurity
]) {
  report.evidence = {
    usable: true,
    coverageComplete: report.scan.status === 'SCANNED',
    limitations: []
  }
}

// The PostgreSQL panel is a runtime view of PostgreSQL's own statistics views, so its mock mirrors what
// the engine produces for a single datasource: a live pg_stat_activity session snapshot plus the
// cumulative statistics sections, each reported with its row count and read status, and no findings.
const postgresql = {
  localOnly: true,
  disclaimer:
    "Read-only reads of PostgreSQL's own pg_stat_* and pg_catalog views, bounded by row count and a wall-clock budget. The session list is a live snapshot; every other number is cumulative since the last statistics reset and covers every client of the database, not only this application.",
  status: 'READ',
  message: null,
  readAt: nowMillis - 9 * 1000,
  databasesRead: 1,
  truncated: false,
  limitations: [],
  databases: [
    {
      name: 'dataSource',
      databaseName: 'bootui_sample',
      serverVersion: 'PostgreSQL 18.0',
      serverMajorVersion: 18,
      role: 'bootui_reader',
      monitoringRole: true,
      status: 'READ',
      message: null,
      truncated: false,
      vitalSigns: {
        databaseName: 'bootui_sample',
        cacheHitRatio: 0.9941,
        rollbackRatio: 0.0038,
        transactionsCommitted: 4128366,
        transactionsRolledBack: 15742,
        connections: 23,
        maxConnections: 100,
        connectionUsageRatio: 0.23,
        activeSessions: 6,
        idleInTransactionSessions: 2,
        longestTransactionSeconds: 412.6,
        blockedSessions: 1,
        transactionIdAge: 21648213,
        wraparoundLimit: 200000000,
        wraparoundUsageRatio: 0.1082,
        databaseSizeBytes: 1824361676,
        deadlocks: 0,
        temporaryFiles: 0,
        temporaryBytes: 0
      },
      sections: [
        {
          id: 'vital-signs',
          title: 'Vital signs',
          status: 'AVAILABLE',
          reason: null,
          hint: null,
          rowCount: 1,
          truncated: false
        },
        {
          id: 'sessions',
          title: 'Sessions',
          status: 'AVAILABLE',
          reason: null,
          hint: null,
          rowCount: 4,
          truncated: false
        },
        {
          id: 'statements',
          title: 'Statement ranking',
          status: 'AVAILABLE',
          reason: null,
          hint: null,
          rowCount: 4,
          truncated: false
        },
        {
          id: 'indexes',
          title: 'Index usage',
          status: 'AVAILABLE',
          reason: null,
          hint: null,
          rowCount: 3,
          truncated: false
        },
        {
          id: 'tables',
          title: 'Largest relations',
          status: 'AVAILABLE',
          reason: null,
          hint: null,
          rowCount: 3,
          truncated: false
        },
        {
          id: 'vacuum',
          title: 'Autovacuum health',
          status: 'AVAILABLE',
          reason: null,
          hint: null,
          rowCount: 3,
          truncated: false
        },
        {
          id: 'replication',
          title: 'Replication, checkpoints and WAL',
          status: 'AVAILABLE',
          reason: null,
          hint: null,
          rowCount: 1,
          truncated: false
        },
        {
          id: 'settings',
          title: 'Notable settings',
          status: 'AVAILABLE',
          reason: null,
          hint: null,
          rowCount: 4,
          truncated: false
        }
      ],
      sessions: [
        {
          pid: 48219,
          user: 'bootui_sample',
          applicationName: 'bootui-sample-app',
          clientAddress: '127.0.0.1',
          state: 'active',
          waitEventType: null,
          waitEvent: null,
          blockedBy: null,
          stateSeconds: 0.4,
          transactionSeconds: 0.4,
          querySeconds: 0.4,
          query: 'select o.id, o.total from orders o where o.customer_id = $1 order by o.created_at desc'
        },
        {
          pid: 48224,
          user: 'bootui_sample',
          applicationName: 'bootui-sample-app',
          clientAddress: '127.0.0.1',
          state: 'active',
          waitEventType: 'Lock',
          waitEvent: 'transactionid',
          blockedBy: '48231',
          stateSeconds: 12.7,
          transactionSeconds: 13.1,
          querySeconds: 12.7,
          query: 'update orders set status = $1 where id = $2'
        },
        {
          pid: 48231,
          user: 'bootui_sample',
          applicationName: 'bootui-sample-app',
          clientAddress: '127.0.0.1',
          state: 'idle in transaction',
          waitEventType: 'Client',
          waitEvent: 'ClientRead',
          blockedBy: null,
          stateSeconds: 412.6,
          transactionSeconds: 412.9,
          querySeconds: 412.6,
          query: 'select * from orders where id = $1 for update'
        },
        {
          pid: 48240,
          user: 'bootui_reader',
          applicationName: 'BootUI',
          clientAddress: '127.0.0.1',
          state: 'active',
          waitEventType: null,
          waitEvent: null,
          blockedBy: null,
          stateSeconds: 0.02,
          transactionSeconds: 0.03,
          querySeconds: 0.02,
          query: 'select a.pid, a.usename, a.state from pg_stat_activity a'
        }
      ],
      statements: [
        {
          queryId: '-4512837465019283746',
          query: 'select o.id, o.total from orders o where o.customer_id = $1 order by o.created_at desc',
          calls: 184213,
          totalTimeMs: 412783.4,
          meanTimeMs: 2.24,
          maxTimeMs: 318.7,
          rows: 1842130,
          cacheHitRatio: 0.9987
        },
        {
          queryId: '8812736451029384756',
          query: 'update orders set status = $1 where id = $2',
          calls: 42871,
          totalTimeMs: 98214.7,
          meanTimeMs: 2.29,
          maxTimeMs: 1284.3,
          rows: 42871,
          cacheHitRatio: 0.9992
        },
        {
          queryId: '-1029384756102938475',
          query: 'select c.id, c.email from customers c where lower(c.email) = $1',
          calls: 91240,
          totalTimeMs: 74128.9,
          meanTimeMs: 0.81,
          maxTimeMs: 42.1,
          rows: 91240,
          cacheHitRatio: 0.9964
        },
        {
          queryId: '5647382910564738291',
          query: 'insert into audit_events (id, payload, created_at) values ($1, $2, $3)',
          calls: 218400,
          totalTimeMs: 61284.2,
          meanTimeMs: 0.28,
          maxTimeMs: 18.4,
          rows: 218400,
          cacheHitRatio: 0.9999
        }
      ],
      indexes: [
        {
          schema: 'public',
          table: 'orders',
          index: 'orders_pkey',
          scans: 1284712,
          tuplesRead: 1284712,
          sizeBytes: 41943040,
          unique: true,
          primaryKey: true,
          constraintBacked: true
        },
        {
          schema: 'public',
          table: 'orders',
          index: 'orders_customer_created_idx',
          scans: 184213,
          tuplesRead: 1842130,
          sizeBytes: 62914560,
          unique: false,
          primaryKey: false,
          constraintBacked: false
        },
        {
          schema: 'public',
          table: 'audit_events',
          index: 'audit_events_payload_gin_idx',
          scans: 0,
          tuplesRead: 0,
          sizeBytes: 402653184,
          unique: false,
          primaryKey: false,
          constraintBacked: false
        }
      ],
      tables: [
        {
          schema: 'public',
          table: 'audit_events',
          totalSizeBytes: 1073741824,
          tableSizeBytes: 671088640,
          indexSizeBytes: 402653184,
          liveTuples: 21840000,
          deadTuples: 412800,
          sequentialScans: 18,
          sequentialTuplesRead: 392000000,
          indexScans: 4210,
          sequentialScanRatio: 0.0043
        },
        {
          schema: 'public',
          table: 'orders',
          totalSizeBytes: 524288000,
          tableSizeBytes: 419430400,
          indexSizeBytes: 104857600,
          liveTuples: 4128366,
          deadTuples: 18420,
          sequentialScans: 4,
          sequentialTuplesRead: 16513464,
          indexScans: 1468925,
          sequentialScanRatio: 0.0000027
        },
        {
          schema: 'public',
          table: 'customers',
          totalSizeBytes: 94371840,
          tableSizeBytes: 67108864,
          indexSizeBytes: 27262976,
          liveTuples: 412836,
          deadTuples: 1284,
          sequentialScans: 91,
          sequentialTuplesRead: 37568076,
          indexScans: 91240,
          sequentialScanRatio: 0.000997
        }
      ],
      vacuum: [
        {
          schema: 'public',
          table: 'audit_events',
          liveTuples: 21840000,
          deadTuples: 412800,
          deadTupleRatio: 0.0189,
          vacuumThreshold: 4368050,
          vacuumDue: false,
          autovacuumEnabled: true,
          lastVacuum: null,
          lastAutoVacuum: nowMillis - 42 * 60 * 1000,
          lastAnalyze: null,
          lastAutoAnalyze: nowMillis - 42 * 60 * 1000
        },
        {
          schema: 'public',
          table: 'orders',
          liveTuples: 4128366,
          deadTuples: 18420,
          deadTupleRatio: 0.0045,
          vacuumThreshold: 825723,
          vacuumDue: false,
          autovacuumEnabled: true,
          lastVacuum: nowMillis - 6 * 60 * 60 * 1000,
          lastAutoVacuum: nowMillis - 18 * 60 * 1000,
          lastAnalyze: null,
          lastAutoAnalyze: nowMillis - 18 * 60 * 1000
        },
        {
          schema: 'public',
          table: 'customers',
          liveTuples: 412836,
          deadTuples: 1284,
          deadTupleRatio: 0.0031,
          vacuumThreshold: 82617,
          vacuumDue: false,
          autovacuumEnabled: true,
          lastVacuum: null,
          lastAutoVacuum: nowMillis - 3 * 60 * 60 * 1000,
          lastAnalyze: null,
          lastAutoAnalyze: nowMillis - 3 * 60 * 60 * 1000
        }
      ],
      replication: {
        inRecovery: false,
        replicas: [
          {
            applicationName: 'bootui_sample_standby',
            clientAddress: '127.0.0.1',
            state: 'streaming',
            syncState: 'async',
            sentLagBytes: 0,
            flushLagBytes: 16384,
            replayLagBytes: 32768
          }
        ],
        checkpointsTimed: 4128,
        checkpointsRequested: 12,
        checkpointWriteSeconds: 184.7,
        replicationSlots: 1,
        inactiveReplicationSlots: 0,
        walLevel: 'replica'
      },
      settings: [
        {
          name: 'shared_buffers',
          value: '2048',
          unit: 'MB',
          source: 'configuration file',
          note: 'Shared buffer cache size'
        },
        {name: 'work_mem', value: '4', unit: 'MB', source: 'default', note: 'Per-sort and per-hash memory'},
        {
          name: 'max_connections',
          value: '100',
          unit: null,
          source: 'configuration file',
          note: 'Cluster-wide connection ceiling'
        },
        {
          name: 'autovacuum_vacuum_scale_factor',
          value: '0.2',
          unit: null,
          source: 'default',
          note: 'Share of a relation that must be dead before autovacuum runs'
        }
      ],
      changes: [
        {metric: 'Cache hit ratio', previous: '99.2%', current: '99.4%', direction: 'UP'},
        {metric: 'Rollback ratio', previous: '0.3%', current: '0.4%', direction: 'UP'},
        {metric: 'Connections', previous: '19', current: '23', direction: 'UP'},
        {metric: 'Database size', previous: '1.6 GB', current: '1.7 GB', direction: 'UP'}
      ]
    }
  ],
  diagnostics: [
    {
      source: 'dataSource',
      level: 'INFO',
      message: 'Session pinned with statement_timeout=5s, lock_timeout=2s, transaction read only.'
    }
  ]
}

const screenshots = [
  [
    'home',
    'Home',
    'bootui-home.webp',
    async (page) => {
      for (const guide of [
        'Understand this application',
        'Follow its behavior',
        'Tune its performance',
        'Test its security',
        'Review its code',
        'Improve its build',
        'Let your agent help'
      ]) {
        await page.getByRole('button', {name: new RegExp(guide)}).waitFor()
      }
    }
  ],
  [
    'scorecard',
    'Scorecard',
    'bootui-overview.webp',
    async (page) => {
      await page.getByRole('button', {name: /Re-run all scanners/}).click()
      await page.getByText('9 of 9 advisors assessed').waitFor()
      await page.getByRole('img', {name: /Overall score: \d+ out of 100 — Average of 9 scores/}).waitFor()
      await page.locator('.overall-gauge').waitFor()
      await page.getByText('Where the points went', {exact: true}).waitFor()
      await page.locator('.overall-deductions > li').first().waitFor()
    }
  ],
  ['health', 'Health', 'bootui-health.webp', waitForText('Component tree')],
  [
    'http-sessions',
    'HTTP Sessions',
    'bootui-http-sessions.webp',
    async (page) => {
      await page.getByText('session-a1b2...').waitFor()
      await page
        .getByRole('button', {name: /Details/})
        .first()
        .click()
      await page.getByText('SPRING_SECURITY_CONTEXT').waitFor()
    }
  ],
  [
    'metrics',
    'Metrics',
    'bootui-metrics.webp',
    async (page) => {
      await page.getByText('jvm.memory.used').first().waitFor()
      await page.waitForTimeout(2300)
    }
  ],
  ['live-memory', 'Live Memory', 'bootui-live-memory.webp', waitForText('Memory Pools')],
  [
    'jvm-tuning',
    'JVM Tuning',
    'bootui-jvm-tuning.webp',
    async (page) => {
      await page.getByText('Passive workload & GC observations').waitFor()
      for (const tab of ['Observe', /^Startup/, 'Budget', 'GC & target', 'Bare metal', 'Kubernetes', 'Compare']) {
        await expect(page.getByRole('tab', {name: tab, exact: typeof tab === 'string'})).toBeVisible()
      }
    }
  ],
  [
    'heap-dump',
    'Heap Dump',
    'bootui-heap-dump.webp',
    async (page) => {
      await page.getByText('Live classes by shallow size').waitFor()
      await page.getByText('java.lang.String').first().waitFor()
    }
  ],
  [
    'threads',
    'Threads',
    'bootui-threads.webp',
    async (page) => {
      await expect(page.getByRole('button', {name: 'Observe threads', exact: true})).toBeEnabled()
      await expect(page.getByRole('button', {name: 'Capture snapshot', exact: true})).toBeEnabled()
      await expect(page.getByLabel('Thread source', {exact: true})).toHaveValue('')
      for (const name of ['Threads', 'Contention', 'Observe & compare']) {
        await expect(page.getByRole('tab', {name, exact: true})).toBeVisible()
      }
      await expect(page.getByRole('switch', {name: 'Show BootUI threads', exact: true})).not.toBeChecked()
      await expect(page.locator('main').getByText('http-nio-8080-exec-1', {exact: true})).toBeVisible()
      await expect(page.getByRole('alert')).toHaveCount(0)
    }
  ],
  ['startup', 'Startup Timeline', 'bootui-startup-timeline.webp', waitForText('spring.context.refresh')],
  ['graalvm', 'GraalVM', 'bootui-graalvm.webp', waitForText('Reflective API usage may need reflection metadata')],
  ['crac', 'CRaC', 'bootui-crac.webp', waitForText('Open resources held in fields must be released at checkpoint')],
  ['config', 'Configuration', 'bootui-configuration.webp', waitForText('sample.greeting')],
  ['profile-diff', 'Profile Diff', 'bootui-profile-diff.webp', waitForText('classpath:/application-dev.properties')],
  ['loggers', 'Loggers', 'bootui-loggers.webp', waitForText('io.github.jdubois.bootui')],
  [
    'beans',
    'Beans',
    'bootui-beans.webp',
    async (page) => {
      await page.locator('svg.bean-graph-svg').waitFor()
      const focusInput = page.getByPlaceholder('Search for a bean to focus…')
      await focusInput.fill('sampleController')
      await focusInput.press('Enter')
      await page.locator('[aria-label*="sampleController"][aria-pressed="true"]').waitFor()
      await page.locator('.bean-graph-svg .bg-node').nth(7).waitFor()
      await page.getByRole('button', {name: 'Zoom out'}).click()
      await page.getByRole('heading', {name: 'Why this bean exists'}).waitFor()
    }
  ],
  ['conditions', 'Conditions', 'bootui-conditions.webp', waitForText('BootUiAutoConfiguration')],
  ['mappings', 'Mappings', 'bootui-mappings.webp', waitForText('/api/sample/products')],
  [
    'database-connection-pools',
    'Connection Pools',
    'bootui-database-connection-pools.webp',
    async (page) => {
      await page.getByText('HikariPool-1').first().waitFor()
      await page.locator('.pool-sizing-card').waitFor()
      for (let i = 0; i < 3; i += 1) {
        await page.getByRole('button', {name: 'Refresh panel', exact: true}).click()
        await page.waitForTimeout(150)
      }
      await page.locator('.chart-empty').waitFor({state: 'hidden'})
    }
  ],
  [
    'transactions',
    'Transactions',
    'bootui-transactions.webp',
    async (page) => {
      await page.getByText('SampleTransactionScenarios.slowCommit').waitFor()
      await page.getByText('SampleCatalog.updateInventory').waitFor()
      await page.getByText('ROLLED_BACK').waitFor()
    }
  ],
  [
    'sql-trace',
    'SQL Trace',
    'bootui-sql-trace.webp',
    async (page) => {
      await page.getByText('Statement rankings').waitFor()
      await page.getByText('Database time by request route').waitFor()
      await page.getByText('/api/sample/orders/{id}').waitFor()
      await page.getByText('possible N+1').first().waitFor()
      await page.getByText('at io.github.jdubois.bootui.sample.OrderService.enrichOrderItems').waitFor()
      await page.getByText('at io.github.jdubois.bootui.sample.ProductController.list').waitFor()
    }
  ],
  [
    'hibernate-statistics',
    'Hibernate Statistics',
    'bootui-hibernate-statistics.webp',
    async (page) => {
      await page.getByText('Session lifecycle').waitFor()
      await page.getByText('Second-level cache', {exact: true}).waitFor()
      await page.getByText('io.github.jdubois.bootui.sample.domain.Product').waitFor()
    }
  ],
  [
    'data',
    'Spring Data',
    'bootui-data.webp',
    async (page) => {
      await page.getByText('ProductRepository').waitFor()
      await page.getByRole('button', {name: /ProductRepository/}).click()
      await page.getByText('findByActiveTrueOrderByNameAsc').waitFor()
    }
  ],
  [
    'database-advisor',
    'Database',
    'bootui-database-advisor.webp',
    async (page) => {
      await page.getByText('Tables without a primary key').waitFor()
      await page.getByText('Foreign-key access-path review').waitFor()
    }
  ],
  [
    'postgresql',
    'PostgreSQL',
    'bootui-postgresql.webp',
    async (page) => {
      await page.getByText('idle in transaction').first().waitFor()
      // Sections are tabs, so the index rows only exist once their tab is the selected one.
      await page.getByRole('tab', {name: /^Index usage/}).click()
      await page.getByText('orders_customer_created_idx').waitFor()
    }
  ],
  ['hibernate', 'Hibernate', 'bootui-hibernate.webp', waitForText('Eager collection fetching should stay bounded')],
  [
    'mysql',
    'MySQL',
    'bootui-mysql.webp',
    async (page) => {
      await page.getByRole('tab', {name: /^Statements/}).click()
      await page.getByRole('heading', {name: 'Vital signs', exact: true}).waitFor()
      await page
        .getByRole('cell', {name: 'SELECT `status` , COUNT ( * ) FROM `orders` GROUP BY `status`', exact: true})
        .waitFor()
    }
  ],
  [
    'oracle',
    'Oracle',
    'bootui-oracle.webp',
    async (page) => {
      await page.getByRole('tab', {name: /^Statements/}).click()
      await page.getByRole('heading', {name: 'Vital signs', exact: true}).waitFor()
      await page.getByRole('cell', {name: '7f3q9k1n5b2vx', exact: true}).waitFor()
    }
  ],
  ['flyway', 'Flyway', 'bootui-flyway.webp', waitForText('V3__add_catalog_tags.sql')],
  ['liquibase', 'Liquibase', 'bootui-liquibase.webp', waitForText('003-add-location')],
  ['spring-security', 'Spring Security', 'bootui-spring-security.webp', waitForText('/api/sample/hello')],
  ['security-logs', 'Security Logs', 'bootui-security-logs.webp', waitForText('AUTHENTICATION_SUCCESS')],
  ['security', 'Security', 'bootui-security.webp', waitForText('SEC-ACT-002')],
  [
    'pentesting',
    'Pentesting',
    'bootui-pentesting.webp',
    async (page) => {
      await page.getByText(/application route\(s\) mapped/).waitFor()
      await page.getByRole('button', {name: 'Run all checks'}).waitFor()
      for (const tab of [/^Attack Surface/, /^Authorization Matrix/, /^Verified Proofs/, 'How Probes Work']) {
        await expect(page.getByRole('tab', {name: tab, exact: typeof tab === 'string'})).toBeVisible()
      }
    }
  ],
  [
    'dependencies',
    'Dependencies',
    'bootui-vulnerabilities.webp',
    async (page) => {
      await page.getByText('GHSA-example-001').waitFor()
      await page.locator('#vulnerableOnly').check()
      await page.getByText('Dismissed').waitFor()
    }
  ],
  [
    'dependencies',
    'Dependencies',
    'bootui-vulnerabilities-triage.webp',
    async (page) => {
      await page.getByRole('button', {name: /Triage GHSA-example-002/}).click()
      const form = page.getByRole('form', {name: /Triage GHSA-example-002/})
      await form.getByLabel('Decision').selectOption('NOT_AFFECTED')
      await form.getByLabel('VEX justification').selectOption('requires_configuration')
    }
  ],
  ['scheduled', 'Scheduled Tasks', 'bootui-scheduled-tasks.webp', waitForText('EchoScheduler.echo')],
  [
    'rest-client-trace',
    'REST Client',
    'bootui-rest-client-trace.webp',
    async (page) => {
      await page.getByText('inventory.internal').first().waitFor()
      await page.getByText('Most frequent calls').waitFor()
      await page.locator('.rest-row').first().click()
      await page.getByText('Call site').waitFor()
    }
  ],
  [
    'fault-tolerance',
    'Fault Tolerance',
    'bootui-fault-tolerance.webp',
    async (page) => {
      await page.getByText('inventory-service').first().waitFor()
      await page.getByText('Recent events').waitFor()
      await page.getByText('SHORT_CIRCUITED').first().waitFor()
    }
  ],
  [
    'websockets',
    'WebSockets',
    'bootui-websockets.webp',
    async (page) => {
      await page.getByText('Broker routing').waitFor()
      await page.getByText('/topic/chat').first().waitFor()
      await page.getByRole('tab', {name: /Endpoints/}).waitFor()
    }
  ],
  ['ai', 'AI Framework', 'bootui-ai.webp', waitForText('Token usage')],
  ['cache', 'Cache', 'bootui-cache.webp', waitForText('sample-products')],
  [
    'activity',
    'Live Activity',
    'bootui-activity.webp',
    async (page) => {
      await page.getByRole('heading', {name: 'Live flow'}).waitFor()
      const inboundNode = page.locator('.flow-svg .flow-node').filter({hasText: 'Local HTTP clients'})
      const applicationNode = page.locator('.flow-svg .flow-node--app')
      await inboundNode.waitFor()
      await page.locator('.flow-svg .flow-node-label').filter({hasText: 'inventory.internal'}).waitFor()
      const [inboundBox, applicationBox] = await Promise.all([inboundNode.boundingBox(), applicationNode.boundingBox()])
      if (!inboundBox || !applicationBox || inboundBox.x + inboundBox.width >= applicationBox.x) {
        throw new Error('Live flow screenshot requires the inbound HTTP lane to render left of the application')
      }
      await page.getByText('GET /api/sample/products').first().waitFor()
      await page.getByText('inventory.internal').first().waitFor()
      await page.getByText('Your order has shipped').first().waitFor()
      await page.getByText('EchoScheduler.echo').first().waitFor()
      await page.getByText('orders.created').first().waitFor()
      await page.getByText('Cache hit ratio').waitFor()
    }
  ],
  [
    'runtime-insights',
    'Runtime Insights',
    'bootui-runtime-insights.webp',
    async (page) => {
      await page.getByPlaceholder(/Search checks, routes/).fill('/api/secure/products')
      await page.getByRole('button', {name: /Route time breakdown.*observation/}).click()
      await page.locator('#insight-sentence', {hasText: '/api/secure/products'}).waitFor()
      await page.locator('.insight-evidence').getByText('Authentication').waitFor()
    }
  ],
  [
    'runtime-insights',
    'Runtime Insights',
    'bootui-run-comparison.webp',
    async (page) => {
      await page.getByRole('tab', {name: /^Changes/}).click()
      await page.getByRole('heading', {name: 'Compared with the previous run'}).waitFor()
      await page.locator('[data-testid="comparison-status"]').getByText('Compared', {exact: true}).waitFor()
      await page.getByRole('heading', {name: /^What the routes and executions did/}).waitFor()
    }
  ],
  [
    'activity',
    'Live Activity',
    'bootui-activity-profile.webp',
    async (page) => {
      await page.getByText('GET /api/sample/products').first().waitFor()
      await page
        .locator('tr', {hasText: 'GET /api/sample/products'})
        .first()
        .getByRole('button', {name: /Profile/})
        .click()
      await page.getByRole('dialog', {name: 'Request profile'}).waitFor()
      await expect(page.getByRole('button', {name: 'Wide', exact: true})).toBeVisible()
      await expect(page.getByRole('tablist', {name: 'Request profile sections'})).toBeVisible()
    }
  ],
  [
    'activity',
    'Live Activity',
    'bootui-activity-baseline.webp',
    async (page) => {
      await page
        .locator('tr', {hasText: 'GET /api/sample/products'})
        .first()
        .getByRole('button', {name: /Profile/})
        .click()
      const drawer = page.getByRole('dialog', {name: 'Request profile'})
      await drawer.getByRole('button', {name: 'Wide', exact: true}).click()
      await drawer.getByRole('tab', {name: 'Timeline & journal'}).click()
      const baseline = drawer.locator('.request-journal__baseline')
      await expect(baseline.getByText('Compared with baseline request', {exact: true})).toBeVisible()
      await baseline.scrollIntoViewIfNeeded()
      await expect(baseline.getByRole('combobox', {name: 'Compare with baseline request'})).toHaveValue('req-warm-04')
    }
  ],
  [
    'activity',
    'Live Activity',
    'bootui-activity-authorization.webp',
    async (page) => {
      await page
        .locator('tr', {hasText: 'GET /api/sample/products'})
        .first()
        .getByRole('button', {name: /Profile/})
        .click()
      const drawer = page.getByRole('dialog', {name: 'Request profile'})
      await drawer.getByRole('tab', {name: 'Timeline & journal'}).click()
      const decisions = drawer.locator('.request-journal__authorizations')
      await decisions.scrollIntoViewIfNeeded()
      await expect(decisions.getByRole('cell', {name: 'Granted', exact: true})).toBeVisible()
    }
  ],
  [
    'runtime-insights',
    'Runtime Insights',
    'bootui-runtime-insights-profile.webp',
    async (page) => {
      await page.getByRole('tab', {name: /JFR profile/}).click()
      await page.getByRole('tabpanel').first().waitFor()
    }
  ],
  [
    'runtime-insights',
    'Runtime Insights',
    'bootui-runtime-insights-coverage.webp',
    async (page) => {
      await page.getByRole('tab', {name: /Coverage & limits/}).click()
      await page.getByRole('heading', {name: 'How this run was linked'}).waitFor()
      await page.getByRole('heading', {name: 'Checks and their limits'}).waitFor()
    }
  ],
  ['traces', 'Traces', 'bootui-traces.webp', waitForText('/api/chat')],
  ['log-tail', 'Log Tail', 'bootui-log-tail.webp', waitForText('Started BootUI sample application')],
  [
    'exceptions',
    'Exceptions',
    'bootui-exceptions.webp',
    async (page) => {
      await page.getByText('IllegalStateException').first().waitFor()
      await page.getByText('Reopened ×2').first().waitFor()
      await page.getByRole('button', {name: 'Details'}).first().click()
      await page.getByText('Caused by: java.lang.NumberFormatException').waitFor()
    }
  ],
  [
    'exceptions',
    'Exceptions',
    'bootui-exceptions-binding.webp',
    async (page) => {
      await page
        .locator('tr', {hasText: 'MethodArgumentTypeMismatchException'})
        .getByRole('button', {name: 'Details'})
        .click()
      await page.getByText('Binding & validation diagnostics', {exact: true}).waitFor()
      await page.locator('.binding-diagnostics-section').scrollIntoViewIfNeeded()
      await page.evaluate(() => {
        window.__bootuiKeepWorkspaceScroll = true
      })
      await expect(page.getByRole('cell', {name: 'Integer', exact: true})).toBeVisible()
      await expect(page.locator('.stack-pane')).toContainText('AbstractNamedValueMethodArgumentResolver')
    }
  ],
  [
    'http-exchanges',
    'HTTP Exchanges',
    'bootui-http-exchanges.webp',
    async (page) => {
      const summary = httpRoutes.routes.find((route) => route.id === 'GET /api/sample/orders/{id}')
      expect(orderRouteExchanges).toHaveLength(summary.requests)
      expect(orderRouteExchanges.filter((exchange) => exchange.status < 300)).toHaveLength(summary.status2xx)
      expect(orderRouteExchanges.reduce((total, exchange) => total + exchange.durationMs, 0)).toBe(
        summary.totalDurationMs
      )
      await page.locator('.http-routes-table').getByText('/api/sample/orders/{id}').waitFor()
      await page.getByRole('button', {name: 'Show the retained exchanges of GET /api/sample/orders/{id}'}).click()
      const drawer = page.getByRole('dialog', {name: 'Route exchanges'})
      await expect(drawer.getByText('/api/sample/orders/1042', {exact: true})).toBeVisible()
      await expect(drawer.getByText('/api/sample/products?category=tools', {exact: true})).toHaveCount(0)
      await expect(drawer.getByRole('button', {name: 'Close route exchanges'})).toBeVisible()
    }
  ],
  [
    'http-probe',
    'HTTP Probe',
    'bootui-http-probe.webp',
    async (page) => {
      await page.getByPlaceholder('/api/sample/hello').fill('/api/sample/products')
      await page.getByRole('button', {name: 'Send'}).click()
      await page.getByText('200 OK').waitFor()
    }
  ],
  [
    'email',
    'Email',
    'bootui-email.webp',
    async (page) => {
      await page.getByText('Your order has shipped').waitFor()
      await page.getByRole('button', {name: 'View'}).first().click()
      await page.getByText('HTML preview').waitFor()
    }
  ],
  [
    'kafka',
    'Kafka',
    'bootui-kafka.webp',
    async (page) => {
      await page.getByText('orders.created').first().waitFor()
      await page.locator('.badge.text-bg-danger').waitFor()
    }
  ],
  [
    'rabbitmq',
    'RabbitMQ',
    'bootui-rabbitmq.webp',
    async (page) => {
      await page.getByText('orders.created').first().waitFor()
      await page.locator('.badge.text-bg-danger').waitFor()
      await page.getByRole('link', {name: /^RabbitMQ/}).scrollIntoViewIfNeeded()
    }
  ],
  [
    'jms',
    'JMS',
    'bootui-jms.webp',
    async (page) => {
      await page.locator('.jms-filter-input').waitFor()
      await page.getByText('orders.created').first().waitFor()
      await page.locator('.badge.text-bg-danger').waitFor()
    }
  ],
  [
    'architecture',
    'Architecture',
    'bootui-architecture.webp',
    async (page) => {
      const results = page.locator('.advisor-rule-results')
      await results.getByRole('button', {name: /Packages should be free of cycles/}).click()
      await results.evaluate((section) => section.closest('.card').scrollIntoView({block: 'start'}))
      await page.evaluate(() => (window.__bootuiKeepWorkspaceScroll = true))
    }
  ],
  ['rest-api', 'REST API', 'bootui-rest-api.webp', waitForText("Don't expose JPA entities in responses")],
  ['spring', 'Spring', 'bootui-spring.webp', waitForText('Review RestTemplate migration')],
  ['memory', 'Memory', 'bootui-memory.webp', waitForText('Old generation is near its maximum')],
  [
    'build-advisor',
    'Maven Build',
    'bootui-build-advisor.webp',
    async (page) => {
      await page.getByRole('region', {name: 'Performance tips'}).waitFor()
      await page.getByRole('button', {name: /BUILD-TEST-003.*Failsafe/}).waitFor()
    }
  ],
  [
    'build',
    'Maven Dashboard',
    'bootui-build.webp',
    async (page) => {
      await page.getByRole('button', {name: 'order-model 2 goals', exact: true}).click()
      await page.getByRole('rowgroup', {name: 'Goals for order-model'}).waitFor()
    }
  ],
  ['mcp-server', 'MCP Server', 'bootui-mcp-server.webp', waitForText('Client configuration')],
  [
    'cli',
    'Command Line',
    'bootui-cli.webp',
    async (page) => {
      await page.getByText('Commands available', {exact: false}).waitFor()
      for (const name of ['enable_agent_sensor', 'disable_agent_sensor', 'get_agent_status']) {
        await page.getByText(name, {exact: true}).waitFor()
      }
      const statusRow = page
        .locator('li.list-group-item')
        .filter({has: page.getByText('get_agent_status', {exact: true})})
      if ((await statusRow.innerText()).includes('--limit')) {
        throw new Error('The agent status command accepts query only, never limit.')
      }
    }
  ],
  [
    'tailscale-access',
    'Tailscale Access',
    'bootui-tailscale-access.webp',
    async (page) => {
      await page.getByRole('button', {name: 'Copy URL', exact: true}).waitFor()
    }
  ],
  [
    'tailscale-access',
    'Tailscale Access',
    'bootui-tailscale-application.webp',
    async (page) => {
      await page.route(
        '**/bootui/api/tailscale-access',
        (route) =>
          fulfillJson(route, {
            ...tailscaleAccess,
            applicationProtected: true,
            applicationOnlyUserCount: 1,
            applicationOnlyUserNames: ['sam']
          }),
        {times: 1}
      )
      await page.reload()
      await page.getByRole('button', {name: 'Copy app URL'}).waitFor()
    }
  ],
  ['devtools', 'Spring DevTools', 'bootui-devtools.webp', waitForText('Development property defaults')],
  ['dev-services', 'Dev Services', 'bootui-dev-services.webp', waitForText('postgres')]
]

// In Quarkus capture mode we only produce the two docs images that differ from Spring:
// the framework advisor (relabelled "Quarkus") and the Quarkus-native Security advisor.
const quarkusScreenshots = [
  [
    'spring',
    'Quarkus',
    'bootui-quarkus.webp',
    waitForText('Automatic schema changes in observed production configuration')
  ],
  ['security', 'Security', 'bootui-quarkus-security.webp', waitForText('QS-CORS-002')]
]

const workshopFixtures = isWorkshopPlatform
  ? createWorkshopFixtures({
      nowMillis,
      bootUiVersion,
      springBootVersion,
      panelManifest,
      cliManifest,
      pagedReport
    })
  : null
let currentWorkshopScenario = 'pre-agent'

const baseScreenshots = isWorkshopPlatform
  ? workshopFixtures.workshopScreenshots
  : isQuarkusPlatform
    ? quarkusScreenshots
    : screenshots

const screenshotFilter = (process.env.BOOTUI_SCREENSHOT_ONLY || '')
  .split(',')
  .map((value) => value.trim())
  .filter(Boolean)
const selectedScreenshots =
  screenshotFilter.length === 0
    ? baseScreenshots
    : baseScreenshots.filter(
        ([route, title, fileName]) =>
          screenshotFilter.includes(route) || screenshotFilter.includes(title) || screenshotFilter.includes(fileName)
      )

if (screenshotFilter.length > 0 && selectedScreenshots.length === 0) {
  throw new Error(`No screenshots matched BOOTUI_SCREENSHOT_ONLY=${process.env.BOOTUI_SCREENSHOT_ONLY}`)
}

let viteProcess
let browser

try {
  await fs.mkdir(imagesDir, {recursive: true})
  const serverMode = selectScreenshotServer({
    workshop: isWorkshopPlatform,
    frontendOverride: process.env.BOOTUI_SCREENSHOT_FRONTEND_DIR,
    baseUrlOverride: process.env.BOOTUI_SCREENSHOT_BASE_URL,
    serverReady: !process.env.BOOTUI_SCREENSHOT_BASE_URL && (await isServerReady(`${baseUrl}/bootui/`))
  })
  if (serverMode === 'external') {
    await waitForServer(`${baseUrl}/bootui/`)
  } else if (serverMode === 'reuse') {
    console.log(`Reusing existing dev server at ${baseUrl}/bootui/`)
  } else {
    viteProcess = startVite()
    await waitForServer(`${baseUrl}/bootui/`)
  }

  browser = await chromium.launch()
  const page = await browser.newPage({
    viewport,
    deviceScaleFactor: 1
  })

  await page.addInitScript(
    ({logLines}) => {
      const styleText = `
      *, *::before, *::after {
        animation-duration: 0s !important;
        animation-delay: 0s !important;
        caret-color: transparent !important;
        transition-duration: 0s !important;
        transition-delay: 0s !important;
      }
    `
      document.addEventListener('DOMContentLoaded', () => {
        const style = document.createElement('style')
        style.textContent = styleText
        document.head.appendChild(style)
      })

      class FakeEventSource {
        constructor() {
          this.listeners = new Map()
          this.readyState = 0
          setTimeout(() => {
            this.readyState = 1
            this.emit('open', {type: 'open'})
            logLines.forEach((line, index) => {
              setTimeout(() => this.emit('log', {type: 'log', data: JSON.stringify(line)}), 40 + index * 50)
            })
          }, 20)
        }

        addEventListener(type, listener) {
          const listeners = this.listeners.get(type) || []
          listeners.push(listener)
          this.listeners.set(type, listeners)
        }

        removeEventListener(type, listener) {
          const listeners = this.listeners.get(type) || []
          this.listeners.set(
            type,
            listeners.filter((candidate) => candidate !== listener)
          )
        }

        close() {
          this.readyState = 2
        }

        emit(type, event) {
          for (const listener of this.listeners.get(type) || []) {
            listener(event)
          }
          const handler = this[`on${type}`]
          if (handler) handler(event)
        }
      }

      window.EventSource = FakeEventSource
    },
    {logLines: sampleLogLines()}
  )

  await page.route('**/bootui/api/**', handleApiRoute)

  for (const [route, title, fileName, prepare, scenarioId] of selectedScreenshots) {
    await page.setViewportSize(
      fileName === 'bootui-vulnerabilities-triage.webp' ? {width: 3200, height: 1800} : viewport
    )
    if (isWorkshopPlatform && scenarioId) {
      currentWorkshopScenario = scenarioId
    }
    // Reset the app between captures, including consecutive views of one route, so drawers,
    // filters, and workshop manifests cannot leak from the previous screenshot.
    await page.goto('about:blank')
    await page.goto(`${baseUrl}/bootui/#/${route}`)
    await page.locator('main .page-panel h2').first().waitFor()
    await page.evaluate(() => {
      window.scrollTo(0, 0)
      document.querySelector('.bootui-workspace')?.scrollTo(0, 0)
      window.__bootuiKeepWorkspaceScroll = false
    })
    await prepare(page)
    await page.evaluate(() => {
      window.scrollTo(0, 0)
      if (!window.__bootuiKeepWorkspaceScroll) {
        document.querySelector('.bootui-workspace')?.scrollTo(0, 0)
      }
    })
    await showActiveMenuItem(page, title)
    await page.waitForTimeout(250)
    if (fileName === 'bootui-vulnerabilities-triage.webp') {
      const form = await page.locator('.triage-editor').boundingBox()
      if (!form || form.y < 0 || form.y + form.height > 1800) {
        throw new Error('The vulnerability triage editor must fit in the documentation screenshot.')
      }
    }
    if (isWorkshopPlatform) {
      const unresolved = (await page.locator('main').innerText()).match(
        /.{0,60}(?:\bundefined\b|\bNaN\b|mean\s+—\s*ms\b).{0,80}/
      )
      if (unresolved) {
        throw new Error(`Workshop screenshot ${fileName} contains an unresolved fixture value: ${unresolved[0]}`)
      }
    }
    if (route === 'mysql' || route === 'oracle') {
      const firstRow = await page.getByRole('tabpanel').locator('tbody tr').first().boundingBox()
      if (!firstRow || firstRow.y + firstRow.height > viewport.height) {
        throw new Error(`The ${route} screenshot must show retained statement evidence, not only its toolbar.`)
      }
    }
    const pngBuffer = await page.screenshot({
      fullPage: false,
      animations: 'disabled'
    })
    const image = sharp(pngBuffer)
    if (fileName === 'bootui-vulnerabilities-triage.webp') image.resize(viewport.width, viewport.height)
    const webpBuffer = await image.webp({quality: 80, effort: 6}).toBuffer()
    await fs.writeFile(path.join(imagesDir, fileName), webpBuffer)
    console.log(`Captured ${fileName}`)
  }
} finally {
  if (browser) await browser.close()
  if (viteProcess) {
    viteProcess.kill('SIGTERM')
  }
}

function startVite() {
  const viteBin = path.join(frontendDir, 'node_modules', 'vite', 'bin', 'vite.js')
  const child = spawn(process.execPath, [viteBin, '--host', '127.0.0.1', '--port', String(port), '--strictPort'], {
    cwd: frontendDir,
    stdio: ['ignore', 'pipe', 'pipe'],
    env: {...process.env, BROWSER: 'none'}
  })
  child.stdout.on('data', (data) => process.stdout.write(data))
  child.stderr.on('data', (data) => process.stderr.write(data))
  child.on('exit', (code) => {
    if (code !== null && code !== 0 && code !== 143) {
      console.error(`Vite exited with status ${code}`)
    }
  })
  return child
}

async function waitForServer(url) {
  const deadline = Date.now() + 60_000
  while (Date.now() < deadline) {
    if (await isServerReady(url)) return
    await new Promise((resolve) => setTimeout(resolve, 500))
  }
  throw new Error(`Timed out waiting for ${url}`)
}

async function isServerReady(url) {
  try {
    const response = await fetch(url)
    return response.ok
  } catch {
    return false
  }
}

async function handleApiRoute(route) {
  const request = route.request()
  const url = new URL(request.url())
  const endpoint = decodeURIComponent(url.pathname.replace(/^\/bootui\/api\/?/, ''))

  if (isWorkshopPlatform) {
    const workshopBody = workshopFixtures.resolveEndpoint(currentWorkshopScenario, endpoint, url)
    if (workshopBody !== undefined) {
      return fulfillJson(route, workshopBody)
    }
  }

  if (endpoint === 'overview') return fulfillJson(route, isQuarkusPlatform ? quarkusOverview : overview)
  if (/^activity\/request\/[^/]+\/journal$/.test(endpoint)) return fulfillJson(route, activityJournalProfile)
  if (endpoint === 'panels')
    return fulfillJson(route, {
      platform: isQuarkusPlatform ? 'quarkus' : 'spring-boot',
      panels
    })
  if (endpoint === 'startup') return fulfillJson(route, startup)
  if (endpoint === 'jvm-tuning/startup-check')
    return fulfillJson(route, {
      applicable: true,
      notApplicableReason: null,
      signals: {
        jdkFeatureVersion: 25,
        javaVendor: 'Eclipse Adoptium',
        launchKind: 'JAR',
        nestedJarClassLoader: true,
        aotCacheRequested: false,
        sharedArchiveMapped: true,
        bootUiAgentAttached: false,
        garbageCollectors: ['G1 Young Generation', 'G1 Old Generation'],
        availableProcessors: 8,
        maxHeapMb: 1024,
        jvmStartTime: 1730000000000,
        uptimeMs: 42000,
        lazyInitialization: false,
        jspEngine: false,
        tldSkipPatternsConfigured: false,
        startupDurationMs: 2840
      },
      findings: [
        {
          id: 'STARTUP-NESTED-JAR',
          severity: 'MEDIUM',
          title: 'Classes load from nested JARs',
          evidence: 'Application classes load through the Spring Boot nested-JAR class loader (launch form: JAR).',
          suggestion:
            'Run from an unpacked layout: extract the archive with java -Djarmode=tools -jar app.jar extract and start the application on a classpath of plain JAR files.',
          verification:
            'BootUI no longer reports the nested-JAR class loader; confirm that behaviour is unchanged and that the Beans panel reports the same bean count.'
        },
        {
          id: 'STARTUP-AOT-AVAILABLE',
          severity: 'INFO',
          title: 'A JDK AOT cache can shorten start-up',
          evidence: 'JDK 25 supports an AOT cache (JEP 483) and none is requested.',
          suggestion:
            'Record a training run, create the cache, and start with -XX:AOTCache to load and link classes ahead of time. It needs a classpath of plain JAR files, so apply STARTUP-NESTED-JAR first.',
          verification:
            'BootUI reports the cache as requested and the shared archive as mapped; compare the start-up duration with and without it.'
        }
      ]
    })
  if (endpoint.startsWith('jvm-tuning/advisor'))
    return fulfillJson(route, {
      status: 'AVAILABLE',
      unavailableReason: null,
      observedJavaFeatureVersion: 21,
      observedJvmVendor: 'Eclipse Adoptium',
      observedVmName: 'OpenJDK 64-Bit Server VM',
      observedAvailableProcessors: 8,
      targetJavaVersion: null,
      targetJvmVendor: null,
      targetCpuCores: null,
      targetMemoryBudgetMb: null,
      objective: null,
      latencySloMs: null,
      maskedJvmInputArguments: ['-Xms512m', '-Xmx1024m', '-XX:+UseG1GC'],
      memoryPlanning: {
        budgetFeasible: true,
        infeasibilityReason: null,
        targetBudgetBytes: 2048 * 1024 * 1024,
        modeledReservedBytes: 640 * 1024 * 1024,
        observedHeapUsedBytes: 184 * 1024 * 1024,
        observedHeapCommittedBytes: 512 * 1024 * 1024,
        observedHeapMaxBytes: 1024 * 1024 * 1024,
        observedMetaspaceUsedBytes: 62 * 1024 * 1024,
        observedMetaspaceCommittedBytes: 68 * 1024 * 1024,
        observedCodeCacheCommittedBytes: 42 * 1024 * 1024,
        observedDirectBufferUsedBytes: 12 * 1024 * 1024,
        cgroupLimitBytes: 2048 * 1024 * 1024,
        cgroupCurrentBytes: 792 * 1024 * 1024,
        recommendedMinHeapBytes: 320 * 1024 * 1024,
        recommendedMaxHeapBytes: 1280 * 1024 * 1024,
        heapRangeBasis:
          'Lower bound (320 MiB) applies 2.0x headroom to observed post-GC live set (160 MiB); upper bound leaves 640 MiB for non-heap regions, thread stacks, and container headroom.',
        initialMaxHeapNote:
          'Setting -Xms equal to -Xmx avoids resize pauses on G1/Parallel, whereas ZGC needs -Xms below -Xmx if you expect idle heap uncommit.',
        metaspaceCapNote:
          'A snapshot-derived MaxMetaspaceSize hard cap can trigger OutOfMemoryError: Metaspace if lazy routes or proxies load classes later.',
        kubernetesRequestsVsLimitsNote:
          'requests.memory governs Pod scheduling and QoS class; limits.memory enforces the Linux kernel cgroup OOM kill boundary.',
        accountingNotes: [],
        warnings: []
      },
      workloadEvidence: {
        journalEnabled: true,
        runId: 'run-2026-04',
        windowStartEpochMillis: nowMillis - 180000,
        windowEndEpochMillis: nowMillis,
        warmupMillis: 15000,
        steadyStateReached: true,
        windowQualificationNote: 'Steady-state window excludes the first 15 s after application readiness.',
        collectorFamily: 'G1',
        collectorBeanNames: ['G1 Young Generation', 'G1 Old Generation'],
        generationalCollector: true,
        organicStwGcCount: 8,
        organicStwGcTotalMillis: 112,
        organicStwGcMaxMillis: 24,
        organicStwGcP95Millis: 19,
        concurrentCycleCount: 2,
        concurrentCycleTotalMillis: 38,
        diagnosticGcExcludedCount: 0,
        unknownOriginGcCount: 0,
        allocationStallCount: 0,
        pauseQuantizationApplies: false,
        liveSetEstimateBytes: 160 * 1024 * 1024,
        liveSetBasis: 'Peak heap occupancy immediately after steady-state old-generation GC.',
        allocationRateBytesPerSec: 28 * 1024 * 1024,
        steadyStateRequestCount: 420,
        steadyStateErrorCount: 1,
        requestThroughputPerSec: 14.2,
        requestLatencyP50Micros: 4800,
        requestLatencyP95Micros: 18400,
        requestLatencyP99Micros: 41200,
        gcOverlappingRequestCount: 2,
        livePlatformThreads: 38,
        peakPlatformThreads: 44,
        cgroupCpuQuotaCores: 4,
        cgroupCpuPeriods: 1200,
        cgroupCpuThrottledPeriods: 6,
        cgroupCpuThrottledMillis: 18,
        cgroupMemoryOomEvents: 0,
        jfrSessionAvailable: false,
        jfrCpuSamples: null,
        jfrAllocatedBytes: null,
        jfrPinnedEvents: null,
        unavailableSignals: [],
        limitations: []
      },
      candidates: [],
      developmentAdvice: [],
      runComparison: null,
      guidance: []
    })
  if (endpoint.startsWith('live-memory') || endpoint.startsWith('jvm-tuning')) return fulfillJson(route, memory)
  if (endpoint === 'health') return fulfillJson(route, health)
  if (endpoint === 'http-sessions') return fulfillJson(route, httpSessions)
  if (endpoint.startsWith('http-sessions/') && endpoint.endsWith('/clear'))
    return fulfillJson(route, {status: 'success', message: 'Cleared HTTP session attributes.'})
  if (endpoint.startsWith('http-sessions/') && endpoint.endsWith('/invalidate'))
    return fulfillJson(route, {status: 'success', message: 'Destroyed HTTP session.'})
  if (endpoint === 'metrics') return fulfillJson(route, metrics)
  if (endpoint === 'metrics/detail')
    return fulfillJson(route, metricDetail(url.searchParams.get('name') || 'jvm.memory.used'))
  if (endpoint === 'conditions') return fulfillJson(route, conditions)
  if (endpoint === 'beans') return fulfillJson(route, beans)
  if (endpoint === 'mappings') return fulfillJson(route, mappings)
  if (endpoint === 'mappings/flat') return fulfillJson(route, pagedReport('mappings', flatMappings, url))
  if (endpoint === 'config') return fulfillJson(route, configuration)
  if (endpoint === 'profile-diff') return fulfillJson(route, profileDiff)
  if (endpoint === 'loggers') return fulfillJson(route, loggers)
  if (endpoint === 'threads') return fulfillJson(route, pagedReport('threads', threads.threads, url, threads))
  if (endpoint === 'threads/captures') return fulfillJson(route, threadCaptures)
  if (endpoint === 'threads/download') return fulfillJson(route, {status: 'OK'})
  if (endpoint === 'traces') return fulfillJson(route, traceReport)
  if (endpoint === `traces/${traceId}`) return fulfillJson(route, traceDetail)
  if (endpoint === 'exceptions') return fulfillJson(route, exceptions)
  if (endpoint === 'activity/service-map') return fulfillJson(route, activityServiceMap)
  if (endpoint === 'activity') return fulfillJson(route, activityReport)
  if (endpoint === 'runtime-insights') return fulfillJson(route, runtimeInsightsReport)
  if (endpoint.startsWith('runtime-insights/insights/route-latency-outliers'))
    return fulfillJson(route, runtimeOutlierInsightDetail)
  if (endpoint.startsWith('runtime-insights/insights/')) return fulfillJson(route, runtimeInsightDetail)
  if (endpoint === 'runtime-insights/comparison') return fulfillJson(route, runtimeRunComparison)
  if (endpoint === 'runtime-insights/resource-profile') return fulfillJson(route, runtimeResourceProfile)
  if (endpoint === `activity/request/${activityRequestId}`) return fulfillJson(route, activityProfile)
  if (endpoint.startsWith('exceptions/'))
    return fulfillJson(route, exceptionDetail(endpoint.slice('exceptions/'.length)))
  if (endpoint === 'ai/overview') return fulfillJson(route, aiOverview)
  if (endpoint === 'ai/tokens') return fulfillJson(route, aiTokens)
  if (endpoint === `ai/chats/${aiSpanId}`) return fulfillJson(route, aiDetail)
  if (endpoint === 'fault-tolerance') return fulfillJson(route, faultTolerance)
  if (endpoint === 'websockets') return fulfillJson(route, webSockets)
  if (endpoint === 'http-probe') return fulfillJson(route, probeResponse(postDataJson(request)))
  if (endpoint === 'devtools') return fulfillJson(route, devTools)
  if (endpoint === 'mcp-server' || endpoint === 'mcp-server/toggle') return fulfillJson(route, mcpServer)
  if (endpoint === 'tailscale-access') return fulfillJson(route, tailscaleAccess)
  if (endpoint === 'cli') return fulfillJson(route, cli)
  if (endpoint === 'dev-services') return fulfillJson(route, devServices)
  if (endpoint === 'dev-services/compose:redis/logs') {
    return fulfillJson(route, {
      id: 'compose:redis',
      logs: 'Redis ready to accept connections\nCache hit sample-products::active',
      truncated: false,
      maxBytes: 65536
    })
  }
  if (endpoint === 'scheduled') return fulfillJson(route, scheduled)
  if (endpoint === 'data/repositories') return fulfillJson(route, dataReport)
  if (endpoint.startsWith('data/repositories/')) return fulfillJson(route, dataDetail)
  if (endpoint === 'database-advisor' || endpoint === 'database-advisor/scan')
    return fulfillJson(route, databaseAdvisor)
  if (endpoint === 'postgresql' || endpoint === 'postgresql/read') return fulfillJson(route, postgresql)
  if (endpoint === 'mysql' || endpoint === 'mysql/read') return fulfillJson(route, mysqlReport())
  if (endpoint === 'oracle' || endpoint === 'oracle/read') return fulfillJson(route, oracleReport())
  if (endpoint === 'hibernate') return fulfillJson(route, hibernate)
  if (endpoint === 'hibernate/scan') return fulfillJson(route, hibernate)
  if (endpoint === 'hibernate-statistics' || endpoint === 'hibernate-statistics/enable')
    return fulfillJson(route, hibernateStatistics)
  if (endpoint === 'flyway/migrations') return fulfillJson(route, flyway)
  if (endpoint === 'flyway/migrate')
    return fulfillJson(route, {status: 'success', message: 'Applied 2 pending Flyway migration(s).'})
  if (endpoint === 'flyway/clean') return fulfillJson(route, {status: 'blocked', message: 'Flyway clean is disabled.'})
  if (endpoint === 'liquibase/changesets') return fulfillJson(route, liquibase)
  if (endpoint === 'liquibase/update')
    return fulfillJson(route, {status: 'success', message: 'Applied 2 pending Liquibase change set(s).'})
  if (endpoint === 'database-connection-pools/pools') return fulfillJson(route, databaseConnectionPoolsReport)
  if (endpoint === 'database-connection-pools/sizing') return fulfillJson(route, databaseConnectionPoolSizingReport)
  if (endpoint.startsWith('database-connection-pools/pools/') && endpoint.endsWith('/snapshot')) {
    const poolName = endpoint.slice('database-connection-pools/pools/'.length, -'/snapshot'.length)
    return fulfillJson(route, databaseConnectionPoolSnapshot(poolName))
  }
  if (endpoint === 'sql-trace/insights') return fulfillJson(route, sqlTraceInsights)
  if (endpoint === 'sql-trace' || endpoint === 'sql-trace/clear' || endpoint === 'sql-trace/recording')
    return fulfillJson(route, sqlTrace)
  if (endpoint === 'transactions' || endpoint === 'transactions/clear' || endpoint === 'transactions/recording')
    return fulfillJson(route, transactions)
  if (endpoint.startsWith('heap-dump')) return fulfillJson(route, heapDump)
  if (endpoint === 'cache') return fulfillJson(route, cache)
  if (endpoint === 'spring-security') return fulfillJson(route, springSecurity)
  if (endpoint === 'spring-security/endpoints') return fulfillJson(route, securityEndpoints)
  if (endpoint === 'spring-security/explain')
    return fulfillJson(route, {
      matched: true,
      bestEffort: false,
      chainIndex: 1,
      matcherDescription: 'any request',
      filters: springSecurity.chains[1].filters
    })
  if (endpoint === 'security-logs') return fulfillJson(route, securityLogs)
  if (endpoint === 'security') return fulfillJson(route, isQuarkusPlatform ? quarkusSecurity : security)
  if (endpoint === 'security/scan') return fulfillJson(route, security)
  if (endpoint === 'http-exchanges/routes') return fulfillJson(route, httpRoutes)
  if (endpoint === 'http-exchanges') {
    // The list shows the newest page of the same retained window the route rankings summarize.
    const selectedRoute = url.searchParams.get('route')
    const exchanges =
      selectedRoute === 'GET /api/sample/orders/{id}'
        ? orderRouteExchanges
        : selectedRoute
          ? httpExchanges.filter((exchange) => `${exchange.method} ${exchange.route}` === selectedRoute)
          : httpExchanges
    const report = pagedReport('exchanges', exchanges, url, {unavailableReason: null})
    return fulfillJson(route, {
      ...report,
      total: httpRoutes.window.summarizedExchanges,
      recorded: httpRoutes.window.retainedExchanges,
      hiddenSelf: httpRoutes.window.hiddenSelfExchanges,
      page: {
        ...report.page,
        total: httpRoutes.window.summarizedExchanges,
        matched: selectedRoute ? exchanges.length : httpRoutes.window.summarizedExchanges,
        hasMore: selectedRoute ? report.page.hasMore : true
      },
      retention: {
        applicationManaged: false,
        capacity: httpRoutes.window.bufferSize,
        reservedCapacity: 50,
        retained: httpRoutes.window.retainedExchanges,
        reserved: 6,
        evicted: httpRoutes.window.evicted,
        slowThresholdMillis: 1000
      }
    })
  }
  if (endpoint === 'email') return fulfillJson(route, email)
  if (endpoint === 'kafka') return fulfillJson(route, kafka)
  if (endpoint === 'rabbitmq') return fulfillJson(route, rabbit)
  if (endpoint === 'jms') return fulfillJson(route, jms)
  if (endpoint === 'rest-client-trace') return fulfillJson(route, restClientTrace)
  if (endpoint === 'rest-client-trace/clear') return fulfillJson(route, restClientTrace)
  if (endpoint === 'rest-client-trace/recording') return fulfillJson(route, restClientTrace)
  if (endpoint === 'vulnerabilities') return fulfillJson(route, dependencies)
  if (endpoint === 'vulnerabilities/scan') return fulfillJson(route, dependencies)
  if (endpoint === 'pentesting') return fulfillJson(route, pentesting)
  if (endpoint === 'pentesting/scan') return fulfillJson(route, pentesting)
  if (endpoint === 'pentesting/status') {
    return fulfillJson(route, {
      localOnly: true,
      mode: 'ARMED',
      safetyTier: 'READ_ONLY',
      activeEnabled: true,
      personaMintingEnabled: true,
      agentArmed: true,
      maxRps: 40,
      maxRequestsPerRun: 400,
      requestsUsed: 18,
      aborted: false,
      reason: 'Armed on literal 127.0.0.1 loopback.',
      activationSnippet: 'bootui.pentesting.active=ON',
      personasSnippet: '# .bootui/personas.properties',
      running: false,
      activePhase: null,
      activeRoute: null,
      routesCompleted: 2,
      routesTotal: 2,
      completedRoutes: ['GET:/api/orders/{id}', 'GET:/api/catalog/search']
    })
  }
  if (endpoint === 'pentesting/personas') {
    return fulfillJson(route, {
      localOnly: true,
      mode: 'ARMED',
      personaMintingEnabled: true,
      personasFile: '.bootui/personas.properties',
      personasFilePresent: false,
      personas: [
        {
          id: 'anonymous',
          source: 'BUILT_IN',
          roles: [],
          tenant: null,
          hasHeaders: false,
          hasCookies: false,
          hasTokenEnv: false
        },
        {
          id: 'test-user',
          source: 'MINTED',
          roles: ['USER'],
          tenant: 'tenant-a',
          hasHeaders: true,
          hasCookies: false,
          hasTokenEnv: false
        },
        {
          id: 'test-peer',
          source: 'MINTED',
          roles: ['USER'],
          tenant: 'tenant-b',
          hasHeaders: true,
          hasCookies: false,
          hasTokenEnv: false
        }
      ],
      limitations: []
    })
  }
  if (endpoint === 'pentesting/targets') {
    return fulfillJson(route, {
      localOnly: true,
      available: true,
      learning: false,
      captureAvailable: true,
      learnedTargets: 2,
      learnedRoutes: 1,
      maxTargetsPerRoute: 3,
      maxTotalTargets: 256,
      excludedWriteRoutes: 0,
      startedAt: null,
      routes: [
        {
          method: 'GET',
          routeTemplate: '/api/orders/{id}',
          samplePaths: ['/api/orders/1042', '/api/orders/1043'],
          lastObservedAt: nowMillis - 30_000
        }
      ],
      limitations: []
    })
  }
  if (endpoint === 'pentesting/surface') {
    return fulfillJson(route, {
      localOnly: true,
      mode: 'ARMED',
      safetyTier: 'READ_ONLY',
      totalRoutes: 2,
      publicRoutes: 1,
      restrictedRoutes: 1,
      unknownAuthRoutes: 0,
      unexercisedRoutes: 0,
      truncated: false,
      aiTools: [{signature: 'OrderTools#refundOrder', authenticated: false, sideEffects: 'DATABASE_WRITE'}],
      routes: [
        {
          method: 'GET',
          pattern: '/api/orders/{id}',
          handler: 'OrderController#getOrder',
          authentication: 'RESTRICTED',
          exercised: true,
          aiOrMcpSurface: false,
          tablesTouched: ['orders'],
          outboundHosts: []
        },
        {
          method: 'GET',
          pattern: '/api/catalog/search',
          handler: 'CatalogController#search',
          authentication: 'PUBLIC',
          exercised: true,
          aiOrMcpSurface: false,
          tablesTouched: ['products'],
          outboundHosts: ['pricing.internal']
        }
      ],
      limitations: []
    })
  }
  if (endpoint === 'pentesting/bola') {
    return fulfillJson(route, {
      localOnly: true,
      status: 'COMPLETED',
      confirmedViolations: 1,
      personas: [
        {id: 'anonymous', roles: []},
        {id: 'test-user', roles: ['USER']},
        {id: 'test-peer', roles: ['USER']}
      ],
      matrix: [],
      limitations: []
    })
  }
  if (endpoint === 'pentesting/findings') {
    return fulfillJson(route, {
      localOnly: true,
      status: 'COMPLETED',
      verifiedCount: 1,
      discardedUnproven: 1,
      routesProbed: 2,
      findings: [
        {
          id: 'PVF-BOLA-1',
          category: 'BOLA_IDOR',
          severity: 'HIGH',
          retestStatus: 'VERIFIED',
          cwe: 'CWE-639',
          title: 'Cross-tenant object access on /api/orders/{id}',
          method: 'GET',
          routePattern: '/api/orders/{id}',
          probePath: '/api/orders/1',
          handler: 'OrderController#getOrder',
          recommendation: 'Scope order lookups by authenticated tenant.',
          proofChain: []
        }
      ],
      limitations: []
    })
  }
  if (endpoint === 'architecture') return fulfillJson(route, architecture)
  if (endpoint === 'architecture/scan') return fulfillJson(route, architecture)
  if (endpoint === 'rest-api/error-contract') return fulfillJson(route, restApiErrorContract)
  if (endpoint === 'rest-api') return fulfillJson(route, restApi)
  if (endpoint === 'rest-api/scan') return fulfillJson(route, restApi)
  if (endpoint === 'spring') return fulfillJson(route, isQuarkusPlatform ? quarkusAdvisor : spring)
  if (endpoint === 'spring/scan') return fulfillJson(route, spring)
  if (endpoint === 'memory') return fulfillJson(route, memoryAdvisor)
  if (endpoint === 'build-advisor' || endpoint === 'build-advisor/scan') return fulfillJson(route, buildAdvisor)
  if (endpoint === 'build')
    return fulfillJson(route, {
      workspace: buildWorkspace,
      available: true,
      message: null,
      builds: [
        buildRun,
        {
          ...buildRun,
          id: 'previous',
          startedAt: nowMillis - 3600000,
          durationMs: 21200,
          parallelism: {
            ...buildRun.parallelism,
            averageModules: 22900 / 20100,
            utilizationPercent: (22900 / 40200) * 100,
            underfilledMs: 17300,
            underfilledPeriods: [
              {startMs: 800, durationMs: 3800},
              {startMs: 7400, durationMs: 13500}
            ]
          },
          modules: buildRun.modules.map((item) => (item.name === 'orders' ? {...item, durationMs: 11200} : item)),
          executions: buildRun.executions.map((item) =>
            item.module === 'orders' && item.goal === 'test' ? {...item, durationMs: 7700} : item
          )
        }
      ]
    })
  if (endpoint === 'memory/scan') return fulfillJson(route, memoryAdvisor)
  if (endpoint === 'graalvm') return fulfillJson(route, graalVm)
  if (endpoint === 'graalvm/scan') return fulfillJson(route, graalVm)
  if (endpoint === 'crac') return fulfillJson(route, crac)
  if (endpoint === 'crac/scan') return fulfillJson(route, crac)

  return fulfillJson(route, {error: `No screenshot fixture for ${endpoint}`}, 404)
}

function waitForText(text) {
  return (page) => page.locator('main').getByText(text).first().waitFor()
}

function serviceMapNode(overrides) {
  return {
    kind: 'DEPENDENCY',
    configured: false,
    observed: true,
    interactions: 1,
    failures: 0,
    distinctOperations: 1,
    lastSeen: nowMillis - 12_000,
    outcome: 'OBSERVED_OK',
    note: null,
    ...overrides
  }
}

function serviceMapEdge({
  id,
  fromId = 'app',
  toId,
  protocol,
  direction = 'OUTBOUND',
  interactions,
  failures = 0,
  outcome = 'OBSERVED_OK',
  operation
}) {
  return {
    id,
    fromId,
    toId,
    protocol,
    direction,
    interactions,
    failures,
    lastSeen: nowMillis - 12_000,
    outcome,
    recentInteractions: [
      {
        id: `${id}:latest`,
        timestamp: nowMillis - 12_000,
        operation,
        outcome: failures > 0 ? 'FAILED' : 'OK',
        durationMs: failures > 0 ? 680 : 24
      }
    ]
  }
}

function requiredMatch(source, pattern, label, sourcePath) {
  const value = source.match(pattern)?.[1]?.trim()
  return requiredValue(value, label, sourcePath)
}

function requiredValue(value, label, sourcePath) {
  if (typeof value !== 'string' || !value.trim()) {
    throw new Error(`Could not resolve ${label} from ${sourcePath}`)
  }
  return value.trim()
}

async function showActiveMenuItem(page, expectedTitle) {
  const activeMenuItem = page.locator('aside.bootui-sidebar .bootui-nav-link[aria-current="page"]')
  await activeMenuItem.scrollIntoViewIfNeeded()

  const actualTitle = (await activeMenuItem.locator('.bootui-nav-link__label').innerText()).trim()
  if (actualTitle !== expectedTitle) {
    throw new Error(`Expected active sidebar item "${expectedTitle}", found "${actualTitle}"`)
  }
}

function pagedReport(itemsKey, items, url, extra = {}) {
  const offset = Number(url.searchParams.get('offset') || 0)
  const limit = Number(url.searchParams.get('limit') || items.length)
  const returnedItems = items.slice(offset, offset + limit)
  return {
    ...extra,
    total: items.length,
    [itemsKey]: returnedItems,
    page: {
      total: items.length,
      matched: items.length,
      offset,
      limit,
      returned: returnedItems.length,
      hasMore: offset + returnedItems.length < items.length
    }
  }
}

function mapping(method, pattern, handler) {
  return {
    handler,
    predicate: `{${method} [${pattern}]}`,
    details: {
      requestMappingConditions: {
        patterns: [pattern],
        methods: [method],
        produces: [],
        consumes: []
      }
    }
  }
}

function span(trace, spanId, parentSpanId, name, kind, serviceName, offsetNanos, durationNanos) {
  return {
    traceId: trace,
    spanId,
    parentSpanId,
    name,
    kind,
    serviceName,
    scope: 'io.micrometer.tracing',
    startEpochNanos: nowNanos + offsetNanos,
    endEpochNanos: nowNanos + offsetNanos + durationNanos,
    durationNanos,
    statusCode: 'OK',
    statusMessage: null,
    attributes: [],
    events: []
  }
}

function aiChat(spanId, provider, model, inputTokens, outputTokens, durationNanos, finishReason) {
  return {
    traceId,
    spanId,
    startEpochNanos: nowNanos - Number.parseInt(spanId.slice(0, 2), 16) * 1_000_000_000,
    durationNanos,
    provider,
    requestModel: model,
    responseModel: model,
    inputTokens,
    outputTokens,
    totalTokens: inputTokens + outputTokens,
    finishReason,
    statusCode: 'OK',
    operation: 'chat',
    toolCallCount: spanId === aiSpanId ? 2 : 0,
    vectorOperationCount: spanId === aiSpanId ? 1 : 0
  }
}

function cacheEntry(managerName, name, puts, hits, misses) {
  const hitRatio = hits / (hits + misses)
  const statistics = {
    available: true,
    source: 'NATIVE',
    provider: 'Spring Data Redis',
    scope: 'CACHE',
    window: 'APPLICATION_LIFETIME',
    since: new Date(nowMillis - 23 * 60_000).toISOString(),
    unavailableReason: null,
    requests: hits + misses,
    hits,
    misses,
    hitRatio,
    missRatio: 1 - hitRatio,
    puts,
    evictions: null,
    removals: 1,
    loadSuccesses: null,
    loadFailures: null,
    size: null,
    ratioUnavailableReason: null
  }
  return {
    managerName,
    name,
    nativeType: 'org.springframework.data.redis.cache.DefaultRedisCacheWriter',
    size: null,
    opaque: false,
    opaqueReason: null,
    tiers: [
      {
        id: 'redis',
        name: 'Redis',
        level: 0,
        implementationType: 'org.springframework.data.redis.cache.RedisCache',
        locality: 'DISTRIBUTED',
        maximumSize: null,
        expiryPolicy: 'Time to live: 5 minutes',
        policyNote: null,
        statistics: {...statistics, scope: 'TIER'}
      }
    ],
    statistics,
    metrics: {
      available: true,
      hits,
      misses,
      hitRatio,
      puts,
      evictions: null,
      removals: 1
    }
  }
}

function dependency(packageName, version, highestSeverity, vulnerabilities, spdxId) {
  return {
    packageName,
    version,
    highestSeverity,
    vulnerabilityCount: vulnerabilities.length,
    vulnerabilities,
    license: {
      entries: spdxId ? [{value: spdxId, spdxId, category: 'PERMISSIVE', source: 'Maven POM'}] : [],
      incomplete: false
    }
  }
}

function vulnerability(id, severity, summary, aliases, fixedVersions, dismissed = false) {
  return {
    id,
    severity,
    summary,
    details: summary,
    aliases,
    fixedVersions,
    references: ['https://osv.dev/vulnerability/' + id],
    dismissed
  }
}

function architectureResult(
  id,
  name,
  category,
  severity,
  description,
  status,
  violationCount,
  sampleViolations,
  recommendation
) {
  return {
    id,
    name,
    category,
    severity,
    description,
    status,
    violationCount,
    sampleViolations,
    recommendation
  }
}

function restApiResult(
  id,
  name,
  category,
  severity,
  description,
  status,
  violationCount,
  sampleViolations,
  recommendation,
  learnMoreUrl
) {
  return {
    id,
    name,
    category,
    severity,
    description,
    status,
    violationCount,
    sampleViolations,
    recommendation,
    learnMoreUrl
  }
}

function hibernateResult(id, name, category, severity, description, violationCount, sampleViolations, recommendation) {
  return {
    id,
    name,
    category,
    severity,
    description,
    status: 'VIOLATION',
    violationCount,
    sampleViolations,
    recommendation,
    learnMoreUrl: 'https://docs.jboss.org/hibernate/orm/current/userguide/html_single/Hibernate_User_Guide.html'
  }
}

function securityResult(id, name, category, severity, description, violationCount, sampleViolations, recommendation) {
  return {
    id,
    name,
    category,
    severity,
    description,
    status: 'VIOLATION',
    violationCount,
    sampleViolations,
    recommendation,
    learnMoreUrl: 'https://docs.spring.io/spring-security/reference/index.html'
  }
}

function quarkusSecurityResult(
  id,
  name,
  category,
  severity,
  description,
  violationCount,
  sampleViolations,
  recommendation,
  learnMoreUrl = 'https://quarkus.io/guides/security-overview'
) {
  return {
    id,
    name,
    category,
    severity,
    description,
    status: 'VIOLATION',
    violationCount,
    sampleViolations,
    recommendation,
    learnMoreUrl
  }
}

function graalVmFinding(id, name, category, severity, description, occurrenceCount, sampleOccurrences, recommendation) {
  return {
    id,
    name,
    category,
    severity,
    description,
    status: 'REVIEW',
    occurrenceCount,
    sampleOccurrences,
    recommendation
  }
}

function cracFinding(id, name, category, severity, description, occurrenceCount, sampleOccurrences, recommendation) {
  return {
    id,
    name,
    category,
    severity,
    description,
    status: 'REVIEW',
    occurrenceCount,
    sampleOccurrences,
    recommendation,
    learnMoreUrl: 'https://docs.spring.io/spring-framework/reference/integration/checkpoint-restore.html'
  }
}

function sqlTraceEntry(
  id,
  secondsAgo,
  sql,
  category,
  durationMillis,
  success,
  affectedRows,
  connectionId,
  threadSuffix,
  errorMessage = null,
  callSite = null
) {
  return {
    id,
    timestamp: nowMillis - secondsAgo * 1000,
    sql,
    statementType: 'PREPARED',
    category,
    durationMicros: durationMillis * 1000,
    durationMillis,
    success,
    errorMessage,
    affectedRows,
    batchSize: 0,
    connectionId,
    thread: `http-nio-8080-exec-${threadSuffix}`,
    slow: durationMillis >= 100,
    parameters: [],
    callSite
  }
}

function httpSessionAttribute(name, type) {
  return {
    name,
    type,
    value: '******',
    masked: true,
    truncated: false
  }
}

function flywayMigration(version, description, type, state, script, executionTime) {
  return {
    version,
    description,
    type,
    script,
    state,
    installedBy: executionTime == null ? null : 'bootui',
    installedOn: executionTime == null ? null : new Date(nowMillis - Number(version) * 60_000).toISOString(),
    installedRank: executionTime == null ? null : Number(version),
    executionTime,
    checksum: executionTime == null ? null : 1000 + Number(version)
  }
}

function liquibaseChangeSet(id, author, changeLog, description, execType, orderExecuted) {
  return {
    id,
    author,
    changeLog,
    description,
    comments: null,
    execType,
    dateExecuted: orderExecuted == null ? null : new Date(nowMillis - orderExecuted * 90_000).toISOString(),
    orderExecuted,
    checksum: orderExecuted == null ? null : `9:${orderExecuted}abcdef`,
    tag: id === '002-seed-inventory' ? 'demo-baseline' : null,
    deploymentId: orderExecuted == null ? null : `deploy-${orderExecuted}`,
    contexts: [],
    labels: []
  }
}

function thread(id, name, state, daemon, cpuTimeMillis, stackTrace, virtual = false) {
  return {
    id,
    name,
    state,
    priority: 5,
    daemon,
    virtual,
    cpuTimeMillis,
    userTimeMillis: cpuTimeMillis == null ? null : Math.round(cpuTimeMillis * 0.8),
    deadlocked: false,
    lockName: null,
    lockOwnerId: null,
    lockOwnerName: null,
    stackTrace
  }
}

function securityEvent(principal, type, timestampMillis, data) {
  return {
    principal,
    type,
    timestamp: new Date(timestampMillis).toISOString(),
    data
  }
}

function httpExchange(
  id,
  method,
  path,
  query,
  status,
  durationMs,
  responseSizeBytes,
  exchangeTraceId,
  requestHeaders,
  route = path
) {
  return {
    id,
    timestamp: new Date(nowMillis - durationMs * 100).toISOString(),
    method,
    uri: query ? `http://localhost:8080${path}?${query}` : `http://localhost:8080${path}`,
    path,
    query,
    status,
    statusFamily: `${Math.floor(status / 100)}xx`,
    durationMs,
    responseSizeBytes,
    traceId: exchangeTraceId,
    remoteAddress: '127.0.0.1',
    principal: method === 'POST' ? 'alice' : null,
    sessionId: null,
    requestHeaders,
    responseHeaders: [
      {name: 'content-type', values: ['application/json'], masked: false},
      {name: 'x-content-type-options', values: ['nosniff'], masked: false}
    ],
    route,
    routeSource: 'FRAMEWORK_TEMPLATE'
  }
}

function sampleLogLines() {
  return [
    {
      timestamp: nowMillis - 12_000,
      level: 'INFO',
      logger: 'io.github.jdubois.bootui.sample.BootUiSampleApplication',
      message: 'Started BootUI sample application in 1.28 seconds'
    },
    {
      timestamp: nowMillis - 8_000,
      level: 'DEBUG',
      logger: 'io.github.jdubois.bootui.autoconfigure.web.SpringCacheController',
      message: 'Discovered 3 caches across 1 cache manager'
    },
    {
      timestamp: nowMillis - 4_000,
      level: 'INFO',
      logger: 'io.github.jdubois.bootui.sample.EchoScheduler',
      message: 'echo'
    },
    {
      timestamp: nowMillis - 2_000,
      level: 'WARN',
      logger: 'io.github.jdubois.bootui.sample.ChatController',
      message: 'Ollama latency above local threshold: 820 ms'
    }
  ]
}

function probeResponse(request) {
  return {
    status: 200,
    statusText: 'OK',
    headers: {
      'content-type': 'application/json',
      'x-bootui-probe': 'local'
    },
    body: JSON.stringify(
      {
        path: request.path || '/api/sample/products',
        products: [
          {id: 1, name: 'BootUI Starter', category: 'library'},
          {id: 2, name: 'Sample Console', category: 'demo'}
        ]
      },
      null,
      2
    ),
    durationMs: 18,
    error: null
  }
}

function postDataJson(request) {
  try {
    return request.postDataJSON() || {}
  } catch {
    return {}
  }
}

function fulfillJson(route, body, status = 200) {
  return route.fulfill({
    status,
    contentType: 'application/json',
    body: JSON.stringify(body)
  })
}
