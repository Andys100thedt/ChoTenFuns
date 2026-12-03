# Power / Electricity Subsystem Audit

Scope: `power/*` (11 files) + `plan/电力系统.md`, `plan/电力机器.md`, `README-power.md`,
`resources/machines/electric.yml`, `resources/machines/generators/basic.yml`.
Method: read-only static analysis of the actual sources; every finding quotes verbatim
lines re-read from disk. Cross-checked against `AUDIT_REPORT.md` (294 lines),
CraftEngine source (`E:\craft-engine`) and TabooLib 6.3.0 (`BukkitExecutor.kt`,
`Executor.kt`). **No file was modified.**

Dup tags: `[ALREADY-IN-AUDIT C5/C6/M10/M12/误报4]` = still present, not a new issue.

---

## CRITICAL

### [SEVERITY: CRITICAL] `hubBaseCapacity` is never added to pool capacity → `power.hub-base-capacity` is a silent no-op
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerNetworkManager.kt:167-179`
- status: CONFIRMED
- dup-tag: NEW
- symptom: A hub-gated grid only stores `Σ energy_capacity`. With the documented
  README example (`hub-base-capacity: 50000`, no `energy_capacity` blocks) capacity is
  **0**, so every generator deposit is truncated to 0 and no consumer can ever draw.
  `!grid` / `PowerGridEnergyManager.pool()` report `0/0`.
- evidence:
  - `:175` `if (status == PowerNetworkStatus.ACTIVE) capacity += hubBaseCapacity`
  - `:179` `results += PowerNetworkSnapshot(networkId++, keys, hubCount, status, snapshot.revision, identity, generation, capacity)`
  - `PowerNetworkModels.kt:28` `/** 电容节点贡献的储能总和 (B)；不含中枢基础容量，由能量管理器叠加。 */`
  - `PowerNetworkModels.kt:29` `val capacitorCapacity: Long = 0L`
  - `calculate()` is the **only** caller that builds `PowerNetworkSnapshot` (grep: no other construction site).
- root cause: the local `capacity` accumulator in `calculate()` already includes
  `hubBaseCapacity`, but the field it is assigned to is named `capacitorCapacity` and is
  documented + consumed as "capacitors only, hub base added by the energy manager". The
  manager side does the opposite and never adds it: `PowerGridEnergyManager.kt:66`
  `val capacity = network.capacitorCapacity`. The two halves each assume the other adds it,
  so `PowerGridEnergyManager.hubBaseCapacity` (`:32`, set by `ChoTenFuns.kt:145,281`) is
  written and never read by the capacity path. Note the comment at `:167-168` claims the
  value is always computed so non-ACTIVE networks "show theoretical capacity" — but
  `hubBaseCapacity` is only added *when ACTIVE*, contradicting that comment.
- fix: two-line change — pass the capacitor-only sum as the snapshot field and let the
  manager add the base once:
  `capacity = component.sumOf { it.energyCapacity }` in `calculate()`, and in
  `PowerGridEnergyManager.tick()` `val capacity = network.capacitorCapacity + hubBaseCapacity`
  (clamped ≥ 0). Alternatively keep `calculate()` as-is and rename the field, but then the
  manager must stop assuming the base is missing.

### [SEVERITY: CRITICAL] `PowerGridEnergyManager.tick()` mints generation: the first tick of any new/na-stable network `+= added` **and then** `+= generationPerTick`, and non-ACTIVE pools keep minting
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerGridEnergy.kt:82-115`
- status: CONFIRMED
- dup-tag: NEW
- symptom: (a) A pool whose `identity` changes every topology recompute (see next finding)
  is recreated with `stored = generationPerTick` every 20 ticks ≈ **free energy equal to
  the whole grid's per-tick output × (ticks/recompute-period)**, above and beyond
  `draw()`. (b) In the `else` branch a pool that receives orphan compensation is also
  charged a full generation tick in the same call, so orphan energy + new generation
  can exceed what one `tick()` should deliver.
- evidence:
  - `:84` `val stored = minOf(capacity, network.generationPerTick)`
  - `:92-95` `val room = capacity - created.stored` / `if (room > 0L) {` / `val added = minOf(room, remainingOrphaned)` / `created.stored += added`
  - `:104-113` `if (remainingOrphaned > 0L && pool.stored < capacity) {` … `pool.stored += added` … `} else if (pool.stored < capacity) {` / `pool.stored = minOf(capacity, pool.stored + network.generationPerTick)`
- root cause: the "new pool" branch both seeds one generation period (`:84`) and then
  tops up with orphan energy (`:90-97`), and the `else` branch does compensation
  (`:104-108`) *plus* a generation period (`:112-113`) in the same invocation. Both are
  expansions of an invariant-violating design: `stored` has no upper bound check against
  what generation actually produced this tick. Combined with the identity instability
  below, each recompute that renames a network re-runs `:82-88` and re-seeds a full
  `generationPerTick`.
- fix: make the seed branch start at `0` (`Pool(0L, capacity)`) and apply the *same*
  single generation step to every ACTIVE pool regardless of branch
  (`pool.stored = minOf(pool.stored + orphanAdded + generationPerTick, capacity)`),
  so compensation and generation are mutually exclusive paths, not additive. Better:
  keep a `lastTickAt` per pool and prorate.

---

## HIGH

### [SEVERITY: HIGH] `identity` is **not** stable: it is the min node key, so camera-adjacent networks rename themselves whenever a lower key loads → pool energy silently relocated/destroyed
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerNetworkManager.kt:176-179`
- status: CONFIRMED
- dup-tag: NEW (the KDoc/README claim that identity is stable is what is wrong)
- symptom: `AUDIT_REPORT.md:232` / 误报 4 asserts network merging is compensated. It is —
  but identity churn makes every recompute a fake "split+merge" cycle: adding a node with
  a smaller key to a live grid renames the pool, so the *old* pool becomes an orphan and
  its charge is dumped into whichever pool has room first (`pools.entries.filter { it.key !in live }`
  summed with **no attribution**), and the surviving pool is then treated as brand new
  (→ energy minting, previous finding). With a hub at a positive X and a connector at a
  negative X in the same grid, removing/adding one block flips the identity.
- evidence:
  - `:177-178` `// Stable across recomputes: the smallest node key identifies the network.` / `val identity = keys.minOf { it.toString() }`
  - `PowerNodeKey.kt:10` `override fun toString(): String = "$worldId:$x,$y,$z"`
  - `PowerTopologyService.kt:62` `if (!manager.apply(result)) manager.markAllDirty()` (a rejected result re-enters `calculate`, but identities are content-derived, so they only change when membership does — see the load/unload race below)
  - `PowerGridEnergy.kt:60-62` `var remainingOrphaned = pools.entries` / `.filter { it.key !in live }` / `.sumOf { it.value.stored }`
  - `PowerGridEnergy.kt:14-16` KDoc: "identity 在拓扑不变时稳定, 网络拆分/合并会换 identity, 旧池在下一轮清理时移除 (能量不跨网络迁移)"
- root cause: identity is derived from the lexicographically smallest *member key*, so any
  membership change at the low end of the key ordering (chunk load of an adjacent span, a
  placed connector to the "west", a machine node that sorts before the hub) renames a
  network that did not actually split. The orphan-recovery logic then treats its charge as
  loose energy and pours it into an arbitrary successor pool in `network.identity` sort
  order — for a genuine two-way split the charge lands **entirely in one half** and the
  other half starts at 0, i.e. the split is "compensated" only if you sum the halves.
- fix: derive identity from membership **content** that is invariant under node-key
  ordering changes, or better, persist a stable network uid keyed by the hub's
  `PowerNodeKey` + a generation counter, and migrate the pool on hub-equal merges:
  `merge(newIdentity) = pools.remove(oldIdentity)`. At minimum, document and enforce that
  orphan energy is split proportionally across succeeding networks
  (`added = orphan * networkNodes / totalNodes`) instead of first-come-first-served.

### [SEVERITY: HIGH] `tick()` gives LOSS whenever a grid needs a new hub **and** compensation: the `else` branch hands compensation to `pool.capacity` before the clamp
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerGridEnergy.kt:99-114`
- status: CONFIRMED
- dup-tag: NEW
- symptom: Removing one capacitor (capacity shrinks) while the grid holds orphan energy
  makes the surplus vanish silently: `:105` computes `room = capacity - pool.stored` from
  the **new** capacity, so a shrunken pool is first padded toward the new cap from orphan
  energy and only then clamped, double-counting the lost headroom. If an ACTIVE pool is
  refilled from an orphan pool that is *larger* than the new capacity, the delta is
  destroyed with no log.
- evidence:
  - `:100-108` `pool.capacity = capacity` … `if (remainingOrphaned > 0L && pool.stored < capacity) {` / `val added = minOf(capacity - pool.stored, remainingOrphaned)` / `pool.stored += added` / `remainingOrphaned -= added`
  - `:109-111` `// 容量收缩 (拆电容): 立即夹紧存量; 未满时继续充能` / `if (pool.stored > capacity) {` / `pool.stored = capacity`
  - `:118` `pools.keys.retainAll(seen)` — the unspent `remainingOrphaned` remainder is discarded at the end of the loop with **no warning and no accounting**.
- root cause: compensation is applied *before* the clamp and is bounded only by the
  destination's capacity, never by the source's identity. A remainder that no pool can
  absorb is dropped by `retainAll` without a log, so the documented "合并/拆分都不丢"
  invariant holds only when total capacity ≥ total orphan energy. Removing the last
  capacitor of a grid therefore deletes all stored energy with zero diagnostics.
- fix: after the loop, `if (remainingOrphaned > 0L) warning("power: $remainingOrphaned B of orphaned pool energy lost (no capacity)")`;
  move the clamp before the compensation; and skip compensation into a pool whose
  capacity just shrank below its stored value.

### [SEVERITY: HIGH] Energy is created across `/ctf reload` when `power.recompute-period` changes: `stop()` clears the pools, `start()` re-seeds from `generationPerTick`
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerTopologyService.kt:29-38`
- status: CONFIRMED
- dup-tag: NEW (adjacent to, but distinct from, C5's `restoreDirty` leak)
- symptom: Every reload that changes `power.recompute-period` (or toggles
  `power.enabled` off→on) calls `gridEnergy.clear()` and then re-runs `tick()` against the
  *stale* `manager.networks()`, whose `capacitorCapacity`/`generationPerTick` are still the
  last applied snapshot. The new pool is created with `stored = generationPerTick`
  (`PowerGridEnergy.kt:84`) → a free energy burst equal to one full generation period per
  reload, and the previous charge is destroyed. The same reload path also *duplicates*
  machines' cached energy because machine instances survive reload (`ChoTenFuns.kt:305-308`
  comment says the registry is deliberately kept) while the grid pool is wiped.
- evidence:
  - `PowerTopologyService.kt:36-37` `gridEnergy?.clear()` / `manager.clear()`
  - `PowerTopologyService.kt:23` `manager.markAllDirty()` (start), then `:41-43`
    `if (!running || !manager.hasDirtyNodes()) {` / `gridEnergy?.tick(manager.networks())`
  - `PowerGridEnergy.kt:165` `fun clear() = lock.write { pools.clear() }` — no compensation.
  - `ChoTenFuns.kt:286-288` `} else if (powerTopology == null || powerPeriod != period) {` / `if (powerTopology != null) stopPowerService()` / `initializePowerSystem()`
- root cause: `stop()` treats the pool table as owned ephemeral state (`gridEnergy?.clear()`)
  while `ChoTenFuns.kt:53` deliberately shares one `powerGridEnergy` instance across
  reloads ("跨 reload 共享"). The two intents contradict: the shared object is cleared by
  the per-reload service teardown, and the following `tick()` reseeds it with a full
  generation period because `pools[identity] == null`.
- fix: do not `clear()` the pool from `PowerTopologyService.stop()`; only clear on real
  DISABLE (`ChoTenFuns.shutdownPowerSystem`). If a fresh start must be forced, set a
  `reseed=false` flag so `PowerGridEnergy.tick`'s `pool == null` branch starts at `0L`.

### [SEVERITY: HIGH] `scheduleRecompute` blocks topology repair behind an in-flight async calculation (`calculationRunning`) and silently drops the dirty set on contention
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerTopologyService.kt:47-56`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `snapshotIfDirty()` **clears** `dirtyNodes` (`PowerNetworkManager.kt:69`). If a
  second recompute arrives while the first is still calculating, the new dirty set is
  never snapshotted; the early-return path at `:48-50` skips `snapshotIfDirty` entirely.
  Worse, the restoration path depends on `apply()` *succeeding*: on `apply()` failure
  `:62` calls `markAllDirty()`, which is correct — but on the `running == false` path
  `:64` restores only the *stale* snapshot. Simultaneously newly-placed nodes are only
  picked up after the compute round-trip completes. Under a churny world (machines
  loading/unloading every tick during a `/spreadplayers` or a world save) the grid can
  stay a full recompute behind indefinitely, with consumers reading `network(key) == null`
  and refusing to draw (`MachineBlockBehavior.kt:516`).
- evidence:
  - `:47` `if (!calculationRunning.compareAndSet(false, true)) {`
  - `:48-50` `gridEnergy?.tick(manager.networks())` / `return` (no `snapshotIfDirty`, no dirty flag for "recompute again")
  - `:51` `val snapshot = manager.snapshotIfDirty()`
  - `PowerNetworkManager.kt:67-70` `fun snapshotIfDirty(): PowerTopologySnapshot? = lock.write {` / `if (dirtyNodes.isEmpty()) return@write null` / `dirtyNodes.clear()`
  - `:62` `if (!manager.apply(result)) manager.markAllDirty()` (correct path — contrast with the drop path at `:47-50`)
- root cause: the dirty set is a consume-once queue but the consumer is guarded by a
  single-flight flag whose "busy" branch discards the pending signal instead of
  remembering it. Nodes registered during the window are lost from `dirtyNodes` only
  because `snapshotIfDirty` already took them; nodes registered *after* the snapshot but
  *before* `apply` are recovered by the revision check, and nodes that make it dirty
  while `calculationRunning` is held are recovered because `register()` adds to
  `dirtyNodes` — so the real hole is the missing "reschedule when the in-flight job
  finishes" edge, which only a `pendingRecompute` flag can supply.
- fix: add `private val pendingRecompute = AtomicBoolean(false)`; in the
  `compareAndSet` failure branch `pendingRecompute.set(true)`; in the
  `finally { calculationRunning.set(false) }` blocks (`:66-68`, `:74-76`) re-invoke
  `scheduleRecompute()` if `pendingRecompute.getAndSet(false)`.

---

## MEDIUM

### [SEVERITY: MEDIUM] `PowerTopologyService.scheduleRecompute` drives the cargo topology recompute, so `power.enabled: false` freezes all logistics topology
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerTopologyService.kt:83-86`
- status: CONFIRMED
- dup-tag: NEW (related to the C4 co-location note at `AUDIT_REPORT.md:134`, different mechanism and different line)
- symptom: With power disabled there is no `PowerTopologyService`, so this tick never
  runs; `CargoScheduler.start()` still consumes the dirty flag 20×/s
  (`CargoScheduler.kt:41` `if (consumeDirty()) { CargoNetworkManager.recompute() }`), so
  logistics topology itself keeps working — but any cargo node whose
  `notifyNodeLoaded`/`markDirty` lands through this path during the window is lost, and
  the *power* copy of the same heartbeat is the only place the two are coupled. The real
  defect is the layering: a power service owns a cargo call, so any future change to the
  power heartbeat silently changes cargo timing.
- evidence:
  - `:83-86` `// 物流拓扑: 节点增删标脏后按同一节拍重算 (并查集, 纯内存, 主线程直算)。` / `if (io.github.zzzyyylllty.chotenfun.cargo.CargoScheduler.consumeDirty()) {` / `io.github.zzzyyylllty.chotenfun.cargo.CargoNetworkManager.recompute()`
  - `CargoScheduler.kt:41-45` `if (consumeDirty()) {` / `runCatching { CargoNetworkManager.recompute() }`
- root cause: two independent heartbeats are registered (`ChoTenFuns.kt:177` and
  `PowerTopologyService.kt:24`) and both call `CargoNetworkManager.recompute()`; the
  power one only exists when power is enabled. Whoever consumes the `AtomicBoolean`
  first wins and the other is a no-op, which happens to work, but it means cargo
  recompute frequency is a function of the *power* config.
- fix: delete lines `:83-86` from `PowerTopologyService`; `CargoScheduler` already owns
  the heartbeat. This also removes two cross-module class references from the power
  service.

### [SEVERITY: MEDIUM] `restoreDirty` re-adds keys for nodes that no longer exist → `hasDirtyNodes()` latches true
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerNetworkManager.kt:61-63`
- status: CONFIRMED
- dup-tag: [ALREADY-IN-AUDIT C5]
- symptom: `stop()` → `manager.clear()` (`PowerTopologyService.kt:37`) then the
  orphaned async closure calls `restoreDirty(snapshot)` (`:64`) and every key from the
  pre-`stop` snapshot is pushed back into `dirtyNodes` of a manager whose `nodes` map is
  empty. Because `snapshotIfDirty()` only checks `dirtyNodes.isEmpty()`, the dead manager
  reports "dirty" forever (it is unreachable, so bounded — hence MEDIUM, not the HIGH the
  original report assigned).
- evidence:
  - `:62` `lock.write { dirtyNodes.addAll(snapshot.nodes.map { it.key }) }`
  - `PowerTopologyService.kt:61-65` `if (running) {` / `if (!manager.apply(result)) manager.markAllDirty()` / `} else {` / `manager.restoreDirty(snapshot)`
- root cause: the snapshot is pre-unregister membership and `restoreDirty` has no
  membership filter. Previously reported as C5; still present.
- fix: `lock.write { dirtyNodes.addAll(snapshot.nodes.map { it.key }.filter { it in nodes }) }`

### [SEVERITY: MEDIUM] Connectivity extraction re-introduces Θ(N²) with `minWith` on every component
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerNetworkManager.kt:145-149`
- status: CONFIRMED
- dup-tag: [ALREADY-IN-AUDIT C6]
- symptom: With k components over N nodes, `minWith(compareBy({worldId},{x},{y},{z}))`
  rescans all of `remaining` each round; all-isolated topology is Θ(N²) comparator calls
  plus a fresh `Comparator` allocation per round. This is exactly the sparse machine
  topology the spatial bucketing was added for.
- evidence:
  - `:145` `val remaining = orderedNodes.toMutableSet()`
  - `:148-149` `while (remaining.isNotEmpty()) {` / `val start = remaining.minWith(compareBy({ it.key.worldId }, { it.key.x }, { it.key.y }, { it.key.z }))`
- root cause: `orderedNodes` at `:103` is already sorted by the same comparator, so the
  minimum of `remaining` is simply the next unvisited element. Still present.
- fix: `for (start in orderedNodes) { if (!remaining.remove(start)) continue; …BFS… }`.

### [SEVERITY: MEDIUM] `calculate()` returns resolver-driven edges unconditionally in **both** directions → asymmetric/one-sided edges can split a component or fabricate connectivity
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerNetworkManager.kt:130-133`
- status: SUSPECTED (no resolver is registered in-tree today; `PowerConnectionResolvers` registry is public API)
- dup-tag: NEW
- symptom: A directional resolver (the plan's "远程电力提供器 … 由机器本身的 facing 决定"
  semantics, `plan/电力系统.md:54`) returns `B` as connected to `A` but not the reverse.
  `adjacency[A] = {B}` while `adjacency[B] = {}`; the BFS at `:154-160` starts from the
  lexicographically smallest node, so component membership depends on key ordering, and
  `resolveConnections(node, byWorld[...])` is called once per node with the **whole world**
  as candidates (`:131`) — O(N) per resolver node, O(N²) if several resolvers exist.
- evidence:
  - `:130-133` `resolver != null ->` / `resolver.resolveConnections(node, byWorld[node.key.worldId].orEmpty())` / `.mapNotNull { byKey[it] }` / `.toSet()`
  - `:157-159` `for (neighbor in adjacency[node].orEmpty()) {` / `if (remaining.remove(neighbor)) queue.addLast(neighbor)`
- root cause: the adjacency map is built as a directed relation (`orderedNodes.associateWith`)
  but consumed as undirected (`remaining.remove(neighbor)` only walks outgoing edges; a
  node whose only incident edge is *incoming* is never reached from the component that
  owns the other end, and vice versa). For symmetric policies this is invisible; for a
  directional resolver it is a correctness bug by construction.
- fix: symmetrise the relation after building
  (`for ((a, bs) in adj) for (b in bs) edges[b] += a`) or union-find over the edge list,
  and cap resolver candidate sets to their own `powerDistance` bucket.

### [SEVERITY: MEDIUM] `registerMachineNode` hardcodes `defaultPowerDistance`, and machine node type is re-derived from a registry that reload may have emptied → nodes disconnect after reload
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerNodeBlockBehavior.kt:152-166`
- status: CONFIRMED
- dup-tag: NEW
- symptom: Machine grid registration uses `PowerBlockBehaviors.defaultPowerDistance`
  (a single global scalar) rather than anything from the machine definition. A server
  configuring `power.default-power-distance: 0` (the documented `LOAD` fallback when the
  key is absent — `ChoTenFuns.kt:63-66` warns "nodes without an explicit power_distance
  will never connect") gets **every machine with `powerDistance = 0`**, hence
  `supportsBasicDistanceEdges() == false` (`PowerNode.kt:23`), hence
  `EuclideanPowerEdgePolicy.connects` returns `false` at `PowerEdgePolicy.kt:11` — machines
  silently never receive power while power_node blocks with an explicit distance work.
- evidence:
  - `:152-153` `fun registerMachineNode(key: PowerNodeKey) {` / `manager?.register(PowerNode(key, PowerNodeType.CONSUMER, PowerBlockBehaviors.defaultPowerDistance))`
  - `:164-165` `fun registerMachineNode(key: PowerNodeKey, type: PowerNodeType) {` / `manager?.register(PowerNode(key, type, PowerBlockBehaviors.defaultPowerDistance))`
  - `PowerNode.kt:23` `fun supportsBasicDistanceEdges(): Boolean = type.usesBasicDistanceEdges && powerDistance > 0`
  - `PowerEdgePolicy.kt:11` `if (!first.supportsBasicDistanceEdges() || !second.supportsBasicDistanceEdges()) return false`
  - `CargoBlockBehavior.kt:187` `PowerNodeBridge.registerMachineNode(PowerNodeKey(k.worldId, k.x, k.y, k.z))` — cargo hubs use the same 1-arg form
- root cause: machine and cargo-hub nodes have no configurable grid distance at all; they
  inherit one process-wide value that can legitimately be `0`. There is no warning, no
  per-machine override, and no validation that a registered node can actually form an
  edge. Additionally the *type* (GENERATOR vs CONSUMER) is read from
  `MachineDefinitionRegistry` at registration time (`PowerNodeBlockBehavior.kt:267`,
  `MachineBlockBehavior.kt:228`); `AUDIT_REPORT.md M7` documents that a bad YAML reload
  clears the definition registry, so machines re-registered in that window become
  CONSUMER and their generation is then silently mis-classified.
- fix: add `energy.power-distance` to `MachineDefinition` (default `power.default-power-distance`,
  clamped ≥ 1) and pass it through `registerMachineNode(key, type, distance)`; emit a
  one-time warning when a machine node is registered with `powerDistance == 0`.

### [SEVERITY: MEDIUM] `registerExistingNodes` re-runs a 4096-position-per-section scan on every enable **and** every reload, and is called up to 3× per enable
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerNodeBlockBehavior.kt:184-221,292-315`
- status: CONFIRMED
- dup-tag: [ALREADY-IN-AUDIT M12] (M12 covers duplicate invocation; the NEW part below is that the palette pre-filter cannot skip a fully-placed node section and there is no memo)
- symptom: For each loaded chunk whose sections contain *any* power node, the inner
  triple loop runs 4096 `container.get(x,y,z)` + a `behavior().getFirst(...)` reflection-ish
  lookup each (`:305-307`) — 24 sections × 4096 = 98 304 per chunk, per invocation, on
  the main thread during `ENABLE`. Called at `ChoTenFuns.kt:155`, again at `:183`, and
  again at `:292` on the reload path that does not restart the service.
- evidence:
  - `:207` `for (world in Bukkit.getWorlds()) {`
  - `:218-221` `for (target in targets) {` / `registerChunkNodes(…)` / `}` / `finishScan()`
  - `:296-307` `for (section in sections) {` … `for (y in 0 until 16) for (z in 0 until 16) for (x in 0 until 16) {` / `val state = runCatching { container.get(x, y, z) }.getOrNull() ?: continue`
  - `:251` `val ceChunk = runCatching { ceWorld.getChunkAtIfLoaded(chunkX, chunkZ) }.getOrNull() ?: return`
- root cause: there is no per-chunk "already scanned" memo, so the cost repeats; and the
  palette pre-filter at `:300-301` legitimately returns true for any section that has one
  power node, which is the common case for a machine room — so the optimization rarely
  engages. Also `runCatching` inside the innermost loop allocates a `Result` per position.
- fix: keep a `mutableSetOf<Long>(chunkKey)` of migrated chunk keys (world uid + packed
  chunk pos) inside `PowerNodeBridge` (or a `WeakHashMap<World, MutableSet<Long>>`), skip
  the whole `migrateLegacyNodes` body once the chunk is memoized, and only *re-register*
  block entities (cheap, `ceChunk.blockEntities()`). Move the outer `runCatching` outside
  the `y/z/x` loops.

### [SEVERITY: MEDIUM] Node registration can be permanently lost: `onLoad` fires before `PowerNodeBridge.manager` exists and the compensating scan fakes the node type
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerNodeBlockBehavior.kt:250-290`
- status: SUSPECTED (depends on CE's chunk-activation ordering vs. TabooLib `ENABLE`)
- dup-tag: NEW (the C4 report covers the *cargo* scan; this is the power/machine scan)
- symptom: Every pre-existing node relies on `registerExistingNodes` because CE
  activates chunks before this plugin's `ENABLE` (`README-power.md:36`), and
  `PowerTopologyService.start()` sets `PowerNodeBridge.manager` in `ENABLE`. The scan
  reconstructs the node from the *behavior object* (`:255-258` `behavior` +
  `register(world, blockEntity.pos, behavior)`), which is correct — but the machine path
  reconstructs from the **definition registry** (`:267`) instead of from the block's own
  config (`node_type` is stored on `MachineBlockBehavior` as `joinsGrid` only, `:180-181`),
  and the generator/consumer decision is then re-derived. If the definition registry is
  empty or stale at scan time the node is registered as CONSUMER even when the block
  config said otherwise; and if `manager` is set later than the scan (or `power.enabled`
  flips), `manager?.register` is a silent no-op with no retry.
- evidence:
  - `:255-258` `val behavior = blockEntity.blockState.behavior().getFirst(PowerNodeBlockBehavior::class.java)` / `if (behavior != null) {` / `register(world, blockEntity.pos, behavior)` / `registered.incrementAndGet()`
  - `:265-271` `val machineBehavior = …getFirst(…MachineBlockBehavior::class.java)` / `if (machineBehavior != null && machineBehavior.joinsGrid) {` / `val machineNodeType = if (…MachineDefinitionRegistry.find(machineBehavior.machineId)?.type?.isGenerator == true) {`
  - `:131` `manager?.register(` / `:153` `manager?.register(PowerNode(key, PowerNodeType.CONSUMER, PowerBlockBehaviors.defaultPowerDistance))` — `manager == null` = silent drop
  - `:185` `val manager = manager ?: return` — the `registerExistingNodes` early return also gates the cargo pass (see the next finding)
- root cause: `PowerNodeBridge.register` swallows the "no manager yet" case instead of
  queueing the node for replay, and the machine path does not read the authoritative
  per-block config. `registered.incrementAndGet()` is also incremented on every scan even
  when `register` was a no-op, so the log line reporting "N nodes registered" is
  unreliable (`:200`).
- fix: have `PowerNodeBridge` buffer `(worldId, pos, behavior)` in a
  `ConcurrentLinkedQueue` when `manager == null` and drain it in
  `PowerTopologyService.start()` right after `PowerNodeBridge.manager = manager`; add a
  `val nodeType: PowerNodeType` field to `MachineBlockBehavior` derived from `node_type`
  and use it in the scan instead of `MachineDefinitionRegistry`.

### [SEVERITY: MEDIUM] `power.enabled: false` blocks the *cargo* backfill pass, contradicting the stated intent
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerNodeBlockBehavior.kt:184-187,277-284`
- status: CONFIRMED
- dup-tag: [ALREADY-IN-AUDIT C4] (sub-defect at `AUDIT_REPORT.md:134`)
- symptom: `registerExistingNodes()` returns at `:185` before any branch when
  `PowerNodeBridge.manager == null`, which is exactly the case when `power.enabled: false`
  (`PowerTopologyService` is never constructed, so `manager` is never assigned). The
  cargo backfill at `:278-283` therefore never runs with power disabled, while
  `ChoTenFuns.kt:180-183` claims "内部各分支已判空" and cargo is deliberately power-independent
  (`CargoScheduler.kt:9`).
- evidence:
  - `:185` `val manager = manager ?: return`
  - `:277-283` `// 物流节点: 同样的 pre-ENABLE 生命周期问题 -> 补注册 (真实参数 + 中枢电力节点)。` / `val cargoBehavior = …getFirst(…CargoBlockBehavior::class.java)` / `if (cargoBehavior != null) {` / `CargoExistingNodeScan.registerNode(…)`
  - `ChoTenFuns.kt:142` `fun initializePowerSystem() {        if (!config.getBoolean("power.enabled", true)) return`
- root cause: a single early return gates three logically independent passes. Still present.
- fix: replace `:185` with `val manager = manager` and gate only the power-specific work
  (`:255-258`, `:289`, `:198-201`) on `manager != null`, leaving the cargo pass and
  `migrateLegacyNodes` reachable.

### [SEVERITY: MEDIUM] Fuel is consumed even when the grid cannot accept the energy → generator burns fuel for zero output (energy destroyed at the source)
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineProcessor.kt:357-373`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `generateToGrid` returns the **accepted** amount (`PowerGridEnergy.kt:144-155`,
  `room = pool.capacity - pool.stored; if (room <= 0L) return 0L`) and the return value is
  discarded at `:312` / `MachineType.kt:409`. A coal generator with no valid grid (hub
  unloaded → `manager.network(key) == null` → `MachineBlockBehavior.kt:524` returns 0,
  or pool full) burns a whole coal block (1600 ticks) generating into nothing. Because
  `hubBaseCapacity` is effectively 0 (first finding) the pool is *always* full at 0 for a
  hub-only grid, so **every generator in the default configuration destroys 100% of its
  fuel**.
- evidence:
  - `:311-314` `if (generated > 0L) {` / `machine.environment.generateToGrid(machine.key, generated)` / `context.generate(generated)` — return value ignored at both sites
  - `:361` `if (!machine.access.consume(slot.index, 1)) continue` — fuel consumed *before* any grid check
  - `MachineBlockBehavior.kt:526` `return ChoTenFun.powerGridEnergy.deposit(network.identity, amount)`
  - `PowerGridEnergy.kt:149-151` `val room = pool.capacity - pool.stored` / `if (room <= 0L) return 0L` / `val added = minOf(room, amount)`
- root cause: `generateToGrid` is specified as "injects at most `amount`, returns the
  accepted part" but no caller checks the accepted part, so a full/absent grid behaves
  exactly like a burning generator that works — the fuel item is already gone by the time
  the burn starts, and `generationPerTick` (the *configured* value, per the comment at
  `MachineType.kt:218-220`) is reported as if it were produced.
- fix: in `driveGenerator`'s ignition branch, pre-check grid acceptance
  (`val probe = environment.generateToGrid(key, 0)` is 0-amount, so instead expose
  `gridFreeCapacity(key): Long`) and, if it is 0, hold the fuel (`return` with
  `MachineStatus.NO_POWER`) instead of igniting; or refund the fuel item when the burn
  period produced nothing.

### [SEVERITY: MEDIUM] Capacitor storage is unreachable: `PowerGridEnergyManager` has no per-network accumulator, so a capacitor's charge is the pool's charge minus the hub base — and it belongs to the whole grid
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerGridEnergy.kt:22-32,126-135`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `pool(identity)` cannot answer "how much is stored in capacitor X"; `!grid`
  shows one aggregate number and the merge/split path can move a capacitor's charge to a
  different grid (via `remainingOrphaned`). README-power.md:26-28 promises capacitors
  "add `energy_capacity` B of pool capacity" only, so this is arguably by design — but it
  means removing *any* capacitor can free room that the *whole grid's* charge occupies,
  and the clamp at `:110-111` then deletes real energy without attribution. Flagged as
  MEDIUM because it amplifies the two CRITICAL/HIGH findings above rather than being
  independently exploitable.
- evidence:
  - `:24-28` `data class GridPool(` / `val stored: Long,` / `val capacity: Long,` / `val generationPerTick: Long` / `)` — no per-node breakdown
  - `:66` `val capacity = network.capacitorCapacity`
  - `:110-111` `if (pool.stored > capacity) {` / `pool.stored = capacity`
- root cause: the pool is keyed solely by network identity with a single `stored` scalar,
  so individual capacitor charge is unrepresentable. Combined with identity churn it
  makes charge ownership undefined.
- fix: store `storedByNode: MutableMap<PowerNodeKey, Long>` (or at least a
  `hubCharge`/`capacitorCharge` split) and clamp per contributor; the aggregate becomes a
  derived sum.

---

## LOW

### [SEVERITY: LOW] `restoreDirty` is also used on the exception path, so a `calculate` failure pins the dirty set and re-runs the same failing compute every tick
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerTopologyService.kt:70-79`
- status: CONFIRMED
- dup-tag: NEW
- symptom: If `calculate` throws deterministically (a resolver throwing, a malformed
  `powerDistance`, OOM-adjacent `Long` overflow in bucketing), the snapshot is restored as
  dirty, `calculationRunning` is cleared, and the **next** period re-enters with the same
  input: an infinite retry loop that also spams the log via `throw throwable`.
- evidence:
  - `:70-78` `} catch (throwable: Throwable) {` / `submit {` / `try {` / `manager.restoreDirty(snapshot)` / `} finally {` / `calculationRunning.set(false)` / `}` / `throw throwable`
- root cause: no failure counter/backoff; `restoreDirty` is used both for the "service
  stopped" case (legitimate) and for the "compute failed" case (should back off).
- fix: count consecutive failures per manager; after N remove the offending nodes
  (`dirtyNodes` minus the failing subset) or stop restoring and log one
  `warning` per failure class.

### [SEVERITY: LOW] Folia scan completion uses a raw `AtomicInteger` in `finally` — an exception in `registerChunkNodes` that escapes `runCatching` still decrements, but `finishScan` may run on a region thread
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerNodeBlockBehavior.kt:231-247`
- status: SUSPECTED
- dup-tag: [ALREADY-IN-AUDIT M10] (M10's "pending never reaches 0" concern is already fixed by the `finally`; the remaining issue is *where* `finishScan` runs)
- symptom: `finishScan()` (`:195-202`) calls `manager.markAllDirty()` and `info(...)` from
  whichever region thread finished last; `markAllDirty` is lock-protected (safe), but
  `info` and the `markAllDirty` storm all fire on a region thread while
  `PowerTopologyService`'s main-thread tick may be mid-`snapshotIfDirty`. Not a data race
  (all guarded), but the log ordering and `registered`/`migrated` counters are
  racy-by-construction.
- evidence:
  - `:240-241` `if (pending.decrementAndGet() == 0) finishScan()` (inside the region task)
  - `:198-201` `if (registered.get() > 0 || migrated.get() > 0) {` / `manager.markAllDirty()` / `info("[ChoTenFuns] Power node scan: …")`
  - `:243-246` `.onFailure { … if (pending.decrementAndGet() == 0) finishScan() }` — a second path to `finishScan`, and the `runCatching` at `:233` can decrement **twice** if `execute` throws after the task was accepted
- root cause: exactly-once completion is expressed with a shared counter and no
  once-guard; the exception path decrements in addition to the task's own `finally` when
  `execute` fails *after* scheduling.
- fix: wrap `finishScan` in an `AtomicBoolean` once-guard (`if (!done.compareAndSet(false,true)) return`)
  and move the actual work to `submit(async = false) { … }` so `info`/`markAllDirty`
  run on the main/global thread.

### [SEVERITY: LOW] `registerExistingNodes` reads `world.loadedChunks` and CE chunk state on the calling thread; on Folia that enumeration is region-unsafe
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerNodeBlockBehavior.kt:205-215`
- status: SUSPECTED
- dup-tag: NEW
- symptom: The `Target` collection loop runs on the caller's thread (main, or the Folia
  global region thread during `ENABLE`) and iterates `world.loadedChunks`, which on Folia
  is a region-owned collection. Only the *per-chunk* reads were moved into region tasks
  (`:234-236`); the enumeration itself was not.
- evidence:
  - `:207-213` `for (world in Bukkit.getWorlds()) {` / `val ceWorld = runCatching {` / `net.momirealms.craftengine.bukkit.api.BukkitAdaptor.adapt(world).storageWorld()` / `}.getOrNull() ?: continue` / `for (chunk in world.loadedChunks) {` / `targets.add(Target(world, ceWorld, chunk.x, chunk.z))`
- root cause: the Folia hop was applied at the wrong granularity (per chunk instead of
  around the whole enumeration).
- fix: on Folia, iterate `world.loadedChunks` inside a
  `Bukkit.getGlobalRegionScheduler().run(plugin) {}` or use CE's own per-chunk API, and
  collect the target list only from CE's `loadedChunkMap` snapshot (`CEWorld.isChunkLoaded`
  / `getChunkAtIfLoaded`), which is a `ConcurrentChainedLong2ReferenceHashTable`.

### [SEVERITY: LOW] A generator machine is never `isConsumer`, so `storedEnergy` is silently reset to 0 yet persisted — the machine UI shows 0% for a machine that declares `energy.capacity`
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineProcessor.kt:100-109`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `def.energyCapacity` defaults to `0L` for generators only when built via
  `MachineDefinition.generator(...)` (`MachineDefinition.kt:263`); a generator authored with
  the generic `energy: { capacity: 5000 }` block (the same schema `electric.yml:48-52`
  uses for consumers) gets `energyCapacity = 5000` but `type.isConsumer == false`, so it is
  clamped to `storedEnergy = 0` every tick at `:100-101` and can never buffer. It is not a
  conservation violation (the energy is never gained), but it makes the documented
  `capacity` field a no-op for `solar`/`fuel`/`dynamic` and the UI/comparator read 0.
- evidence:
  - `:100-101` `if (state.storedEnergy > def.energyCapacity) {` / `state.storedEnergy = def.energyCapacity`
  - `:103` `if (type.isConsumer && state.storedEnergy < def.energyCapacity && drawBudget > 0) {`
  - `MachineType.kt:80` `val isConsumer: Boolean get() = energyRole == MachineEnergyRole.CONSUMER`
  - `MachineDefinition.kt:255` comment `[maxDrawPerTick] 默认 0 —— 发电机不主动从电网取电`
- root cause: `electric.yml:20` documents "capacity … 发电机默认 0" — but nothing enforces
  it, and nothing warns when a generator declares a non-zero capacity it can never use.
- fix: warn once when a generator definition has `energyCapacity > 0`, then coerce it to
  `0L` in the definition factory so the UI reports a truthful 0%.

---

## Non-issues verified

- **`EuclideanPowerEdgePolicy` negative-coordinate / overflow safety** (`PowerEdgePolicy.kt:12-17`):
  `dx/dy/dz` are widened with `.toLong()` before squaring, so no `Int` overflow; `range` is
  `minOf(...).toLong()` and `range * range` cannot overflow for `powerDistance ≤ Int.MAX_VALUE`
  only up to ~3e9 — an `Int.MAX_VALUE` `power_distance` would overflow `range*range` in
  `Long` at 4.6e18 > 4.6e18… actually `(2^31)^2 = 4.6e18 < 9.2e18`, so it is safe. World
  ids are compared before the distance test. Correct.
- **Spatial bucketing correctness** (`PowerNetworkManager.kt:113-143,184-207`): cells are
  keyed by `(floorDiv(x, maxDistance), floorDiv(z, maxDistance))`, each node scans
  `ceilDiv(node.powerDistance, maxDistance)` cells in each direction, which is a
  conservative **upper** bound on the reachable cells, and the exact
  `edgePolicy.connects` re-filters. `floorDiv`/`ceilDiv` are `Math.floorDiv`-based, so
  negative coordinates bucket symmetrically (`-1` and `0` land in adjacent cells). Verified
  with the boundary case in `PowerNetworkManagerTest.kt:115-128`. Correct.
- **Revision protocol** (`PowerNetworkManager.kt:33-51,67-82`): `register`/`unregister`/
  `clear` all bump `revision`; `apply` rejects stale results with `result.revision != revision`
  and `PowerTopologyService` converts rejection into `markAllDirty()` (`:62`). A node
  registered during the async window is therefore never lost from the *manager*
  (only its dirty mark can be, which is the separate MEDIUM finding above). Correct.
- **`revision++` does not increment when `old === node`** (`:36`): re-registering the same
  instance is a no-op, which is what makes `snapshotIfDirty`/`apply` idempotent for
  `registerMachineNode` being called from both `onLoad` and the scan. Correct.
- **`PowerGridEnergyManager` lock discipline** (`PowerGridEnergy.kt:126-155`): `draw` and
  `deposit` do read-modify-write *inside* `lock.write`, `taken` is clamped to `pool.stored`,
  `stored` can never go negative, and `room <= 0` short-circuits. No double-draw, no
  negative stored value, no `Long` overflow (`minOf`/`+` are bounded by `capacity`).
  Correct — unlike the reported `MachineProcessor` zero-budget bug (`AUDIT_REPORT.md:246`),
  which is fixed.
- **`draw`/`deposit` refuse non-ACTIVE networks** (`:130`, `:148`): `MISSING_HUB` and
  `HUB_CONFLICT` grids cannot be drained or filled, matching `README-power.md:31`
  ("pools hold their charge but neither generate nor discharge"). Correct.
- **`Connectivity` BFS cannot infinite-loop**: `remaining.remove(neighbor)` gates
  enqueueing (`:158`), so each node is visited once even with self-edges; `it !== node`
  at `:140` prevents a node from being its own neighbour in the bucket path. Correct.
- **`PowerNode.init` invariants** (`PowerNode.kt:17-21`): negative `powerDistance`,
  `generationRate`, `energyCapacity` are rejected at construction, and
  `PowerNodeBlockBehavior.Factory` additionally `coerceAtLeast(0)` each field
  (`:93,96,97`), so a bad YAML cannot produce a negative-capacity node. Correct.
- **CE palette pre-filter is conservative** (`PowerNodeBlockBehavior.kt:300-302`):
  checked all four `Palette` implementations — `SingularPalette.hasAny`
  (`SingularPalette.java:40-46`, throws on uninitialized → caught by the surrounding
  `runCatching` → `getOrDefault(false)` → safe skip because an uninitialized palette has
  no blocks), `ArrayPalette` (`:79-86`), `BiMapPalette` (`:69-76`) and `IdListPalette`
  (`:28-30`, returns `true` always). None can return a false negative. Correct.
- **CE unload pairing** (`BlockEntityController.java:80-91`): `onLoad`/`onUnload` are
  documented as a pair, and `onUnload` also runs for removal in an active chunk, so
  `PowerNodeBlockEntityController.onUnload`/`onRemove` (`:346-354`) both unregister and
  the second call is a no-op (`unregister` checks `nodes.remove(key) != null`).
  Chunk unload correctly disconnects the grid, as `README-power.md:37` promises.
  The original audit's "`onNodeUnloaded` vs `saveCustomData` ordering" caveat
  (`AUDIT_REPORT.md:293`) does **not** affect power: `saveCustomData` (`:356-358`) writes
  nothing.
- **`PowerBlockBehaviors.register` is reload-idempotent** (`:33-49`): CE throws on a
  duplicate key, the catch falls back to `BuiltInRegistries.BLOCK_BEHAVIOR_TYPE.getValue`,
  and the two scalars (`defaultPowerDistance`, `powerEnabled`) are refreshed every call.
  Matches `AUDIT_REPORT.md:249`. Correct.
- **`PowerTopologyService.start`/`stop` handle pairing** (`:19-38`): `task` is stored and
  `cancel()`ed, and `PowerNodeBridge.manager` is only nulled when it is *this* manager
  (`if (PowerNodeBridge.manager === manager)`), so a reload that builds a new service
  cannot be un-linked by the old one's `stop()`. This is the correct pattern that
  `MachineScheduler` (C1) lacks.
- **`PowerTopologyService.stop()` clears `gridEnergy` before `manager.clear()`** (`:36-37`):
  ordering is harmless (both are independent lock-protected maps), and `draw`/`deposit`
  consult `pools` first, so a mid-stop consumer gets 0 rather than a stale value. Correct.
- **Resource configs** (`resources/machines/electric.yml`, `generators/basic.yml`):
  checked every `energy:`/`generation:` value for sign and for internal consistency. All
  `capacity`, `max-draw`, `idle-drain`, `idle-timeout`, `per-tick`, `burn` are non-negative;
  `generators/basic.yml:14-27` fuel list entries all have `burn > 0`; the map-form fuels
  (`:51-62`) use the documented `item:`-omitted shorthand. `solar_generator`
  (`:77-90`) declares `night-factor: 0.0` which is handled by `SolarMachineHandler:401`
  (`factor <= 0.0 → BLOCKED`). No negative or unbounded value found. Correct.
- **`plan/电力系统.md` vs implementation scope**: the plan documents 3-D basic connectors,
  a required hub, hub-conflict disable, and matrix/remote geometry. Implementation matches
  for hubs/connectors/hub-conflict; matrix and remote are explicitly inert
  (`README-power.md:20,40`) and the factory warns at `PowerNodeBlockBehavior.kt:87-91`.
  This is a documented gap, not a defect. `plan/电力机器.md` duplicates the
  "标准机器" heading (`:5` and `:11`) — cosmetic, not a code issue.
