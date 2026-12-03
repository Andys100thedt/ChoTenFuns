# Adversarial verification — `scan-power.md` + `scan-cargo.md`

Verifier pass. Every line quoted below was read from disk by me; line numbers were re-derived and
do not come from the reports. No source file was modified. Only this file was written.

Method note: for every claim I first tried to **refute** it by reading the surrounding code and, for
CE-ordering claims, the CraftEngine sources under `E:\craft-engine`
(`CEChunk.java`, `BlockEntityController.java`, `BlockEntity.java`, `DefaultBlockEntitySerializer.java`,
`DefaultChunkSerializer.java`, `BukkitWorldManager.java`, `AsyncStorage.java`,
`LifecycleCachedStorage.java`, `BukkitStorageAdaptor.java`, `common-files/src/main/resources/config.yml`).

Independent structural finding that both reports missed and that drives most of the cargo verdicts:

```
CargoBlockBehavior.kt:71-72   final override fun createBlockEntityController(blockEntity: BlockEntity): BlockEntityController =
                                  CargoBlockEntityController(blockEntity, this)
```
The controller is created **once per `BlockEntity` object**, and CE persists that object across chunk
unload. `CEChunk.activateAllBlockEntities()` therefore returns early on re-load:

```
CEChunk.java:507-508   public void activateAllBlockEntities() {
                           if (this.activated) return;
```
```
CEChunk.java:537-539   e.setValid(false);
                       try {
                           e.controller.onUnload();
```
```
CEChunk.java:704-706   if (!blockEntity.isValid()) {
                           this.blockEntities.remove(pos.asLong());
                           return null;
```
and no production path re-creates a live `BlockEntity` (`setBlockEntity` is only called from
`CEChunk.java:92` (deserialize) and `:474` (`addBlockEntity`)). Consequence: after a chunk unload
`CargoBlockEntityController.key` is `null`, so `onTick()` (`CargoBlockBehavior.kt:222`
`val k = key ?: return`) and `saveCustomData` → `dispatchSave(data, key)` (`:227`, and
`:120-121` `if (key == null) return`) are permanently dead for that controller, and `onLoad` is never
called again. This is a bigger issue than most of the individual cargo findings and changes several
severities below.

---

## 1 `hubBaseCapacity` / `capacitorCapacity` — capacity definition
- verdict: **CONFIRMED** (the `hubBaseCapacity` hand-off is correct; the report's "double-counted" half is WRONG)
- severity: **LOW** (field naming / documentation only; the report's CRITICAL and its user-visible symptom are wrong)
- evidence:
  - `PowerNetworkManager.kt:171-175`
    `for (node in component) {` … `capacity += node.energyCapacity` … `if (status == PowerNetworkStatus.ACTIVE) capacity += hubBaseCapacity`
  - `PowerNetworkManager.kt:179` `results += PowerNetworkSnapshot(networkId++, keys, hubCount, status, snapshot.revision, identity, generation, capacity)`
  - `PowerNetworkModels.kt:28-29` `/** 电容节点贡献的储能总和 (B)；不含中枢基础容量，由能量管理器叠加。 */` / `val capacitorCapacity: Long = 0L`
  - `PowerGridEnergy.kt:66` `val capacity = network.capacitorCapacity`
  - `PowerGridEnergy.kt:32` `private var hubBaseCapacity: Long = 0L`; `:35-40` `fun setHubBaseCapacity(...)`; `:42` `fun hubBaseCapacity(): Long` — write/read helpers only
- why: The pool capacity ends up being exactly
  `Σ node.energyCapacity + hubBaseCapacity (only when ACTIVE)` — i.e. what the README promises.
  `hubBaseCapacity` is **not** a no-op and **not** double-counted: `calculate()` adds it once and
  `tick()` never adds it again, so the pipeline is arithmetically correct. What is genuinely wrong is
  (a) the field name/doc (`capacitorCapacity` claims "中枢基础容量由能量管理器叠加" — false, nothing
  adds it) and (b) `capacity` is over-reported for non-ACTIVE grids *without* the base, which
  contradicts the comment at `:167-168` ("值始终计算"). The report's CRITICAL symptom ("README example
  → capacity 0") only reproduces if the operator *also* omits `power.hub-base-capacity`, i.e. it is a
  config error, not a code defect.
- minimal fix: rename the field to `poolCapacity` (or fix the KDoc) and decide one owner for the base;
  no behavioural change needed.

---

## 2 `PowerGridEnergy.tick()` "mints energy"
- verdict: **MIS-SEVERITY(CRITICAL → LOW)** — the mechanism is real in two narrow cases, the premise is wrong
- severity: **LOW**
- evidence:
  - `PowerGridEnergy.kt:84` `val stored = minOf(capacity, network.generationPerTick)`
  - `PowerGridEnergy.kt:90-96` `if (remainingOrphaned > 0L) { val room = capacity - created.stored; if (room > 0L) { val added = minOf(room, remainingOrphaned); created.stored += added; remainingOrphaned -= added`
  - `PowerGridEnergy.kt:104-113` `if (remainingOrphaned > 0L && pool.stored < capacity) {` … `} else if (pool.stored < capacity) { pool.stored = minOf(capacity, pool.stored + network.generationPerTick)`
- why: The report is **wrong that compensation and generation are both credited in the `else`
  branch** — look at the braces: the generation step is the `else` *arm of the same `if`*
  (`:104` … `:112`), so a pool that received orphan energy does **not** also get
  `generationPerTick` in that call. Net credit per tick is therefore ≤ `max(orphan, generationPerTick)`,
  and the "orphan + new generation in the same tick" claim is refuted by the code. Two real
  (small) minting paths remain: (a) the seed at `:84` is not attributable to elapsed time — a pool
  created mid-cycle receives a full period's generation at the very next tick; (b) the `<= capacity`
  test at `:112` means a pool that is *exactly* full never accumulates (harmless). Both are bounded by
  `generationPerTick` (default tens, not "the whole grid's output × ticks") and both `deposit`/`draw`
  clamp.
- minimal fix: stamp `createdAtTick` and prorate, or seed at `0L` and let the generation step run
  once (which is what the `else` branch already does for existing pools).

---

## 3 `identity` = smallest node key is unstable
- verdict: **CONFIRMED** (mechanism), **MIS-SEVERITY(HIGH → LOW)** (consequence)
- severity: **LOW**
- evidence:
  - `PowerNetworkManager.kt:177-178` `// Stable across recomputes: the smallest node key identifies the network.` / `val identity = keys.minOf { it.toString() }`
  - `PowerNodeKey.kt` `override fun toString(): String = "$worldId:$x,$y,$z"` (string ordering, so `-5` sorts before `10`)
  - `PowerGridEnergy.kt:60-62` `var remainingOrphaned = pools.entries.filter { it.key !in live }.sumOf { it.value.stored }`
  - `PowerGridEnergy.kt:64` `for (network in networks.sortedBy { it.identity })` — first-fit compensation
- why: The mechanism is exactly as described: `.toString()` ordering means adding a lower-sorting
  member (negative coordinate, or a different chunk of the same world UUID) renames a network that did
  not split. The **user-visible consequence is smaller than claimed**: I could not construct any path
  that *destroys* charge — a renamed network becomes an orphan pool, its stored value is summed into
  `remainingOrphaned`, and (the k-th pool is visited in identity order, one pool per network) it is
  re-injected; the only loss is the leftover when `Σ new capacity < Σ old stored`, and capacity itself
  does not change on a pure rename, so no loss. What does happen is **unattributed redistribution**
  (charge can land in a different network of a real split) plus the one-period free seed from item 2.
- minimal fix: key the pool by the hub node key (`component.firstOrNull { it.type == HUB }?.key`) with
  a membership hash fallback, and split `remainingOrphaned` proportionally.

---

## 4 `scheduleRecompute` drops the dirty signal on single-flight contention
- verdict: **WRONG** (as a "lost recompute")
- severity: **NONE**
- evidence:
  - `PowerTopologyService.kt:41` `if (!running || !manager.hasDirtyNodes()) {`
  - `PowerTopologyService.kt:47-50` `if (!calculationRunning.compareAndSet(false, true)) {` / `gridEnergy?.tick(manager.networks())` / `return`
  - `PowerNetworkManager.kt:53-55` `fun markDirty(key: PowerNodeKey) { lock.write { dirtyNodes.add(key) } }`
  - `PowerNetworkManager.kt:36-39` `if (old != node) { revision++; dirtyNodes.add(node.key) }`
- why: The premise "the dirty set is consume-once and the busy branch discards it" is false. The
  consume (`PowerNetworkManager.kt:67-71` `snapshotIfDirty`) happens **after** the guard, so a node
  registered while a calculation is in flight sets `nodes[key]` **and** `dirtyNodes`, and
  `hasDirtyNodes()` is still true on the next period → the next recompute runs. Nothing is lost; the
  worst case is one period of latency, which the comment at `:45-46` states as the design intent.
  (The report's own "root cause" paragraph admits this, then still files it HIGH.)
- minimal fix: none required; a `pendingRecompute` flag would only reduce latency, not correctness.

---

## 5 clamp after compensation / `remainingOrphaned` discarded at `:118`
- verdict: **MIS-SEVERITY(HIGH → LOW)**
- severity: **LOW**
- evidence:
  - `PowerGridEnergy.kt:118` `pools.keys.retainAll(seen)`
  - `PowerGridEnergy.kt:109-113` `// 容量收缩 (拆电容): 立即夹紧存量; 未满时继续充能` / `if (pool.stored > capacity) { pool.stored = capacity } else if (pool.stored < capacity) { … }`
- why: Clamping a pool to a *shrunken* capacity is the documented, unavoidable behaviour ("拆电容 →
  立即夹紧"), so "silently destroys charge when capacity shrinks" is by design, not a bug. The lost
  `remainingOrphaned` remainder is only reachable when total new capacity is smaller than total orphan
  charge *and* the capacity shrink (which already discards the excess) has happened, so the residual
  is a tiny residue of an already-lossy operation. Genuine but LOW: missing diagnostics.
- minimal fix: `if (remainingOrphaned > 0L) warning("... $remainingOrphaned B orphaned pool energy lost")`.

---

## 6 `stop()` clears the shared grid energy → reload wipes pools and re-seeds
- verdict: **CONFIRMED**
- severity: **MEDIUM** (report: HIGH)
- evidence:
  - `PowerTopologyService.kt:36-37` `gridEnergy?.clear()` / `manager.clear()`
  - `PowerTopologyService.kt:147` (`PowerGridEnergy`) `fun clear() = lock.write { pools.clear() }`
  - `ChoTenFuns.kt:52-53` `/** 电网能量池 (跨 reload 共享; 纯运行时数据) */` / `val powerGridEnergy = PowerGridEnergyManager()`
  - `ChoTenFuns.kt:286-287` `} else if (powerTopology == null || powerPeriod != period) {` / `if (powerTopology != null) stopPowerService()`
  - `PowerGridEnergy.kt:19-20` `数据纯内存, 不持久化 —— 电网池是瞬时缓冲, 重启后由发电机组重新充满`
- why: The contradiction is real: a deliberately shared object is cleared by per-reload teardown.
  The re-seed is however `minOf(capacity, generationPerTick)` (`PowerGridEnergy.kt:84`) — one period of
  generation, which is the *designed* fill rate (`draw` is the only sustained sink and it is capped by
  the same rate), and the system is documented as a non-persistent transient buffer. So "energy created
  across reload" is true but tiny and bounded; the real damage is that **stored charge is discarded**
  on any `recompute-period` change.
- minimal fix: drop `gridEnergy?.clear()` from `PowerTopologyService.stop()`; clear the pool only from
  `ChoTenFuns.shutdownPowerSystem()` (DISABLE).

---

## 7 `registerExistingNodes` first line `val manager = manager ?: return` gates the cargo pass
- verdict: **CONFIRMED**
- severity: **HIGH** for the stated intent, **MEDIUM** for realised impact (partial self-compensation)
- evidence:
  - `PowerNodeBlockBehavior.kt:185` `val manager = manager ?: return`
  - `PowerNodeBlockBehavior.kt:277-283` `// 物流节点: 同样的 pre-ENABLE 生命周期问题 -> 补注册 (真实参数 + 中枢电力节点)。` / `val cargoBehavior = …getFirst(…CargoBlockBehavior::class.java)` / `if (cargoBehavior != null) {` / `CargoExistingNodeScan.registerNode(world, blockEntity.pos, cargoBehavior)` / `}`
  - `ChoTenFuns.kt:142` `fun initializePowerSystem() {        if (!config.getBoolean("power.enabled", true)) return`
  - `ChoTenFuns.kt:180-183` `// 物流存量节点补注册: registerExistingNodes 同时扫 power/machine/cargo,` / `// 但电力未启用时 PowerNodeBridge.manager 为空, 方法开头会提前返回,` / `// 因此无论电力开关都要跑一次扫描 (内部各分支已判空)。` / `runCatching { PowerNodeBridge.registerExistingNodes() }`
  - mitigation I found (not in the report): `CargoBlockBehavior.kt:180-184` `override fun onLoad() { … CargoNetworkManager.register(…) }` plus `CargoTransports.kt:492-505` — CE's own `onLoad` fires for chunks activated after ENABLE (`CEChunk.java:507`), so with power disabled only the chunks that were **already active during that session before ENABLE** lose their nodes. The caller's comment ("内部各分支已判空") is still a lie.
- why: Verbatim confirmed — one early return gates three logically independent passes, and the cargo
  pass is unreachable whenever `PowerNodeBridge.manager == null` (which is exactly `power.enabled:
  false`). The intended "power-independent cargo backfill" does not exist on that path.
- minimal fix: `val manager = manager` and null-gate only the power work (`:198-201`, `:255-258`,
  `:289`, `registerMachineNode` is already null-safe).

---

## 8 machines get `PowerBlockBehaviors.defaultPowerDistance`; `0` ⇒ no edges
- verdict: **CONFIRMED**
- severity: **MEDIUM** (report: MEDIUM — agreed)
- evidence:
  - `PowerNodeBlockBehavior.kt:152-153` `fun registerMachineNode(key: PowerNodeKey) {` / `manager?.register(PowerNode(key, PowerNodeType.CONSUMER, PowerBlockBehaviors.defaultPowerDistance))`
  - `PowerNodeBlockBehavior.kt:164-165` same with `type`
  - `PowerNode.kt:23` `fun supportsBasicDistanceEdges(): Boolean = type.usesBasicDistanceEdges && powerDistance > 0`
  - `PowerEdgePolicy.kt:11` `if (!first.supportsBasicDistanceEdges() || !second.supportsBasicDistanceEdges()) return false`
  - `PowerBlockBehaviors.kt:20` `var defaultPowerDistance: Int = 0`; `ChoTenFuns.kt:63-66` falls back to `0` with a warning
- why: With `default-power-distance: 0` every machine and cargo-hub node has `powerDistance == 0`,
  `supportsBasicDistanceEdges()` is false, and `EuclideanPowerEdgePolicy.connects` short-circuits to
  false — so machine nodes are isolated singletons and consumers can never draw. A `power_node` block
  with an explicit `power_distance` still works, exactly as claimed. `calculate()` also degrades
  gracefully (`PowerNetworkManager.kt:108-109,136` empty adjacency), so the failure is silent.
- minimal fix: add `energy.power-distance` to `MachineDefinition`, default to
  `max(1, power.default-power-distance)`, and warn once on `0`.

---

## 9 `driveGenerator` / solar ignore `generateToGrid`'s accepted amount
- verdict: **CONFIRMED** — energy is destroyed at the source, it is **not** only statistics
- severity: **MEDIUM** (report: MEDIUM — agreed; but for the right reason, see below)
- evidence:
  - `MachineProcessor.kt:311-314` `if (generated > 0L) {` / `machine.environment.generateToGrid(machine.key, generated)` / `context.generate(generated)`
  - `MachineType.kt:406-411` `val produced = (base * worldFactor * factor).toLong().coerceAtLeast(0L)` / `context.generationPerTick = produced` / `if (produced > 0L) { context.machine.environment.generateToGrid(context.machine.key, produced)` / `context.generate(produced)`
  - `MachineBlockBehavior.kt:521-526` `override fun generateToGrid(...): Long {` … `val room = pool.capacity - pool.stored`… actually `return ChoTenFun.powerGridEnergy.deposit(network.identity, amount)`
  - `PowerGridEnergy.kt:149-153` `val room = pool.capacity - pool.stored` / `if (room <= 0L) return 0L` / `val added = minOf(room, amount)` / `pool.stored += added` / `return added`
  - `MachineProcessor.kt:361` `if (!machine.access.consume(slot.index, 1)) continue` — the fuel item is gone *before* any grid check
- why: The accepted amount is truncated inside `deposit`, so with a full pool (or `manager.network(key)
  == null`, e.g. hub chunk unloaded) the joules are simply never created while the fuel keeps burning:
  real energy destruction, plus `gridGained` (`MachineType.kt:245-246`) over-reports what entered the
  grid. The report's *reason* ("because `hubBaseCapacity` is 0 the pool is always full at 0, so every
  generator destroys 100% of its fuel") is **wrong** — item 1 shows capacity is `Σ energy_capacity +
  hubBase`. The defect still exists for every genuinely full pool and every unloaded-grid window.
- minimal fix: expose `gridFreeCapacity(key)`; if 0, hold the fuel (return `NO_POWER`) instead of
  igniting; at minimum use the returned value for `gridGained`.

---

## 10 `scheduleRecompute` also drives `CargoNetworkManager.recompute()`
- verdict: **MIS-SEVERITY(MEDIUM → LOW)** — real bug, but a bounded one-tick delay, plus layer violation
- severity: **LOW**
- evidence:
  - `PowerTopologyService.kt:83-86` `// 物流拓扑: 节点增删标脏后按同一节拍重算 (并查集, 纯内存, 主线程直算)。` / `if (io.github.zzzyyylllty.chotenfun.cargo.CargoScheduler.consumeDirty()) {` / `io.github.zzzyyylllty.chotenfun.cargo.CargoNetworkManager.recompute()` / `}`
  - `CargoScheduler.kt:31` `fun consumeDirty(): Boolean = dirty.compareAndSet(true, false)`
  - `CargoScheduler.kt:40-45` `task = submit(period = periodTicks.coerceAtLeast(1L)) { if (consumeDirty()) { runCatching { CargoNetworkManager.recompute() } … } }`
  - `CargoBlockBehavior.kt:193` `CargoScheduler.markDirty()` (the only producer on the load path)
- why: It is a real defect, not merely style: with power enabled two heartbeats race for one
  `AtomicBoolean`. If the power task wins, changes made between its `consumeDirty()` and its ticker
  firing again are re-marked (`CargoBlockBehavior.kt:193` / `:200` set the flag on every load **and**
  every unload), so nothing is permanently lost — the cost is up to one extra period of staleness.
  The report's own text admits "which happens to work"; MEDIUM is too high.
- minimal fix: delete `PowerTopologyService.kt:83-86`; `CargoScheduler` already owns the heartbeat.

---

## 11 `CargoInjectorStorage.insert` missing the meta guard
- verdict: **CONFIRMED**
- severity: **MEDIUM** (report: CRITICAL)
- evidence:
  - `CargoBehaviors.kt:433-448` `override fun insert(key: String, amount: Int): Int {` … `if (CargoTransfer.itemKeyOf(cur) != key) continue` / `val room = maxStack - cur.amount` — no `isSimilar` test
  - `CargoBehaviors.kt:94-96` `// 只与"完全同款"的堆合并 …` / `if (cur.itemMeta != null && !cur.isSimilar(sample)) continue`
  - `CargoTransports.kt:98-99` `// 只与"完全同款"的堆合并, 避免把附魔/改名/损伤不同的物品堆在一起` / `if (cur.itemMeta != null && !cur.isSimilar(sample)) continue`
  - `CargoTransports.kt:117-125` `extract` … `if (!CargoTransfer.isPlainStack(cur)) continue`
- why: The guard is genuinely missing, so a plain insert **into** the injector inflates an enchanted /
  named / damaged stack of the same material. Severity is **not** CRITICAL because the matching
  `extract` uses `isPlainStack` (`:467`), i.e. the contaminated stack can never leave again — the
  concrete loss is that the destination container now holds a stack with a *wrong quantity* and the
  inflated copies can never be extracted or moved (they are stranded, and a container-full check based
  on `countOf` overstates stock). Nothing is deleted, so CRITICAL is over-stated.
- minimal fix: `if (cur.itemMeta != null && !cur.isSimilar(sample)) continue` as the first statement of
  the merge loop at `:442`.

---

## 12 `MachineAutoOutputBridge.pushOut` hands meta/container outputs to a key-only `insert`
- verdict: **WRONG**
- severity: **NONE** (for the stated harm; a separate, smaller MEDIUM does exist — see why)
- evidence:
  - `MachineAutoOutputBridge.kt:34-44` `fun pushOut(machine: MachineInstance, item: PendingItem): PendingItem? {` … `for (storage in network.storages()) { … remaining -= storage.insert(item.key, remaining)`
  - `MachineProcessor.kt:515` `val leftover = autoOutputHook?.invoke(machine, PendingItem(pending.key, remaining))`
  - `MachineProcessor.kt:194-199` / `MachineProcessor.kt:249-259` `if (outSlots.isNotEmpty() && !hasRoom(machine, outSlots, recipe.output, recipe.outputAmount)) {` → machine never starts without output room
  - `CargoTransports.kt:111` / `CargoBehaviors.kt:454` `inv.setItem(i, CargoTransfer.buildItem(key, put))`
- why: I cannot find a reachable path in which the bridge receives a meta-bearing `PendingItem`. A
  machine output is `PendingItem(recipe.output, …)` / `PendingItem(fuel.output, …)`, i.e. a **string
  key** — meta is not representable, so it was already lost upstream, not by the bridge. The bridge
  only runs when the output slot group cannot take the whole batch (`deliverPending` → `deliver`), and
  a new craft is refused outright when there is no output room. So "the destination stores a rebuilt
  bare item instead of a shulker box" describes a stack that never existed as a container. The
  genuine (unreported) defect on this line is the **return-value convention**: `insert` returns the
  *accepted* count (`CargoNetwork.kt:142-148`) but the bridge subtracts it — `remaining -= storage.insert(...)`
  overflows negative, so a full first endpoint makes the bridge believe everything was delivered and
  it drops the rest (item loss). The report's own "Non-issues verified #2" lists this very line as
  correct, which is itself wrong.
- minimal fix (given key+amount only): gate on transportability —
  `if (CargoTransfer.buildItem(item.key, 1)?.let { CargoTransfer.isPlainStack(it) } != true) return item`
  so the machine keeps it in `OUTPUT_FULL` — and fix the algebra to `remaining -= inserted`.

---

## 13 `CargoTransfer.move` buys energy before knowing acceptance
- verdict: **CONFIRMED** (energy side); the report's "item half is fixed" claim is also **wrong**
- severity: **HIGH** (report: CRITICAL)
- evidence:
  - `CargoBlockBehavior.kt:331-341` `val grabbed = from.extract(key, amount) ?: return 0` / … / `val budget = drawEnergy(sourceKey, gAmount * energyPerItem)` / `payable = (budget / energyPerItem).toInt().coerceAtMost(gAmount)` / `if (payable <= 0) { refund(from, gKey, gAmount, "insufficient power")`
  - `CargoBlockBehavior.kt:342-346` `val accepted = to.insert(gKey, payable)` / `val shortfall = gAmount - accepted` / `if (shortfall > 0) refund(from, gKey, shortfall, "destination rejected or unpaid")`
  - `PowerGridEnergy.kt:126-135` `draw` is a partial debit with no refund API anywhere in `cargo/`
- why: Item side: **conserved** — every extracted unit is either in `accepted` or refunded via
  `gAmount - accepted`, so the report's C2-fixed claim holds for the *amount*. But the report's
  arithmetic label is wrong: `shortfall` over-refunds by `payable - accepted` whenever the energy
  budget was partial yet non-zero (`1 ≤ budget < gAmount*energyPerItem`), because
  `accepted ≤ payable < gAmount` and the refund restores `gAmount - accepted` **plus** the
  `gAmount - payable` units that were never paid for — a genuine dupe. Energy side: real — `draw` is
  a partial debit (`PowerGridEnergy.kt:131-133`) and no refund path exists, so a short pool burns
  `budget` every ChoTen tick for `payable == 0` service. Two defects, both HIGH.
- minimal fix: `if (shortfall > 0) refund(from, gKey, gAmount - payable + (payable - accepted), …)`
  is the same thing — use `gAmount - accepted` **only when `payable == gAmount`**, otherwise refund
  `playable - accepted` (the unpaid part never left the source) — and price only what moved.

---

## 14 chain transport never ingests from behind the transporter
- verdict: **CONFIRMED** (read literally) but the mechanism in the report is wrong
- severity: **MEDIUM** (report: HIGH → "chain mode is inert" is false)
- evidence:
  - `CargoTransports.kt:357-375` `val dir = CargoRouting.dirOf(facing)` / `var steps = 1` / `while (steps <= MAX_CHAIN) { val at = VanillaContainerStorage.at(CargoRouting.offset(key, dir, steps)) ?: break` / `if (chain.size < 2) return` / `// 尾 -> 头: 每段把物品推向下一段 (链头 chain[0] 由外部供给)` / `for (i in chain.size - 2 downTo 0) { val moved = CargoTransfer.move(chain[i], chain[i + 1], null, budget, energyPerItem, key)`
- why: Confirmed: the scan never includes `offset(key, dir, -1)`, and `chain[0]` is only ever written
  to, never read from — but the report's conclusion "nothing ever moves" is **refuted by its own
  quoted code**: the loop *does* move `chain[i] → chain[i+1]` for every `i` down to `0`
  (`:371`), so items do flow forward through the chain; the first segment simply has no in-scope
  supplier inside the chain window. Items appear only after a player manually stocks the head. So the
  defect is "no self-feed from the block behind", not "inert chain".
- minimal fix: prepend `VanillaContainerStorage.at(offset(key, dir, -1))` as `chain[0]`.

---

## 15 mesh `faceRoles` wiped by `onUnload` before `saveExtra`
- verdict: **CONFIRMED** (with a corrected mechanism), severity depends on the CE cache mode
- severity: **HIGH** (report: HIGH — agreed, but for different reasons and with a second, bigger bug)
- evidence (CE ordering, settled):
  - `CEChunk.java:507-508` `if (this.activated) return;` — an already-active chunk never re-runs `onLoad`
  - `CEChunk.java:537-539` `e.setValid(false); … e.controller.onUnload();`
  - `CEChunk.java:704-706` `if (!blockEntity.isValid()) { this.blockEntities.remove(pos.asLong()); return null; }`
  - `BukkitWorldManager.java:529-532` `if (ceChunk.isUnsaved()) { try { world.worldDataStorage().writeChunkAt(pos, ceChunk);`
  - `LifecycleCachedStorage.java:99-101` `public void writeChunkAt(...) { this.storage.writeChunkAt(pos, chunk); }` (no resolution)
  - `BukkitChunkLifecycle.java:80-84` `release(...) { … storage.release(new ChunkPos(...), args[3])` → `LifecycleCachedStorage.java:35-40` `entry.retired = true; return null;`
  - `AsyncStorage.java:88-92` `writeChunkAt(...) { CompoundTag tag = DefaultChunkSerializer.serialize(chunk);` and `CachedStorage.java:89-91` / `DefaultStorageAdaptor.java:37-42`: `Config.enableAsyncChunkWrite()` default **true**, `cache-system: true`, `cache-mode: lifecycle` (`common-files/src/main/resources/config.yml:743-765`)
- why: Ordering is **save-before-unload** (`BukkitWorldManager.java:529-532` then `:586-587`), so the
  report's stated mechanism is wrong — a plain chunk unload saves while `faceRoles[key]` still exists.
  But the save *returns the chunk object* to storage instead of serializing when the lifecycle cache
  holds it, and the lifecycle release (which happens by the time the chunk is really unloaded) retires
  the entry, so the next load re-deserializes it in `CEChunk`'s **constructor**
  (`CEChunk.java:87-92`), i.e. **before** `loadCustomData`/`onLoad`. In that mode `saveExtra` never
  runs. And even in the async-write mode where the snapshot *is* taken, the controller is still dead
  after the unload (`key = null`, `onLoad` never re-fires) — see the structural note at the top.
- minimal fix: (a) stop keying per-node state on a controller that cannot be revived — rebuild it in
  `onLoad` or make `CargoBlockEntityController` re-derive `key` from `blockEntity.pos` instead of
  caching `null`; (b) for the mesh specifically, keep `faceRoles` alive past `onUnload` (or persist it
  from `onNodeSaving`), and have `saveExtra` fall back to the last loaded NBT.

---

## 16 `CargoNetworkManager.unregister` does not touch `networkByNode`
- verdict: **CONFIRMED** (verbatim) but the stated consequence is **WRONG**
- severity: **LOW**
- evidence:
  - `CargoNetwork.kt:205-207` `fun register(node: CargoNode) = synchronized(lock) { nodes[node.key] = node }` / `fun unregister(key: CargoNodeKey) = synchronized(lock) { nodes.remove(key) }`
  - `CargoNetwork.kt:268-270` `fun network(key: CargoNodeKey): CargoNetwork? = synchronized(lock) { networkByNode[key] }`
  - `CargoNetwork.kt:108-110` `fun storages(): List<CargoStorage> = synchronized(this) { nodes.values.mapNotNull { it.storage }.filter { it.isOnline() } }`
  - `MachineAutoOutputBridge.kt:38-43` (network), `CargoSpecial.kt:328-331` (network), `CargoBlockBehavior.kt:379-384` (`drawEnergy`, re-resolves the live HUB node)
- why: The asymmetry exists, but none of the cited consumers can be fooled: every one of them loads
  state through `network.storages()`, which iterates the **live** `CargoNetwork.nodes` map that
  `CargoNetwork.remove` maintains — an unregistered key is simply absent, and a departed hub is absent
  from the `firstOrNull { it.type == HUB }` lookup. The stale `networkByNode` entry is only a
  memory/consistency wart (a destroyed terminal can still open an empty mesh view until the next
  heartbeat), repaired by the next `recompute()` (`CargoNetwork.kt:260-263`). HIGH is not justified.
- minimal fix: `networkByNode.remove(key)` inside `unregister`, or validate `nodes.containsKey(key)`.

---

## 17 `recompute()` installs unconditionally, losing nodes registered during the window
- verdict: **CONFIRMED** (transient), **MIS-SEVERITY(HIGH → MEDIUM)**
- severity: **MEDIUM**
- evidence:
  - `CargoNetwork.kt:217-218` `fun recompute(): Int {` / `val snapshot = synchronized(lock) { nodes.values.toList() }`
  - `CargoNetwork.kt:257-264` `synchronized(lock) { networks.clear(); networks.putAll(built); networkByNode.clear(); for (net in built.values) { for (node in net.nodes()) networkByNode[node.key] = net } }`
  - repair path: `CargoBlockBehavior.kt:193` / `:200` `CargoScheduler.markDirty()` then `CargoScheduler.kt:41-45` `if (consumeDirty()) { runCatching { CargoNetworkManager.recompute() } }`
- why: The node is **not** permanently lost: every registration/unregistration path sets the
  `CargoScheduler` dirty flag, and the *next* heartbeat rebuilds from `nodes` (`:218`), which was never
  lost. The exposure is one heartbeat (≤ `cargo.recompute-period`, full window because the async-free
  recompute still holds the snapshot for its O(N²) pass). The power subsystem has the same shape plus a
  revision gate; cargo genuinely lacks it, so "mirror the power revision protocol" is a legitimate fix,
  but HIGH over-states a self-healing one-period staleness.
- minimal fix: revision counter bumped in `register`/`unregister`/`clear`, compared inside `:257`.

---

## 18 destroyer applies `rate` per storage
- verdict: **CONFIRMED**
- severity: **HIGH** (report: HIGH — agreed)
- evidence:
  - `CargoSpecial.kt:324` `private val rate = section?.getInt("rate", 64)?.coerceAtLeast(1) ?: 64`
  - `CargoSpecial.kt:326-333` `override fun onCargoTick(key: CargoNodeKey) {` / `val network = CargoNetworkManager.network(key) ?: return` / `for (source in network.storages()) {` / `source.extract(template, rate) // 销毁 (不退回)` / `}`
- why: `rate` is never decremented; each endpoint gets the full budget, so the effective burn rate is
  `rate × endpoints`. Irreversible item destruction with a 20×-scale overshoot — HIGH is right.
- minimal fix: shared budget (`budget -= source.extract(template, budget)?.second ?: 0`, `break` at 0).

---

## 19 auto-crafter refunds 100% after a partial product insert
- verdict: **CONFIRMED**
- severity: **MEDIUM** (report: MEDIUM — agreed; trace and net yield corrected)
- evidence:
  - `CargoSpecial.kt:238-246` `var outRemaining = recipe.outputAmount` / `outRemaining -= target.insert(recipe.output, outRemaining)` / `if (outRemaining > 0) {` / `refundAll(gathered, endpoints)` / `return`
  - `CargoSpecial.kt:258-265` `for ((source, got) in gathered) { var remaining = got.second; remaining -= source.insert(got.first, remaining)`
  - `CargoSpecial.kt:229-236` `if (energyPerCraft > 0) { … CargoTransfer.drawEnergy(key, energyPerCraft)` (charged before the product insert, never refunded)
- why: Precise trace per tick: `k = recipe.outputAmount - outRemaining` products stay in the network
  (`0 < k < outputAmount`), and then **all** `Σ i.amount` materials come back. The player nets **`k`
  products plus the full material set** per craft tick (plus the `k` products re-gathered on the next
  tick, which is what makes it compound). The report says "100% of the consumed materials" — correct —
  but omits that the energy (`energyPerCraft`) is also burned, so the net is a pure gain of `k` items
  and a loss of one craft charge.
- minimal fix: withdraw the already-inserted `outputAmount - outRemaining` products before
  `refundAll`, or make the product step all-or-nothing (`countOf`/room pre-check like
  `MachineProcessor.hasRoom`).

---

## 20 configurator paste writes `node.variant`, comment says distance only
- verdict: **WRONG**
- severity: **NONE**
- evidence:
  - `CargoTools.kt:104-108` `// 粘贴: 只更新连接距离 (变体语义在 behavior/storage 构造期固化,` / `// 注册表单改会造成注册表↔行为分歧; 变体粘贴需重建方块, 不支持)` / `CargoNetworkManager.register(CargoNode(key, node.type, clip.linkDistance, node.variant, node.storage))` / `CargoScheduler.markDirty()`
  - `CargoBehaviors.kt:360-364` `override fun createStorage(key: CargoNodeKey): CargoStorage {` … `return CargoUnitStorage({ inventories[key] }, variant)` — storage closes over the **behavior's** `variant` (`CargoBehaviors.kt:287,363`), not over `node.variant`
  - `CargoNetwork.kt:126` `val variant: CargoUnitVariant = CargoUnitVariant()` (only used for display, e.g. `CargoCommand.kt:93`)
- why: The code writes `node.variant` — the **destination's own** variant — not `clip.variant`. The
  comment is satisfied exactly: the registry entry keeps the destination variant and only
  `linkDistance` is transplanted, and the storage closure is unaffected because it never read
  `node.variant`. Cosmetic/dependency-correct, no defect.
- minimal fix: none.

---

## 21 `CargoTerminalMenu.open` has no quit cleanup
- verdict: **CONFIRMED** (verbatim) but the stated harm is largely **WRONG**
- severity: **LOW**
- evidence:
  - `CargoTerminalMenu.kt:23` `private val open = java.util.concurrent.ConcurrentHashMap<java.util.UUID, Pair<CargoNodeKey, Int>>()`
  - `CargoTerminalMenu.kt:171-173` `onClose {` / `open.remove(player.uniqueId)` / `}`
  - `CargoTerminalMenu.kt:30-33` `fun open(player: Player, key: CargoNodeKey)` / `open[player.uniqueId] = key to 0`
  - `CargoListener.kt:75-78` `@EventHandler` / `fun onQuit(event: PlayerQuitEvent) {` / `ConfiguratorClipboards.remove(event.player.uniqueId)` / `}`
- why: The map is keyed by UUID with exactly one entry per player, so it can never grow beyond the
  online-player count — "unbounded per-player leak / grows monotonically" is false. The surviving
  entries are **stale, not leaked**: with a stale key, the next `open()` overwrites it (`:31`), and the
  only reader is `:165` `if (open.containsKey(player1.uniqueId))`. So the real effect is cosmetic.
  (A worse, unreported bug in the same file: `render` at `:36-38` calls `CargoNetworkManager.network(key)`
  — a private member of an object, so that line cannot compile; the file is not in a buildable state.)
- minimal fix: `fun forget(id: UUID) = open.remove(id)` + call it from `CargoListener.onQuit`.

---

## Sibling findings worth escalating (not asked about, but they change the priority list)

1. **Every cargo controller dies after the first chunk unload** (structural note at the top):
   `CargoBlockBehavior.kt:71-72` creates one controller per `BlockEntity`; CE invalidates and orphans
   that `BlockEntity` on unload (`CEChunk.java:537-539`, `:704-706`) and never re-activates the chunk
   (`:507-508`). After that, `key == null` makes `onTick()` (`:222`), `saveCustomData` /
   `dispatchSave` (`:120-121`, `:227`) and `onNodeLoaded` permanently no-ops. Severity **CRITICAL**.
   `MachineBlockBehavior.saveCustomData` has the same shape (guarded by `live ?: return`,
   `MachineBlockBehavior.kt:303`).
2. **`MachineAutoOutputBridge` return-value inversion** (`MachineAutoOutputBridge.kt:42`, `:51`)
   subtracts an *accepted* count → item loss on a full first endpoint. Severity **HIGH**.
3. **`CargoTransfer.move` over-refunds** the unpaid-but-extracted remainder (`CargoBlockBehavior.kt:345`)
   *and* burns energy for nothing → dupe + energy destruction. Severity **HIGH**.
4. `ChoTenFuns.kt` compiles `initializePowerSystem()` with the guard on the same line as the
   signature (`:142` `fun initializePowerSystem() {        if (!config.getBoolean("power.enabled", true)) return`) —
   legal Kotlin; I mention it only because it makes the report's `grep` evidence look like a
   formatting artefact.
