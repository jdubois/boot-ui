import {describe, expect, it} from 'vitest'
import {
  appendOlderPage,
  bucketEntries,
  buildActivityQueryParams,
  deepLink,
  filterEntries,
  groupEntries,
  mergeActivityPages,
  nestEntries
} from './activityStream.js'

const entries = [
  {id: 'r2', type: 'REQUEST', severity: 'ERROR', summary: 'GET /b → 500', path: '/b', method: 'GET', timestamp: 3000},
  {id: 'e1', type: 'EXCEPTION', severity: 'ERROR', summary: 'Boom', timestamp: 2500},
  {id: 's1', type: 'SQL', severity: 'OK', summary: 'SELECT 1', timestamp: 2000},
  {id: 'r1', type: 'REQUEST', severity: 'OK', summary: 'GET /a → 200', path: '/a', method: 'GET', timestamp: 1000}
]

describe('filterEntries', () => {
  it('returns everything when no filters are set', () => {
    expect(filterEntries(entries)).toHaveLength(4)
  })

  it('filters by type case-insensitively', () => {
    expect(filterEntries(entries, {type: 'request'}).map((e) => e.id)).toEqual(['r2', 'r1'])
  })

  it('filters by severity', () => {
    expect(filterEntries(entries, {severity: 'ERROR'}).map((e) => e.id)).toEqual(['r2', 'e1'])
  })

  it('combines type and severity filters', () => {
    expect(filterEntries(entries, {type: 'REQUEST', severity: 'ERROR'}).map((e) => e.id)).toEqual(['r2'])
  })

  it('filters by free text across summary and path case-insensitively', () => {
    expect(filterEntries(entries, {text: '/A'}).map((e) => e.id)).toEqual(['r1'])
    expect(filterEntries(entries, {text: 'boom'}).map((e) => e.id)).toEqual(['e1'])
  })

  it('keeps only error-severity entries when errorsOnly is set', () => {
    expect(filterEntries(entries, {errorsOnly: true}).map((e) => e.id)).toEqual(['r2', 'e1'])
  })
})

describe('groupEntries', () => {
  it('collapses adjacent identical entries with a count', () => {
    const repeated = [
      {id: 'a', type: 'SQL', severity: 'OK', summary: 'SELECT 1'},
      {id: 'b', type: 'SQL', severity: 'OK', summary: 'SELECT 1'},
      {id: 'c', type: 'SQL', severity: 'OK', summary: 'SELECT 1'},
      {id: 'd', type: 'REQUEST', severity: 'OK', summary: 'GET /a'}
    ]
    const grouped = groupEntries(repeated)
    expect(grouped).toHaveLength(2)
    expect(grouped[0]).toMatchObject({id: 'a', count: 3})
    expect(grouped[1]).toMatchObject({id: 'd', count: 1})
  })

  it('does not merge non-adjacent identical entries', () => {
    const list = [
      {id: 'a', type: 'SQL', severity: 'OK', summary: 'SELECT 1'},
      {id: 'b', type: 'REQUEST', severity: 'OK', summary: 'GET /a'},
      {id: 'c', type: 'SQL', severity: 'OK', summary: 'SELECT 1'}
    ]
    expect(groupEntries(list)).toHaveLength(3)
  })
})

describe('nestEntries', () => {
  it('nests correlated children under their request, chronologically', () => {
    const list = [
      {id: 'r1', type: 'REQUEST', summary: 'GET /a → 200', timestamp: 1000},
      {id: 'sec-0', type: 'SECURITY', summary: 'AUTH', timestamp: 1020, parentId: 'r1'},
      {id: 'sql-1', type: 'SQL', summary: 'SELECT 1', timestamp: 1010, parentId: 'r1'},
      {id: 'r0', type: 'REQUEST', summary: 'GET /b → 200', timestamp: 500}
    ]
    const nested = nestEntries(list)
    expect(nested.map((e) => e.id)).toEqual(['r1', 'r0'])
    expect(nested[0].children.map((c) => c.id)).toEqual(['sql-1', 'sec-0'])
    expect(nested[1].children).toEqual([])
  })

  it('keeps an entry top-level when its parent is not in the list', () => {
    const list = [
      {id: 'sql-1', type: 'SQL', summary: 'SELECT 1', timestamp: 1010, parentId: 'gone'},
      {id: 'r0', type: 'REQUEST', summary: 'GET /b → 200', timestamp: 500}
    ]
    const nested = nestEntries(list)
    expect(nested.map((e) => e.id)).toEqual(['sql-1', 'r0'])
    expect(nested[0].children).toEqual([])
  })

  it('ignores a self-referential parentId', () => {
    const list = [{id: 'r1', type: 'REQUEST', summary: 'GET /a → 200', timestamp: 1000, parentId: 'r1'}]
    const nested = nestEntries(list)
    expect(nested.map((e) => e.id)).toEqual(['r1'])
    expect(nested[0].children).toEqual([])
  })
})

describe('bucketEntries', () => {
  it('returns an empty array when there are no entries', () => {
    expect(bucketEntries([], 5)).toEqual([])
  })

  it('distributes entries into equal-width buckets oldest first', () => {
    const sample = [
      {timestamp: 0, severity: 'OK'},
      {timestamp: 10, severity: 'OK'},
      {timestamp: 95, severity: 'ERROR'},
      {timestamp: 100, severity: 'ERROR'}
    ]
    const buckets = bucketEntries(sample, 10)
    expect(buckets).toHaveLength(10)
    // width = 100/10 = 10: ts 0 -> bucket 0, ts 10 -> bucket 1, ts 95/100 -> bucket 9
    expect(buckets[0].count).toBe(1)
    expect(buckets[1].count).toBe(1)
    expect(buckets[9].count).toBe(2)
    expect(buckets[9].errors).toBe(2)
  })

  it('puts all entries in the last bucket when timestamps are identical', () => {
    const buckets = bucketEntries([{timestamp: 5}, {timestamp: 5}], 4)
    expect(buckets).toHaveLength(4)
    expect(buckets[3].count).toBe(2)
  })
})

describe('deepLink', () => {
  it('keeps same-summary exceptions from distinct groups separate before building their links', () => {
    const base = {type: 'EXCEPTION', severity: 'ERROR', summary: 'java.lang.IllegalStateException: boom'}
    const grouped = groupEntries([
      {...base, id: 'one', exceptionGroupId: 'group-1'},
      {...base, id: 'two', exceptionGroupId: 'group-2'},
      {...base, id: 'legacy'}
    ])
    expect(grouped).toHaveLength(3)
    expect(grouped.map((entry) => deepLink(entry).query)).toEqual([
      {id: 'group-1'},
      {id: 'group-2'},
      {q: 'java.lang.IllegalStateException'}
    ])
  })

  it.each(['group-one', 'group-two'])('links the exact exception group %s with its owning request', (id) => {
    expect(
      deepLink({
        type: 'EXCEPTION',
        exceptionGroupId: id,
        summary: 'java.lang.IllegalStateException: same class',
        parentId: 'request-7'
      })
    ).toEqual({
      path: '/exceptions',
      query: {id, request: 'request-7'},
      label: 'Open exception details'
    })
  })

  it.each([null, undefined, '', '   '])('falls back to a class search for an unusable group id %s', (id) => {
    expect(
      deepLink({type: 'EXCEPTION', exceptionGroupId: id, summary: 'java.lang.IllegalStateException: boom'})
    ).toEqual({
      path: '/exceptions',
      query: {q: 'java.lang.IllegalStateException'},
      label: 'Open in Exceptions'
    })
  })

  it('links a request entry to HTTP Exchanges filtered by path', () => {
    expect(deepLink({type: 'REQUEST', path: '/users', summary: 'GET /users → 200'})).toEqual({
      path: '/http-exchanges',
      query: {q: '/users'},
      label: 'Open in HTTP Exchanges'
    })
  })

  it('links a SQL entry to SQL Trace and strips the truncation ellipsis', () => {
    expect(deepLink({type: 'SQL', summary: 'select * from orders …'})).toEqual({
      path: '/sql-trace',
      query: {q: 'select * from orders'},
      label: 'Open in SQL Trace'
    })
  })

  it('links an exception entry to Exceptions using the class name', () => {
    expect(deepLink({type: 'EXCEPTION', summary: 'java.lang.IllegalStateException: boom'})).toEqual({
      path: '/exceptions',
      query: {q: 'java.lang.IllegalStateException'},
      label: 'Open in Exceptions'
    })
  })

  it('links a REST entry to REST Client filtered by path', () => {
    expect(deepLink({type: 'REST_CLIENT', path: '/api/orders', summary: 'GET /api/orders → 200'})).toEqual({
      path: '/rest-client-trace',
      query: {q: '/api/orders'},
      label: 'Open in REST Client'
    })
  })

  it('returns null for a REST entry without a path', () => {
    expect(deepLink({type: 'REST_CLIENT', summary: 'GET → 200'})).toBeNull()
  })

  it('links a scheduled-task-run entry to Scheduled Tasks filtered by the runnable name', () => {
    expect(deepLink({type: 'SCHEDULED', summary: 'com.example.jobs.NightlyJob.run'})).toEqual({
      path: '/scheduled',
      query: {q: 'com.example.jobs.NightlyJob.run'},
      label: 'Open in Scheduled Tasks'
    })
  })

  it('returns null for a scheduled-task-run entry without a summary', () => {
    expect(deepLink({type: 'SCHEDULED', summary: ''})).toBeNull()
    expect(deepLink({type: 'SCHEDULED'})).toBeNull()
  })

  it('links a fault tolerance entry to the Fault Tolerance panel filtered by policy name', () => {
    expect(deepLink({type: 'FAULT_TOLERANCE', summary: 'RETRY paymentGateway (retry)'})).toEqual({
      path: '/fault-tolerance',
      query: {q: 'paymentGateway'},
      label: 'Open in Fault Tolerance'
    })
    expect(deepLink({type: 'FAULT_TOLERANCE', summary: 'STATE_TRANSITION orders-breaker (circuit breaker)'})).toEqual({
      path: '/fault-tolerance',
      query: {q: 'orders-breaker'},
      label: 'Open in Fault Tolerance'
    })
  })

  it('links a mail row from the runtime journal to the Email panel without a message id', () => {
    expect(deepLink({type: 'MAIL', id: 'a1b2c3d4-7', summary: 'Email to 2 recipients'})).toEqual({
      path: '/email',
      label: 'Open in Email'
    })
    expect(
      deepLink({
        type: 'MAIL',
        id: '0123456789abcdef0123456789abcdef-8',
        summary: 'Email to 1 recipient'
      })
    ).toEqual({
      path: '/email',
      label: 'Open in Email'
    })
  })

  it('links transaction and log rows from the runtime journal to their panels', () => {
    expect(deepLink({type: 'TRANSACTION', summary: 'OrderService.pay'})).toEqual({
      path: '/transactions',
      label: 'Open in Transactions'
    })
    expect(deepLink({type: 'LOG', summary: 'Order {} failed'})).toEqual({path: '/log-tail', label: 'Open in Log Tail'})
  })

  it('links an AI call row from the runtime journal to the AI Framework panel', () => {
    expect(deepLink({type: 'AI', summary: 'chat gpt-4o (openai)'})).toEqual({
      path: '/ai',
      label: 'Open in AI Framework'
    })
  })

  it('links a Hibernate session row from the runtime journal to the Hibernate Statistics panel', () => {
    expect(deepLink({type: 'ORM', summary: 'Hibernate session', detail: '7 statements'})).toEqual({
      path: '/hibernate-statistics',
      label: 'Open in Hibernate Statistics'
    })
  })

  it('links Optimizer findings to the Hibernate Advisor', () => {
    expect(deepLink({type: 'HYPERSISTENCE_OPTIMIZER', summary: 'Hypersistence Optimizer: QueryTimeoutEvent'})).toEqual({
      path: '/hibernate',
      label: 'Open in Hibernate Advisor'
    })
  })

  it('links a WebSocket message row from the runtime journal to the WebSockets panel', () => {
    expect(deepLink({type: 'WEBSOCKET', summary: '← /app/chat/{room}', detail: 'websocket stomp:/ws'})).toEqual({
      path: '/websockets',
      label: 'Open in WebSockets'
    })
  })

  it('links a messaging row from the runtime journal by the broker its detail names', () => {
    expect(deepLink({type: 'MESSAGING', id: 'a1b2c3d4-12', summary: '→ orders.queue', detail: 'jms'})).toEqual({
      path: '/jms',
      query: {q: 'orders.queue'},
      label: 'Open in JMS'
    })
    expect(deepLink({type: 'MESSAGING', id: 'a1b2c3d4-13', summary: '← invoices', detail: 'rabbitmq'})).toEqual({
      path: '/rabbitmq',
      query: {q: 'invoices'},
      label: 'Open in RabbitMQ'
    })
    expect(deepLink({type: 'MESSAGING', id: 'a1b2c3d4-14', summary: '→ orders', detail: 'kafka'})).toEqual({
      path: '/kafka',
      query: {q: 'orders'},
      label: 'Open in Kafka'
    })
  })

  it('still links a fault tolerance entry with an unexpected summary to the unfiltered panel', () => {
    expect(deepLink({type: 'FAULT_TOLERANCE', summary: ''})).toEqual({
      path: '/fault-tolerance',
      label: 'Open in Fault Tolerance'
    })
  })

  it('links a cache entry to the Cache panel', () => {
    expect(deepLink({type: 'CACHE', summary: 'MISS orders'})).toEqual({
      path: '/cache',
      label: 'Open in Cache'
    })
  })

  it('links a mail entry to the Email panel by its id, opening that message directly', () => {
    expect(deepLink({type: 'MAIL', id: 'msg-1', summary: 'Order shipped'})).toEqual({
      path: '/email',
      query: {id: 'msg-1'},
      label: 'Open in Email'
    })
  })

  it('returns null for a mail entry without an id', () => {
    expect(deepLink({type: 'MAIL', summary: 'Order shipped'})).toBeNull()
  })

  it('links a messaging entry to the Kafka panel filtered by topic', () => {
    expect(deepLink({type: 'MESSAGING', id: 'kafka-1', summary: '→ orders.created [0]'})).toEqual({
      path: '/kafka',
      query: {q: 'orders.created'},
      label: 'Open in Kafka'
    })

    expect(deepLink({type: 'MESSAGING', summary: '← orders.created'})).toEqual({
      path: '/kafka',
      query: {q: 'orders.created'},
      label: 'Open in Kafka'
    })
  })

  it('links JMS activity to the JMS panel filtered by destination', () => {
    expect(deepLink({type: 'MESSAGING', id: 'jms-2', summary: '→ orders'})).toEqual({
      path: '/jms',
      query: {q: 'orders'},
      label: 'Open in JMS'
    })
  })

  it('links unknown-destination JMS activity without a filter that would hide the record', () => {
    expect(deepLink({type: 'MESSAGING', id: 'jms-3', summary: '← (unknown destination)'})).toEqual({
      path: '/jms',
      label: 'Open in JMS'
    })
  })

  it('links RabbitMQ activity to the RabbitMQ panel filtered by routing key or queue', () => {
    expect(deepLink({type: 'MESSAGING', id: 'rabbit-2', summary: '→ orders/order.created'})).toEqual({
      path: '/rabbitmq',
      query: {q: 'order.created'},
      label: 'Open in RabbitMQ'
    })
    expect(deepLink({type: 'MESSAGING', id: 'rabbit-3', summary: '← fulfillment'})).toEqual({
      path: '/rabbitmq',
      query: {q: 'fulfillment'},
      label: 'Open in RabbitMQ'
    })
  })

  it('uses RabbitMQ routing metadata when the consumer queue is unknown', () => {
    expect(
      deepLink({
        type: 'MESSAGING',
        id: 'rabbit-4',
        summary: '← (unknown queue)',
        detail: 'exchange=orders routingKey=order.created correlationId=a1b2c3'
      })
    ).toEqual({
      path: '/rabbitmq',
      query: {q: 'order.created'},
      label: 'Open in RabbitMQ'
    })

    expect(deepLink({type: 'MESSAGING', id: 'rabbit-5', summary: '← (unknown queue)'})).toEqual({
      path: '/rabbitmq',
      label: 'Open in RabbitMQ'
    })
  })

  it('links a messaging entry with no parsable topic to the Kafka panel without a filter', () => {
    expect(deepLink({type: 'MESSAGING', summary: ''})).toEqual({
      path: '/kafka',
      label: 'Open in Kafka'
    })
    expect(deepLink({type: 'MESSAGING'})).toEqual({
      path: '/kafka',
      label: 'Open in Kafka'
    })
  })

  it('returns null for security entries and unknown types', () => {
    expect(deepLink({type: 'SECURITY', summary: 'AUTHENTICATION_FAILURE'})).toBeNull()
    expect(deepLink(null)).toBeNull()
  })
})

describe('mergeActivityPages', () => {
  it('returns the head as-is when no older entries have been loaded', () => {
    const head = [{id: 'a'}, {id: 'b'}]
    expect(mergeActivityPages(head, [])).toBe(head)
    expect(mergeActivityPages(head, null)).toBe(head)
  })

  it('appends older entries after the head, preserving order', () => {
    const head = [{id: 'a'}, {id: 'b'}]
    const older = [{id: 'c'}, {id: 'd'}]
    expect(mergeActivityPages(head, older).map((e) => e.id)).toEqual(['a', 'b', 'c', 'd'])
  })

  it('drops older entries that have drifted into the head after a refresh', () => {
    const head = [{id: 'a'}, {id: 'b'}]
    const older = [{id: 'b'}, {id: 'c'}]
    expect(mergeActivityPages(head, older).map((e) => e.id)).toEqual(['a', 'b', 'c'])
  })
})

describe('appendOlderPage', () => {
  it('appends fresh entries after the already-accumulated older list', () => {
    const head = [{id: 'a'}]
    const older = [{id: 'b'}]
    const newEntries = [{id: 'c'}, {id: 'd'}]
    expect(appendOlderPage(head, older, newEntries).map((e) => e.id)).toEqual(['b', 'c', 'd'])
  })

  it('drops entries already visible in the head or already accumulated', () => {
    const head = [{id: 'a'}]
    const older = [{id: 'b'}]
    const newEntries = [{id: 'a'}, {id: 'b'}, {id: 'c'}]
    expect(appendOlderPage(head, older, newEntries).map((e) => e.id)).toEqual(['b', 'c'])
  })

  it('handles empty accumulators', () => {
    expect(appendOlderPage([], [], [{id: 'a'}]).map((e) => e.id)).toEqual(['a'])
  })
})

describe('buildActivityQueryParams', () => {
  it('returns an empty object when no filters are set', () => {
    expect(buildActivityQueryParams()).toEqual({})
    expect(buildActivityQueryParams({})).toEqual({})
  })

  it('includes type, severity and a trimmed free-text needle', () => {
    expect(buildActivityQueryParams({type: 'SQL', severity: 'ERROR', text: '  orders  '})).toEqual({
      type: 'SQL',
      severity: 'ERROR',
      q: 'orders'
    })
  })

  it('forces severity to ERROR when errorsOnly is set, overriding an explicit severity', () => {
    expect(buildActivityQueryParams({severity: 'SLOW', errorsOnly: true})).toEqual({severity: 'ERROR'})
  })

  it('omits blank filters', () => {
    expect(buildActivityQueryParams({type: '', severity: '', text: '   ', errorsOnly: false})).toEqual({})
  })
})

describe('markerPositions', () => {
  it('places each control marker on the events axis and names it', async () => {
    const {markerPositions} = await import('./activityStream.js')
    const entries = [
      {id: 'a', type: 'REQUEST', timestamp: 1_000},
      {id: 'm', type: 'MARKER', timestamp: 1_500, summary: 'BootUI action', detail: 'cache: POST /cache/clear'},
      {id: 'b', type: 'REQUEST', timestamp: 2_000}
    ]
    expect(markerPositions(entries)).toEqual([{key: 'm', x: 50, label: 'BootUI action: cache: POST /cache/clear'}])
    expect(markerPositions([{id: 'a', type: 'REQUEST', timestamp: 1}])).toEqual([])
  })
})
