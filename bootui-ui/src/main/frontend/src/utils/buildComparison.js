function known(value) {
  return value && value !== 'unknown' && !value.startsWith('[redacted ')
}

function isLaunch(build) {
  return (
    build.goals.some((goal) => goal === 'spring-boot:run' || goal === 'quarkus:dev') ||
    build.executions.some(
      ({plugin, goal}) =>
        (plugin === 'spring-boot-maven-plugin' && goal === 'run') ||
        (plugin === 'quarkus-maven-plugin' && goal === 'dev')
    )
  )
}

export function hasRecordingLimit(build) {
  return build.limitations.some((note) => note.startsWith('Some events could not be recorded'))
}

export function comparisonIssue(build) {
  if (isLaunch(build)) return 'Launch time includes application uptime. Compare builds instead.'
  if (build.status !== 'SUCCESS') return 'Timing comparisons need two successful builds.'
  if (!build.goals.length || !build.goals.every(known)) return 'This recording does not identify the build goals.'
  if (!build.modules.length || !build.modules.every(({name}) => known(name)))
    return 'This recording does not identify all the modules.'
  if (
    build.modules.some(({status}) => status !== 'SUCCESS') ||
    build.executions.some(({status}) => status !== 'SUCCESS' && status !== 'SKIPPED')
  )
    return 'This build has failed or unfinished work.'
  // MavenBuildHistory reports truncation only in limitations, alongside unrelated cache and test notes.
  if (
    build.limitations.some(
      (note) => note.endsWith('modules are shown.') || note.endsWith('goal executions are shown.')
    ) ||
    (hasRecordingLimit(build) && !build.criticalPath.length)
  )
    return 'This recording is incomplete. Compare builds with complete timings.'
  return null
}

// The observer records phases, not the command line. In particular, -pl can change the reactor.
export function comparisonGroups(builds) {
  const groups = new Map()
  for (const build of builds) {
    if (comparisonIssue(build)) continue
    const modules = build.modules.map((module) => module.name)
    const key = JSON.stringify([build.goals, modules.sort()])
    if (!groups.has(key)) groups.set(key, [])
    groups.get(key).push(build)
  }
  return [...groups.values()].filter((group) => group.length > 1)
}

export function goalKey(goal) {
  return JSON.stringify([goal.module, goal.plugin, goal.goal])
}

// A plugin can bind the same goal several times. Without execution IDs, compare totals, never row positions.
function goalTotals(build) {
  const totals = new Map()
  for (const goal of build.executions) {
    if (![goal.module, goal.plugin, goal.goal].every(known)) continue
    const key = goalKey(goal)
    const total = totals.get(key) ?? {goal, count: 0, durationMs: 0, skipped: 0}
    if (goal.status === 'SKIPPED') total.skipped++
    else {
      total.durationMs += goal.durationMs
      total.count++
    }
    totals.set(key, total)
  }
  return totals
}

function cacheStates(build) {
  return new Map(build.cache.filter(({module}) => known(module)).map(({module, status}) => [module, status]))
}

export function compareGoals(selected, baseline) {
  const current = goalTotals(selected)
  const previous = goalTotals(baseline)
  const changes = new Map()
  const work = []
  for (const key of new Set([...current.keys(), ...previous.keys()])) {
    const after = current.get(key)
    const before = previous.get(key)
    if (after?.count !== before?.count || after?.skipped !== before?.skipped) {
      const {module, plugin, goal} = (after ?? before).goal
      work.push({label: `${module} / ${plugin}:${goal}`, before, after})
      continue
    }
    if (!after.count || after.skipped) continue
    changes.set(key, {before, after, delta: after.durationMs - before.durationMs})
  }
  const recordedTime = ({before, after}) => Math.max(before?.durationMs ?? 0, after?.durationMs ?? 0)
  work.sort((a, b) => recordedTime(b) - recordedTime(a))
  const beforeCache = cacheStates(baseline)
  const afterCache = cacheStates(selected)
  for (const module of new Set([...beforeCache.keys(), ...afterCache.keys()])) {
    const before = beforeCache.get(module) ?? 'unknown'
    const after = afterCache.get(module) ?? 'unknown'
    if (before !== after) work.push({label: `${module} / cache`, before, after})
  }
  const ranked = [...changes.values()]
    .filter(({delta}) => delta !== 0)
    .sort((a, b) => Math.abs(b.delta) - Math.abs(a.delta))
  return {changes, ranked, work}
}
