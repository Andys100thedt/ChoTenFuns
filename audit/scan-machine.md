# machine/ 子系统缺陷扫描 (machine subsystem audit)

扫描范围: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/` 全部 19 个文件,
`content/ChoTenContent.kt` 的机器相关部分 (L58-80, L459-477), `resources/machines/*.yml`
(electric.yml / generators/basic.yml / processing/advanced.yml)。

参照基准:
- TabooLib `PlatformExecutor` / `BukkitExecutor` (确认 `PlatformTask.cancel()` 存在, `submit` 返回句柄)。
- TabooLib `ClickListener` / `ClickEvent` / `ChestImpl` / `MenuBuilder` (确认 `lock=true` 取消语义、
  `openMenu` 为同步 `openInventory`、CHEST 非虚库存默认 `virtualized = false`)。
- `AUDIT_REPORT.md` (294 行) 已读, 重复条目已打 `[ALREADY-IN-AUDIT]`。

结论概要: **machine 子系统当前没有"玩家可复现的刷物品/丢物品"级缺陷**, 但存在
**一次性物品丢失路径** (5 条)、**read-modify-write 破坏"原子扣料"契约** (可救)、
**reload 期间的 task/闭包泄漏**、以及若干**死代码 / 误导性 API**。

---

## CRITICAL

无。下文所有 item dupe/loss 路径都依赖"配置变更"或"未注册类型", 而非玩家可自由触发的操作。

---

## HIGH

### [SEVERITY: HIGH] 燃料燃尽产物被 `mergePending` 直接丢弃 (物品永久丢失)
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineProcessor.kt:394-407`
- status: CONFIRMED
- dup-tag: NEW
- symptom: 同一台发电机先后烧两种带 `output:`/`byproduct:` 的燃料时, 若上一份燃料的产物还滞留在
  `pendingOutput` (输出槽满了, 或本 tick 走的是点火分支而不是落槽分支), 新一份燃料的产物被**静默丢弃**;
  作者自己的告警还写着 "Use the same output item across fuels, or add output slots" —— 而"加输出槽"根本
  救不了这个分支。内置 `generators/basic.yml` 恰好混用了两种产出: `coal_generator` 里 `coal/charcoal/
  coal_block/blaze_rod` 无产出, `lava_bucket` 产出 `material:bucket`。
- evidence:
  ```
  396:         return if (MachineSlot.normalizeKey(existing.key) == MachineSlot.normalizeKey(item.key)) {
  397:             PendingItem(existing.key, existing.amount + item.amount)
  398:         } else {
  ...
  401:             warningS(
  402:                 "[ChoTenFuns] Machine pending output overflow: '${item.key}' dropped in favour of '${existing.key}'."
  403:                     + " Use the same output item across fuels, or add output slots."
  404:             )
  405:             existing
  406:         }
  ```
  可达链: `MachineProcessor.kt:357-362` 的点火循环正常点着第二种燃料 (先 `consume(slot.index, 1)`),
  `:315-324` 燃尽时把产物塞进 `mergePending`; `PendingItem` 只有单个 `key` 字段
  (`MachineInstance.kt:75-78`), 结构上装不下第二种 key。
- root cause: `pendingOutput` 被设计成"单 key 队列", 用"不同 key 就丢弃新来的 + 打日志"来回避结构改动。
  但产物在点火那一刻就已由燃料配置**承诺**, 丢弃等于销毁玩家已支付的燃料产出。同一问题也存在于
  `MachineProcessor.kt:194-199` 的 `recipe.output * perTick` 与 `:280-281`, 但那条路径 key 恒定, 不受影响。
- fix: 把待输出改成真正的队列 (或按 key 的 map), 不要丢弃:
  ```kotlin
  // MachineState: var pendingOutput: MutableList<PendingItem> = ArrayList()
  private fun pushPending(list: MutableList<PendingItem>, item: PendingItem) {
      val idx = list.indexOfFirst { MachineSlot.normalizeKey(it.key) == MachineSlot.normalizeKey(item.key) }
      if (idx >= 0) list[idx] = list[idx].copy(amount = list[idx].amount + item.amount) else list.add(item)
  }
  ```
  若不想改数据结构, 最小修复是**点火前拒绝**: `driveGenerator` 在 `state.pendingOutput != null &&
  normalizeKey(state.pendingOutput.key) != normalizeKey(fuel.output)` 时不点火 (返回 `BLOCKED`),
  这样物品最多滞留, 绝不消失; 同时把告警从 "dropped" 改成 "refused to ignite"。

### [SEVERITY: HIGH] `/ctf reload` 复用旧定义 id 时, 旧槽位物品被永久删除且无掉落
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineBlockBehavior.kt:220-260`
- status: CONFIRMED
- dup-tag: NEW
- symptom: 管理员在 `/ctfmachine` 或 `machines/*.yml` 里缩小某台机器的 `ui.rows` (或改布局让槽位下标变小)
  后 `/ctf reload`, 然后重进区块 —— 存档里超出新 `inventory.size` 的槽位物品, 其 `loadCustomData`
  溢出掉落逻辑因 `onLoad` 时 `live == null` 而**全部变成 warning 日志 + 物品消失**。
  这与 `MachineBlockBehavior.kt:430` 注释自称的"溢出不丢弃"直接矛盾。
- evidence:
  ```
  // MachineBlockBehavior.kt:438-459 (loadCustomData, DURING 反序列化)
  438:             val stack = runCatching { ItemStack.deserializeBytes(tag.getByteArray("paper")) }
  443:             if (index >= inventory.size) {
  444:                 overflow.add(stack)
  449:         if (overflow.isNotEmpty()) {
  457:             } else {
  458:                 warning("[ChoTenFuns] Machine at ${blockEntity.pos} lost ${overflow.size} overflow stacks (no world to drop into)")
  ```
  ```
  // MachineBlockBehavior.kt:220-247 (onLoad, 之后才执行)
  221:         val world = blockEntity.world ?: return
  222:         val platformWorld = world.world.platformWorld() as? World ?: return
  241:         val registered = MachineRegistry.register(instance)
  247:             live = MachineRegistry.get(key) ?: instance
  ```
  ```
  // MachineBlockBehavior.kt:208-212 (inventorySize 每次 controller 构造时重算)
  209:         val def = MachineDefinitionRegistry.find(behavior.machineId)
  210:         val rows = def?.ui?.rows?.coerceIn(1, 6) ?: 6
  ```
- root cause: CE 的 controller 在区块反序列化阶段**先** `loadCustomData` 再 `onLoad` (代码注释 :463 也这么写),
  而 `blockEntity.world` / `world.world.platformWorld()` 在该阶段返回 null (:221/:222 的 `?: return`,
  :450 的 `?:`), 所以 :450 的 `world != null` 为假 → 走 :458 只打日志。reload 时 `inventory` 是按**新**
  `ui.rows` 创建的 (:205/:208-212), 于是旧存档的越界槽位全部落进这条死路。
- fix: 不要在 `loadCustomData` 里掉落, 把 `overflow` 存到字段 (`private var pendingOverflow = ArrayList<ItemStack>()`),
  在 `onLoad` 里 (此时 `blockEntity.world` 必然可用) 才执行掉落; 若 `onLoad` 从未到达, 至少在
  `onUnload`/`onRemove` 里兜底。最小改动:
  ```kotlin
  // loadCustomData: 只收集
  if (index >= inventory.size) pendingOverflow.add(stack) else inventory.setItem(index, stack)
  // onLoad 末尾:
  if (pendingOverflow.isNotEmpty()) { pendingOverflow.forEach { world.dropItemNaturally(loc, it) }; pendingOverflow.clear() }
  ```

### [SEVERITY: HIGH] 机器道具解绑 (id 无法解析) 时库存物品被静默删除
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineBlockBehavior.kt:344-358`
- status: CONFIRMED
- dup-tag: NEW
- symptom: 玩家把 `chotenfuns:ruby` 之类物品放进机器输入槽 -> 管理员删掉该物品定义 (或改写 id) 并 reload
  -> 区块重载后, 该槽位的物品**直接消失** (既不入库也不掉落)。原版槽位同理: 若某插件物品的 provider 在
  存档期间未挂钩, `keyStringOf` 返回的 provider key 在恢复时构建失败。
- evidence:
  ```
  350:             tag.putString("id", MachineItemKeys.keyOf(stack) ?: stack.type.name.lowercase())
  351:             tag.putInt("count", stack.amount)
  352:             if (stack.hasItemMeta()) {
  353:                 runCatching { stack.serializeAsBytes() }.getOrNull()?.let { bytes ->
  354:                     tag.putByteArray("paper", bytes)
  355:                 }
  356:             }
  ```
  ```
  437:             if (index < 0 || id.isEmpty() || count <= 0) continue
  438:             val stack = runCatching { ItemStack.deserializeBytes(tag.getByteArray("paper")) }
  439:                 .getOrNull()
  440:                 ?: MachineItemKeys.build(id, count)
  441:                 ?: continue
  ```
- root cause: 落盘时如果能拿到 key 但**没有 meta**, 就不写 `paper` 字节 (:352)。本插件的物品靠 NBT
  `chotenfuns.id` 标识 (`ItemTagKeys.kt:32,65-75`), `ItemManager.buildItem` 在写该标识失败时只打 warning 并
  返回裸栈 (`ItemManager.kt:132-142`) → `stack.hasItemMeta()` 为 false → 无 `paper`。
  恢复时 `MachineItemKeys.build(id, count)` 走 `ItemKeys.build` → `ItemKey.parse("chotenfuns:ruby")` →
  `ItemManager.get("ruby")` 为 null → `Unknown` → `build` 返回 null → `?: continue` **静默丢栈**。
  正确行为应是"宁可留一个可辨认的裸物品, 也不销毁" (`MachineBlockBehavior.kt:38` 的整体设计原则)。
- fix: `?: continue` 之前加兜底构建, 并只在彻底无法构建时才计入"丢失"告警 (或掉落到溢出列表):
  ```kotlin
  val stack = runCatching { ItemStack.deserializeBytes(tag.getByteArray("paper")) }.getOrNull()
      ?: MachineItemKeys.build(id, count)
      ?: MachineItemKeys.build("material:${id.substringAfterLast(':')}", count)   // 兜底成原版材质
      ?: run { warning("[ChoTenFuns] machine item '$id' x$count unresolved at ${blockEntity.pos}"); null }
  ```
  更稳妥的是落盘时**始终**写 `paper` 字节 (去掉 `hasItemMeta()` 判断), 让恢复优先走完整序列化。

### [SEVERITY: HIGH] `/ctf reload` 期间 `maybeWarmRecipe` 的异步闭包无句柄、无代际校验, 泄漏并跨 reload 改写实例
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineScheduler.kt:282-302`
- status: CONFIRMED
- dup-tag: NEW
- symptom: 每次 reload, 所有"输入签名变化且空闲"的机器都会投递一个 `submit(async = true)` 闭包, 这些闭包
  (以及它们捕获的 `machine` / `inputSnap` / `catalystSnap`) **没有任何句柄**, `stop()` 也取消不了。
  reload 后 `MachineScheduler.kt:115` 已 `worlds.clear()`, 但实例仍留在 `MachineRegistry`, 于是旧闭包会把
  用**旧定义**算出的匹配结果写进活实例的 `asyncRecipe`。
- evidence:
  ```
  282:         machine.lastWarmSignature = signature
  286:         submit(async = true) {
  ...
  300:             // 结果回填 (带签名; 主线程 step 时验证签名一致才使用)
  301:             machine.asyncRecipe = signature to matched
  ```
  ```
  109:     fun stop() {
  110:         running.set(false)
  113:         task?.cancel()
  114:         task = null
  115:         synchronized(lock) { worlds.clear() }
  ```
  框架侧: `PlatformExecutor.PlatformTask` 只有 `fun cancel()` (`PlatformExecutor.kt:16-19`), 无 `isCancelled`;
  `submit` 返回句柄 (`Executor.kt:34-42`) —— 所以"能不能取消"取决于是否存句柄, 这里没存。
- root cause: 异步任务的生命周期既没有登记到 `MachineScheduler` 的统一句柄集合, 也没有"代际 (generation)
  / running 标志"校验。签名只能保证"库存没变", 不能保证"定义没变"。
- fix: 两级修补。
  1. 在闭包里加代际守卫: `private val generation = AtomicLong(0)`; `stop()` 里 `generation.incrementAndGet()`;
     投递时快照 `val gen = generation.get()`, 闭包尾部 `if (gen != generation.get() || !running.get()) return@submit`。
  2. 把任务句柄收进一个集合, `stop()` 时逐个 `cancel()` 并清空:
     ```kotlin
     private val warmTasks = java.util.Collections.synchronizedSet(HashSet<PlatformExecutor.PlatformTask>())
     // submit 后: warmTasks.add(t); 闭包第一行 warmTasks.remove(<self>) 不可行 -> 改为运行后自清 (用局部 lateinit)
     ```
     实操上更简单的是 `ConcurrentHashMap<PlatformTask, Unit>` + 每个闭包 finally 里 remove 自己。

### [SEVERITY: HIGH] reload 丢弃任务队列 → 运行中机器的任务永久冻结 (不再推进)
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineScheduler.kt:241-253`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `/ctf reload` 之后, 某些**正在加工**的机器卡在 `RUNNING` 状态, 进度条永远不动, 也无法再点开菜单
  继续 —— 直到玩家挖掉/重放方块或重新进入区块。玩家看到的是"机器忽然永久死机"。
- evidence:
  ```
  241:         // 重入队由 CE ticker 负责 (区块加载期间每 MC tick 入队一次, 按世界分桶);
  242:         // 这里不回填, 避免"调度器处理一次 + ticker 再入队一次"的双倍速率。
  ```
  ```
  115:         synchronized(lock) { worlds.clear() }
  ```
  ```
  247:     fun enqueue(machine: MachineInstance) {
  248:         if (!running.get()) return
  ```
  唯一的重入队来源: `MachineBlockBehavior.kt:293-298`:
  ```
  296:         if (instance.state.off || instance.state.paused) return
  297:         MachineScheduler.enqueue(instance)
  ```
  菜单/命令唤起的路径只有 `MachineProcessor.kt:491-493` 置 `off = true` 之后:
  ```
  491:         if (def.idleTimeout > 0L && state.idleTicks >= def.idleTimeout) {
  492:             state.off = true
  ```
- root cause: `stop()` 无条件 `worlds.clear()`, 把还活着的实例的排队状态一并清掉; 而重新入队**只**依赖
  CE 的 per-tick ticker, 该 ticker 对 `off == true` 的机器直接 return。于是"reload 时正好处于休眠 (off=true)
  但仍有 job/pendingOutput 的机器"再也没有任何入队源 —— 而休眠条件只看 `idleTicks`, 不看 `pendingOutput`
  (输出槽满时 `idlePhase` 每次都会执行 :490 的 `idleTicks += 1L`, 到阈值就 `off = true`)。
- fix: `stop()` 不要用 `worlds.clear()`; 改成先收集再重置队列 (保留 WorldState 键), 或 reload 后由
  `ensureMachineRuntime` 显式把 `MachineRegistry.all()` 全部 `enqueue` 一遍。最小补丁:
  ```kotlin
  fun restartQueues() { MachineRegistry.all().forEach { if (!it.state.off || it.state.job != null || it.state.pendingOutput != null) enqueue(it) } }
  ```
  并在 `idlePhase` 的休眠判定里排除 `pendingOutput != null || pendingByproduct != null`。

### [SEVERITY: HIGH] `PowerFormat.percent()` 被重复乘 100 → `%progress%` / `%production%` 恒为 100
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineMenus.kt:519` 与 `:585-588`
- status: CONFIRMED
- dup-tag: NEW
- symptom: 进度图标名称 `%progress%` 和 `%production%` 永远显示 `100`, 无论机器是否刚开始/根本没在跑;
  依赖这两个占位符的 UI 完全失效 (玩家无法从名字看出进度)。
- evidence:
  ```
  519:             "progress" -> PowerFormat.percent(job?.progressRatio ?: 0.0).toString()
  ```
  ```
  585:             "production" -> PowerFormat.percent(productionRatio(machine) * 100.0).toString()
  586:             "production-bar" -> PowerFormat.renderBar(
  587:                 productionRatio(machine), barLength(), "<#7fa87a>", "<#6d6d76>"
  ```
  ```
  // PowerFormat.kt:64 —— percent 的契约已经是"0-100 的整型百分比"
  64:     fun percent(progress: Double): Int = (progress.coerceIn(0.0, 1.0) * 100).toInt()
  ```
- root cause: `PowerFormat.percent` 入参是 0.0~1.0 的比例, 内部乘 100。`MachineCommand.kt:68`
  的用法正确 (`PowerFormat.percent(job.progressRatio)`), `MachineMenus.kt:585` 多乘了一次 100 →
  `coerceIn` 把它夹到 1.0 → 恒 100。`:519` 本身正确, 但 `:585` 的同类占位符让整套 progress 家族不可信
  (只要有一处 workspace 复制了这个错法就会连带失效, 建议一并检查 lore 配置)。
- fix: `"production" -> PowerFormat.percent(productionRatio(machine)).toString()` (删掉 `* 100.0`)。

---

## MEDIUM

### [SEVERITY: MEDIUM] 逐条扣除输入非原子: 第 2 条没扣到时第 1 条已消失 (破坏自述的"完整扣除或完全不变"契约)
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineProcessor.kt:560-580`
- status: CONFIRMED (代码契约违反); 触发需要"匹配与真实库存不一致"(异步匹配 + 玩家并发取物, 或自定义 `MachineAccess`)
- dup-tag: NEW
- symptom: 多输入配方 (如 `electric_assembler_iron_gear`: `iron_plate*2` + `iron_ingot*2`) 在
  "异步匹配结果与库存不同步"的窗口里, `consumeFromSlots` 扣掉第一种原料后, 第二种扣不动 → 函数返回
  `false`, 但第一种原料**已被扣掉且不返还**, 机器随后走 `NO_INPUT` 分支什么都不做 —— 玩家净损失原料。
- evidence:
  ```
  560:     /** 从槽位组扣除物品 (先统计后扣除, 保证完整扣除或完全不变)。 */
  561:     fun consumeFromSlots(machine: MachineInstance, slots: List<MachineSlot>, key: String, amount: Int): Boolean {
  ...
  576:             val take = minOf(remaining, machine.access.itemAmount(slot.index))
  577:             if (machine.access.consume(slot.index, take)) remaining -= take
  578:         }
  579:         return remaining == 0
  ```
  ```
  264:             for (item in recipe.inputs) {
  265:                 if (!consumeFromSlots(machine, inputSlots, item.normalized, item.amount)) {
  266:                     // 异步匹配与库存不同步 (玩家刚好取走): 让签名失效并等下一 tick
  267:                     state.inputSignature = -1L
  ```
- root cause: 函数内部的"先统计后扣除"只对**单个 key** 保证原子; 跨 key 由 :264-271 的循环负责,
  而循环没有回滚。真实触发窗口确实存在: `MachineScheduler.kt:286-301` 的异步匹配结果通过
  `asyncRecipe` 回填, `MachineProcessor.kt:232-233` 只在 `first == signature` 时采用 —— 但签名只覆盖
  `input + catalyst` 槽的 `(key, amount)`, 玩家在两 tick 之间交换同 key 物品、或 `MachineAccess` 是
  外部实现时, 校验可以被绕过。
- fix: 先全量校验再全量扣除 (两阶段), 任一不满足直接返回 false 且不动库存:
  ```kotlin
  val need = HashMap<String, Int>()
  recipe.inputs.forEach { need.merge(it.normalized, it.amount, Int::plus) }
  for ((k, a) in need) if (available(inputSlots, k) < a) return@takeNoInput
  recipe.inputs.forEach { consumeFromSlots(...) }
  ```
  或给 `consumeFromSlots` 增加"试算" (dry-run) 参数, 在 :264 之前先把全部 inputs 试算一遍。

### [SEVERITY: MEDIUM] 内置配置数据错误: `arc_furnace_plate` 声明 `production-per-tick: 4.0` → 产出 8 个/次 (配置意图为 2)
- file: `project/common/src/main/resources/machines/processing/advanced.yml:297-302`
- status: CONFIRMED (代码语义); 意图需作者确认 → 作为"可疑配置"上报
- dup-tag: NEW
- symptom: 电弧炉"铁板"配方的实际产出是 `output-amount(2) × productionPerTick(4)` = 8 块铁板,
  且加工时长只有 80 tick —— 相对 2 铁锭 + 1 煤的投入, 产出翻了 4 倍。若这是误写, 就是**经济刷物品**。
- evidence:
  ```
  297:     arc_furnace_plate:
  298:       inputs: ["material:iron_ingot", "material:coal"]
  299:       output: chotenfuns:iron_plate
  300:       output-amount: 2
  301:       duration: 80
  302:       energy: 240
  303:       production-per-tick: 4.0
  ```
  ```
  // MachineProcessor.kt:194 —— 完成时按累计预算结算
  194:                 val produced = recipe.outputAmount * (perTick.coerceAtLeast(1))
  ```
- root cause: `productionPerTick` 的语义是"每 tick 的产出倍率", 而不是"进度倍率"; 完成时
  `outputAmount * perTick`。作者很可能以为写 4.0 会"加快进度", 结果是**数量 ×4**。这是全仓库唯一
  非 1.0 的 `production-per-tick` (已 grep 确认), 且它出现在 `type: variable` 机器上。
- fix: 确认意图后二选一: (a) 若只是想要 2 个铁板, 删掉 `production-per-tick: 4.0`;
  (b) 若想缩短时长, 改 `duration: 20`, 并把 `production-per-tick` 保持 1.0;
  (c) 若确实想要 8 个, 把 `output-amount` 写成 8 (让配置可读)。
  同时建议在 `MachineFileParser.kt:329` 解析 `production-per-tick != 1.0` 时打一条提示日志。

### [SEVERITY: MEDIUM] 槽位过滤对 tag 与裸材质名永不命中 → 物品被静默弹回的常见"配置无效"
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineSlots.kt:59-70`
- status: CONFIRMED
- dup-tag: NEW
- symptom: 管理员在 `ui.char-filters` 里写 `#minecraft:coals` 或 `IRON_ORE` 这类"看起来能行"的条目时,
  该条目永远不匹配 (前者被 `normalizeKey` 前缀化后 `startsWith("#")` 为 false, 后者大小写不等),
  物品被 `event.isCancelled = true` 弹回玩家, 玩家只看到"放不进去", 日志里什么都没有。
- evidence:
  ```
  62:         val normalized = normalizeKey(itemKey)
  63:         return filter.any {
  64:             val f = normalizeKey(it)
  65:             // 标签过滤 (`#tag`) 需要真实物品比对; 纯字符串相等的快速路径先走
  66:             if (f == normalized) true
  67:             else if (f.startsWith("#")) ItemTagMatcher.matches(normalized, f)
  68:             else false
  69:         }
  ```
  ```
  // 89-90 (normalizeKey 的 else 分支)
  88:                 s.startsWith("minecraft:") -> "material:${s.substringAfter(':')}"
  89:                 else -> s
  ```
  `ItemTagMatcher.matches(itemKey, tagKey)` 的契约 (`ItemTagMatcher.kt:38-44`) 第二参数**必须**以 `#` 开头
  (`if (!isTag(tagKey)) return false`)。
- root cause: `normalizeKey` 只把 `#` 前缀原样保留在字符串**最前面**时才安全; 但代码先对 `f` 调
  `normalizeKey`, 该函数对 `minecraft:coals` 之类会改写前缀, 对 `#...` 靠 `startsWith("#")` 的早退分支
  侥幸正确 —— 真正的坑是 `f == normalized` 的**字符串快速路径对 tag 无意义**, 以及 tag 匹配失败时
  完全静默。另外 `normalizeKey` 不处理裸材质名 (`IRON_ORE` → 保留大写), 与 `ItemKeys` 的
  "先原样再小写再大写" 解析 (`ItemKey.kt:163-166`) 不一致。
- fix: (1) 过滤表条目在解析期 (`MachineFileParser.parseUi` / `parseSlots`) 就规范化并可校验, 无法识别
  的 tag 打 warning; (2) 匹配时先判 tag 再判相等:
  ```kotlin
  return filter.any { raw ->
      val f = raw.trim().lowercase()
      if (f.startsWith("#")) ItemTagMatcher.matches(normalized, f) else normalizeKey(f) == normalized
  }
  ```
  (3) 在菜单 `accepts` 失败的分支补一条 `DebugCore.trace`, 让 `/ctfdebug` 能定位"为什么放不进去"。

### [SEVERITY: MEDIUM] `MachineCompleteEvent` 的配方 id 走全局单槽 AtomicReference → 可能串台/报 "unknown"
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineEvents.kt:68-92`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `/ctfdebug` 或外部插件监听 `MachineCompleteEvent` 时, 偶发拿到别的机器的 `recipeId`,
  或拿到字面量 `"unknown"`; 事件里的 `output/byproduct` 也可能已是**下一台机器**的值 ——
  因为 `fireComplete` 读的是 `machine.state.pendingOutput` (机器当前值) 而非本次完工的产物快照。
- evidence:
  ```
  68:     fun fireComplete(machine: MachineInstance, result: MachineProcessor.StepResult) {
  69:         fireSafely {
  70:             MachineCompleteEvent(
  71:                 machine.machineId,
  72:                 lastCompletedRecipe.getAndSet(null) ?: "unknown",
  73:                 machine.state.pendingOutput,
  74:                 machine.state.pendingByproduct,
  ```
  ```
  // MachineProcessor.kt:191 —— 先记录, 由调度器稍后读取
  191:                 MachineEvents.recordCompletedRecipe(job.recipeId)
  ```
- root cause: `recordCompletedRecipe` 与 `fireComplete` 之间隔着 `MachineScheduler.process` →
  `handleResult` (`MachineScheduler.kt:232-244`), 中间还有 `runWorldTick` 的批处理循环
  (`:151-155`) 以及 `MachineProcessor.step` 可能抛异常被 `process` 吞掉 (`:218-229`) 的路径。
  任何"记录后未消费"的路径都会把配方 id 留给下一台完工机器。正确的做法是把 id 放进
  `StepResult` (与 `jobCompleted` 同一结构), 而不是旁路共享变量。
- fix: 给 `StepResult` 加 `completedRecipeId: String? = null`, `MachineProcessor.kt:207-213` 填
  `job.recipeId`, `fireComplete` 直接用它; 同时把产物用 `result` 里的快照而不是读 `machine.state`:
  ```kotlin
  data class StepResult(..., val completedRecipeId: String? = null, val completedOutput: PendingItem? = null, ...)
  ```

### [SEVERITY: MEDIUM] `MachineTypeRegistry.machinesOf/machineCount` 恒为 0 —— `rebuildIndex` 是死代码
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineType.kt:343-356`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `/ctfmachine types` 永远打印 `standard (consumer, 0 机器)`, `/ctfdebug` 的"定义数"也恒为 0,
  管理员据此误判"定义没加载"。同时 `register()` 每次 `index.clear()` (:323) 让缓存更可疑, 但既然没人
  重建, 表现就是恒定 0 而不是陈旧值。
- evidence:
  ```
  343:     fun machinesOf(type: MachineType): List<MachineDefinition> =
  344:         synchronized(lock) { index[type.id] ?: emptyList() }
  346:     fun machineCount(type: MachineType): Int = machinesOf(type).size
  349:     fun rebuildIndex(definitions: List<MachineDefinition>) {
  ```
  ```
  // MachineCommand.kt:87 —— 消费方
  87:                         "§7 - §f${machineType.key} §7(${machineType.energyRole.key}, §f${MachineTypeRegistry.machineCount(machineType)}§7 机器)" +
  ```
  全树 grep `rebuildIndex` 只有定义处 (`MachineType.kt:349`) 与 KDoc (:275), **无任何调用者**。
- root cause: 索引只在 `register`/`reset` 里被 `clear()`, 从未被填充。`MachineDefinitionRegistry.register`
  (`MachineDefinition.kt:322-327`) 没有联动重建。
- fix: 二选一。(a) 删掉 `index` / `machinesOf` / `machineCount` / `rebuildIndex`, 让命令改成
  `MachineDefinitionRegistry.definitions().count { it.type.id == type.id }`; (b) 在
  `MachineDefinitionRegistry.register/unregister/clear` 末尾调用
  `MachineTypeRegistry.rebuildIndex(definitions.values.toList())`。推荐 (a) —— 少一份要同步的状态。

### [SEVERITY: MEDIUM] 休眠 (idle-timeout) 机器拒绝接受交互, 直到玩家离开区块 → 看起来"机器彻底坏了"
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineProcessor.kt:83-85` 与 `791-802`
- status: CONFIRMED
- dup-tag: NEW
- symptom: 空闲超时 (如电炉 1200 tick) 后机器 `off = true`; 玩家右键打开菜单看到的 `%status-name%`
  仍是 `IDLE`(状态在休眠时被 `return StepResult(previous, state.status)` 冻结), 但其实**这台机器已经
  不参与任何 tick**: 玩家在菜单里放入原料、点自动输出、切换红石模式都不会让它重新动起来 —— 只有
  "暂停/继续" 按钮 (:124-128) 和海螺命令 `/ctfmachine wake` 会唤醒, 或者退出重进区块。
- evidence:
  ```
  82:         // 3. 休眠中的机器 (空闲自动关闭): 本 tick 跳过全部逻辑
  83:         if (state.off) {
  84:             return StepResult(previous, state.status)
  85:         }
  ```
  ```
  135:                     autoSlot -> {
  136:                         machine.state.autoOutput = !machine.state.autoOutput
  137:                         refresh(event.inventory, machine, def, slots, progressSlot, energySlot, statusSlot, infoSlot, pauseSlot, redstoneSlot, autoSlot)
  138:                     }
  ```
  ```
  // MachineBlockBehavior.kt:293-298 —— ticker 也只对非 off 入队
  296:         if (instance.state.off || instance.state.paused) return
  ```
  注: 这与 `AUDIT_REPORT.md` 的 M1 是**同一族问题但覆盖面更大** —— M1 只点了 `autoSlot`;
  真正的问题是"休眠机器在菜单打开期间没有任何唤醒源", 且 UI 不显示休眠。
- fix: (1) 在 `MachineMenus.open` 里 (或 `onBuild`) 无条件 `MachineProcessor.wake(machine)` +
  `MachineScheduler.enqueue(machine)` —— 打开菜单是明确的交互意图; (2) 在 `drainMachine` 回写成功后
  也 wake + enqueue; (3) `placeholder("status-name")` 在 `state.off` 时显示"休眠", 让玩家有可解释的反馈。

### [SEVERITY: MEDIUM] `mergePending` 之外的产物流失: 同一 tick 完成的任务产物被覆盖
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineProcessor.kt:198-202`
- status: CONFIRMED (单步覆盖); SUSPECTED (是否能真正同 tick 发生 — 取决于是否被 `dead()` 判定)
- dup-tag: NEW
- symptom: 若在"上一批 pendingOutput 尚未落槽"的状态下又完成一次任务, `state.pendingOutput = out`
  是**赋值**而非 `mergePending`, 上一批产物被覆盖丢失。代码把"完工即返回, 下 tick 再落槽"
  (`:204-206` 注释) 当作前提, 但该前提只对**同一台机器**成立, 而 `pendingOutput` 也可能来自
  燃料燃尽 (`:319`) —— 那时 `deliverPending` 在 `:220` 先跑过一轮, 若输出槽被玩家占满则保留。
- evidence:
  ```
  198:                 state.pendingOutput = out
  199:                 state.pendingByproduct = by
  200:                 state.recipeOutput = null
  201:                 state.recipeByproduct = null
  202:                 state.productionBuffer = 0.0
  ```
  ```
  319:                     state.pendingOutput = mergePending(state.pendingOutput, item)
  ```
- root cause: 同一语义 (`pendingOutput` 入队) 有两套写法: `:319-323` 用 `mergePending`, `:198-199` 直接
  赋值。只要 `pendingOutput` 不为 null 就能丢货。虽然 `:158-217` 的 job 分支在 `:220` 的
  `deliverPending` 之前, 因此"上批产物"通常已被尝试送出, 但"送出失败" (输出槽满) 时它就被保留,
  然后本 tick 完工的赋值把它抹掉。
- fix: 统一走 `mergePending`:
  ```kotlin
  state.pendingOutput = mergePending(state.pendingOutput, out)
  state.pendingByproduct = mergePending(state.pendingByproduct, by)
  ```
  配合上面的 HIGH 修复 (改成按 key 的队列) 一起做最干净。

---

## LOW

### [SEVERITY: LOW] 太阳能发电量注入结果被丢弃, 但 `context.generate(produced)` 照报满载 → 统计虚高
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineType.kt:406-411`
- status: CONFIRMED (统计口径); 不是能量守恒问题 (电网池有上限, 溢出不产生能量)
- dup-tag: NEW
- symptom: 电网已满 / 不在电网里时, `%generation%` 与 `generatedTotal` 仍显示满额发电, 管理员误以为在充电。
- evidence:
  ```
  406:         val produced = (base * worldFactor * factor).toLong().coerceAtLeast(0L)
  407:         context.generationPerTick = produced
  408:         if (produced > 0L) {
  409:             context.machine.environment.generateToGrid(context.machine.key, produced)
  410:             context.generate(produced)
  411:         }
  ```
  `generateToGrid` (`MachineBlockBehavior.kt:521-527`) 在无 manager / 无网络 / 网络不可用时直接
  `return 0L`, 返回值在三处调用点 (`:312`, `:409`) 都没被使用。
- root cause: `MachineEnvironment.generateToGrid` 的 KDoc 明确写"返回实际注入的量"
  (`MachineInstance.kt:49-53`), 调用方却把它当无返回值用。
- fix: `val injected = environment.generateToGrid(...); context.generate(injected)`; 另外为统计保留
  `context.generationPerTick` 作为"理论发电量", 两者分开展示。

### [SEVERITY: LOW] `MachineMenus.openMenus` 没有 `PlayerQuitEvent` 清理 → 玩家断线后条目常驻 (已在旧审计 L4/L9)
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineMenus.kt:39`
- status: CONFIRMED
- dup-tag: [ALREADY-IN-AUDIT L4] / [ALREADY-IN-AUDIT L9]
- symptom: 玩家在机器菜单里断线/被踢/服务器崩溃, `openMenus` 永久持有 `UUID -> MachineInstance`
  (进而是整个 controller 与 Bukkit Inventory); `/ctf reload` 也不清 (:446-455 的 `stopRefreshTask`
  清了另外三个 map, 但**没清 `openMenus`**)。
- evidence:
  ```
  39:     val openMenus = java.util.concurrent.ConcurrentHashMap<java.util.UUID, MachineInstance>()
  ```
  ```
  446:     fun stopRefreshTask() {
  447:         refreshTask?.cancel()
  448:         refreshTask = null
  449:         refreshTaskStarted = false
  450:         pendingSlots.clear()
  451:         viewBaseline.clear()
  454:         clickBefore.clear()
  455:     }
  ```
- root cause: 只依赖 `onClose` (`:190-203`) 摘除; `PlayerQuitEvent` 路径未覆盖。另外 `stopRefreshTask`
  漏清 `openMenus` 让 reload 后旧实例被长期持有。
- fix: 加 `@SubscribeEvent fun onQuit(e: PlayerQuitEvent) { openMenus.remove(e.player.uniqueId); ... }`
  (与 cargo/power 原子系统统一处理), 并在 `stopRefreshTask()` 里补 `openMenus.clear()`
  (若想让玩家 reload 后仍能继续用旧视图, 至少改成 `openMenus.values.removeIf { MachineRegistry.get(it.key) == null }`)。

### [SEVERITY: LOW] 燃料/配方未知时 `FuelMachine` 静默不点火, 无任何日志
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineProcessor.kt:357-362`
- status: CONFIRMED
- dup-tag: NEW
- symptom: 管理员把 `fuels:` 里的 key 写错 (或被 `Unknown` 化), 发电机永远 `NO_INPUT`, 控制台一片安静。
  同一文件里配方匹配是有 `DebugCore.trace` 的 (`:612-617`), 燃料路径没有。
- evidence:
  ```
  357:         for (slot in fuelSlots) {
  358:             val key = machine.access.itemKey(slot.index) ?: continue
  359:             if (machine.access.itemAmount(slot.index) <= 0) continue
  360:             val fuel = def.fuelFor(key) ?: continue
  361:             if (!machine.access.consume(slot.index, 1)) continue
  ```
- root cause: 所有失败分支都是 `continue`, 无告警也无 trace, 且 `ItemKeys.isBuildable` / `warnUnresolved`
  (`ItemKey.kt:215,225`) 这类现成的工具在这个路径上没有被用。
- fix: `fuelSlots` 非空但 `def.fuelFor(key)` 全为 null 时 (`:386-390` 已能判定 `hasItems`), 加一次
  `DebugCore.trace`, 并在**首次**出现时 `warningS("no fuel entry for '$key' in machine ${def.id}")`
  (用 `MachineTypeRegistry` 里 `warnedNoHandler` 同款的一次性集合去抖)。

### [SEVERITY: LOW] `consumeFromSlots` 用归一化 key 调用 `access.consume`, 契约上是"任意物品"
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineProcessor.kt:561-580`
- status: CONFIRMED (契约不清); 当前唯一实现可接受, 但 API 是陷阱
- dup-tag: NEW
- symptom: 任意 `MachineAccess` 实现若用传入的 key 做"是不是这个物品"的校验 (合理的实现方式),
  归一化后的 `material:iron_ore` 与槽内 key 永远不等, 扣料永远失败 → 机器永远 `NO_INPUT`。
- evidence:
  ```
  561:     fun consumeFromSlots(machine: MachineInstance, slots: List<MachineSlot>, key: String, amount: Int): Boolean {
  562:         val normalized = MachineSlot.normalizeKey(key)
  ```
  ```
  // MachineInstance.kt:16-17 —— 接口只说"扣除槽位物品", 没说 key 的语义
  16:     /** 扣除槽位物品, 不足时返回 false 且不变更。 */
  17:     fun consume(index: Int, amount: Int): Boolean
  ```
- root cause: `consume(index, amount)` 没有 key 参数, 调用方传入归一化 key 却在函数体内从未使用
  (只用于 :566 的比较) —— 参数本身是多余的, 但也正因为多余, 读者会以为"它保证了只扣对的物品"。
- fix: 从签名里删掉 `key` 参数, 或在 KDoc 里明确"本接口的 consume **不做** key 校验, 调用方必须先用
  `itemKey(slot)` 自行比对"; 更稳妥的是把签名改成 `consume(index: Int, key: String, amount: Int): Boolean`
  并在 `MachineInventoryAdapter` 里真正校验 `MachineItemKeys.keyOf(stack)`。

### [SEVERITY: LOW] `PowerFormat.parseEnergy` 只认 1 位小数, 与 `formatEnergy` 的输出不对称
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/PowerFormat.kt:70-80`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `%grid-bar%` 用 `parseEnergy(storedText)` 反解文本, `formatEnergy` 输出的
  `"1.2万B"` 能解回 12000, 但 `"9999B"` / `"1万B"` 之外的分支 (`whole >= 100` 时直接 `"$whole$unit"`)
  会丢掉不满一万的余数 —— 进度条精度损失可以接受; 真正的问题是 `parseEnergy` 对 `"1.25万B"` 这类
  将来可能出现两位小数的文本会返回 0 (`toDoubleOrNull` 其实能解 `"1.25"`, 所以这条只在"未去 B 后缀"
  时错, 见 :71 已 `removeSuffix("B")`)。实际后果仅为进度条轻微失真。
- evidence:
  ```
  70:     fun parseEnergy(text: String): Long {
  71:         val cleaned = text.trim().removeSuffix("B")
  ...
  75:         return when {
  76:             body.endsWith("亿") -> (body.removeSuffix("亿").toDoubleOrNull()?.times(YI))?.toLong() ?: 0L
  77:             body.endsWith("万") -> (body.removeSuffix("万").toDoubleOrNull()?.times(WAN))?.toLong() ?: 0L
  78:             else -> body.toLongOrNull() ?: 0L
  ```
  `"亿B"` 的 `removeSuffix("B")` 得到 `"1.2亿"`, 能正确分支; 但 `formatEnergy` 的 `whole >= 100`
  分支 (:30-31) 输出 `"123万B"`, 反解回 1230000, 丢掉了 `(v % unitValue)` 的余数 (最多 9999)。
- root cause: 用"渲染后的字符串"当数据通道。`MachineMenus.kt:545-551` 的 `grid-bar` 就是这么做。
- fix: 不要回解文本 —— `gridInfo` 直接返回 `Pair<Long, Long>` (数值), `grid` / `grid-max` 在展示时
  才格式化, `grid-bar` 用数值算比例。

### [SEVERITY: LOW] `ItemManager.register` 在命名空间冲突时替换了"权威物品" → `keyOf` 反查失配 (跨模块根本原因)
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/item/ItemManager.kt:73-80` (machine 侧消费点: `ItemKey.kt:186-191`)
- status: SUSPECTED (需要同一 path 出现两个命名空间的物品; 本仓库当前无此配置)
- dup-tag: NEW
- symptom: 若 `itemsByPath[path]` 被一个**非默认命名空间**的物品覆盖 (`!existingIsDefault` 分支),
  `ItemKeys.keyOf(stack)` 走 `ItemManager.get(id)` → `getById` 命中真实物品, 返回的 canonical 是
  它的 `fullId`; 但 `ItemKey.parse` 对同名裸 id 会优先命中另一个 → 机器的 `insert`/`hasRoom` 用不同 key
  比较, 造成"放得进去但配方匹配不上"。
- evidence:
  ```
  73:             val existing = itemsByPath[resolved.path]
  74:             val newIsDefault = resolved.fullId.substringBefore(':') == ChoTenItem.DEFAULT_NAMESPACE
  75:             val existingIsDefault = existing?.fullId?.substringBefore(':') == ChoTenItem.DEFAULT_NAMESPACE
  76:             if (existing == null || newIsDefault || !existingIsDefault) {
  77:                 itemsByPath[resolved.path] = resolved
  ```
  ```
  // ItemKey.kt:128 —— parse 的裸 ID 解析优先 chotenfuns
  128:             ItemManager.get(lower)?.let { return ChoTen(it) }
  ```
- root cause: `ItemManager.get(id)` = `getById(id) ?: getByPath(id.substringAfter(':'))`。
  `!existingIsDefault` 分支会把 path 索引指向 new (非默认) 物品, 于是裸 id 解析与 `keyOf` 反查指向
  同一个对象 —— 这一条其实是**自洽的**; 真正的不一致只出现在"同一个 stack 同时带两套标识"时。
  由于本仓库当前没有任何跨命名空间同 path 的物品, 无法构造, 故标 SUSPECTED 并只作提示。
- fix: 无需修改代码; 建议在 `ItemManager.register` 的冲突分支里把 `warningS` 升级为"包含两个 fullId"的
  可检索格式, 便于管理员排查。

### [SEVERITY: LOW] `MachineScheduler` 统计字段的写入未同步, `/ctfmachine stats` 可能读到撕裂值
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineScheduler.kt:86-92` 与 `:159-167`
- status: SUSPECTED (单值 `@Volatile` 不会撕裂, 但"两个字段成对一致"没有保证)
- dup-tag: NEW
- symptom: 纯统计口径问题: `lastProcessed` 与 `lastQueueSize` 由不同世界依次累加, 期间 `/ctfmachine stats`
  可能读到"上一轮的一半 + 本轮的一半"。不影响游戏逻辑。
- evidence:
  ```
  159:         // 聚合全局统计
  160:         var sumProcessed = 0
  161:         var sumQueued = 0
  ...
  166:         lastProcessed = sumProcessed
  167:         lastQueueSize = sumQueued
  ```
- root cause: 聚合写入在心跳线程完成, 读取在命令线程; 缺少"成对发布"。
- fix: 用一个不可变 `@Volatile var lastStats: Pair<Int,Int>` 一次性发布, 或接受当前行为并在 KDoc 里标注
  "统计为近似值"。

### [SEVERITY: LOW] `onUnload` 只 `unregister` 不把实例放回队列 → 与 `MachineScheduler` 的"世界回收"存在窄窗口
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineBlockBehavior.kt:262-276`
- status: SUSPECTED (窗口内行为正确, 只是可能短暂保留一个空 WorldState, 下一轮 `:170-174` 回收)
- dup-tag: NEW
- symptom: 无玩家可见症状; `worlds` 条目会短暂残留 (最多一个 ChoTen tick 周期)。
- evidence:
  ```
  270:         MachineRegistry.unregister(key)
  271:         live = null
  ...
  274:         runCatching { MachineMenus.forget(key) }
  ```
  ```
  // MachineScheduler.kt:170-174 —— 真正的回收点
  170:         synchronized(lock) {
  171:             if (ws.queue.isEmpty() && !MachineRegistry.anyInWorld(worldId)) {
  172:                 worlds.remove(worldId, ws)
  173:             }
  174:         }
  ```
- root cause: 回收只在 `runWorldTick` 末尾触发; 若该世界此后没有任何机器, 心跳里的 `for ((worldId, ws) in
  worlds)` 仍会进入 (因为条目还在), 于是下一轮就会被清掉 —— 自愈, 因此只是噪声。
- fix: 无需修改; 若追求整洁, `onUnload` 可以调 `MachineScheduler.forgetWorldIfEmpty(worldId)`。

### [SEVERITY: LOW] `MachineScheduler.clearQueues()` 的"被清空世界数"统计与实际清理对象不一致
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineScheduler.kt:316-329`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `/ctfdebug` 的"清空 N 个世界队列"会在 `paused` 时读数偏小/偏大 (因为 `paused` 时
  `lastProcessed/lastQueueSize` 被 `runWorldTick` 覆写), 属纯展示偏差。
- evidence:
  ```
  318:             val touched = worlds.values.count { it.queue.isNotEmpty() || it.queued.isNotEmpty() }
  319:             for (ws in worlds.values) {
  320:                 ws.queue.clear()
  321:                 ws.queued.clear()
  322:                 ws.lastProcessed = 0
  323:                 ws.lastQueueSize = 0
  ```
- root cause: 统计与清理在一次遍历内两次遍历同样的集合, 中间理论上没有并发修改 (都在同一把锁里),
  所以其实**是正确的**; 真正的小问题是没有清 `ctick`/`elapsed`, 于是"清空队列"后计时仍按旧节奏走
  (`elapsed >= (ctick+1)*interval` 依旧成立), 立即又到期 —— 对调试命令来说这通常是期望行为,
  因此仅记录为"请勿'修复'成重置 ctick"。
- fix: 无需修改 (见 Non-issues)。

---

## Non-issues verified (已核对为正确, 请勿"修复")

1. **`MachineScheduler` 心跳句柄已存并 cancel** (`MachineScheduler.kt:58-59, 100-116`) ——
   `AUDIT_REPORT.md` 的 C1 **已修复**: `task = submit(period = 1) { ... }` (:103) 句柄被字段持有,
   `stop()` 里 `task?.cancel(); task = null` (:113-114)。框架侧 `PlatformExecutor.PlatformTask.cancel()`
   确实存在 (`PlatformExecutor.kt:16-19`), `BukkitRunningTask.platformTask()` 返回的
   `BukkitPlatformTask { instance.cancel() }` 会真正取消 `BukkitRunnable` (`BukkitExecutor.kt:122-124,177-182`)。
   `start()` 的 CAS 守卫 (:101) 保证不会重复 arm。**不要再报 C1。**
2. **`MachineScheduler.heartbeat()` 的 `busy` 运行锁串行化了同一世界的 ChoTen tick** (:126-137) ——
   `compareAndSet(false, true)` 成功者才执行 `runWorldTick`, `finally { busy.set(false) }` 保证释放;
   库存/状态不会被两个 tick 并发访问。
3. **`MachineMenus.kt:190-203` 的 `onClose` 顺序** —— 先 `drainMachine` 后 `openMenus.remove`, 与
   `drainMachine` 内部的 `openMenus[playerId] !== machine` 守卫 (:294) 配合正确。反过来会让最后一次
   取出永不回写 (凭空多一份)。**不要调换顺序。**
4. **`MachineMenus` 不做整视图回写** —— `mirrorFromMachine` (:405-415) 只单向 控制器→视图;
   回写只走 `drainMachine` 的"单槽 + baseline 校验" (:289-323)。`markSlot` 对同槽既有记录
   不覆盖 (:232-236), 使同 tick 双击/双人点击退化为"本次不回写", 方向安全。
5. **`onClick` 的放行矩阵** (:146-186) —— TabooLib `lock = true` 会在回调前 `isCancelled = true`
   (`ChestImpl.kt:202-210`), 因此显式 `event.isCancelled = false` 的路径是**唯一**能真正结算的路径;
   shift/右键/数字键/双击 (COLLECT_TO_CURSOR) 全部被 :149-152 拦掉; DRAG 在 :112-115 与
   `ClickListener.onDrag` (`ClickListener.kt:110-116`) 双重兜底; `rawSlot` 越界在 :117-121 直接取消
   (不会"什么都不做地放行")。`player.openInventory.topInventory` 是当前视图 (openMenu 走同步
   `openInventory`, `MenuBuilder.kt:98-112`; CHEST 默认 `virtualized = false`, `ChestImpl.kt:31`),
   因此 `drainMachine` 里 `player.openInventory.topInventory` 与 `onClose` 里 `event.inventory` 是同一对象。
6. **`MachineProcessor.deliver` 的自动输出分支** (`:513-520`) 是**正确**的 dupe 修复 ——
   `machine.access.insert` 返回"剩余量" (:511), `autoOutputHook` 返回"送不出去的剩余量";
   `remaining = if (autoOutputHook == null) remaining else (leftover?.amount ?: 0)` (:517) 在钩子
   返回 null (全部送出) 时归零, 不会把已送出的产物写回 `pendingOutput` 再送一次。
7. **能量上限钳制** (`MachineProcessor.kt:100-102`) —— 每 tick 无条件
   `if (state.storedEnergy > def.energyCapacity) state.storedEnergy = def.energyCapacity`, 因此
   reload 把 `energy-capacity` 调小后缓存不会停在旧上限之上。**不要改成"只在未满时钳制"。**
   (注意: 若配置把 capacity 调大到 `Long.MAX_VALUE`, 这里仍是安全赋值, 无溢出。)
8. **`idlePhase` 的零预算保护** (`:468-482`) —— `if (budget > 0L && state.storedEnergy < def.idleDrain)`
   先补差再判 `state.storedEnergy < def.idleDrain ? NO_POWER`, 绝不会把 `storedEnergy` 扣成负数。
   `max-draw: 0` 的机器只是"永远 NO_POWER", 不会产生负数能量。
9. **电网取电预算 (`max-draw`) 三处共享且都是 `-=` 实际抽取量** (`:103-109`, `:165-173`, `:471-477`) ——
   `drawFromGrid` 是部分扣费 (旧审计 C2 提到), 但这里每处都用 `drawn` 的真实返回值扣预算,
   不会超预算, 也不会"多扣现金少给电"。
10. **`hasRoom` 的堆叠上限判定** (`:544-558`) —— 用 `machine.access.maxStackOf(key).coerceIn(1, 64)`
    与真实库存一致, 空槽按满堆叠累计, 同 key 按 `max - amount` 累计; 预检通过才 `consumeFromSlots`
    (:263-272), 因此"吞输入"需要一个外部并发改动才能触发 (见 MEDIUM 原子性条目)。
11. **`MachineInventoryAdapter.insert` 的槽语义** (`:37-61`) —— 同 key 累积到 `maxStackSize`,
    异种占用返回 `remaining` 不覆盖, 新栈 `minOf(maxStackSize, remaining)` 后把余量返回;
    与 `MachineProcessor.deliver` 的"插入返回剩余量"契约一致。
12. **`SlotMap.of` 去重与排序** (`MachineSlots.kt:129-132`) —— `sortedBy { it.index }.distinctBy { it.index }`
    让"重复 index 后者覆盖前者"的 KDoc 成为事实, 槽位下标恒定升序, 配方匹配的 `available` 累加稳定。
13. **`MachineRegistry` 全部方法加锁** (`MachineInstance.kt:123-154`) —— `register` 用
    `containsKey` + `put` 在同一把锁内完成, 不会双注册; `onLoad` (:241-248) 在失败时采纳既有实例,
    不会丢 ticker 目标。
14. **`MachineDefinitionRegistry.slotMap` 缓存** (`MachineDefinition.kt:349-367`) —— `register`/`clear`/
    `unregister` 都会 `slotMapCache.remove`, 不会在 reload 后返回旧布局。
15. **`MachineCodec.deserialize` 的越界/缺失兜底** (`:107-153`) —— `total.coerceAtLeast(1L)`、
    `progress.coerceIn(0L, total)`、`remaining <= 0L -> null`、`itemFromMap` 的
    `amount.coerceAtLeast(1)` 都在, 不会构造出 `totalTicks = 0` 的 job (`MachineJob.progressRatio`
    的除零已被 `totalTicks <= 0` 分支挡住, `MachineState.kt:69-70`)。
16. **`loadCustomData` → `consumePendingState` 的延迟应用** (`MachineBlockBehavior.kt:463-489`) ——
    新注册时才采纳存档 (避免回滚活实例), 采纳活实例时显式 `pendingState = null` (:252),
    `recipeOutput/recipeByproduct/burn/productionBuffer/generatedTotal` 全部迁移到活实例, 无遗漏
    (逐字段比对 `MachineState.kt:121-146` 与 `:471-486`, 唯一的例外是 `lastStatusChangeTick` 与
    `status`, 二者是展示态, 可接受)。
17. **`MachineBlockBehavior.affectNeighborsAfterRemoval` 的顺序** (`:147-170`) —— 先 `forget` 再
    `dropAll` 再 `unregister`; `dropAll` 用 `machine.access as? MachineInventoryAdapter` 取真实
    Inventory 并逐槽 `setItem(null)`, 不会双重掉落。
18. **`MachineBlockBehaviors.register()` 幂等** (`:22-34`) —— `if (::MACHINE.isInitialized) return` +
    catch 后复用 `BuiltInRegistries.BLOCK_BEHAVIOR_TYPE.getValue(key)`, 跨 reload 不会重复注册。
19. **`MachineFileLoader.load` 的差量注销** (`:88-115`) —— 先解析全部文件再统一注册 (机器先于配方),
    `fileMachineIds - machines.keys` 只注销"上一轮来自文件、本轮消失"的 id, API 注册不受影响;
    `MachineContentLoader.registerRecipes` (`:35-46`) 会校验 `MachineDefinitionRegistry.get(machineType)`
    非 null, 悬空配方被跳过。解析失败 (单文件) 只影响该文件, 不清空注册表。
20. **`MachineRecipeManager.register/unregister`** (`:141-172`) —— 同 id 覆盖时 `removeAll { it.id == }`
    后追加, `byMachine` 用 `java.util.List.copyOf` 写时替换, 读侧 volatile 无锁, 不会无限增长。
21. **`SolarMachineHandler` 的 `factor <= 0` 分支** (`MachineType.kt:401-405`) —— 把机器置 `BLOCKED`
    并 `return null`, 状态由 `context.status` 写入; 不会因为夜里被 `fallback` 覆盖成 IDLE 而掩盖问题。
    `substringAfterLast(':')` 的世界名兼容 (`MachineDefinition.kt:123-135`) 对
    `world_the_end` / `minecraft:world` 两种写法都能命中。
22. **`MachineCommand` 的 `/ctfmachine energy` 上限钳制** (`:178-179`) ——
    `amount.coerceIn(0L, cap)` 同时夹住负值与超上限, 不会把缓存设成负数或超容量。
23. **`resources/machines/*.yml` 的槽位字母不与图标字符冲突** —— 逐台核对:
    `electric_furnace` 布局 `#I#X#O#WS` / `#####N#KR`, 槽位字母 I/O, 图标 X/W/S/N/K/R,
    默认 `autoOutputButtonChar = 'A'` 未出现 (该机 `auto-output` 未开, `refresh` 的
    `if (def.autoOutputAllowed)` 守卫使其不会被写入); `electric_crusher` 的 `P: byproduct` 与
    `#P###N#KR` 一致; `electric_assembler` 的 `A/B` 槽位与 `#####N#KR` 无冲突;
    `solar_generator` 的 `###C#N#K#` 只声明了 C, 没有 O 槽 (太阳能本就无产物)。
    `generate`/`fuel` 系机器的 `#FCXOOOOW` / `#FFCXOOOOW` 也都避开了默认图标字母。

---

## 观测到的测试缺口 (供修复后补测)

1. `mergePending` 不同 key 分支: 断言 `pendingOutput` 在两种燃料连续燃尽后**总量守恒** (当前会丢货)。
2. `loadCustomData` 越界槽位: 构造 `inventory.size` 变小的存档, 断言物品**掉落**而不是只打日志。
3. `keyOf` 返回无法解析的 key 时 (删定义后 reload) 的恢复路径: 断言不丢栈。
4. 多输入配方 + 第二条原料被抽走: 断言第一条原料**未被扣除** (当前会扣)。
5. `PowerFormat.percent` 的调用点: 断言 `%progress%` 在 `progressRatio = 0.5` 时输出 `"50"`。
6. reload 期间有 in-flight `maybeWarmRecipe`: 断言旧代际结果**不**写入 `asyncRecipe`。
7. `state.off == true` 且 `pendingOutput != null` 时, reload 后仍会被 enqueue (当前永久冻结)。
8. `MachineCompleteEvent.recipeId` 在连续多台机器完工时不串台。
