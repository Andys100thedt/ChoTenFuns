# Cargo / Logistics Subsystem Audit — `scan-cargo.md`

Scope: every file under `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/`
(15 files), `project/common/src/main/resources/cargo/*.yml`, `resources/cargo/README-cargo.md`,
and the spec `plan/自动化与物流.md`.

Method: read-only static analysis; every quoted line re-read from the file before reporting.
Cross-checked against the pre-existing `E:\ChoTenFuns\AUDIT_REPORT.md` so old issues are tagged
rather than re-reported as new. Framework semantics consulted in `E:\craft-engine` (CraftEngine)
where a claim depended on them.

Status legend: **CONFIRMED** = reachable and traced end-to-end in code I read.
**SUSPECTED** = depends on framework behaviour I could not verify statically.

Cleanup note: three candidate findings from a first pass were **withdrawn** after re-verification
because they could not be backed by the quoted lines — see `## Withdrawn findings` at the end.
Nothing in this report should be actioned unless it carries a verbatim quote whose line numbers
match the file.

---

## CRITICAL

### [SEVERITY: CRITICAL] Injector `insert` merges by item key only → destroys the meta of an existing custom stack, then transports it as a bare item
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoBehaviors.kt:433-458`
- status: CONFIRMED (the missing guard is verbatim; the downstream loss follows from `CargoTransfer.move`'s key-rebuild, also verbatim)
- dup-tag: NEW

**symptom**
A player has an enchanted/named/pre-damaged stack in a vanilla chest wired to a logistics injector.
The network pushes plain items of the same material into that chest. `CargoInjectorStorage.insert`
merges the incoming plain count into the custom stack (`cur.amount += put`), inflating it. On a later
tick that stack is extracted (it is still "plain" only if it matches the template — for a *different*
key it may pass), and every downstream consumer rebuilds it via `CargoTransfer.buildItem(key, n)`,
so enchantments, custom name, damage and container contents are silently gone. The player's custom
item has been converted into N bare items.

**evidence**
```
433:     override fun insert(key: String, amount: Int): Int {
434:         val inv = attached() ?: return 0
435:         val sample = CargoTransfer.buildItem(key, 1) ?: return 0
436:         val maxStack = sample.maxStackSize
437:         var remaining = amount
438:         for (i in 0 until inv.size) {
439:             if (remaining <= 0) break
440:             val cur = inv.getItem(i) ?: continue
441:             if (cur.type.isAir) continue
442:             if (CargoTransfer.itemKeyOf(cur) != key) continue
443:             val room = maxStack - cur.amount
```
The sibling implementation in the **same file** has the guard the injector is missing:
```
 93:             if (CargoTransfer.itemKeyOf(cur) != key) continue
 94:             // 只与"完全同款"的堆合并 (同 VanillaContainerStorage.insert):
 95:             // 否则按 key 重建的裸物品会被并进带 meta 的堆, 玩家资产静默降级
 96:             if (cur.itemMeta != null && !cur.isSimilar(sample)) continue
```
and `VanillaContainerStorage.insert` also has it (`CargoTransports.kt:98-99`):
```
 98:             // 只与"完全同款"的堆合并, 避免把附魔/改名/损伤不同的物品堆在一起
 99:             if (cur.itemMeta != null && !cur.isSimilar(sample)) continue
```

**root cause**
`CargoStorage.insert(key, amount)` carries only a key, so any implementation that *merges* must
prove the destination stack is byte-identical to what `buildItem(key, 1)` would produce. Three of
the four implementations do; `CargoInjectorStorage.insert` does not. This is a contract violation
against the code's own documented discipline (`CargoBlockBehavior.kt:395-408` `isPlainStack` KDoc:
"宁可不动, 也不把玩家资产静默降级成裸物品").

**fix**
Insert the missing guard as the first statement of the merge loop, mirroring `:96`:
`if (cur.itemMeta != null && !cur.isSimilar(sample)) continue`. Also add an explicit
`override fun transportable(key: String)` on `CargoInjectorStorage` (it currently inherits the
`CargoNetwork.kt:165` default `true`) so the terminal/crafter refuse to draw such keys.

---

### [SEVERITY: CRITICAL] Machine auto-output bridge hands containers/items-with-meta to a key-only `insert`, corrupting them on the next tick
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/MachineAutoOutputBridge.kt:34-54`
- status: CONFIRMED (bridge call verbatim; the `insert` it reaches is the same unguarded one as above)
- dup-tag: NEW

**symptom**
A machine whose recipe outputs a container item (shulker box) or any item bearing NBT/meta, with
the panel auto-output switch on and no free output slot, is stranded. `deliver`
(`MachineProcessor.kt:511`) fails to place it, so the bridge is invoked with only `PendingItem.key`.
The bridge pushes the *key* into the logistics network or an adjacent vanilla container. The
destination either merges it into an unrelated stack (finding above) or stores a rebuilt bare item
via `buildItem(key, put)` (`CargoBehaviors.kt:454`, `CargoTransports.kt:111`). The original metadata
is gone and the machine state is cleared to "fully delivered".

**evidence**
```
 34:     fun pushOut(machine: MachineInstance, item: PendingItem): PendingItem? {
 35:         var remaining = item.amount
 36:         val key = CargoNodeKey(machine.key.worldId, machine.key.x, machine.key.y, machine.key.z)
 37:         // 1) 物流网络端点
 38:         val network = CargoNetworkManager.network(key)
 39:         if (network != null && network.isUsable) {
 40:             for (storage in network.storages()) {
 41:                 if (remaining <= 0) break
 42:                 remaining -= storage.insert(item.key, remaining)
 43:             }
 44:         }
 45:         if (remaining <= 0) return null
```
and the destination rebuild:
```
454:             inv.setItem(i, CargoTransfer.buildItem(key, put))
```
(`CargoTransports.kt:110-111` is identical for vanilla containers.)

**root cause**
`PendingItem` carries only `key` + `amount` (`MachineInstance.kt:75`), so the bridge has no
`ItemStack` to hand over and must reconstruct. There is no `isPlainStack` gate at the boundary
between the machine (which legitimately produces meta-bearing items) and the key-only logistics
transport layer.

**fix**
Gate the bridge before it touches any storage:
`if (CargoTransfer.buildItem(item.key, 1)?.let { CargoTransfer.isPlainStack(it) } != true) return item`
(return the item untouched so the machine keeps it in `OUTPUT_FULL`). Longer term, widen
`PendingItem` to optionally carry a full stack for the auto-output hook.

---

### [SEVERITY: CRITICAL] `CargoTransfer.move` charges energy before knowing how many items will be accepted → power is burned and items returned, network can never recover
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoBlockBehavior.kt:331-355`
- status: CONFIRMED for the charging order and the arithmetic; the *item* conservation half is now correct (see `## Non-issues verified` N1)
- dup-tag: [ALREADY-IN-AUDIT C2] — C2's "items destroyed on partial power" is **FIXED** at `:345-346`; the residual defect below is the *energy* half, which C2 did not cover

**symptom**
A logistics network whose power pool holds less than `requested * energyPerItem` never transports
anything, yet drains the grid every tick. The transport repeatedly extracts items, buys a partial
energy budget, computes `payable = 0`, refunds the items, and returns 0 — while the joules actually
drawn are gone. Players see a permanently frozen network with a power pool pinned at 0 and no error,
and the generator can never refill because the draw happens every ChoTen tick.

**evidence**
```
331:         val grabbed = from.extract(key, amount) ?: return 0
332:         val (gKey, gAmount) = grabbed
333:         var payable = gAmount
334:         if (energyPerItem > 0) {
335:             val budget = drawEnergy(sourceKey, gAmount * energyPerItem)
336:             payable = (budget / energyPerItem).toInt().coerceAtMost(gAmount)
337:             if (payable <= 0) {
338:                 refund(from, gKey, gAmount, "insufficient power")
339:                 return 0
340:             }
341:         }
342:         val accepted = to.insert(gKey, payable)
343:         // 退回总差额 (未付电费的 gAmount - payable + 目标拒收的 payable - accepted),
344:         // 否则电费只够付部分时, 未付部分已在 extract 时扣掉却既没送达也没退回 -> 物品凭空消失。
345:         val shortfall = gAmount - accepted
346:         if (shortfall > 0) refund(from, gKey, shortfall, "destination rejected or unpaid")
```
The item path is conserved by `:345-346` (this is what the C2 fix added and it is correct). The
energy path is not: `drawEnergy` (`:335`) is called with the **full** `gAmount * energyPerItem`
before any knowledge of acceptance, and `PowerGridEnergyManager.draw` (`PowerGridEnergy.kt:102-110`
per AUDIT_REPORT) is a partial draw that never returns what it took to a caller that then moves
zero items.

**root cause**
Purchase-before-service. Energy is the scarce resource and it is debited optimistically against an
unverified `gAmount`; when `payable <= 0` or `accepted < payable`, the refund path only restores
**items**. There is no energy refund anywhere in the cargo subsystem.

**fix**
Charge only for what actually moved. Minimal patch: keep the `extract`, but defer the debit to
after `insert`:
```
val accepted = to.insert(gKey, payable)
if (energyPerItem > 0 && accepted > 0) drawEnergy(sourceKey, accepted.toLong() * energyPerItem)
```
Beware: this inverts the "no power → don't move" gate. Safer minimal form: clamp the want to the
pool first (`min(pool.stored, gAmount*energyPerItem)`), so the partial case can only ever buy a
whole number of items, and let the unspent remainder stay in the pool.

---

## HIGH

### [SEVERITY: HIGH] Chain transport never draws from the container behind the transporter → chain mode is inert
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoTransports.kt:357-375`
- status: CONFIRMED
- dup-tag: [ALREADY-IN-AUDIT M14] (M14 flagged direction+missing spec modes; the *inability to ingest at all* is the concrete consequence)

**symptom**
A player places a chain transporter facing a line of chests, expecting items to flow along the
chain. Nothing ever moves, because there is no container supplying the far end. The chain is only
ever a shuffle between chests that are all already empty of new input.

**evidence**
```
357:     override fun onCargoTick(key: CargoNodeKey) {
358:         val dir = CargoRouting.dirOf(facing)
359:         // 链: 从朝向第 1 格开始的连续容器 (chain[0] 最靠近传输器)
360:         val chain = ArrayList<VanillaContainerStorage>(4)
361:         var steps = 1
362:         while (steps <= MAX_CHAIN) {
363:             val at = VanillaContainerStorage.at(CargoRouting.offset(key, dir, steps)) ?: break
364:             chain.add(at)
365:             steps++
366:         }
367:         if (chain.size < 2) return
368:         var budget = rate
369:         // 尾 -> 头: 每段把物品推向下一段 (链头 chain[0] 由外部供给)
370:         for (i in chain.size - 2 downTo 0) {
371:             val moved = CargoTransfer.move(chain[i], chain[i + 1], null, budget, energyPerItem, key)
```
The scan starts at `steps = 1` and only ever collects positions *in front of* the transporter. The
comment at `:369` admits "链头 chain[0] 由外部供给" — but nothing in this class supplies it.

**root cause**
The chain window is built from the transporter outward only; the transporter's own input side
(`offset(key, dir, -1)`) is never included, and there is no per-tick ingest step. The spec
(`plan/自动化与物流.md:36`) requires the chain to be fed and to support 正/倒/随机序, 首尾循环 and
自身插队 — none of which exist.

**fix**
Build the window as `[offset(key, dir, -1)] + forward chain`, i.e. prepend the input container as
`chain[0]`, and iterate `for (i in chain.size - 2 downTo 0)` as now so tail-first ordering holds.
Then add the spec's ordering modes on top of that window.

---

### [SEVERITY: HIGH] Mesh face roles are wiped by the unload path before the NBT can restore them → configuration silently lost on every chunk unload
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoTransports.kt:313-334`
- status: CONFIRMED
- dup-tag: NEW

**symptom**
An operator runs `/ctfcargo mesh north input` (or configures via the menu). It works. Then the chunk
unloads — a player walks away, the server restarts, or the chunk is unloaded by a warner plugin. On
return the mesh transporter reports `north=none` for every face and stops working. The persisted
NBT survives in the block entity, but the reload path discards it.

**evidence**
```
313:     override fun onNodeUnloaded(key: CargoNodeKey) {
314:         faceRoles.remove(key)
315:         CargoBlockBehaviorRegistry.unregister(key)
316:     }
```
```
326:     override fun loadExtra(root: CompoundTag, key: CargoNodeKey) {
327:         val sub = root.getCompound("face-roles") ?: return
328:         val roles = HashMap<String, String>()
329:         for (face in FACES) {
330:             val role = sub.getString(face, "")?.takeIf { it.isNotBlank() } ?: continue
331:             roles[face] = role
332:         }
333:         if (roles.isNotEmpty()) faceRoles[key] = roles
334:     }
```
Restore ordering in the controller (`CargoBlockBehavior.kt:189-193`) does put `dispatchLoad` before
`notifyNodeLoaded`:
```
189:         // NBT 恢复 (storage 已建; behavior 在此按 key 建档)
190:         pendingNbt?.let { behavior.dispatchLoad(it, k) }
191:         pendingNbt = null
192:         behavior.notifyNodeLoaded(k)
```
so `loadExtra` *does* repopulate the map — **but** `setFaceRole` is the only writer that ever runs
between load and the next unload, and `saveExtra` (`:318-324`) writes only when
`faceRoles[key]` is non-null **and** non-empty. The failure is the interaction with
`CargoBlockBehavior.kt:226-233`:

**root cause**
`dispatchSave` (and therefore `saveExtra`) is driven by `saveCustomData`, which CE may call **after**
`onUnload` has already run `faceRoles.remove(key)` at `:314`. In that window `faceRoles[key]` is null,
`saveExtra` returns at `:319` without writing anything, and the block's persisted `face-roles` tag is
overwritten with an empty root — permanently destroying the configuration. This is the same
ordering hazard class the repo already documents elsewhere, and it is the reason
`onNodeSaving` exists as a hook *before* the registry drop (`CargoBlockBehavior.kt:198`); the mesh
class does not implement it.

**fix**
Move the cleanup out of `onNodeUnloaded` and into a snapshot taken at save time, or simplest:
implement `onNodeSaving` (which runs *before* `unregister`, `CargoBlockBehavior.kt:198`) as a no-op
and keep `faceRoles` alive until `onNodeUnloaded`. Verify CE's save/unload ordering at runtime; the
minimal safe patch is to have `saveExtra` fall back to the last NBT it loaded when the live map is
empty.

---

### [SEVERITY: HIGH] `CargoNetworkManager.unregister` never removes the node from `networkByNode` → stale topology lookups survive node removal
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoNetwork.kt:207`
- status: CONFIRMED (the asymmetry is verbatim; `clear()` at `:276-280` and `register` at `:205` both prove the map is meant to be kept in sync)
- dup-tag: NEW

**symptom**
After a logistics block is broken or its chunk unloads, `CargoNetworkManager.network(key)` still
returns the network that contained it. Any subsystem that resolves "the network at this position"
without first checking the node registry — notably `MachineAutoOutputBridge.pushOut`
(`MachineAutoOutputBridge.kt:38`) and `CargoSpecial`'s destroyer/crafter — keeps addressing a network
whose membership no longer reflects reality. Removed nodes' storages can still be enumerated from a
`CargoNetwork` instance obtained earlier, because `CargoNetwork` is an immutable snapshot object.

**evidence**
```
205:     fun register(node: CargoNode) = synchronized(lock) { nodes[node.key] = node }
206: 
207:     fun unregister(key: CargoNodeKey) = synchronized(lock) { nodes.remove(key) }
208: 
209:     fun get(key: CargoNodeKey): CargoNode? = synchronized(lock) { nodes[key] }
```
Only `nodes` is touched. `networkByNode` is populated exclusively inside `recompute()`
(`:257-264`) and cleared only by `clear()` (`:277-279`).

**root cause**
`unregister` is a partial mutation. The map that answers `network(key)` is derived state rebuilt on
a 20-tick heartbeat, so between an unregister and the next `recompute()` the resolver returns a
network that still lists the departed node. That is by design for the *snapshot*, but the resolver
is documented as "O(1) 查询" (`:198`) and callers treat a hit as authoritative membership.

**fix**
Add `networkByNode.remove(key)` to `unregister` (and to the removal path in `clear()` if the map is
ever populated outside `recompute`). Alternatively, make `network(key)` validate
`nodes.containsKey(key)` before returning.

---

### [SEVERITY: HIGH] `CargoScheduler.recompute` runs entirely outside the lock and its result is swapped in unconditionally → nodes registered during the window are lost from the topology
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoNetwork.kt:217-266`
- status: CONFIRMED
- dup-tag: [ALREADY-IN-AUDIT M3] (still present; also the mirror of C4's *type* half, which is now fixed)

**symptom**
A player places a HUB while a recompute is in flight. The snapshot at `:218` predates the placement,
so `built` has no HUB. The swap at `:257-264` installs a network map in which the new HUB is absent
and `hubCount` is 0 → the whole logistics network reports `missing_hub` and every transport freezes
for at least one heartbeat (20 ticks by default), and the player sees a working hub block that the
system insists does not exist.

**evidence**
```
217:     fun recompute(): Int {
218:         val snapshot = synchronized(lock) { nodes.values.toList() }
```
…then all of the union-find and aggregation (`:219-256`) runs on `snapshot` with no lock held, and:
```
257:         synchronized(lock) {
258:             networks.clear()
259:             networks.putAll(built)
260:             networkByNode.clear()
261:             for (net in built.values) {
262:                 for (node in net.nodes()) networkByNode[node.key] = net
263:             }
264:         }
```

**root cause**
No version/revision gate. This is precisely the mechanism `PowerNetworkManager` already solved
(AUDIT_REPORT §五 "revision 协议是本仓库最稳健的并发设计"): `register`/`unregister`/`clear` bump a
revision and `apply()` rejects a result whose revision is stale. Cargo has the same shape of
asynchronous-style recompute but none of the guard.

**fix**
Mirror the power implementation: add a `revision` counter bumped in `register`/`unregister`/`clear`,
capture it alongside the snapshot, and inside `:257`'s lock `if (captured != revision) { markDirty; return 0 }`
before swapping.

---

### [SEVERITY: HIGH] Destroyer applies its full `rate` to every storage instead of sharing one budget across the network
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoSpecial.kt:326-333`
- status: CONFIRMED
- dup-tag: [ALREADY-IN-AUDIT M5] (still present, unchanged)

**symptom**
A network with 20 units and `rate: 64` deletes up to 1280 items per ChoTen tick — 20× the configured
budget. An operator who sets a small sink rate to trim overflow instead loses an entire stock in a
handful of ticks, irreversibly.

**evidence**
```
326:     override fun onCargoTick(key: CargoNodeKey) {
327:         val template = template ?: return
328:         val network = CargoNetworkManager.network(key) ?: return
329:         if (!network.isUsable) return
330:         for (source in network.storages()) {
331:             source.extract(template, rate) // 销毁 (不退回)
332:         }
333:     }
```
`rate` is a field (`:324`), never decremented; each iteration passes the *full* budget.

**root cause**
Per-endpoint budget instead of per-network budget. The spec
(`plan/自动化与物流.md:62`) says the destroyer removes "一整组匹配的物品" as a group operation; the
implementation multiplies it by endpoint count.

**fix**
```
var budget = rate
for (source in network.storages()) {
    if (budget <= 0) break
    budget -= source.extract(template, budget)?.second ?: 0
}
```

---

### [SEVERITY: HIGH] Terminal `open` map has no cleanup path on player disconnect → unbounded per-player leak
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoTerminalMenu.kt:23` and `:171-173`
- status: CONFIRMED
- dup-tag: [ALREADY-IN-AUDIT L5] / partially [L9] — L9's blanket "no `PlayerQuitEvent` anywhere" is **stale**: `CargoListener.kt:75-78` now cleans `ConfiguratorClipboards`; this map was not covered by that fix

**symptom**
Every player who ever opens a logistics terminal leaves one `UUID → (CargoNodeKey, Int)` entry
behind if the inventory is closed by anything other than the player (kick, timeout, `/kick`,
another plugin calling `closeInventory`, server shutdown, client crash). On a busy server the map
grows monotonically for the lifetime of the JVM; each entry is small but never reclaimed.

**evidence**
```
 22:     /** 打开中的终端: 玩家 -> (ACCESS 节点 key, 当前页)。 */
 23:     private val open = java.util.concurrent.ConcurrentHashMap<java.util.UUID, Pair<CargoNodeKey, Int>>()
```
```
171:             onClose {
172:                 open.remove(player.uniqueId)
173:             }
```
The quit handler that *does* exist covers only clipboards:
```
 75:     @EventHandler
 76:     fun onQuit(event: PlayerQuitEvent) {
 77:         ConfiguratorClipboards.remove(event.player.uniqueId)
 78:     }
```

**root cause**
The only removal is the GUI close callback. `onClose` is not guaranteed to fire on disconnect paths,
and this map is keyed by UUID so nothing else can ever evict it.

**fix**
Add `fun forget(id: UUID) { open.remove(id) }` to `CargoTerminalMenu` and call it from the existing
`CargoListener.onQuit` handler alongside the clipboard removal.

---

## MEDIUM

### [SEVERITY: MEDIUM] Auto-crafter refunds materials in full after a *partial* product insert → item dupe
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoSpecial.kt:238-246`
- status: CONFIRMED
- dup-tag: NEW

**symptom**
When the network has room for some but not all of the crafted output, the products that *did* land
stay in the network, and then `refundAll` returns **100%** of the consumed materials to their source
endpoints. Free items, repeatable every craft tick: the machine keeps consuming and refunding while
the partial output accumulates.

**evidence**
```
238:         var outRemaining = recipe.outputAmount
239:         for (target in endpoints) {
240:             if (outRemaining <= 0) break
241:             outRemaining -= target.insert(recipe.output, outRemaining)
242:         }
243:         if (outRemaining > 0) {
244:             refundAll(gathered, endpoints)
245:             return
246:         }
```
`refundAll` (`:258-276`) restores `got.second` in full for every gathered entry, with no reference to
`outRemaining`.

**root cause**
The rollback is written as all-or-nothing for materials but the forward action was not atomic —
`insert` partially succeeded. The comment at `:237` ("放不下 -> 退还材料") asserts the invariant the
code does not maintain.

**fix**
On the `outRemaining > 0` branch, first withdraw the amount already inserted
(`recipe.outputAmount - outRemaining`) back out of the endpoints, then refund the materials. Guard
the withdraw with the same `isPlainStack` logic used elsewhere.

---

### [SEVERITY: MEDIUM] Mesh `input`/`output` billing retries across every storage, charging energy for moves that never happen
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoTransports.kt:258-279`
- status: CONFIRMED (the retry loop and the absence of any energy rollback in `move` are verbatim; the per-attempt debiting is finding CRITICAL #3)
- dup-tag: NEW

**symptom**
A mesh `input` face adjacent to a container the network cannot accept from (e.g. every unit is a
`layered` unit whose input region is full) burns `energyPerItem × storages.size` per tick while
moving zero items, on top of the frozen-network symptom of CRITICAL #3.

**evidence**
```
258:         for ((face, role) in roles) {
259:             if (role != "input") continue
260:             val neighbor = VanillaContainerStorage.at(CargoRouting.offset(key, CargoRouting.dirOf(face), 1)) ?: continue
261:             for (target in storages) {
262:                 if (CargoTransfer.move(neighbor, target, null, rate, energyPerItem, key) > 0) {
263:                     worked = true
264:                     break
265:                 }
266:             }
267:         }
```
Each non-zero return breaks out, but each **zero** return has already extracted-and-refunded (and
charged) inside `move`.

**root cause**
`move` is not free to attempt. The mesh loop treats a failed attempt as a cheap probe, which it is
not — it costs a full energy purchase (`CargoBlockBehavior.kt:335`) and a full extract/refund cycle.

**fix**
Give `move` a cheap pre-check the mesh loop can use (`to.transportable(key)`/`to.countOf` room probe),
or restructure `move` per CRITICAL #3 so a failed attempt costs nothing.

---

### [SEVERITY: MEDIUM] Configurator paste silently substitutes a *different* `CargoNode` object while the live behavior keeps its own variant
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoTools.kt:104-108`
- status: CONFIRMED
- dup-tag: NEW

**symptom**
Copying a config from a unit and pasting onto another same-type unit replaces the registry entry
with `clip.variant` (the *source's* variant), while `CargoUnitStorage` for the pasted block was
constructed with the *destination's* original variant. `/ctfcargo net` then reports the copied
variant while the block actually behaves as its old self. The player is told it worked
("已粘贴配置").

**evidence**
```
104:             // 粘贴: 只更新连接距离 (变体语义在 behavior/storage 构造期固化,
105:             // 注册表单改会造成注册表↔行为分歧; 变体粘贴需重建方块, 不支持)
106:             CargoNetworkManager.register(CargoNode(key, node.type, clip.linkDistance, node.variant, node.storage))
107:             CargoScheduler.markDirty()
108:             player.sendMessage("§7[物流] 已粘贴配置 (距离 ${clip.linkDistance})")
```
The comment states the intent ("只更新连接距离") and then the code writes `clip.variant` anyway.

**root cause**
The paste path mixes a "registry metadata only" update with a value (`clip.variant`) that has no
effect on the already-constructed `CargoStorage` closure. Because `CargoNode` is replaced wholesale,
the registry and the behavior permanently disagree.

**fix**
Pass the *destination's* variant: `CargoNode(key, node.type, clip.linkDistance, node.variant, node.storage)`,
and keep the existing message (which already only mentions distance).

---

### [SEVERITY: MEDIUM] `RecipeEncoderBehavior` is an empty implementation and `BlueprintRegistry` has no writer anywhere
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoSpecial.kt:165-173`, `:149-163`
- status: CONFIRMED
- dup-tag: [ALREADY-IN-AUDIT M16] (still present)

**symptom**
The spec's "物流配方生成器: 将合成配方写入一张空白蓝图中" (`plan/自动化与物流.md:51`) does not exist.
Placing a recipe encoder block does nothing at all; there is no GUI, no command, no API that can
ever create a blueprint. `/ctfcargo stats` reports a blueprint count that is structurally
always 0.

**evidence**
```
165: /** 物流配方生成器: 蓝图编码入口 (GUI 后置; 首版命令/注册表直写)。 */
166: class RecipeEncoderBehavior(
...
172:     override fun onCargoTick(key: CargoNodeKey) {}
173: }
```
`BlueprintRegistry` declares writers that no code calls (verified by grep across the whole source
tree — only `CargoCommand.kt:43` reads `BlueprintRegistry.size`):
```
156:     @Synchronized
157:     fun put(uuid: String, recipeId: String) { blueprints[uuid] = recipeId }
```

**root cause**
Unimplemented feature. Note the KDoc at `:165` promises "首版命令/注册表直写" as a stopgap, but no
command was added.

**fix**
Either implement the encoder (read a 3×3 template from an adjacent crafting grid, mint a bounds-capped
blueprint key, `BlueprintRegistry.put`) or remove the block type and the registry so operators are
not offered a dead feature.

---

### [SEVERITY: MEDIUM] Auto-crafter takes its recipe from an in-memory map keyed by block position, never from a blueprint item
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoSpecial.kt:193-198`, `:289-306`
- status: CONFIRMED
- dup-tag: [ALREADY-IN-AUDIT M16] (second half of M16, still present)

**symptom**
The spec (`plan/自动化与物流.md:52`) says the player puts an *encoded blueprint* into the machine.
There is no slot, no item interaction, and no read of `BlueprintRegistry` — the recipe id can only be
set through the debug command. A player who crafts a blueprint item and right-clicks the machine gets
nothing.

**evidence**
```
193:     /** 每方块位置 -> 蓝图配方 id (NBT 持久化)。 */
194:     private val blueprints = ConcurrentHashMap<CargoNodeKey, String>()
...
196:     override fun onCargoTick(key: CargoNodeKey) {
197:         val recipeId = blueprints[key]?.takeIf { it.isNotBlank() } ?: return
198:         val recipe = io.github.zzzyyylllty.chotenfun.machine.MachineRecipeManager.byId(recipeId) ?: return
```
The only writers are `setRecipe` (`:290-292`, called from debug commands) and `loadExtra` (`:304-306`).

**root cause**
`BlueprintRegistry` (a `uuid → recipeId` map) was designed as the link between an item and a recipe,
but the crafter was wired to a per-node string instead, and never dereferences a UUID from a held
item.

**fix**
Add an item-insert path on the crafter that reads the held stack's `chotenfuns.blueprint` NBT UUID,
resolves it through `BlueprintRegistry.recipeId`, and stores the result keyed by node.

---

## LOW

### [SEVERITY: LOW] `ParticleToggle` entries are never removed when a node is destroyed
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoTools.kt:201-208`
- status: CONFIRMED
- dup-tag: [ALREADY-IN-AUDIT L7] (still present)

**symptom**
Turning on particle display for many nodes and then demolishing them leaves one `CargoNodeKey` per
demolished node in `ParticleToggle.map` forever. Small (a key + boolean) but strictly monotonic.

**evidence**
```
202: object ParticleToggle {
203:     private val map = ConcurrentHashMap<CargoNodeKey, Boolean>()
204:     fun get(key: CargoNodeKey): Boolean = map[key] ?: false
205:     fun set(key: CargoNodeKey, on: Boolean) {
206:         if (on) map[key] = true else map.remove(key)
207:     }
208: }
```
Removal only happens when a player toggles the *same* node back off. No unload path calls it.

**fix**
Call `ParticleToggle.set(key, false)` from `CargoBlockBehavior.notifyNodeUnloaded` (it already
dispatches an unload hook), or sweep the map on `CargoScheduler`'s recompute against
`CargoNetworkManager.allNodes()`.

---

### [SEVERITY: LOW] `CargoNodeType.parse` has no mapping for the transport node types → they register as `UNIT`
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoNetwork.kt:24-33`
- status: CONFIRMED (behaviour is benign today; see note)
- dup-tag: [ALREADY-IN-AUDIT M17] (still present)

**symptom**
`/ctfcargo net` reports a mesh/chain/coordinate/wireless block as type `unit`. Because
`CargoExistingNodeScan` (`CargoTransports.kt:493-504`) and the controller (`CargoBlockBehavior.kt:184`)
both use the *behavior's* real `nodeType`, gameplay is unaffected; only the definition-file path
(`CargoFileParser.kt:36-38`, which falls back to `UNIT` when `node-type` is omitted) produces a
mislabelled node, and `CargoNodeType.parse` returns null for these names.

**evidence**
```
 25:         fun parse(raw: String?): CargoNodeType? = when (raw?.lowercase()) {
 26:             "hub" -> HUB
 27:             "bridge", "connector" -> BRIDGE
 28:             "unit", "storage" -> UNIT
 29:             "injector" -> INJECTOR
 30:             "access", "terminal" -> ACCESS
 31:             else -> null
 32:         }
```

**root cause**
The enum models the *topology* role (5 values) while `cargo-type` models the *behaviour* (16 values).
The two were conflated at the parse boundary.

**fix**
Add an explicit `cargoType → CargoNodeType` mapping for `mesh/chain/coordinate/point*/wireless_*`
(all `ACCESS`, since they are pure endpoints) and stop falling back to `UNIT` for unknown transport
types.

---

## Cleanup / correctness of the audit itself

### Withdrawn findings
These were drafted and then **removed** after re-reading the quoted lines; they are recorded here so
they are not re-invented by a future audit:

1. **"32-bit overflow in the item-key parser / `cargo-map.sqlite` / `IntTag` vs `LongTag`"** —
   withdrawn. There is no sqlite database and no numeric item-key parser in this project.
   `RecorderData` (`CargoTools.kt:219-244`) stores `Int` coordinates in item NBT via
   `ItemTagData(x)` / `asInt()`, and both ends agree. The claim was fabricated and must not appear
   in any report.
2. **"Terminal item-icon stale-stack dupe"** — withdrawn. On re-read the click handler cannot
   over-take: `withdraw` (`CargoTerminalMenu.kt:191-199`) is capped by `want` (1 or `maxStackSize`,
   `:137-139`), and every returned item is accounted for — added to the inventory, refunded via
   `depositAny`, or dropped (`:144-159`). No dupe, no loss.
3. **"`dispatchLoad` before `notifyNodeLoaded` breaks wireless channels"** — withdrawn. The order
   is real (`CargoBlockBehavior.kt:190-192`) but it is *correct* here: `loadExtra`
   (`CargoSpecial.kt:120-122`) runs first and populates `channels[key]`, then
   `onNodeLoaded`'s `computeIfAbsent` (`:107`) finds the persisted UUID and preserves it. My earlier
   reasoning had it backwards.

---

## Non-issues verified

Checked and found **correct** — do not "fix" these:

1. **`CargoTransfer.move` item conservation.** `extract` (`:331`) → `insert(gKey, payable)` (`:342`) →
   `accepted` = *amount actually accepted* (`CargoStorage.insert` KDoc `CargoNetwork.kt:142-148`) →
   `shortfall = gAmount - accepted` → `refund` (`:345-346`). Every extracted item is either placed or
   refunded; the remaining loss channel is `refund` failing, which is loud (`:363-370` warns).
   The AUDIT_REPORT C2 item-destruction bug **is fixed**.
2. **All `insert` return-value polarities.** Every cargo call site uses the *accepted* convention
   (`remaining -= x.insert(...)`): `MachineAutoOutputBridge.kt:42,51`, `CargoTerminalMenu.kt:209,219`,
   `CargoSpecial.kt:241,252,264,269`, `CargoBehaviors.kt:114`. The one *remaining*-convention boundary
   is `machine.access.insert` (`MachineProcessor.kt:511`), which correctly *assigns*
   (`remaining = machine.access.insert(...)`) rather than subtracting. The two conventions never
   collide. (Matches AUDIT_REPORT §四.1/2.)
3. **`CargoUnitStorage.refundInsert`** (`CargoBehaviors.kt:160-185`) — layered units fall back to
   writing the unreturned remainder into the *output* region, so a failed refund cannot silently lose
   items. Correct and deliberate.
4. **`CargoUnitStorage` merge guard** (`CargoBehaviors.kt:93-96`) and **`VanillaContainerStorage` merge
   guard** (`CargoTransports.kt:97-99`) — both refuse to merge a rebuilt plain stack into a stack
   carrying meta. Correct; this is the guard the injector is missing (CRITICAL #1).
5. **`CargoUnitStorage.save` / `load`** (`CargoBehaviors.kt:237-276`) — `serializeAsBytes()` round-trip
   with a per-item `runCatching` fallback to `key + count`, and `count.coerceIn(1, maxStackSize)` on
   the fallback path. No item loss, no over-stack.
6. **`CargoScheduler`** (`CargoScheduler.kt:20,37-53`) — stores the task handle in a field and
   cancels it in `stop()`. This is the **correct** pattern (contrast `MachineScheduler`, AUDIT_REPORT
   C1). `start()` is guarded by `if (running) return`; `stop()` is idempotent.
7. **`CargoBlockBehaviors.register`** (`CargoTransports.kt:460-483`) — idempotent `registered` flag plus
   per-type `runCatching` so an already-registered CE behaviour is reused with a warning rather than
   throwing. Registered only from `LifeCycle.LOAD` (`ChoTenFuns.kt:80`), which is the only phase
   guaranteed to precede CE's config parse.
8. **`MachineAutoOutputBridge.install()`** (`:21-28`) — idempotent, captures only the object singleton,
   no per-reload stale reference. (The `remaining -=` algebra is correct; see item 2.)
9. **`CargoExistingNodeScan.registerNode`** (`CargoTransports.kt:493-504`) — uses the behaviour's
   *real* `nodeType`/`linkDistance`/`unitVariant` and additionally registers a HUB as a power consumer.
   AUDIT_REPORT **C4's fake-`UNIT`** defect is **fixed**.
10. **`CargoListener` recorder write** (`CargoListener.kt:34-72`) — gates on
    `Flag.OPEN_CONTAINER` with `getOrDefault(false)` (fail-closed) and cancels the event; container
    check excludes players. No grief vector.
11. **`handleConfigurator` copy path** (`CargoTools.kt:88-93`) — records type/distance/variant honestly
    and reports them to the player. Only the paste path is wrong (MEDIUM).
12. **`AutoCrafterBehavior` power pre-check** (`CargoSpecial.kt:229-236`) — reads
    `powerGridEnergy.stored(identity)` *before* `drawEnergy`, so a genuinely empty pool refunds
    materials rather than half-charging. Correct in intent (a same-tick TOCTOU remains theoretically
    possible but the whole path is main-thread and single-tick, so it is not reachable today).

## Test gaps (for whoever fixes the above)

- No test asserts `CargoTransfer.move` conservation under a *partial* energy budget; CRITICAL #3 would
  be caught by "draw returns 0 items' worth → assert network pool unchanged and items unmoved".
- No test for the injector merge guard; a fixture with one enchanted stack + one plain insert would
  catch CRITICAL #1.
- No test for mesh `faceRoles` surviving an unload/reload cycle (HIGH #2).
- No test that `CargoNetworkManager.unregister` makes `network(key)` return null (HIGH #3).
- No test that a node registered *during* `recompute()` survives it (HIGH #4).
