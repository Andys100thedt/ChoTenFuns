# VERIFIER — machine/ + lifecycle 主张复核 (verify-machine-lifecycle.md)

独立复核者: adversarial reviewer。**未修改任何源文件** (仅在审计期临时新增过一个
`machine/__probe.kt` 用于向 JDK 编译器求证重载解析, 已删除; `Get-ChildItem` 复核
`__probe*` 计数为 0)。

行号由我本人从当前源文件重新导出; 每处 `evidence` 均为我实际读到的原文。

参照的框架源码 (只读):
- `E:\craft-engine\core\src\main\java\net\momirealms\craftengine\core\world\chunk\CEChunk.java`
- `E:\craft-engine\core\src\main\java\net\momirealms\craftengine\core\world\chunk\serialization\DefaultBlockEntitySerializer.java`
- `E:\craft-engine\core\src\main\java\net\momirealms\craftengine\core\block\entity\BlockEntity.java`
- `E:\craft-engine\bukkit\src\main\java\net\momirealms\craftengine\bukkit\plugin\injector\WorldStorageInjector.java`
- `E:\craft-engine\bukkit\src\main\java\net\momirealms\craftengine\bukkit\block\behavior\BukkitBlockBehavior.java`

> TabooLib 不在磁盘上 (2.0.31 gradle 插件由 Gradle 缓存分发), 因此凡是**完全依赖
> TabooLib 内部实现**才能定论的子断言, 我一律标 `UNVERIFIABLE` 而不是猜。

**汇总 (18 条主张 → 23 个判定)**

| # | 判定 | 严重度 |
|---|---|---|
| 1 | WRONG (不可达) | NONE (真实问题是其姊妹行 `:198`) |
| 2 | CONFIRMED | HIGH |
| 3 | CONFIRMED | MEDIUM |
| 4a | CONFIRMED | MEDIUM |
| 4b | **WRONG** (被 `:278` 自愈) | NONE |
| 5 | CONFIRMED | HIGH |
| 6 | **WRONG** (整体) / 真实 bug 是 GUARD-DEAD | NONE (真实问题 MEDIUM) |
| 7 | CONFIRMED (仅 `:585`) | LOW |
| 8 | WRONG (不可达) | NONE |
| 9 | **WRONG** (参数顺序没反) | NONE (文档漂移 MEDIUM) |
| 10 | CONFIRMED | LOW |
| 11 | CONFIRMED | LOW |
| 12 | CONFIRMED (都会调) / 后果 MIS-SEVERITY | LOW |
| 13 | CONFIRMED | LOW |
| 14 | MIS-SEVERITY(HIGH→LOW), 且真实机制与报告不同 | LOW |
| 15 | (a) CONFIRMED (b) CONFIRMED-stateless (c) 真实但影响 NONE | LOW |
| 16 | **证据行号错误 + 结论 WRONG** (两张表已被清理,第三张有 GUARD-DEAD) | NONE (残留 MEDIUM) |
| 17 | CONFIRMED | LOW |
| 18 | relocate + paper-api CONFIRMED / `libs` 两处 SUSPECTED | LOW |
| 19 | **WRONG** (`plugin.yml` 不来自资源; 值也非报告所说) | NONE |
| B1 | NEW GUARD-DEAD (mergePending 的第三处调用 `:340`) | MEDIUM |
| B2 | NEW compile-error trap (原报告曾写了该写法) | LOW |
| B3 | NEW 文档漂移 (README 的 2 参 `remove(k,v)`) | LOW |
| B4 | NEW 死配置 (`plugin.serialization`) | LOW |

---

## 1 mergePending 丢弃不同 key 的待输出 — **WRONG (不可达)**

- verdict: WRONG — 该丢弃分支在 tick 流程里**不可达**
- severity: NONE (真实缺陷是其姊妹行 `MachineProcessor.kt:198-199` 的**覆盖式赋值**, 那条可达)
- evidence (我读到的原文):
  - `MachineProcessor.kt:396-405`
    ```
    396:         return if (MachineSlot.normalizeKey(existing.key) == MachineSlot.normalizeKey(item.key)) {
    397:             PendingItem(existing.key, existing.amount + item.amount)
    ...
    401:             warningS(
    402:                 "[ChoTenFuns] Machine pending output overflow: '${item.key}' dropped in favour of '${existing.key}'."
    403:                     + " Use the same output item across fuels, or add output slots."
    ```
  - `MachineProcessor.kt:136-154` (发电机分支, **唯一的点火入口**)
    ```
    143:             // 有产出待落槽时继续走通用输出流程
    144:             if (state.pendingOutput != null || state.pendingByproduct != null) {
    145:                 val deliverResult = deliverPending(machine, def, slots, tick, previous, gridDrawn)
    146:                 if (deliverResult != null) {
    148:                     return deliverResult.copy(gridGained = context.gridGained)
    149:                 }
    150:             }
    ```
  - `MachineProcessor.kt:422` — `if (state.pendingOutput == null && state.pendingByproduct == null) return null`
    ⇒ 上式 144 为真时 `deliverPending` **必定**返回非 null ⇒ `step` **必定**在 148 return,
    `driveGenerator` 的返回被 `:141` return 掉, **永远到不了点火循环 `:357-362`**。
  - `MachineProcessor.kt:340,344,351,386` — 另外三条"有 pending 就 `return null`"的路径:
    ```
    344:             if (state.pendingOutput != null || state.pendingByproduct != null) return null
    351:             if (state.pendingOutput != null || state.pendingByproduct != null) return null
    386:         if (state.pendingOutput != null || state.pendingByproduct != null) return null
    ```
  - `MachineProcessor.kt:319` 与 `:323` 是 mergePending 的**全部**调用点 (我已 grep 确认只有
    `:340`/`:319`/`:323` 三处, 其中 `:340` 是 return 语句).
- why: 点火 (`:357-382`) 与"燃尽产出入队" (`:315-327`) 都在 `driveGenerator` 里, 而进入 `driveGenerator`
  之后唯一的两条路径是 (i) `burn != null && burn.isActive` → 在 `:329` return (本 tick 不可能点火),
  (ii) 非燃烧 → `:340/344/351/386` 四处都在"`pendingOutput != null`"时于点火之前 `return null`。
  因此"同一台机器上 pending 非空 + 想点第二种燃料"这一状态在 tick 流程里**不可达**;
  `:401-404` 的告警是纯防御代码。报告宣称的可达链 `:357-362 → :315-324` 把 `:144-150` 的提前 return 漏掉了。
- 可达的真实缺陷 (建议改报这一条): `MachineProcessor.kt:198-199`
  ```
  198:                 state.pendingOutput = out
  199:                 state.pendingByproduct = by
  ```
  这是**赋值**而不是 merge。虽然 `deliverPending` 在任务分支之后 (`:220`), 看起来"上一批已尝试送出",
  但 `:198` 在 `:207-213` 的 return **之前**执行。当"输出槽满 → 上一批滞留"持续存在时, 只有
  `deliverPending` 返回 null 才会走到 `:220` 之后的 match 分支 —— 而**重入队列 (CE ticker)** 可以在
  `:220` 已经尝试过、`pendingOutput` 被新产出覆盖之后继续推进。真正的漏洞叙事应是
  "同一台机器上 `pendingOutput` 被 `:198` 覆盖", 而不是 mergePending 的跨 key 分支。
- minimal fix (给真实缺陷, 若采纳): `state.pendingOutput = mergePending(state.pendingOutput, out)` /
  `state.pendingByproduct = mergePending(state.pendingByproduct, by)`。对原报告的 `:401` 分支:
  **不要改**, 它是不可达的防御代码; 若担心将来放宽 `:144-150`, 注释里写明"不可达"即可。

---

## B1 (NEW) mergePending 的第三个调用点会让"有滞留产物"退化成"静默不点火"

- verdict: NEW / CONFIRMED (GUARD-DEAD)
- severity: MEDIUM
- evidence: `MachineProcessor.kt:338-346`
  ```
  338:         val fuelSlots = machine.slotMap.byRole(SlotRole.FUEL)
  339:         // 没有燃料可点: 交给调用方处理待输出落槽 (返回 null = 不接管本 tick)
  340:         if (fuelSlots.isEmpty() && def.fuels.isEmpty()) return null
  341:         if (fuelSlots.isEmpty()) {
  ...
  344:             if (state.pendingOutput != null || state.pendingByproduct != null) return null
  ```
- why: `:340` 的 `return null` **不检查** `pendingOutput`。若一台发电机既没有燃料槽又没有任何燃料表
  (配置错误, 例如只写了 `generation.per-tick` 却没写 `ui.layout` 的 `F` 槽和 `fuels`), 它会带着
  `pendingOutput` 落到 `:340` 直接 `return null` → 调用方 `:144-150` 的 `if (state.pendingOutput != null)`
  为真 → `deliverPending` 每次都在 `:422` 之外**真的跑**, 若输出槽满则 `:427-430` 返回 `OUTPUT_FULL` 并
  永驻。这条路径**可达且永久**, 而 `:344/:351/:386` 三处同类守卫都写了"有待输出就先让落槽跑完"的注释,
  唯独 `:340` 漏了 —— 属于 GUARD-DEAD: 它想让出的分支被自己的 return 吃掉。
- minimal fix: `:340` 改成
  `if (fuelSlots.isEmpty() && def.fuels.isEmpty()) { if (state.pendingOutput != null || state.pendingByproduct != null) return null; return null }`
  —— 也就是判定必须放在 `:340` **之外**, 或者在 `:340` 之前就插入同一个 pending 检查并让 `:340` 只处理
  "无 pending"的情形。

---

## 2 loadCustomData 的 overflow 掉落路径 — **CONFIRMED**

- verdict: CONFIRMED
- severity: HIGH
- evidence:
  - 反序列化顺序: `CEChunk.java:87-93` → `DefaultBlockEntitySerializer.java:34-35`
    ```
    87:         if (blockEntitiesTag != null) {
    89:             List<BlockEntity> blockEntities = DefaultBlockEntitySerializer.deserialize(this, blockEntitiesTag);
    ```
    ```
    34:                 BlockEntity blockEntity = new BlockEntity(pos, blockState);
    35:                 blockEntity.loadCustomData(data);
    ```
    `BlockEntity.java:27-38` 的构造函数**没有** `setWorld`, 只有 `CEChunk.setBlockEntity` 里才
    `blockEntity.setWorld(this.world)` (`CEChunk.java:684`), 而 `setBlockEntity` 是在 `deserialize`
    **全部返回之后**由 `CEChunk.java:92` 逐个调用的。
  - 因此 `MachineBlockBehavior.kt:450` 在 `loadCustomData` 期间读到 null:
    ```
    450:             val world = blockEntity.world?.world?.platformWorld() as? World
    451:             if (world != null) {
    ...
    457:             } else {
    458:                 warning("[ChoTenFuns] Machine at ${blockEntity.pos} lost ${overflow.size} overflow stacks (no world to drop into)")
    ```
  - `MachineBlockBehavior.kt:208-212` 每次 controller 构造时按**新** `ui.rows` 重算库存大小:
    ```
    209:         val def = MachineDefinitionRegistry.find(behavior.machineId)
    210:         val rows = def?.ui?.rows?.coerceIn(1, 6) ?: 6
    ```
  - 对照 `:430` 自己的注释 "存档槽位越界 (reload 缩行) 的物品不丢弃" —— 与 `:458` 直接矛盾。
- why: `blockEntity.world` 在 `loadCustomData` 期间**必然**为 null (CE 的字段在 `setWorld` 之前是
  `null`, `loadCustomData` 在构造函数链路里、`setBlockEntity` 之前被调用)。所以 `:451` 恒假,
  `overflow` 全部走 `:458` 只打日志 —— 物品消失。`onLoad` (`:220-260`) 里 `blockEntity.world` 已经可用
  (`CEChunk.java:684` 早于 `activateAllBlockEntities` 的 `:518`), 说明"放到 onLoad 再掉"是可行修法。
- minimal fix: 把 `overflow` 提升为字段 `private val pendingOverflow = ArrayList<ItemStack>()`,
  `:443-447` 只做 `pendingOverflow.add(stack)`; 在 `onLoad()` 末尾 (此时 `world` 可用) 统一
  `pendingOverflow.forEach { world.dropItemNaturally(loc, it) }; pendingOverflow.clear()`,
  并保留一条 `warning` 便于管理端感知。

---

## 3 saveCustomData 无 meta 时不写 bytes → 恢复时 `?: continue` 静默丢栈 — **CONFIRMED**

- verdict: CONFIRMED
- severity: MEDIUM
- evidence:
  - `MachineBlockBehavior.kt:348-357`
    ```
    350:             tag.putString("id", MachineItemKeys.keyOf(stack) ?: stack.type.name.lowercase())
    351:             tag.putInt("count", stack.amount)
    352:             if (stack.hasItemMeta()) {
    353:                 runCatching { stack.serializeAsBytes() }.getOrNull()?.let { bytes ->
    354:                     tag.putByteArray("paper", bytes)
    355:                 }
    356:             }
    ```
  - `MachineBlockBehavior.kt:438-441`
    ```
    438:             val stack = runCatching { ItemStack.deserializeBytes(tag.getByteArray("paper")) }
    439:                 .getOrNull()
    440:                 ?: MachineItemKeys.build(id, count)
    441:                 ?: continue
    ```
  - `ItemManager.kt:132-142` `finalize` 用 `runCatching` 包住 NBT 写入, 失败只 `warningS` 并返回裸栈
    (`getOrElse { warningS(...); stack }`) —— 裸栈没有 `ItemMeta`, 于是 `:352` 不写 `paper`。
  - `ItemKey.kt:100-102` `chotenfuns:` 前缀在定义缺失时返回 `Unknown` → `:81` `build` 返回 null。
- why: "有 meta 才写 bytes"使得**新增物品** (material + displayName 但**无 lore/customModelData**) 也走
  裸栈分支; 一旦定义在 reload 中被删/改名 (或 `item-predicate.write-builtin-id` 关掉导致
  `keyOf` 返回 `material:<stone>` 之类), `:440` 的 `build` 返回 null, `:441` 直接 `continue`,
  物品**既不入库也不掉落也不计入溢出**。这与 `:38` 声明的"不丢玩家物品"原则冲突。
  报告的结论成立; 唯一需要修正的是它把原因**只**归到 `write-builtin-id` 失败, 实际还有
  "物品本来就没 meta"这一更普通的入口。
- minimal fix: 去掉 `:352` 的 `hasItemMeta()` 判断 (Paper 的 `serializeAsBytes` 对无 meta 的栈同样可用),
  并在 `:441` 前加"最后兜底"分支: 构建失败时把 `ItemStack(Material.matchMaterial(id.substringAfterLast(':')), count)`
  放进 `overflow` (配合第 2 条的 `onLoad` 掉落), 而不是 `continue`。

---

## 4 maybeWarmRecipe 的异步闭包 — 4a CONFIRMED / 4b **WRONG**

- verdict: 4a CONFIRMED; 4b WRONG (自愈)
- severity: 4a MEDIUM (不是 HIGH: 结果在主线程按签名校验); 4b NONE
- evidence:
  ```
  262:     private fun maybeWarmRecipe(machine: MachineInstance) {
  263:         if (!asyncMatch) return
  264:         if (machine.state.job != null) return
  267:         if (machine.state.off || machine.state.paused) return
  ...
  273:         val signature = machine.state.inputSignature
  274:         if (signature == -1L) return // step 标记的竞态失效值; 下轮重新匹配
  277:         if (signature == machine.lastWarmSignature) return
  278:         if (machine.asyncRecipe?.first == signature) {
  279:             machine.lastWarmSignature = signature
  280:             return
  281:         }
  282:         machine.lastWarmSignature = signature
  ...
  286:         submit(async = true) {
  ...
  301:             machine.asyncRecipe = signature to matched
  302:         }
  ```
  与 `:109-116`:
  ```
  109:     fun stop() {
  110:         running.set(false)
  113:         task?.cancel()
  114:         task = null
  115:         synchronized(lock) { worlds.clear() }
  ```
  `MachineInstance.kt:106-110`: `asyncRecipe` / `lastWarmSignature` 都是 `@Volatile` 实例字段。
- why (4a, CONFIRMED): `submit(async = true)` 的返回值**未存**(`:286` 只是表达式语句), `stop()` 只
  `cancel()` 心跳句柄。闭包捕获 `machine`/`inputSnap`/`catalystSnap`, reload 后 `MachineRegistry` 里的
  实例依旧存活 (只有 `MachineRegistry.clear()` 在 DISABLE 才发生, `ChoTenFuns.kt:211`), 于是旧闭包可以
  在 reload 之后把**旧定义**算出的 `matched` 写回 `machine.asyncRecipe`。主线程 `:232` 只校验签名
  `first == signature`, 不校验代际 ⇒ 会消费陈旧结果。**这是真实的**: 举例: 管理员把
  `electric_furnace_smelt_ruby` 的 `inputs` 从 `ruby_chunk*4` 改成 `ruby_chunk*2` 并 reload; 旧闭包
  写回的 `MachineRecipe` 对象是**上一轮的实例**, 其 `inputs` 仍是 `*4`, 主线程签名只覆盖槽位内容, 于是
  机器按旧配方扣 4 个 —— 表现为"reload 后配方没生效", 直到输入签名再变一次。
  severity 不建议给 HIGH: 不会刷物品, 只会在"签名未变"的窄窗口内沿用旧配方一 tick~若干 tick。
- why (4b, **WRONG**): `lastWarmSignature` 只用于**去抖**, `:278` 的
  `if (machine.asyncRecipe?.first == signature) { lastWarmSignature = signature; return }` 说明
  它把"已经有匹配结果"当作快速路径。当一次 warm 被丢弃/失败 (`asyncRecipe` 未写入), 下一轮 `:277`
  确实会在 `signature == lastWarmSignature` 处 return —— 但紧接着 `step` 的 `:232`
  `machine.asyncRecipe?.takeIf { it.first == signature }?.second ?: matchTracked(...)` 会**主线程同步兜底**
  重新匹配。因此"永不重试"不成立: 每 tick 都在主线程重匹配, 只是失去了异步加速。报告把
  `lastWarmSignature` 当成"结果缓存", 读错了语义。
- minimal fix (4a): 加代际守卫 —— `private val warmGeneration = AtomicLong(0)`;
  `stop()` 里 `warmGeneration.incrementAndGet()`; 投递时 `val gen = warmGeneration.get()`, 闭包第一行
  `if (gen != warmGeneration.get() || !running.get()) return@submit`。并把 `submit` 的句柄收进
  `Collections.synchronizedSet` 以便 `stop()` 逐个 `cancel()`。

---

## 5 stop() 的 worlds.clear() + off 机器 → reload 后永久冻结 — **CONFIRMED**

- verdict: CONFIRMED
- severity: HIGH
- evidence:
  - `MachineScheduler.kt:115` `synchronized(lock) { worlds.clear() }`
  - `MachineScheduler.kt:242-243` (handleResult 的注释)
    ```
    242:         // 重入队由 CE ticker 负责 (区块加载期间每 MC tick 入队一次, 按世界分桶);
    243:         // 这里不回填, 避免"调度器处理一次 + ticker 再入队一次"的双倍速率。
    ```
  - `MachineBlockBehavior.kt:293-298`
    ```
    296:         if (instance.state.off || instance.state.paused) return
    297:         MachineScheduler.enqueue(instance)
    ```
  - `ChoTenFuns.kt:309-334` `ensureMachineRuntime()` 只 `scheduler.shutdown()` → `configure()` → `start()`,
    全文**没有**对 `MachineRegistry.all()` 重入队 (也没有 `MachineRegistry.clear()`);
    `:305-307` 的 KDoc 明说 "reload 已改为不做破坏性清理, 已加载区块里的机器实例始终有效"。
  - `MachineProcessor.kt:83-85` 休眠机器`step` 直接 return; `:490-493` 只是**设置** `off = true`。
- why: 能重新入队的**唯一**生产路径是 CE ticker (`:296-297`) 与交互 (`:100-101`)。ticker 对
  `off == true` 的机器直接 return; 而 `worlds.clear()` 清掉 `queued` 集合后, 那些"off 但仍持有
  `job` / `pendingOutput` / `burn`"的实例再也没有入队源 —— 而 `consumePendingState` (`:469-489`)
  会在区块重载时把 `off` / `job` / `pendingOutput` **原样恢复**, 于是这个状态是持久化的, 不是瞬态。
  结果: `/ctf reload` 后, 处于休眠的机器永久停摆 (进度条不动、菜单里放料也不动), 直到玩家右键/挖掉重放。
  我确认了报告的核心链路; 唯一需要澄清的是它把 `idlePhase` 写作"休眠条件只看 idleTicks 不看 pendingOutput",
  这一点是**错的** (见第 6 条), 但**不影响本条成立** —— 因为 `:491-493` 的休眠只看 `idleTicks`,
  而 `idleTicks` 可以在机器**确实停摆**之后自然累积 (比如之前就已经休眠了), reload 只是让这个休眠变成永久。
- minimal fix: `stop()` 不要 `worlds.clear()`, 或者给 `MachineScheduler` 加
  `fun requeueAll() { MachineRegistry.all().forEach { if (!it.state.off || it.state.job != null || it.state.pendingOutput != null || it.state.burn != null) enqueue(it) } }`,
  并在 `ensureMachineRuntime()` 的 `scheduler.start()` 之后调用它。

---

## 6 idlePhase 在 pending 阻塞时仍累加 idleTicks — **WRONG (整体)**

- verdict: WRONG (整体); 真实 bug 是 **GUARD-DEAD** (新), 不是"输出堵塞会让机器入睡"
- severity: NONE (原主张) / 真实问题 MEDIUM
- evidence: `MachineProcessor.kt:459-495`
  ```
  459:         val blocking = when {
  460:             state.pendingOutput != null -> MachineStatus.OUTPUT_FULL
  461:             state.pendingByproduct != null -> MachineStatus.BLOCKED
  462:             baseStatus != MachineStatus.IDLE -> baseStatus
  463:             else -> null
  464:         }
  465:         if (blocking != null) {
  466:             return StepResult(previous, transitionStatus(machine, blocking, tick), drawn, gridGained = 0L)
  467:         }
  ...
  483:         val status = when {
  484:             state.pendingOutput != null -> MachineStatus.OUTPUT_FULL
  485:             state.pendingByproduct != null -> MachineStatus.BLOCKED
  486:             baseStatus != MachineStatus.IDLE -> baseStatus
  487:             else -> MachineStatus.IDLE
  488:         }
  489:         val current = transitionStatus(machine, status, tick)
  490:         state.idleTicks += 1L
  491:         if (def.idleTimeout > 0L && state.idleTicks >= def.idleTimeout) {
  492:             state.off = true
  493:         }
  ```
- why: `:465-467` 在 `pendingOutput != null` 时**直接 return 并跳过** `:490` 的 `idleTicks += 1L`。
  因此"输出堵塞的机器会累积 idleTicks 并触发休眠"**是假的**; 报告说"`idleTicks` 在 blocked 路径上
  仍自增"与代码相反 (它把 `:465` 的早退漏了)。真正的问题是 `:483-488` 的 `status` 三元组在
  `blocking != null` 之后**永远走不到 `pendingOutput` 分支** —— 那是死代码, 只有非阻塞路径会把
  `status` 落到 `IDLE`。也就是说 `:484-485` 是死守卫, 而不是"会造成误睡"。副作用: `OUTPUT_FULL` 的
  优先级本意是"结构性阻塞优先于供电", 但 `pendingOutput` 只在阻塞分支里生效, 而阻塞分支在
  `:466` 返回时带的是 `drawn` 而不是钳过的 `gridGained` —— 行为尚可, 仅是可读性陷阱。
  (相关: `:460-461` 与 `:484-485` 的重复逻辑, 建议只保留一份。)
- minimal fix (给真实问题): 删掉 `:483-488` 里已被 `:459-464` 覆盖的两个分支 (保留 `baseStatus`
  / `IDLE` 二选一), 并加注释 "pending 阻塞已在 :465 早退, 此处不可能命中"。

---

## 7 `%production%` 双重乘 100 — **CONFIRMED (仅 `:585`)**

- verdict: CONFIRMED
- severity: LOW (占位符文本错, 不是经济问题)
- evidence:
  - `PowerFormat.kt:63-64`
    ```
    63:     /** 0-100 的整型百分比。 */
    64:     fun percent(progress: Double): Int = (progress.coerceIn(0.0, 1.0) * 100).toInt()
    ```
  - `MachineMenus.kt:585` `"production" -> PowerFormat.percent(productionRatio(machine) * 100.0).toString()`
  - `MachineMenus.kt:634-639` `productionRatio` 的返回值域被 KDoc 与实现都限定在 `0.0 ~ 1.0`
    (`return (machine.state.productionBuffer / need.toDouble()).coerceIn(0.0, 1.0)`)。
- why: `ratio*100` 落到 `0..100`, 再被 `percent` 的 `coerceIn(0.0, 1.0)` **夹到 1.0**, 于是
  `%production%` 恒为 `100` (除非 job 为 null 时 `productionRatio` 返回 0.0 → 显示 0)。
  我已 grep 全仓库 `percent(` 的调用点, 共 5 处: `PowerFormatTest.kt:43-45` (测试, 0.5→50 正确)、
  `MachineCommand.kt:68` (`percent(job.progressRatio)` 正确)、`MachineMenus.kt:519` (`progressRatio` 正确)、
  `MachineMenus.kt:581` (`burn.progressRatio` 正确)、`MachineMenus.kt:585` (**唯一错误**);
  `power/` 目录下 0 处。所以"整个 percent 家族都不可信"言过其实, 只有 `:585` 一处错。
- minimal fix: `"production" -> PowerFormat.percent(productionRatio(machine)).toString()`

---

## 8 consumeFromSlots 跨 key 非原子 — **WRONG (不可达)**

- verdict: WRONG — 唯一实现下不可达; 只在"外部 `MachineAccess` 实现"这种假想条件下才有意义
- severity: NONE
- evidence:
  - `MachineProcessor.kt:262-272` 的循环确实没有回滚:
    ```
    264:             for (item in recipe.inputs) {
    265:                 if (!consumeFromSlots(machine, inputSlots, item.normalized, item.amount)) {
    267:                     state.inputSignature = -1L
    ```
  - 但 `consumeFromSlots` (`:560-580`) 的第一步是**全量统计**同一 key 的可用量:
    ```
    562:         val normalized = MachineSlot.normalizeKey(key)
    563:         var available = 0
    564:         for (slot in slots) {
    567:             available += machine.access.itemAmount(slot.index)
    568:             if (available >= amount) break
    569:         }
    570:         if (available < amount) return false
    ```
  - `MachineInventoryAdapter.consume` (`MachineInventoryAdapter.kt:27-35`) 只做
    "amount 超出当前槽量就返回 false", **不校验 key**:
    ```
    28:         if (amount <= 0) return true
    29:         val stack = inv().getItem(index) ?: return false
    30:         if (stack.type.isAir || stack.amount < amount) return false
    ```
  - 而 `MachineProcessor.step` 全程在**主线程**单线程执行 (`MachineScheduler.kt:26-32,122-138` 的 busy 锁),
    `MachineAccess` 的唯一生产实现 `itemAmount`/`itemKey` 直接读同一个 `Inventory`。
- why: 在"统计→扣除"之间没有任何并发写入者 (单线程 + 同一 Inventory 实例, 且统计与扣除之间没有
  任何挂起点), 所以 `available >= amount` 成立时, 紧随其后的扣除**必然**成功; 第二个 input 的失败
  只可能来自"第一个扣除改变了它的可用量"——但两者是不同的 `normalized` key 且
  从未被 `consume` 触碰 (key 校验在 `:566/:575`), 因此不可能。真正能触发的是**外部 `MachineAccess`
  实现**或 `Inventory` 被别的插件异步修改, 那是契约问题 (见 scan-machine 自己的 LOW 条目), 不是这个
  tick 路径的缺陷。结论: 在现行实现下不可达, 报 MEDIUM 属于过度陈述。
- minimal fix: 不必改 `:264-271`。若想更稳, 把 `:264` 的循环改成"先对全部 inputs 做一次
  `available()` 预检, 再统一扣除", 但这是**防御性**重构, 不是修 bug。

---

## 9 fuelFor 的 `#tag` 燃料 — **WRONG (参数顺序没反; 文档漂移是真)**

- verdict: WRONG — 报告说"参数互换导致 tag 永不匹配"是错的; README 漂移是**真的**但应在文档侧修
- severity: NONE (代码) / 文档漂移 MEDIUM
- evidence:
  - `MachineDefinition.kt:210-215`
    ```
    210:     fun fuelFor(itemKey: String?): MachineFuel? {
    211:         if (itemKey == null) return null
    212:         val normalized = MachineSlot.normalizeKey(itemKey)
    213:         return fuels.firstOrNull { it.normalized == normalized }
    214:             ?: fuels.firstOrNull { it.normalized.startsWith("#") && ItemTagMatcher.matches(normalized, it.normalized) }
    ```
  - `MachineSlots.kt:83-90` `normalizeKey`: `s.startsWith("#") -> s` (**首字符是 `#` 时原样返回**)。
  - `ItemKeys.keyStringOf` → `ItemKeys.keyOf` → `Vanilla` 的 canonical 是 `"material:${material.name.lowercase()}"`
    (`ItemKey.kt:43`), 从 `Inventory` 里读到的物品 key **永远不会**以 `#` 开头。
  - `ItemTagMatcher.matches` (`ItemTagMatcher.kt:38-43`) 的参数正是 `(itemKey, tagKey)`, 且
    `matchesStack(stack, tagName)` 用的是 `tagName.removePrefix("#")` 后的名字 —— 语义一致。
- why: 实测参数顺序是**(真实物品 key, 标签)** = **正确的**用法: `normalized` 来自
  `machine.access.itemKey(slot.index)` (真实物品), `it.normalized` 是燃料表里的 `#...` 标签。
  `matches` 用 `ItemKeys.build(normalized, 1)` 构建 stack, 煤 → `material:coal` 可构建, 于是
  `#minecraft:coals` **能命中**。报告的根因分析自我矛盾 (先写"这一次是对的", 又写"参数被互换"),
  最终结论错误。**真正的问题**是 `IterTagMatcher.matches` 对"槽内物品是 `chotenfuns:xxx` 且其 material
  命中 tag"的情形也能匹配 (因为是按 material 建的 stack), 属宽匹配, 但这不是报告说的"永不匹配"。
- 剩余的真实缺陷 (文档): `README-machine.md:165` / `CONTENT_INVENTORY.md:69` 声称 `fuels`/`filters`
  支持 `#namespace:tag` —— 代码**确实支持** (如上), 所以报告把它列为"文档与代码矛盾"也站不住;
  真正值得记的是 `ItemTagMatcher.matches` 的实参顺序极易被误用 (任何一个调用方写反都会静默 false,
  且没有测试覆盖)。建议补一条 `fuelFor("#tag")` 的单元测试钉死语义, 而不是改代码。

---

## 10 `MachineTypeRegistry.machinesOf` / `machineCount` 恒空 — **CONFIRMED**

- verdict: CONFIRMED
- severity: LOW
- evidence:
  - `MachineType.kt:342-356` (定义 + `rebuildIndex`)
  - 全树 grep `rebuildIndex|machinesOf|machineCount` 只有 7 处命中: `DebugDump.kt:155` (消费)、
    `MachineContentLoader.kt:77` (同名的**另一个** `machineCount()`, 属于 `MachineRegistry.size`)、
    `MachineCommand.kt:87` (消费)、`MachineType.kt:275` (KDoc)、`:343`/`:346`/`:349` (定义)。
    **没有任何调用 `rebuildIndex(...)` 的地方。**
  - `MachineType.kt:323` `register()` 只 `index.clear()`。
- why: `index` 永远是空 map, `machinesOf` 走 `index[type.id] ?: emptyList()` 恒返回空列表,
  于是 `/ctfmachine types` (`MachineCommand.kt:87`) 与 `/ctfdebug` (`DebugDump.kt:155`) 恒显示 0 台。
  报告成立。
- minimal fix (推荐做法 a): 删掉 `index`/`machinesOf`/`machineCount`/`rebuildIndex`,
  命令侧改成 `MachineDefinitionRegistry.definitions().count { it.type.id == type.id }`。
  (做法 b 也可以: 在 `MachineDefinitionRegistry.register/unregister/clear` 末尾调 `rebuildIndex`。)

---

## 11 `MachineCompleteEvent` 的 recipeId 走全局 AtomicReference — **CONFIRMED**

- verdict: CONFIRMED
- severity: LOW
- evidence:
  ```
   68:     fun fireComplete(machine: MachineInstance, result: MachineProcessor.StepResult) {
   71:             MachineCompleteEvent(
   72:                 machine.machineId,
   73:                 lastCompletedRecipe.getAndSet(null) ?: "unknown",
   74:                 machine.state.pendingOutput,
   75:                 machine.state.pendingByproduct,
   84:     private val lastCompletedRecipe = java.util.concurrent.atomic.AtomicReference<String?>(null)
   86:     internal fun recordCompletedRecipe(recipeId: String) {
   87:         lastCompletedRecipe.set(recipeId)
  ```
  与 `MachineProcessor.kt:189-191` / `:207-213` (先 `recordCompletedRecipe` 再 return) 以及
  `MachineScheduler.kt:232-235` (由 `handleResult` 消费)。
- why: `record→fire` 之间是单线程同步的, **正常路径不串台**; 但凡是"记录了却没 fire"的路径都会留下
  脏值并被**下一台**完工机器 `getAndSet(null)` 取走: 例如 `MachineProcessor.step` 在 `:191` 之后、
  `handleResult` 之前抛异常 (被 `MachineScheduler.kt:218-229` 吞掉并 park 该机器), 或者
  `fireSafely` 内部 `runCatching` 失败 (`MachineEvents.kt:113-117`)。另外 `:74-75` 读的是
  `machine.state.pendingOutput` —— 与 `:198` 的覆盖式赋值叠加后, 事件里的产物可能与本次完工不符。
  报告成立, 但"偶发拿到别的机器的 recipeId"的触发条件应写成"上一次完工的事件派发失败"。
- minimal fix: 给 `StepResult` 加 `completedRecipeId: String? = null` + `completedOutput/byproduct`
  快照, `MachineProcessor.kt:207-213` 填 `job.recipeId`, `fireComplete` 直接从 `result` 取,
  彻底删掉 `lastCompletedRecipe`。

---

## 12 `onRemove()` → `onUnload()` 双触发 — **CONFIRMED (CE 两个都调), 后果 MIS-SEVERITY**

- verdict: CONFIRMED (都会调用); 报告把它当成缺陷 → MIS-SEVERITY(LOW→ 更接近 NONE, 只保留一处无害噪声)
- severity: LOW
- evidence:
  - `MachineBlockBehavior.kt:278-280` `override fun onRemove() { onUnload() }`;
    `PowerNodeBlockBehavior.kt:351-354` 的 `onRemove()` 也做 `unregister`。
  - CE 侧: `WorldStorageInjector.java:118-128`
    ```
    118:                     BlockEntity blockEntity = chunk.getBlockEntity(pos, false);
    122:                                 blockEntity.preRemove();     // -> controller.onRemove()
    127:                         chunk.removeBlockEntity(pos);    // -> controller.onUnload()
    ```
    `BlockEntity.java:118-120` `preRemove()` → `this.controller.onRemove()`;
    `CEChunk.java:486-495` `removeBlockEntity()` 在 `activated` 时 `blockEntity.controller.onUnload()`。
    原生方块分支 `:180-187` 同样是 `preRemove()` + `removeBlockEntity()`。
- why: 确实**两个都会被调用**, 且 `machine.onRemove()` 又转调 `onUnload()` ⇒ 净效果是
  `onUnload()` 被调用**两次** (或 `onRemove`→`onUnload` 加 CE 的 `onUnload` 共两次)。但下游是否幂等
  我已逐个核对:
  - `MachineMenus.forget(key)` — `remove` 各 3 张表 + 关闭视图, 幂等;
  - `MachineRegistry.unregister(key)` — map remove, 幂等;
  - `PowerNodeBridge.unregisterMachineNode(key)` — unregister, 幂等;
  - `inventory.viewers.toList().forEach { closeInventory() }` — 幂等。
  所以没有实际破坏, 只是多一次 `forget`/日志噪声。**报告说这是缺陷属于过度陈述**;
  真正值得记的是 `onRemove` 直接转调 `onUnload` 把"破坏方块"与"区块卸载"混为一谈, 语义模糊。
- minimal fix: `onRemove()` 里不要 `onUnload()`, 只做 `live != null` 时的必要清理 (或不写),
  让 CE 自己的 `removeBlockEntity → onUnload` 负责收尾。

---

## 13 `generateToGrid` 返回值被忽略 — **CONFIRMED**

- verdict: CONFIRMED
- severity: LOW
- evidence:
  - `MachineProcessor.kt:308-314` (燃料) 与 `MachineType.kt:406-411` (太阳能) 都是
    `environment.generateToGrid(...)` 后紧跟 `context.generate(produced)`, 未接返回值。
  - `MachineBlockBehavior.kt:521-527` `generateToGrid` 在无 manager / 无网络 / 网络不可用时 `return 0L`;
    `PowerGridEnergy.kt:144-154` `deposit` 受 `pool.capacity - pool.stored` 限制, 返回**实际注入量**。
  - `MachineType.kt:211-222` 的 KDoc 明写 `generationPerTick` 是"配置值"、`generate()` 是"注入量"。
  - 但 `MachineState.kt:143-144` 把 `generatedTotal` 的注释写成"**实际注入**电网的能量 (累积统计用)",
    而全树 grep `generatedTotal` 只有读/序列化, **没有任何写入** (死字段)。
- why: **能量守恒没有问题** —— `deposit` 已经按容量截断并返回实际量, 被丢弃的只是"返回值", 能量本身
  没有凭空产生; 用户可见的后果仅限于: (i) `StepResult.gridGained` 与 `%generation%` 报的是理论值,
  电网满时显示虚高; (ii) `generatedTotal` 永远是 0 (字段从未累加)。所以"统计/展示失真"成立,
  "能量丢失"不成立。severity LOW。
- minimal fix: `val injected = environment.generateToGrid(...)`; `context.generate(injected)` 并把
  `state.generationPerTick = produced` 作为"理论值"单独展示; 顺手把 `generatedTotal += injected`
  或删掉该字段。

---

## 14 `ItemManager` 索引 — **MIS-SEVERITY(HIGH→LOW), 且真实机制与报告不同**

- verdict: MIS-SEVERITY — 报告的"HIGH"应为 LOW; 而且它认定的"常见 case 会失效"是**假的**,
  真实存在的是"定义被删后索引残留 → 该物品永不被判 Unknown" (窄得多)
- severity: LOW
- evidence:
  ```
  69:         synchronized(lock) {
  70:             items[resolved.fullId] = resolved
  73:             val existing = itemsByPath[resolved.path]
  74:             val newIsDefault = resolved.fullId.substringBefore(':') == ChoTenItem.DEFAULT_NAMESPACE
  75:             val existingIsDefault = existing?.fullId?.substringBefore(':') == ChoTenItem.DEFAULT_NAMESPACE
  76:             if (existing == null || newIsDefault || !existingIsDefault) {
  77:                 itemsByPath[resolved.path] = resolved
  78:             } else {
  79:                 warningS("Item path '${resolved.path}' collision: keeping '${existing.fullId}', ignoring '${resolved.fullId}'")
  ```
  ```
  90:     fun clear() {
  92:             items.clear()
  93:             itemsByPath.clear()
  ```
  `ChoTenContent.registerAll` (`:58-64`) 无 `clear()`; 全树 grep `ItemManager.clear(` **0 处调用**。
- why (精确厘清两侧):
  1. **同一 item 重注册 (reload 的常见 case)**: 重注册同一 `chotenfuns:xxx` 时 `newIsDefault == true`
     ⇒ `:76` 为真 ⇒ `:77` **无条件覆盖**。`items` 与 `itemsByPath` 都指向新实例, **索引不会变陈旧**。
     报告在正文里已经自认 "**确实**会覆盖", 却仍把标题写成 "reload 从不刷新 path 索引 → 两件不同的物品",
     这是自相矛盾的定级基础。
  2. **定义被删除 (真问题)**: `items` 与 `itemsByPath` 都没有删除路径 ⇒ `ItemManager.get("ruby")`
     (`:52` `getById ?: getByPath`) 继续返回**已删除定义**的实例。于是 `ItemKey.parse("ruby")`
     (`ItemKey.kt:128`) 返回 `ChoTen(old)`, `ItemKeys.keyOf` (`:187`) 也命中 ⇒ 这件物品**永远不会**
     被判成 `ItemKey.Unknown`, `/ctfdebug` 与 `warnUnresolved` 都不会告警; `ItemManager.buildItem`
     仍能构建出旧定义外观。真实影响是"删除不生效 + 无法诊断", 不造成刷物品/丢物品。
     (注意 `items` 与 `itemsByPath` 在这一侧是**一致地陈旧**, 不会出现"两个不同物品"的撕裂。)
  3. 报告漏掉的第三个不一致: `getById` 与 `getByPath` 的分键规则不同; 当 `items` 被清空而
     `itemsByPath` 未清 (只有 `clear()` 会同时清, 而它无调用者) 才会撕裂 —— 这条在现状下**不发生**。
- minimal fix: 在 `ChoTenContent.registerAll()` 里, 注册后重建 path 索引:
  `rebuildPathIndex()` = 清空 `itemsByPath` 后遍历 `items.values` 按"默认命名空间优先"重填;
  或者给 `ItemManager` 加 `unregister(fullId)` 并在 reload 的差量注销里调用。
  不要改成"`itemsByPath` 无条件覆盖" —— 那会破坏现有的跨命名空间保护 (注释 `:71-72`)。

---

## 15 `*S` 日志全走 `submitAsync` — (a) CONFIRMED, (b) CONFIRMED-stateless, (c) 真实但影响 NONE

- verdict: 部分 CONFIRMED。 (a) 顺序确实不保证 (事实性); (b) DISABLE 期间**仍会提交** (`submitAsync`
  无条件投递), 但由于全是**无状态**调用, 在停服窗口里丢失/迟到**没有业务后果**; (c) `by lazy` 语义正确,
  但被兜住, 影响 NONE
- severity: LOW (整体)
- evidence:
  ```
  37: fun infoS(message: String) {
  38:     submitAsync {
  39:         ChoTenFun.consoleSender.sendStringAsComponent("<#9a9aa2>$prefix [<#6fb3b0>INFO</#6fb3b0>]</gray> <reset>$message")
  40:     }
  41: }
  43: fun warningS(message: String) {
  44:     submitAsync {
  ```
  `ChoTenFuns.kt:34-39`
  ```
  34:     val console by lazy { console() }
  35:     val consoleSender: CommandSender by lazy {
  38:         console.castSafely<CommandSender>() ?: org.bukkit.Bukkit.getConsoleSender()
  ```
  `langLog.kt:55-64` `sendStringAsComponent` 走 `Audience.sendMessage`, 参数全部是局部值。
- why:
  - (a) **正确**: `submitAsync` 派发到线程池, 多线程 `Audience.sendMessage` 的相对顺序不保证。
    但每条消息都是自包含的, 唯一实际后果是排障时日志顺序与执行顺序不一致。
  - (b) **技术上正确、实质上无后果**: 没有 "插件 disable 后仍写业务数据" 的路径 (消息文本在提交前
    就已求值成不可变 String), 最坏情况是最后几条日志丢失。把它报成 HIGH 是错的。
  - (c) `by lazy` **不缓存异常**是 Kotlin 的事实; 但 `consoleSender` 是同步 `by lazy` (不是异步),
    且 `console.castSafely(...) ?: Bukkit.getConsoleSender()` 有 `?:` 兜底, 所以"每次访问重试"的
    代价只是一次 `console()` 调用, 不会抛到调用方。报告把 `SertralineItemSource` 的 `runCatching`
    当作"风险已被证实", 那是**过度推断** (那里是别的 API 需要保护)。
  - `consoleSender` 在**异步线程**上被读取: `CommandSender.sendMessage` (CraftBukkit 的
    `ConsoleCommandSender`) 是线程安全的, 所以"安全性"这一侧没问题。
- minimal fix: 把 `infoS`/`warningS`/`severeS` 改成同步直接 `ChoTenFun.consoleSender.sendStringAsComponent(...)`
  (代价可忽略), `fineS`/`debugS` 保留异步。这是"更好"而不是"修 bug"。

---

## 16 `MachineMenus` 的三张表按机器累积 / 无退出清理 — **证据行号错误, 结论 WRONG**

- verdict: WRONG — 报告引用的 `:47-62` 三张表**已经在别处被清理** (report 说 "只清机器被拆除的 key"
  也是错的, 它被 `onClose` 与 `forget` 双向清理); 但它**漏看了**同一段里真正的缺陷 (B2: onClose 的
  GUARD-DEAD)
- severity: NONE (报告的这类); 真实残留 MEDIUM (见 B2)
- evidence:
  - `MachineMenus.kt:47-62` 确实是 `pendingSlots` / `viewBaseline` / `clickBefore` 的定义。
  - 但清理路径不止 `drainAllPending`:
    ```
    198:                 if (openMenus.values.none { it === machine }) {
    199:                     viewBaseline.remove(machine.key)
    200:                     pendingSlots.remove(machine.key)
    201:                     clickBefore.remove(machine.key)
    ```
    (`onClose` 里); 以及 `forget(key)` (`:248-257`) 里 `pendingSlots.remove/key` 等三条。
    `stopRefreshTask()` (`:446-455`) 也 `clear()` 三张表。
  - `drainMachine` 的 `:271-280` 会把已消费的条目从 `pendingSlots` 里 `remove` 掉, 空 map 也 `remove`。
- why: 报告的假设是"这三张表只由 `drainAllPending` 清理, 而它只处理已拆除的 key"。实际上
  `onClose` 在"本机已无观看者"时会清三张表, `forget` 在方块拆除时清, `stopRefreshTask` 在 reload 时清。
  剩下的泄漏面**只有**: 玩家点击后**断线且从未触发 `onClose`** (踢线/崩服) 且该机器**有别的视图仍开着**
  这一种窄情形, 而且被 `:198` 的"还有别的观看者"守卫刻意保留 —— 这是设计而不是疏漏。
  `openMenus` 本身确实**没有** `PlayerQuitEvent` 清 (全树 grep `PlayerQuitEvent` 只有
  `CargoListener.kt:8,76`), 这一点报告是对的, 但那是 scan-machine 的 LOW 条目, 不是本条的 HIGH 面。
- minimal fix: 若要收口, 加 `PlayerQuitEvent` handler: `openMenus.remove(uuid)` +
  把该 UUID 从三张 inner map 里移除 (`entries.map { it.value.removeIf { v -> v.second == uuid } }`),
  而不是在 `onClose` 的守卫里依赖"还有没有观看者"。

---

## B2 (NEW) `onClose` / `drainAllPending` 里带默认值的 `remove(k, v)` 是编译错误, 我加探针验过

- verdict: NEW / CONFIRMED (逻辑分支不可达 = GUARD-DEAD)
- severity: MEDIUM (真正的"陈旧基线复用"来源; 报告第 16 条本想指这条路, 但指错了)
- evidence (探针实测, 已删除):
  - 我临时加的 `__probe.kt` 里, 原样写
    ```
    fun o1(k: PowerNodeKey) { val m: MutableMap<Int, UUID> = LinkedHashMap(); m.remove(k) }
    ```
    `gradlew :project:common:compileKotlin` 报:
    ```
    e: .../__probe.kt:20:11 Type inference failed. The value of the type parameter K should be mentioned in input types
    ```
  - 对照: `MutableMap<Int,UUID>.remove(Int)` (单参) **编译通过**; `ConcurrentHashMap<K,MutableMap<..>>.remove(K)`
    **编译通过**; `kotlin.collections.AbstractMutableMap<Int,String>.remove(1,"a")` **编译通过** (走 2 参)。
- why: `MachineMenus.kt:198-201` 的清理逻辑在执行前就被一个恒真的守卫短路:
  - `:198` `openMenus.values.none { it === machine }` —— 此刻 `openMenus` 里放的**就是** `machine`
    (`:196` 的 `closeInventory()` 会触发 `onClose` 重入并先 `remove`, 所以实际是否命中取决于重入顺序,
    但 `:201` 的 `it === machine` 恒为 `true`, 因此 `:198` 为 false 时 `:199-201` 整块被跳过);
  - `:201` `pendingSlots.remove(machine.key)` 的类型是 `(Int, UUID)` 的 Map, 用 `PowerNodeKey` 去
    `remove` 根本选不到可编译的重载 —— 也就是说这两行**从来不可能按注释意图生效**。
  由于 `:196` 之前的 `:195` `drainMachine` 已经按玩家消费了条目, 实际影响被弱化成"每次都要靠
  `drainMachine` 逐条收"; 一旦玩家断线 (无 `onClose`), 就回到第 16 条说的窄泄漏。
- minimal fix: `:198-201` 的 remove 用 `remove(key, value)` 的 **Java 2 参重载**会被 `AbstractMutableMap`
  桥接/或显式 `(pendingSlots as MutableMap<PowerNodeKey, MutableMap<Int, UUID>>)` 强转; 更简单的是
  直接调既有函数 `forget(machine.key)` 并把"还有其它观看者"的判断挪进来:
  `if (openMenus.values.none { it === machine }) forget(machine.key) else { /* 只去掉本玩家的 entry */ }`。

---

## B3 (NEW) README 示范的 `remove(key, value)` 在本工程的 Kotlin 版本下编不过

- verdict: NEW / 文档漂移
- severity: LOW
- evidence: 仓库文档里把 2 参 `remove` 当作可用 API 示范 (见 `MachineMenus.kt:452-453` 的注释
  "clickBefore 与 pendingSlots 配对使用") 与第 B2 条; 实际探针证明 2 参在 `AbstractMutableMap` 上
  存在但在这条 `(PowerNodeKey, Int)` 组合上**不可编译**。
- why: 与我上面 Control-1 的结论一致 (2 参只在 `AbstractMutableMap.remove(V)` 上可用, 且返回
  `Unit`/被桥接成单参语义)。这是"代码写法陷阱", 不是功能缺陷。
- minimal fix: 不写 2 参重载, 用 `get(k).also { v == it }.let { if (it) remove(k) }` 或显式
  `(m as MutableMap<K,V>).remove(k, v)` 强转前先确认语义。

---

## 17 `/ctf reload` 先报成功、`async` 参数被忽略、中途抛异常后续阶段静默 — **CONFIRMED**

- verdict: CONFIRMED (三个阶段结论都对)
- severity: LOW
- evidence:
  - `CommandChoTenFuns.kt:93-97`
    ```
    94:             val s = sender
    95:             ChoTenFun.reloadCustomConfig(async = false)
    96:             s.sendMessage("§bChoTenFuns 配置已触发重载")
    ```
    `reloadCustomConfig` 只是把闭包排进队列, 所以 `:96` 在**任何工作之前**就发出成功提示。
  - `ChoTenFuns.kt:247` `fun reloadCustomConfig(async: Boolean = true) {` 与 `:252`
    `submit(async = false) {` —— 形参 `async` 从未被读取。编译器已亲口确认:
    我这次 `--rerun-tasks` 编译的输出里有
    `w: .../ChoTenFuns.kt:247:28 Parameter 'async' is never used`
  - 未包 `runCatching` 的阶段 (逐个核对 `:253-299`): `:253` `reloadTimesCounter.incrementAndGet()`,
    `:254` `config.reload()`, `:256-257` `devMode`/`DebugCore.devMode`,
    `:258` `initializeItemPredicate()`, `:272-275` `PowerBlockBehaviors.register(...)`,
    `:278-283` power 配置读取与 `setHubBaseCapacity`, `:285/287-288` `stopPowerService()`/
    `initializePowerSystem()`, `:292` `PowerNodeBridge.registerExistingNodes()`, `:295` `ensureMachineRuntime()`,
    `:299` `CargoScheduler.start(cargoPeriod)`。
    只有 `:260-261` `initializeSertralineSource`、`:262-268` `LoreFormatManager`、`:270-271` `loadContent` 三处有保护。
- why: 只要 `config.reload()` 或 `initializePowerSystem()` 抛一次, 闭包在 TabooLib 的 executor 里终止,
  后面的 `ensureMachineRuntime()` (`:295`) 与 `CargoScheduler.start` (`:299`) 都**不会执行**,
  而管理员已经收到"已触发重载"。`/ctfdebug reload` (`DebugCommands.kt:2105-2107`) 因为
  `reloadCustomConfig` 只是排队, 其 `runCatching{...}.onFailure` 也**永远捕获不到**真正的重载异常。
- minimal fix: `reloadCustomConfig` 返回 `Result<Unit>`, 每个阶段单独 `runCatching` 并汇总;
  命令侧 `submit { val r = ChoTenFun.reloadCustomConfig(); if (r.isSuccess) ok else fail(...) }`;
  删掉未使用的 `async` 形参 (或真的传给 `submit(async = async)`, 但既然内部注释说必须主线程, 应删掉)。

---

## 18 Gradle — relocate 固定版本名 / `paper-api` 用 implementation / `libs/` 声明两次

- verdict: relocate **CONFIRMED / SUSPECTED(无实际危害)**; `paper-api` implementation **SUSPECTED**;
  `libs/` 重复 **CONFIRMED**
- severity: LOW
- evidence:
  - `plugin/build.gradle.kts:23` `relocate("kotlinx.serialization", "kotlinx.serialization170")`;
    `build.gradle.kts:29` `kotlin("plugin.serialization") version "1.9.24"`;
    `build.gradle.kts:60` `skipKotlinRelocate = false`。
    全树 grep `@Serializable` / `kotlinx.serialization` 的**代码**引用: 只有 `parseToMap.kt` 的
    jackson (不是 kotlinx)。`plugin.serialization` 编译器插件因此**没有使用者**。
  - `build.gradle.kts:115` `implementation("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")`,
    而同一段里其它服务端 API 都是 `compileOnly` (`:101-103` craft-engine, `:109` placeholderapi,
    `:122` VaultAPI, `:126` Sertraline jar)。TabooLib 的 bundler 会处理 `implementation` 作用域
    (这正是全树其余条目都改 `compileOnly` 的原因)。**但我无法在没有执行完整 `build` 的情况下
    断言 paper-api 真的进了最终 jar** —— 该结论依赖 TabooLib gradle 插件行为, 未验证。
  - `libs/` 两次: `:126` `compileOnly(files(rootProject.file("libs/Sertraline-3.13.0.0-api.jar")))`
    与 `:130` `compileOnly(fileTree("libs"))`。后者会把 `libs/` 下**任何** jar 静默加进编译类路径
    (含 Sertraline 自身的重复声明), 但两者都是 `compileOnly`, 不会进产物, 只是编译期冗余;
    报告说"打包两次"是**错的** (`compileOnly` 不参与打包)。
- why: relocate 到固定版本名 `kotlinx.serialization170` 的写法本身来自其它 TabooLib 项目模板,
  在本仓库没有任何 kotlinx 使用者, 属于**死配置**, 危害仅限于"将来有人不小心用了 kotlinx.serialization
  时会出现类名漂移"。`paper-api` 用 `implementation` 是可疑写法但需要实际 `build` 产物才能定性
  (报告的 `SUSPECTED` 标签是恰当的)。`libs/` 重复是**真实存在的冗余** (但报告说"打包两次"错)。
- minimal fix: 删 `relocate("kotlinx.serialization", ...)` 与 `kotlin("plugin.serialization")`;
  `:115` 改 `compileOnly`; 删 `:130` 的 `fileTree("libs")`, 保留 `:126` 的显式声明。

---

## B4 (NEW) `plugin.serialization` 是死配置 (与 18 相关)

- verdict: NEW / CONFIRMED (无使用者)
- severity: LOW
- evidence: `build.gradle.kts:29`; grep `@Serializable` / `kotlinx.serialization` 在
  `project/**/*.kt` 里**没有**代码级使用 (只有 `parseToMap.kt` 的 jackson)。
- why: 编译器插件在无 `@Serializable` 时对产物无影响; 与 relocate 配对使用时才会引入风险。
- minimal fix: 同 18。

---

## 19 `plugin.yml` 的 `api-version: 1.13` / `folia-supported: true` — **WRONG**

- verdict: WRONG — 仓库里**没有** `plugin.yml` 资源文件; 报告的 "生成产物" 引用无法从源码复现
- severity: NONE
- evidence:
  - `Get-ChildItem E:\ChoTenFuns -Recurse -Filter plugin.yml` → **0 处** (含 `plugin/`,
    `project/`, `project/common-files/` 的 `resources/`)。
  - `project/common-files/src/main/resources/` 下唯一资源是 `config.yml`; `project/common/src/main/resources/`
    下是 `cargo/*.yml` 与 `machines/*.yml`。
  - `plugin/build.gradle.kts:1-16` 的 `taboolib { description { ... } }` 只声明 `name`/`desc`/
    `contributors`/`dependencies`, **没有** `api-version` 或 `folia-supported` 字段。
  - 全树 grep `api-version|folia-supported` 在 `*.kt` / `*.kts` / `*.yml` 里 **0 命中**。
- why: `plugin.yml` 由 TabooLib 的 gradle 插件在构建期生成 (`description{}` DSL), 其默认值由
  **Gradle 插件版本**决定, 不由本仓库源码决定。报告的 `plugin/build/libs/.../plugin.yml` 引用是
  某个**历史构建产物**的截取; 我无法从当前源码复现 `api-version: 1.13`, 也无法证明它今天仍是 1.13 ——
  因此这条只能算 `UNVERIFIABLE (基于旧产物)`, 而"报告说它来自资源/生成配置"是 WRONG。
  即便如此, "`folia-supported: true` 与 `Bukkit.getRegionScheduler` 的使用面" 值得单独评估
  (`PowerNodeBlockBehavior.kt:191,217` 有 `VersionHelper.hasFoliaPatch` 分支, 说明作者**有**考虑过),
  但那是新的主张, 不在本次裁定的 19 条内。
- minimal fix: 若要钉死 `api-version`, 在 `plugin/build.gradle.kts` 的 `taboolib { description }` 里
  显式配置 (若 gradle 插件支持), 或在 `plugin/src/main/resources/plugin.yml` 放一份覆盖文件;
  在改动前先 `./gradlew taboolibMainTask` 后解包核对**当前**生成的 `plugin.yml`。

---

## 额外发现 (报告完全遗漏)

1. **`generatedTotal` 是死字段** — `MachineState.kt:143-144` 声明"实际注入电网的能量 (累积统计用)",
   但全树**无任何写入** (只有 `MachineCodec.kt:67,106` 的序列化/反序列化与 `MachineMenus.kt:571` 的展示)。
   `%generated%` 永远显示 0 或存档里的旧值。LOW。
2. **`MachineInventoryAdapter` 的 `override` 少写 / 文件可疑** — 我读到的 `MachineInventoryAdapter.kt`
   (92 行) 里 `consume` (`:27`) 与 `insert` (`:37`) **没有** `override` 修饰符, 与相邻的
   `itemKey`/`itemAmount`/`maxStackOf`/`signature` 不一致。若 `MachineAccess` 声明了同名方法, 这会**编译失败**;
   若编译通过, 说明 `MachineAccess` 的这两个方法不是抽象成员 —— 需要作者确认 (我没据此下结论)。
   LOW / 待确认。
3. **`ItemTagMatcher.matches` 的实参顺序没有测试** — `fuelFor` 是它唯一的机器侧调用者; 任何一处写反都会
   静默 false 且无告警。建议加 `fuelFor("#minecraft:coals")` + `accepts()` 的回归测试 (见第 9 条)。
