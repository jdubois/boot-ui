# Memory checks

The Memory advisor evaluates **32 stable rules** (31 in the latest release) against explicit, on-demand JVM
observations. Spring MVC, Spring WebFlux, and Quarkus use the same framework-neutral collector, rules, report, and
dismissal IDs. MCP and the CLI expose that same report. Reading the cached report does not scan, collect a
histogram, or start a recording.

> **Release status:** This page follows the current source. Items marked **Unreleased** are not in the latest release.

Findings are review prompts, not proof of a leak, a sizing prescription, or a production-readiness assessment.
All numerical thresholds below are **BootUI heuristics**, not Oracle-endorsed universal warning thresholds.
Interpret them against representative steady-state and burst workloads.

::: tip Reading more than the preview
Rule reports keep ten-entry `sampleViolations` previews and the full `violationCount`. **View violations** and
`GET <api>/memory/rules/{id}/violations?scanId=...&offset=0&limit=100` read bounded details already retained
by that scan: no new histogram, GC, recording, or JVM observation is triggered. Check `truncated` separately from
measurement coverage. See [snapshot, retention, and MCP/CLI retrieval](features/advisors.md#reading-every-retained-violation).
Rules that already count only a top-five input subset keep that bounded scope; paging retrieves the counted
sequence, not additional unassessed JVM observations.
:::

## Measurement quality, availability, and cost

**Include heap histogram** in the Memory panel controls one explicit scan. The default remains enabled, matching
`bootui.memory.include-histogram=true`; disabling it avoids the histogram command and its GC request, while the
other JVM checks still run. Scorecard's **Run all scanners** and Memory card always omit the histogram. The REST
override is `POST <api>/memory/scan?includeHistogram=true|false`. MCP `memory_scan` and `bootui memory scan` keep
their argument-free contract and use the configured default. Every report, including compact tool answers,
records the selection as `scan.includeHistogram`; `summary.histogramAvailable` separately reports acquisition.
The panel initializes its choice from the latest report (the configured default before the first scan), then
keeps the user's choice for subsequent clicks.

An omitted histogram leaves `MEM-CONTENT-001`, `002`, `003`, and `005` unassessed, with explicit limitations and
`coverageComplete=false`, not a clean heap-content assessment. No previous histogram rows are reused.

Missing histogram, pool, maximum, or other required observations do not turn a no-finding result into a passing check.
Usable known-findings scores retain these limitations under the shared
[score eligibility policy](features/advisors.md#score-eligibility).

- **Occupancy is not retained size.** `MemoryUsage` describes a snapshot, including objects that may be
  unreachable but not yet collected. `committed` is capacity available to the JVM for that purpose, not process
  RSS. An undefined maximum (`-1`) is not proof of unlimited memory. A rule requiring a maximum does not
  substitute committed capacity, including on collectors whose old-generation committed value equals used.
- **A histogram is not proof of a full GC.** The existing explicit `GC.class_histogram` command requests GC,
  but HotSpot can skip the requested collection and still produce rows. Allocations can also resume before the
  subsequent usage reading. The advisor therefore calls these **post-histogram snapshots**, not verified
  post-full-GC live sets. A later low snapshot does not explain why usage fell.
- **The histogram is intrusive.** Oracle rates its impact High, depending on heap size/content. `-all` includes
  unreachable objects and is not a pause-free alternative; BootUI does not switch to it. No additional GC, heap
  dump, NMT, JFR, subprocess, network request, or background sampling is introduced by these rules. Scan admission
  is single-flight. Bounded results do not imply a hard execution-time limit for the JVM diagnostic command.
- **Unknown is not zero.** Buffer `memoryUsed=-1` stays unknown; NIO capacity and estimated used bytes remain
  distinct. GC count and elapsed time have independent availability. A partial unknown total is not presented as
  a complete sum. Overflowing estimates become unavailable instead of wrapping into healthy values.
- **Unsupported and failed are different.** Ordinary unsupported optional metrics cause the dependent rule to
  be `SKIPPED`. Actual thread/histogram supplier or rule failures produce existing `ERROR` entries in
  `analysisErrors` and a `PARTIAL` scan while retaining unrelated valid findings. Failure to collect the whole
  context returns `ERROR`. The `results` list contains findings, not passing or skipped checks; **no findings
  does not mean every measurement was available or the JVM is healthy**.
- **Threads are platform threads.** ThreadMXBean excludes virtual threads and cannot detect every deadlock
  involving them. The bounded ownership fallback may omit monitors and synchronizers. Pagination truncation and
  acquisition omissions are distinct: overall enumeration remains independent of the captured state population.
  Blocked ratios and population-dependent footprint/stack estimates skip incomplete acquisition. Native deadlock
  evidence remains independently usable. A failed thread report never becomes a passing deadlock check.
- **Histogram bytes are shallow.** Totals and `MEM-CONTENT-005` dynamic-`ClassLoader` / generated-proxy aggregates
  cover every parsed row before top-200 truncation; displayed class rows and per-class rules (`MEM-CONTENT-001` to
  `003`) are limited to the largest 200, and finding examples remain bounded. Aggregate array/collection observations
  can consequently undercount the tail. A histogram does not identify one owning collection, retention paths, or
  retained graphs. HotSpot can also log histogram undercounting separately from its returned rows. HotSpot's synthetic
  GC filler objects (JDK 19+: `jdk.internal.vm.FillerObject` and the `FillerArray`/`FillerElement[]` filler array) are
  dead heap space, not application data, so they are excluded from the parsed rows and totals.

For the underlying contracts and collection caveats, see [MemoryUsage][memory-usage], [MemoryPoolMXBean][memory-pool],
[GC counters][gc-bean], [BufferPoolMXBean][buffers], [ThreadMXBean][threads], [jcmd][jcmd], and
[HotSpot's skipped-GC path][histogram-source].

## Time and collector boundaries

Recent-GC comparisons span the previous scan's **post-histogram counter sample** to the current scan's
**pre-histogram counter sample**, excluding the scans' own histogram request intervals. Missing endpoints,
non-positive elapsed windows, decreased counters, or changed collector identities cannot become healthy zero
activity. A valid zero timer delta is possible even when the collection count increases because timers are
approximate milliseconds. Known counts remain usable when time is unknown, and vice versa.
Without a histogram, the two samples are the **same boundary**: no diagnostic interval, GC delta, or post-histogram
event is invented. Application GCs concurrent with the remaining collection work stay in the next observation
window. Switching histogram → no histogram → histogram on the same scanner retains the previous GC sample,
cumulative own-diagnostic exclusions, and explicit-GC window, including failure/reset safeguards.

The time ratio is approximate **collection elapsed time**, not CPU utilization or an exact percentage of application
pause time. ZGC/Shenandoah whole-cycle timers and legacy CMS concurrent timing are excluded to avoid adding
overlapping cycle and pause time. G1's concurrent manager remains included because its timer covers remark/cleanup
VM operations. Collector implementations outside these known conventions need separate interpretation. A completed
collection that crosses a sampling boundary can distort a short-window ratio. The advisor samples runtime GC
counters before `GC.class_histogram`, subtracts cumulative `(postHistogramGc - preHistogramGc)` diagnostic pause
times across scans, and excludes GCs triggered by BootUI's own **Free BootUI memory**, **Low-footprint mode**, and
**Heap Dump** actions from `MEM-GC-002`, `MEM-GC-003`, `MEM-GC-005`, `MEM-GC-006`, and `MEM-GC-009`; startup and
external diagnostic collections remain included.

`MEM-GC-009` counts external stop-the-world `System.gc()` events whose **JVM-uptime end time** is strictly after
the previous successful scan's post-histogram boundary and at or before this scan's post-histogram boundary.
The first scan starts at tracker/listener initialization, not JVM startup. Counts, longest pause, and total pause
time apply only to that interval: a later scan without new events clears the finding. BootUI diagnostic attribution
and cumulative accounting for other GC rules are unchanged. A reset or unavailable/incomparable uptime starts a
new baseline with unknown coverage rather than replaying old pauses. Failed collection does not advance this boundary.

When an epoch changes **during collection**, lifetime GC time/count and the recent trend remain unknown for that frame:
old pre-histogram counters cannot be combined with reset diagnostic exclusions. Other memory observations stay usable.
A proven sole post-reset histogram collection identifies its count contribution. Attributing the whole post-reset
MXBean timer also requires independent timer-rebase evidence: a count/id reset does not prove that the timer reset.
Whole-timer attribution additionally requires the same sole relevant collector in both samples, using the normal
concurrent-cycle exclusions. An extra relevant collector remains ambiguous even at zero count; missing, empty, or
changed collector identities are not proof, and a net aggregate timer decrease is not enough with multiple collectors.
Otherwise time stays unknown while independently proven count accounting remains usable. GcInfo duration is not a
substitute for the accumulated MXBean timer. The same work is never excluded again when diagnostic accounting already
represents it. Missing attribution, diagnostic history loss, or unresolved overlap keeps the affected lifetime
time/count component unknown on later scans, not healthy zero.
With multiple relevant collectors, lifetime GC time can remain unknown after an in-collection reset even while later
event/trend checks and other observations are usable.
An epoch change **between scans** can still leave the current pre/post samples comparable; those samples form the new
counter baseline. Possible own-event identities retain end times for equality, but those old-clock values never become
new-epoch high-water marks. Only a post-histogram event with comparable timing and collector-local identity can seed
a new-epoch event baseline.
Uncertain post-event metadata stays unknown rather than becoming a fresh pause or an old-clock high-water mark;
a reused collector/id with a different end time is not treated as the same event.

Notification history remains capped at 128 events. A bounded minimum/maximum end-time range conservatively marks
possible eviction overlap with the interval; out-of-order delivery can overstate unknown coverage rather than
produce a false clean pass. Untimed events and newly delivered notifications for an already assessed interval also
make coverage incomplete, even if those late notifications were evicted before the scan. Known in-window findings
remain visible. Late events outside the interval are not relabeled as new activity. Notifications for application
GCs preceding a BootUI diagnostic action remain external even when delivered during that action; retained duplicates
are not counted twice. Reset frames have unknown coverage; the following comparable window starts no earlier than
the actual tracker reset, which can occur after the reset frame's last sampled uptime.

Cross-scan old-generation and direct-buffer streak rules (`MEM-HEAP-008` and `MEM-POOL-007`) are retired: requiring
four manual full-GC scans and firing on a 1-byte increase penalized normal allocations and NIO buffer pooling while
leaving `coverageComplete` false on the first scan (and permanently on single-generation collectors). Passive
old-generation growth across collections is covered by Runtime Insights' `HeapGrowthAfterGc` (`>= 10%` and `>= 4 MiB`),
and high direct-buffer capacity relative to the effective cap stays covered by `MEM-POOL-003`.

| JVM/collector scope | Interpretation |
| --- | --- |
| JDK 17 through 27 management APIs | Snapshot, undefined-max, approximate-counter and resettable-thread-peak semantics remain relevant throughout. Implementation details are not promises for every vendor/update build. |
| Serial / Parallel | Old and young collectors/pools differ. A young collection is not a full old-generation live-set refresh. |
| G1 | Reclamation is incremental. `G1 Old Gen` is a pool; `G1 Old Generation` is the full-GC manager. A full-GC count does not reveal its cause. Explicit GC and diagnostic requests can contribute. |
| ZGC | Non-generational ZGC exposes one heap. Generational ZGC arrived in 21, became default ZGC in 23, and replaced non-generational ZGC in 24 (`ZGenerational` became obsolete in 24-25 and expired/was removed in 26 via `JDK-8369983`). JDK 26+ old-pool committed equals used; that ratio must not be called cap pressure. Generation maxima are not independent capacities to add together. |
| Shenandoah | Generational mode was experimental in 24 and productized in 25; non-generational remains default through 26. Exposed pools and collection boundaries depend on the actual mode. |
| Virtual threads | Previewed in 19/20, finalized in 21, with `synchronized` monitor unpinning in 24 (JEP 491, which removed `-Djdk.tracePinnedThreads`). Their heap-backed stacks are not one native `-Xss` reservation each. Scheduler estimates available in newer JDKs are not a full thread census and are not collected by this advisor. |

Sources: [GC event timing][gc-info], [G1 manager implementation][g1-manager], [Generational ZGC][jep439],
[ZGC default change][jep474], [non-generational ZGC removal][jep490], [ZGC pool accounting][zgc-source],
[Generational Shenandoah experiment][jep404], [Shenandoah productization][jep521], [virtual threads][jep444],
and [virtual-thread monitor unpinning][jep491].

## Native and container limits

Configured maxima, reserved address space, committed JVM pools, process RSS, and cgroup charges are different
measurements. The configured-envelope rule mixes maximum heap, currently committed non-heap, direct-buffer capacity,
and approximate platform-stack reservation as an **incomplete capacity estimate**, not a measured footprint.
It excludes GC structures, JIT working memory, native libraries, and non-NIO allocations. A default stack estimate
may be used when the effective reservation cannot be read; per-thread reservations and touched pages can differ.
Do not add all stack reservations to cgroup current usage: touched stack pages are already charged there.

Container observations come from Linux cgroups. The detector resolves the process cgroup, finds the most
restrictive finite ancestor limit (`memory.max`/`memory.limit_in_bytes`, and `memory.high` on cgroup v2), and reads
`memory.current`/`memory.usage_in_bytes`, `memory.stat`, and cgroup v2 `memory.events` (`high`, `max`, `oom`,
`oom_kill`, tracking per-key presence so missing keys stay unknown rather than zero) from the cgroup hierarchy. When
an ancestor directory supplies the effective limit while its usage file is absent or unreadable, usage falls back to
the leaf cgroup and records that scope mismatch rather than treating leaf-only usage against a shared ancestor limit
as silently exact. Finite zero-limit detection remains a detector limitation outside this rule audit. An inactive-file
subtraction is a working-set approximation, not guaranteed reclaimability. Current usage includes the cgroup and
descendants, not just this JVM.

> **Unreleased change:** per-key `memory.events` presence and the recorded leaf-fallback scope mismatch were added
>; the latest release reads missing `memory.events` keys as `0` and uses leaf cgroup usage against an
> ancestor limit without qualification.

Operating-system swap statistics describe the operating environment, not this JVM's swapped pages or active paging,
so the advisor no longer reports them (retired `MEM-FOOTPRINT-004`). Comparing the JVM's estimated footprint with
currently free physical RAM cannot establish process residency.

NMT is useful confirmation evidence but is disabled by default, requires startup enablement, has documented
overhead, and does not account for all native allocations. Its total includes Java Heap; neither its reserved nor
committed totals equal RSS. BootUI does not enable NMT or run native-memory commands as part of this advisor.
See [NMT][nmt], [OS MXBean][os-bean], [Linux cgroups][cgroups], and [Linux process memory][proc].

## Complete rule audit and current behavior

The September 2026 audit retained all 36 IDs. The October 2026 and follow-up 2026 audits (JDK 17-27 HotSpot sources,
Oracle JDK 21/26 documentation, and JEPs 421, 439, 450, 474, 490, 491, 519 and 534) **retired nine noisy rules, fixed
five, and added five**, leaving **32 active IDs** (31 in the latest release; `MEM-GC-010` is **Unreleased**). Each removal,
fix and addition was critiqued independently by three different review models; a new rule shipped only with at least
two of three in favor. `Update` means behavior, measurement handling, severity, or diagnostic text changed; `Retain`
means the existing basic heuristic remains; `New` is an audited addition. Retired IDs are listed in
[Retired rules](#retired-rules) and are never reused.

### Heap pressure

| ID | Disposition | Current trigger, severity, and appropriate action |
| --- | --- | --- |
| MEM-HEAP-001 | Update | **MEDIUM** at 95% of a known heap maximum, preferring a valid post-histogram snapshot and falling back to heap-pool `collectionUsage` when the post-histogram snapshot is unavailable. Histogram success alone no longer escalates to HIGH or claims retained pressure. Confirm representative pressure before changing heap or retention. |
| MEM-HEAP-002 | Update | **MEDIUM** at 85% of a known old-pool maximum, preferring the post-histogram snapshot and falling back to `MemoryPoolMXBean.getCollectionUsage()` when the post-histogram snapshot is unavailable. Skip absent pools/unknown maxima; never divide by committed instead. Investigate collector-specific occupancy, not an asserted fully collected live set. |
| MEM-HEAP-003 | Update | **LOW** when max heap is below 15% of a container limit of at least 1 GiB and occupancy is at least 80%. A large limit is not free memory: confirm total native/container headroom before raising heap. |
| MEM-HEAP-004 | Update | **INFO** when the max heap is at or just above (up to 125% of) the compressed-oops encoding range, which is 4 GiB times `ObjectAlignmentInBytes` (32 GiB at 8 bytes). HotSpot keeps compressed oops only below that range minus alignment padding, so the common `-Xmx32g` already disables them; the earlier rule required more than 32 GiB and never reported it. It now prefers the live `MaxHeapSize` (the Serial/Parallel MXBean maximum excludes a survivor space), live `ObjectAlignmentInBytes`, and live `UseCompressedOops`: live true passes, live false within 15/16 to 125% of the range reports, live false well below it is not a cliff. Skips ZGC and an effective (last) `-XX:-UseCompressedOops`. |
| MEM-HEAP-006 | Retain | **LOW** for at least 1,000 objects pending finalization. Review persistent backlog and resource lifecycle; prefer explicit close/try-with-resources over finalization, deprecated for removal by JEP 421. |

Evidence: [snapshot contracts][memory-usage], [pool semantics][memory-pool], [leak investigation][leaks],
[heap-sizing tradeoffs][gc-tuning], [compressed oops][oops], [HotSpot compressed-oops limit][oops-limit], and
[JEP 421][jep421].

### Native memory

| ID | Disposition | Current trigger, severity, and appropriate action |
| --- | --- | --- |
| MEM-FOOTPRINT-001 | Update | **HIGH** when known max heap itself meets/exceeds the container limit; **LOW** when the 90% threshold is crossed only by adding `threads * -Xss` virtual reservations while cgroup working-set usage is below 75%; otherwise **MEDIUM** at 90% for the incomplete mixed configured-envelope estimate. Unknown components/overflow cannot become zero. A reservation estimate is not committed or resident pressure. |
| MEM-FOOTPRINT-002 | Update | **LOW** (was MEDIUM) for approximate platform-stack reservations of at least 1 GiB or 20% of a known container limit, preferring the live `ThreadStackSize` VM option and last-wins `-Xss`/`-XX:ThreadStackSize=` input arguments. Threads times `-Xss` is reserved address space; only touched pages are charged to RSS or the cgroup, which MEM-FOOTPRINT-003 measures. Review pool bounds before changing `-Xss`. |
| MEM-FOOTPRINT-003 | Update | **HIGH** at 90% of the known cgroup limit using current usage or its inactive-file-adjusted working-set estimate read from the same ancestor cgroup directory that supplied the effective limit. When ancestor usage is absent or unreadable and usage falls back to the leaf cgroup, breaches qualify that sibling cgroups are excluded (with incomplete evidence) and non-breaching readings skip rather than claiming a clean pass. Valid zero usage is not missing. Corroborate hierarchy scope and reclaimability; this is not process RSS. **Unreleased change.** The leaf-fallback qualification is not in the latest release, which compares leaf usage with the ancestor limit as exact. |
| MEM-FOOTPRINT-005 | Update | **MEDIUM** when cgroup v2 usage (working set or current) reaches 90% of a finite `memory.high` throttle limit or when `memory.events` records positive `high`, `max`, or `oom` counts; **HIGH** when usage meets/exceeds `memory.high` or `memory.events` records `oom_kill > 0`. Missing keys in `memory.events` stay `null` (unknown) rather than `0`, so partial files mark incomplete evidence or skip when no breach is observed; ancestor `memory.high` fallback to leaf usage applies the same scope qualification as `MEM-FOOTPRINT-003`. **Unreleased change.** The latest release reads missing `memory.events` keys as `0` and has no leaf-fallback qualification. |

Evidence: [native accounting][nmt], [OS MXBean scope][os-bean], [cgroup semantics][cgroups], and [process residency][proc].

### Memory pools

| ID | Disposition | Current trigger, severity, and appropriate action |
| --- | --- | --- |
| MEM-POOL-001 | Update | **MEDIUM** at 85% of a reported Metaspace maximum, surfacing formatted JVM uptime when known so startup classloading warmup can be distinguished from steady-state saturation. Inapplicable (`SKIPPED` without an evidence limitation) when no Metaspace pool or maximum is reported (`max <= 0`, such as when `-XX:MaxMetaspaceSize` is unset); skipped as unknown evidence when usage is unavailable (`< 0`). Pressure can motivate classloader investigation but is not a diagnosed leak. **Unreleased change.** The JVM uptime note is not in the latest release. |
| MEM-POOL-002 | Update | **MEDIUM** at 90% of the whole code cache (unsegmented `CodeCache` or the sum of all `CodeHeap` segments), or of the combined profiled + non-profiled nmethod segments, surfacing formatted JVM uptime when known to distinguish early JIT compilation warmup from steady-state saturation. A single full segment is no longer reported: HotSpot falls back non-nmethods → non-profiled → profiled when a segment cannot expand, while nmethods never fall back into non-nmethods. Any undefined segment maximum means not assessed. Saturation constrains new compilation; fragmentation is not measured. **Unreleased change.** The JVM uptime note is not in the latest release. |
| MEM-POOL-003 | Update | **LOW** at 80% of a known effective NIO direct-buffer capacity cap, **MEDIUM** when the effective (last) argument is `-XX:+DisableExplicitGC`: before throwing `OutOfMemoryError` for direct memory, `java.nio.Bits.reserveMemory` calls `System.gc()` so cleaners of unreachable buffers run, and that flag makes the call a no-op. Resolve a live HotSpot zero/default option to max heap; otherwise use a known explicit cap or skip. No unknown-to-unlimited inference, mapped-buffer aggregation, or substitution of used bytes for capacity. |
| MEM-POOL-004 | Update | **LOW** for at least 128 MiB Metaspace with no reported maximum inside a detected memory-limited container. Undefined maximum is not proof of a missing effective cap; setting one can cause Metaspace OOM and cannot guarantee graceful failure. |
| MEM-POOL-005 | Update | **MEDIUM** at 85% of reported Compressed Class Space maximum. Compressed class pointers are distinct from ordinary object pointers; no universal 1 GiB default is asserted across versions/header modes, and compact object headers (`UseCompactObjectHeaders`: experimental in JDK 24 via [JEP 450][jep450], product opt-in in JDK 25-26 via [JEP 519][jep519], and enabled by default in JDK 27+ via [JEP 534][jep534], using 22-bit narrow class pointers) are surfaced when active. **Unreleased change.** The latest release does not assume compact headers are active by default on JDK 27+. |

Evidence: [pool contracts][memory-pool], [buffer estimates][buffers], [OpenJDK capacity enforcement][direct-cap],
[OpenJDK default resolution][direct-default], [direct-memory reclamation][direct-reserve],
[code-heap fallback][codecache-fallback], [VM options][java-options], and [JEP 450][jep450]/[JEP 519][jep519]/[JEP 534][jep534].

### GC configuration and activity

| ID | Disposition | Current trigger, severity, and appropriate action |
| --- | --- | --- |
| MEM-GC-001 | Update | **INFO** for a detected container without explicit maximum-heap/RAM sizing (`-Xmx<size>`, `-XX:MaxHeapSize=<size>`, `-XX:MaxRAMPercentage=<pct>` including when paired with `-XX:MinRAMPercentage=<pct>`, or `-XX:MaxRAMFraction=<n>` on JDK `< 24`). `-XX:MaxRAM=` alone is only a JVM-visible RAM ceiling input (deprecated in JDK 26 and removed in JDK 27), `-XX:MinRAMPercentage=` alone applies only to small-RAM ergonomics, and `-XX:MaxRAMFraction=` expired in JDK 24, so none of them satisfy explicit container heap sizing on modern JDKs. **Unreleased change.** The latest release accepts any `-Xmx`, `-XX:MaxHeapSize=`, `-XX:MaxRAM=`, `-XX:MaxRAMPercentage`, or `-XX:MaxRAMFraction` argument as explicit sizing on every JDK. |
| MEM-GC-002 | Update | **MEDIUM** for approximate lifetime collection time at least 10% of uptime after 10 minutes, sampling before `GC.class_histogram` and subtracting cumulative advisor histogram and BootUI offload/heap-dump GC pauses. Preserve unknown totals/counts independently. Startup and external diagnostic collections remain included; do not call this CPU utilization or exact paused time. |
| MEM-GC-003 | Update | **MEDIUM** at 10% recent approximate collection-time ratio, **HIGH** at 25%, after a valid interval of at least 10 seconds, excluding BootUI offload/low-footprint/heap-dump GCs. Reset/incomparable/unknown endpoints do not yield healthy zero deltas. Corroborate collections crossing the interval boundary. |
| MEM-GC-004 | Update | **LOW** for Serial GC with at least two processors and roughly 2 GiB of known memory. Unknown memory is not proven server-class capacity; small environments skip. Review workload tradeoffs rather than claiming Serial necessarily wastes resources or causes long pauses. |
| MEM-GC-005 | Update | **INFO** for a positive comparable `G1 Old Generation` count delta outside histogram request intervals and BootUI offload/low-footprint/heap-dump GCs. A Full GC can be explicit/diagnostic, not necessarily allocation failure. Inspect GC cause/logs before tuning G1. |
| MEM-GC-006 | Update | **MEDIUM** when the most recently completed event lasted at least 1,000 ms. Select by completion time, not historical maximum duration; suppress events from prior histograms and BootUI offload/low-footprint/heap-dump actions. Concurrent-cycle beans (ZGC/Shenandoah `Cycles`, legacy ConcurrentMarkSweep) are now excluded **before** selecting the latest event: their duration spans a whole concurrent cycle and routinely exceeded 1 s, a structural false positive. `G1 Concurrent GC` stays because it times remark/cleanup pauses. |
| MEM-GC-007 | Update | **HIGH** when container awareness remains explicitly disabled despite a visible cgroup limit. Respect a later re-enable option. Keep supported-HotSpot and deliberate-override caveats; no automatic sizing changes. |
| MEM-GC-008 | Update | **INFO** when ZGC runs in non-generational mode (`ZGC Cycles`/`ZGC Pauses` beans) and the live `ZGenerational` option is readable and false. That combination exists only on JDK 21-22 (default) or JDK 23 with the deprecated `-XX:-ZGenerational`; `-XX:+ZGenerational` applies only to JDK 21-22 (default in JDK 23 via JEP 474, obsolete in JDK 24-25 via JEP 490, and expired/removed in JDK 26 via `JDK-8369983` where passing `-XX:+ZGenerational` fails JVM startup). Some workloads on JDK 21-23 deliberately prefer the old mode, hence INFO. |
| MEM-GC-009 | Update | **LOW** for external stop-the-world `System.gc()` full collections (`G1 Old Generation`, `PS MarkSweep`, `MarkSweepCompact`) ending within the [current scan observation interval](#time-and-collector-boundaries), observed via GC cause notifications (excluding `"Heap Inspection Initiated GC"`, `"Heap Dump Initiated GC"`, and BootUI's own memory actions); **MEDIUM** when at least 3 pauses occurred or the longest pause lasted at least 500 ms **within that interval**. Later scans without new pauses clear the finding. Missing/evicted notification evidence stays unknown alongside known findings. Skips when `-XX:+DisableExplicitGC` or `-XX:+ExplicitGCInvokesConcurrent` is active, or on concurrent collectors (ZGC/Shenandoah). |
| MEM-GC-010 | New | **Unreleased.** **LOW** when JVM input arguments contain memory or concurrency flags that are deprecated, obsolete, expired, or silently ignored on the running JDK: `-XX:-ZGenerational` on JDK 24-25 (obsolete warning; silently runs Generational ZGC anyway despite explicit opt-out), `-XX:+ZGenerational` on JDK 23-25 (deprecated/obsolete no-op that fails JVM startup on JDK 26+ via `JDK-8369983`), `-XX:MaxRAM=` on JDK 26 (deprecated) and JDK 27+ (removed and ignored), `-XX:MaxRAMFraction=` / `-XX:MinRAMFraction=` / `-XX:InitialRAMFraction=` on JDK 24+ (expired and ignored), and `-Djdk.tracePinnedThreads` on JDK 24+ (removed by [JEP 491][jep491]; silently does nothing — record JFR `jdk.VirtualThreadPinned` instead). Reports only recognized flag names, never raw argument values. |
| MEM-HEAP-005 | Retain | **INFO** for smaller initial than maximum heap with ZGC/Shenandoah. The collector uses the JVM's reported initial capacity rather than assuming an earlier argument is effective. Equal initial/max may suit latency-sensitive workloads but trades away footprint/uncommit flexibility. |

Evidence: [GC counters][gc-bean], [event timing][gc-info], [G1 full-GC manager][g1-manager],
[diagnostic full-GC causes][gc-causes], [collector tradeoffs][collectors], [ZGC tuning][zgc-tuning],
[VM options][java-options], and [JEP 439][jep439]/[JEP 474][jep474]/[JEP 490][jep490]/[JEP 491][jep491].

### Threads

| ID | Disposition | Current trigger, severity, and appropriate action |
| --- | --- | --- |
| MEM-THREAD-001 | Update | **CRITICAL** for detected platform-thread deadlock cycles. Missing/failed thread observations are not PASS. Detection covers the supported monitor/synchronizer scope, not all virtual-thread cycles. |
| MEM-THREAD-002 | Retain | **MEDIUM** at five BLOCKED threads and 25% of the census, or 20 BLOCKED threads and 10%. Full summary counts support this despite detail paging; a transient snapshot does not prove sustained contention. |

Evidence: [ThreadMXBean, including peak reset and deadlock support][threads], and [virtual-thread scope][jep444].

### Heap content and class loading

| ID | Disposition | Current trigger, severity, and appropriate action |
| --- | --- | --- |
| MEM-CONTENT-001 | Retain | **INFO** for average shallow instance size at least 512 KiB and at least 10 MiB total. An average cannot prove an individual G1 humongous allocation; that also depends on region size. |
| MEM-CONTENT-002 | Update | Collection/node rows reaching 50 MiB, or both 16 MiB and 10% shallow share, receive **LOW**. The group receives **MEDIUM** when its largest row reaches 100 MiB, or selected rows combine to at least 64 MiB and 25% of histogram bytes. The byte floors avoid share-only warnings on tiny development heaps. This is not one identified collection, retained size, or proof of missing eviction. |
| MEM-CONTENT-003 | Update | **LOW** when the largest remaining non-array class reaches both 16 MiB and 25% of total shallow histogram bytes. Excludes only collection rows actually reported by MEM-CONTENT-002, not every collection-like class name; another dominant class remains eligible. Unexpected retention requires reference-path evidence. |
| MEM-CONTENT-005 | New | **LOW** when the full `GC.class_histogram` (aggregated before top-200 truncation) contains at least 50 live dynamic `ClassLoader` instances (excluding standard singleton JVM/framework loaders with `<= 5` instances) or at least 5,000 distinct generated proxy classes (`$$SpringCGLIB$$`, `$$EnhancerBy`, `$ByteBuddy$`, `$Proxy`); **MEDIUM** at 250 dynamic `ClassLoader` instances or 10,000 generated proxy classes. Catches classloader and proxy leaks that retain Metaspace/Compressed Class Space before loader rows reach the top 200 by shallow bytes. |
| MEM-CLASS-001 | Update | **INFO** at 50,000 currently loaded classes, with framework-generation caveats. Historical unloads no longer exempt a large current population: unloading does not prove health or exclude a leak. |

MEM-CONTENT-002 retains its single group severity and at most five counted/retrievable rows. All qualifying selected
rows contribute to its combined-byte/share thresholds before that cap; each counted occurrence uses the group's
severity, not an independently assigned row severity. MEM-CONTENT-003 does not take over a dismissed collection
finding: existing rule IDs and dismissals are unchanged. Missing or omitted histograms remain unassessed.
If rows are available but the total is unknown, the 50/100 MiB absolute collection branches retain known findings
with an unavailable share and incomplete evidence; a missing share cannot produce a healthy assessment.

Evidence: [histogram cost/shape][jcmd], [stable-workload leak investigation][leaks],
[class-loading counters][classes], and [optional class unloading][unloading].

## Retired rules

Retired IDs are never reassigned. Persisted dismissals of a retired ID simply no longer match an active rule.

| ID | Former title | Retired | Reason |
| --- | --- | --- | --- |
| MEM-HEAP-007 | Committed heap is far above observed heap usage | October 2026 | After the histogram request, used heap approximates the live set, and G1's default `MinHeapFreeRatio`/`MaxHeapFreeRatio` (40/70) keep committed heap about 1.7-3.3 times that. Equal `-Xms`/`-Xmx`, which MEM-HEAP-005 and the JVM Tuning calculator produce, always matched. It flagged healthy GC headroom and admitted it was not a sizing recommendation. |
| MEM-HEAP-008 | Old-generation occupancy is increasing across comparable scans | November 2026 | Triggered on a 1-byte increase across four manual full-GC scans, permanently left `coverageComplete` false on Shenandoah and non-generational ZGC (`skipped` instead of `inapplicable`), and is superseded by Runtime Insights' passive `HeapGrowthAfterGc` (`>= 10%` and `>= 4 MiB` floor). |
| MEM-FOOTPRINT-004 | High system or environment swap utilization | October 2026 | Host-wide swap is not attributable to this JVM and does not show active paging; macOS dynamic swap files routinely exceed 50% on developer laptops, BootUI's normal context. |
| MEM-POOL-006 | JIT compiler is disabled or capped below full optimisation | October 2026 | Compiler policy, not a memory signal. IntelliJ's Spring Boot launch optimisation adds `-XX:TieredStopAtLevel=1`, so it fired on deliberate development configuration. Real code-cache pressure stays covered by MEM-POOL-002. |
| MEM-POOL-007 | Direct buffer usage has increased across comparable scans | November 2026 | Triggered on a 1-byte increase across four scans with no capacity-share floor (flagging normal Netty/Vert.x NIO buffer pooling), double-penalized with MEM-POOL-003 when near the cap, and forced `coverageComplete = false` on the first scan. |
| MEM-THREAD-003 | Peak thread count was far above the current count | October 2026 | A peak since start or the last reset far above the current count is normal pool elasticity after a burst, not a leak or exhaustion. Current stack reservation stays covered by MEM-FOOTPRINT-002. |
| MEM-THREAD-004 | Runnable threads with very high lifetime CPU usage | November 2026 | CPU time is unrelated to memory and routinely false-positived on active Netty/Vert.x event-loop threads and JIT compiler threads. |
| MEM-CONTENT-004 | Arrays dominate the sampled heap | October 2026 | Arrays at 50% or more of shallow bytes is the ordinary shape of a Java heap (compact-string `byte[]`, collection `Object[]`); a healthy JVM sample measured 57%. MEM-CONTENT-001 to 003 remain for big objects, collections, and a dominant non-array class. |
| MEM-CLASS-002 | High class-loading churn | November 2026 | `ClassLoadingMXBean.getUnloadedClassCount()` is a monotonic lifetime counter that never recovers without a JVM restart and penalized healthy GC class unloading. |

### MEM-HEAP-008 - Old-generation occupancy is increasing across comparable scans

**Retired.** Triggered on a 1-byte increase (`used > previous`) across four manual full-GC scans, permanently broke
`coverageComplete` on Shenandoah and non-generational ZGC (`skipped` instead of `inapplicable`), and is superseded by
Runtime Insights' passive `HeapGrowthAfterGc` (`>= 10%` and `>= 4 MiB` floor).

### MEM-POOL-007 - Direct buffer usage has increased across comparable scans

**Retired.** Triggered on a 1-byte increase across four manual scans with no capacity-share floor (flagging normal
Netty/Vert.x NIO buffer pooling), double-penalized with `MEM-POOL-003`, and forced `coverageComplete = false` on the
first scan.

### MEM-CLASS-002 - High class-loading churn

**Retired.** `ClassLoadingMXBean.getUnloadedClassCount()` is a monotonic lifetime counter that can never recover
without a JVM restart and penalized healthy GC class unloading.

### MEM-THREAD-004 - Runnable threads with very high lifetime CPU usage

**Retired.** Lifetime thread CPU usage is unrelated to memory and frequently false-positived on active Netty/Vert.x
event-loop threads and JIT compiler threads.

### Considered but not added

- **`-XX:+DisableExplicitGC` with direct buffers at 50% of their cap (proposed MEM-POOL-008).** Two of three reviewers
  opposed a separate rule: 50% is a normal pooled-buffer steady state and the flag is common, so it would duplicate
  MEM-POOL-003. The mechanism is instead folded into MEM-POOL-003 as a MEDIUM escalation at its existing 80% threshold.
- **Single-snapshot `VirtualThreadSchedulerMXBean` queue depth (proposed MEM-THREAD-005), mapped `ByteBuffer` count/capacity (proposed MEM-POOL-009), and unrequested `-XX:+UseCompactObjectHeaders` prompt.** Rejected during the 3-model rubber-duck review to avoid single-snapshot burst false positives, alerts on intentional memory-mapped file workloads, and unrequested JVM-flag suggestions (active `MEM-GC-010` instead checks only deprecated, obsolete, or ignored flags already present on the command line).

## Confirmation work remains explicit

Use GC logs and comparable workload observations first. For a suspected retention issue, an explicitly requested
heap analysis or JFR old-object/root-path investigation can provide stronger evidence; root-path collection can pause
the application. For native growth, an already enabled NMT baseline/diff can help but remains incomplete accounting.
These are investigation choices, not automatic fixes or additional actions performed by this scan.

No rule was removed solely to improve the advisor score. Severity changes reflect evidence confidence, and dismissals
continue to target the same rule IDs. Shared score calculation and incomplete-report presentation are separate concerns.

[memory-usage]: https://docs.oracle.com/en/java/javase/26/docs/api/java.management/java/lang/management/MemoryUsage.html
[memory-pool]: https://docs.oracle.com/en/java/javase/26/docs/api/java.management/java/lang/management/MemoryPoolMXBean.html
[gc-bean]: https://docs.oracle.com/en/java/javase/26/docs/api/java.management/java/lang/management/GarbageCollectorMXBean.html
[gc-info]: https://docs.oracle.com/en/java/javase/26/docs/api/jdk.management/com/sun/management/GcInfo.html
[buffers]: https://docs.oracle.com/en/java/javase/26/docs/api/java.management/java/lang/management/BufferPoolMXBean.html
[threads]: https://docs.oracle.com/en/java/javase/26/docs/api/java.management/java/lang/management/ThreadMXBean.html
[jcmd]: https://docs.oracle.com/en/java/javase/26/docs/specs/man/jcmd.html
[histogram-source]: https://github.com/openjdk/jdk/blob/jdk-17-ga/src/hotspot/share/gc/shared/gcVMOperations.cpp#L141-L169
[g1-manager]: https://github.com/openjdk/jdk/blob/jdk-26-ga/src/hotspot/share/gc/g1/g1MonitoringSupport.cpp#L90-L94
[gc-causes]: https://github.com/openjdk/jdk/blob/jdk-26-ga/src/hotspot/share/gc/shared/collectedHeap.cpp#L331-L349
[zgc-source]: https://github.com/openjdk/jdk/blob/jdk-26-ga/src/hotspot/share/gc/z/zServiceability.cpp#L142-L171
[direct-cap]: https://github.com/openjdk/jdk/blob/jdk-26-ga/src/java.base/share/classes/java/nio/Bits.java#L224-L234
[direct-default]: https://github.com/openjdk/jdk/blob/jdk-26-ga/src/java.base/share/classes/jdk/internal/misc/VM.java#L247-L260
[direct-reserve]: https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/share/classes/java/nio/Bits.java#L109-L179
[codecache-fallback]: https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/code/codeCache.cpp#L530-L560
[oops-limit]: https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/runtime/arguments.cpp#L1451-L1482
[jep439]: https://openjdk.org/jeps/439
[jep450]: https://openjdk.org/jeps/450
[jep474]: https://openjdk.org/jeps/474
[jep490]: https://openjdk.org/jeps/490
[jep491]: https://openjdk.org/jeps/491
[jep404]: https://openjdk.org/jeps/404
[jep519]: https://openjdk.org/jeps/519
[jep521]: https://openjdk.org/jeps/521
[jep534]: https://openjdk.org/jeps/534
[jep444]: https://openjdk.org/jeps/444
[jep421]: https://openjdk.org/jeps/421
[nmt]: https://docs.oracle.com/en/java/javase/26/vm/native-memory-tracking.html
[os-bean]: https://docs.oracle.com/en/java/javase/26/docs/api/jdk.management/com/sun/management/OperatingSystemMXBean.html
[cgroups]: https://docs.kernel.org/admin-guide/cgroup-v2.html
[proc]: https://docs.kernel.org/filesystems/proc.html
[leaks]: https://docs.oracle.com/en/java/javase/26/troubleshoot/troubleshooting-memory-leaks.html
[java-options]: https://docs.oracle.com/en/java/javase/26/docs/specs/man/java.html
[gc-tuning]: https://docs.oracle.com/en/java/javase/21/gctuning/factors-affecting-garbage-collection-performance.html
[zgc-tuning]: https://docs.oracle.com/en/java/javase/21/gctuning/z-garbage-collector.html
[collectors]: https://docs.oracle.com/en/java/javase/17/gctuning/available-collectors.html
[oops]: https://wiki.openjdk.org/display/HotSpot/CompressedOops
[classes]: https://docs.oracle.com/en/java/javase/26/docs/api/java.management/java/lang/management/ClassLoadingMXBean.html
[unloading]: https://docs.oracle.com/javase/specs/jls/se26/html/jls-12.html#jls-12.7
