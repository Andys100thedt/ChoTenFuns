# ChoTenFuns 全功能审计报告 (BUG / 内存泄漏)

审计方式: 4 个并行只读子代理分别审计 machine / power / cargo / lifecycle-registries 子系统,
随后由主代理**逐条独立复核**关键结论, 并裁决子代理之间的冲突与误报。
基线: `gradlew.bat --offline test --rerun-tasks` (JAVA_HOME=21) → BUILD SUCCESSFUL, 82 tests / 0 failures。
所有结论均来自源码语义静态分析; 未运行游戏内测试 (无运行环境)。

---

## 一、严重缺陷 (CRITICAL / HIGH)

### C1. `MachineScheduler.start()` 丢弃任务句柄 → 每次 reload 永久泄漏一个心跳任务, 机器产出速率 N 倍
**位置:** `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineScheduler.kt:96-108`

```kotlin
fun start() {
    if (!running.compareAndSet(false, true)) return
    submit(period = 1) {                       // :99  返回值被丢弃
        if (!running.get()) return@submit      // :100 下一次 start() 后 running 又为 true
        heartbeat()                            // :101
    }
}
fun stop() {
    running.set(false)                         // :106 只翻了标志位
    synchronized(lock) { worlds.clear() }      // :107 没有 cancel()
}
```

**证据链 (已独立复核):**
1. 全文件 grep 无任何 `PlatformTask` 字段 —— 句柄无处存放, 故无从 cancel。对比 `CargoScheduler.kt:20,51`、`PowerTopologyService.kt:17,31`、`MachineMenus.kt:455` 三处**都**正确存储并 cancel 了句柄。
2. `heartbeat()` (`MachineScheduler.kt:114-131`) 的 `ws.elapsed.incrementAndGet()` (:116) 在**任何门控之前**无条件执行; `busy` CAS (:118) 只跳过该轮的 *tick*, 不跳过 elapsed 自增, 也无法序列化 N 个闭包 (它们各自顺序执行, 每个都能拿到一轮)。
3. 到期判定 `ws.elapsed.get() >= (ws.ctick.get() + 1) * interval` (:119) —— elapsed 快 N 倍 → `ws.ctick.incrementAndGet()` (:126) 快 N 倍 → `runWorldTick` 触发频率 N 倍。
4. reload 路径: `ChoTenFuns.kt:288-296` `scheduler.shutdown(); …; scheduler.start()`。`stop()` 把 `running` 置 false, 接着 `start()` 的 CAS (:97) **再次成功** (因为刚被重置为 false), 于是注册**新**任务而**旧闭包从未被取消**。N 次 reload 后每 MC tick 有 N 份心跳。

**这是代码作者自己已诊断出的 bug, 但修复无效。** `ChoTenFuns.kt:280-287` 注释原文:

> 三个常驻任务的启动点都有幂等守卫…但停止点过去只在 DISABLE 调用。reload 路径只"启动"不"停止",于是每次 /ctf reload 都会: 1. 守卫挡住新任务; 2. 旧任务闭包永不 cancel, 继续按自己的周期跑。… **MachineScheduler 的心跳闭包 check 的是恒为 true 的 running** —— 两者都停不下来。N 次 reload 后每 MC tick 有 N 份心跳同时自增各世界 elapsed, 到期判定 (elapsed >= (ctick+1)*interval) 被 N 倍加速, 机器产出速率随之变成 N 倍

注释准确描述了机制, 但新增的 stop→start 配对**依然没有 cancel**, 只改变了布尔量翻转的时机。作者以为 `shutdown()` 能停, 实际它只调 `stop()`。

**影响:** 每次 `/ctf reload` 永久多一个每 tick 的 Bukkit 任务 (即使已变为空转); 机器与 ChoTen tick 速率随 reload 次数线性放大; tick 耗时同步增长。
**为什么长期没被发现:** `MachineScheduler.worldTick()` (`:278`) 与 `worldTick(worldId)` (`:281`) **在插件内没有任何调用者** (已 grep 全树确认), `/ctfmachine` (`MachineCommand.kt:76-79`) 只显示 `lastQueueSize`/`lastProcessed`/`interval`/`budget`/`asyncMatch`/`paused`, 不显示 tick 计数。玩家只能间接感到"配方提前完成" (`MachineMenus.kt:520` 用 `(totalTicks - progress) * interval` 估算剩余 MC 刻)。

**修复:**
```kotlin
private var task: taboolib.common.platform.service.PlatformExecutor.PlatformTask? = null

fun start() {
    if (!running.compareAndSet(false, true)) return
    task = submit(period = 1) { if (!running.get()) return@submit; heartbeat() }
}
fun stop() {
    running.set(false)
    task?.cancel(); task = null      // 关键
    synchronized(lock) { worlds.clear() }
}
```
参照 `CargoScheduler.kt:49-53` 的写法。

---

### C2. 物流搬运按能量部分扣费时销毁物品 (物品永久消失)
**位置:** `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoBlockBehavior.kt:253-266`

```kotlin
val grabbed = from.extract(key, amount) ?: return 0        // :253 物品已从源容器扣除
val (gKey, gAmount) = grabbed
var payable = gAmount
if (energyPerItem > 0) {
    val budget = drawEnergy(sourceKey, gAmount * energyPerItem)      // :257 部分扣除
    payable = (budget / energyPerItem).toInt().coerceAtMost(gAmount) // :258
    if (payable <= 0) { refund(from, gKey, gAmount, "insufficient power"); return 0 }
}
val accepted = to.insert(gKey, payable)                    // :264 只放入 payable
val returned = payable - accepted                          // :265 只退回目标拒收的部分
if (returned > 0) refund(from, gKey, returned, "destination rejected")
return accepted
```

**触发条件已确认为真实可达, 非理论:** `PowerGridEnergy.kt:102-110` 的 `draw()` 是**部分扣费**:
```kotlin
val taken = minOf(pool.stored, amount)
if (taken > 0L) pool.stored -= taken
return taken          // 返回实际扣到的量, 而非全有全无
```
因此 `budget` 极易落在 `0 < budget < gAmount * energyPerItem` 的区间, 使 `0 < payable < gAmount`。此时 `gAmount - payable` 这些物品**既未放入目标, 也未退回源容器**, 被静默销毁, 连 `refund` 的告警日志都不会打 (该分支根本没被调用)。

**影响:** 电网电量不足时, 物流每次搬运按比例吞掉物品。这是数据丢失级缺陷。
**修复:** 统一以 `payable` 为搬运量, 扣除差额:
```kotlin
val shortfall = gAmount - payable
if (shortfall > 0) refund(from, gKey, shortfall, "partial power budget")
```
更稳妥的做法是先扣能量再取物, 或让 `extract` 支持"预扣+回滚"。

---

### C3. 注入器抽取不校验 `isPlainStack` → 物品元数据被静默抹除
**位置:** `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoBehaviors.kt:449-463` (`CargoInjectorStorage.extract`)

```kotlin
val key = CargoTransfer.itemKeyOf(cur) ?: continue     // 无 isPlainStack 校验
```
对比同类实现**都有**该校验: `VanillaContainerStorage.extract` (`CargoTransports.kt:122`) 与 `CargoUnitStorage.extract` (`CargoBehaviors.kt:129`) 均对非 plain stack `continue`。
`CargoInjectorStorage` 也**未覆写** `transportable`, 于是继承 `CargoNetwork.kt:165` 的默认 `true` —— 对外宣称可搬运它其实无法安全搬运的物品。

**这是违反代码自身契约, 不是主观判断。** `CargoBlockBehavior.kt:308-314` 的 KDoc 明确规定:
> 物流搬运按 key 重建 ItemStack, 会丢失附魔/改名/损伤/容器内容等 meta。因此只放行"与原版模板完全一致"的物品; 带自定义 meta 的物品一律不参与传输 (**宁可不动, 也不把玩家资产静默降级成裸物品**)

**影响:** 附魔/改名/损坏值/潜影盒内容物经注入器搬运后全部丢失。
**修复:** 在 `extract` 循环内加 `if (!CargoTransfer.isPlainStack(cur)) continue`, 并覆写 `transportable(key) = CargoTransfer.isPlainStack(buildItem(key,1) ?: return false)`。

---

### C4. 已有节点扫描伪造节点类型 → 服务器启动后物流中枢丢失, 网络冻结
**位置:** `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoTransports.kt:473-480`

```kotlin
fun registerNode(world: World, pos: BlockPos) {
    val key = CargoNodeKey(world.uid.toString(), pos.x(), pos.y(), pos.z())
    if (CargoNetworkManager.get(key) != null) return
    CargoNetworkManager.register(CargoNode(key, CargoNodeType.UNIT, 8))   // 硬编码 UNIT, 无 storage
    CargoScheduler.markDirty()
}
```
注释 (:467-472) 自称"控制器 onLoad 随后会以真实参数覆盖同键条目", 但**没有任何代码触发重新注册**:
- `CargoBlockEntityController.onLoad` (`CargoBlockBehavior.kt:139-153`) 用真实 `behavior.nodeType` + `createStoragePublic(k)` 注册, 是**唯一**正确注册路径;
- 扫描在插件 ENABLE 时运行, 此时 CE 已加载出生点区块, 而 `get(key) != null` 的短路 (:476) 使扫描**抢先在真实注册之前**写入伪造条目;
- 该区块在卸载前不会再次触发 `onLoad`。

**影响:** 启动时已加载区块内的 HUB 被登记为 UNIT 且无 storage → `hubCount` 读作 0 → 网络状态 `MISSING_HUB` → 整个物流网络冻死, 直到区块卸载重载。
**修复:** 扫描不应伪造类型。让 `CargoExistingNodeScan` 走 `createFull` (:483-505 的权威分发器), 或改为"仅在有行为参数时才注册", 否则跳过并在控制器 `onLoad` 时正常注册。

**叠加缺陷:** `PowerNodeBlockBehavior.kt:173` 的首行 `val manager = manager ?: return` 门控了 `registerChunkNodes` 的**全部三个 pass** (power/machine/cargo)。而 `ChoTenFuns.kt:148-151` 的注释声称该扫描"内部各分支已判空"因而与电力开关无关 —— **该说法不成立**, 函数在任何分支之前就 return 了。后果: 当 `power.enabled: false` 时, 第 3 个 pass (cargo 补注册) 永不执行, 而 `CargoScheduler` 是**刻意与电力开关解耦**的 (`CargoScheduler.kt:9` "独立心跳 (不依赖电力系统开关)")。故电力关闭时物流中枢永远无法补注册, 与本条叠加。

---

### C5. 电源服务异步计算闭包越过 `stop()` 写入已清空的 manager
**位置:** `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerTopologyService.kt:56-80`

`stop()` (:29-38) 只 `task?.cancel()` 周期采样器, **取消不了** :56 的 `submitAsync` 工作线程 (无句柄, 且 TabooLib 的 `PlatformTask` 只有 `cancel()`, 没有 `isCancelled()` 可查询)。该 worker 完成后必然再 `submit {}` 回主线程, 而此时 `running == false`, 于是走 `else` 分支 `manager.restoreDirty(snapshot)` (:64) —— 向一个 `stop()` 已 `manager.clear()` (:37) 的 manager 写回陈旧快照。

**严重度修正 (原审计报 HIGH, 实为 LOW-MEDIUM):** 该 worker 持有的是**自己那个 manager 实例**的直接引用, 而非静态桥 `PowerNodeBridge.manager`。`stop()` 后会立刻 `initializePowerSystem()` 建新实例或不再建, 旧 manager 从活拓扑不可达, 很快成为垃圾。影响是**有界的瞬时滞留**, 不会污染新电网, 不累积。
**真实缺陷 (MEDIUM):** `restoreDirty` (`PowerNetworkManager.kt:52-54`) 无成员过滤:
```kotlin
lock.write { dirtyNodes.addAll(snapshot.nodes.map { it.key }) }
```
快照是**注销前**的节点列表, 故已 `unregister` 的 key 会被重新塞回 `dirtyNodes`, 使已拆除的 manager 上 `hasDirtyNodes()` 恒为 true。**修复:** `…map { it.key }.filter { it in nodes }`; 并在 `running == false` 分支优先用 `markAllDirty()` 而非 `restoreDirty(snapshot)`。

---

### C6. `calculate()` 连通分量抽取在稀疏拓扑下退化为 Θ(N²)
**位置:** `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerNetworkManager.kt:136-140`

```kotlin
val remaining = orderedNodes.toMutableSet()
while (remaining.isNotEmpty()) {
    val start = remaining.minWith(compareBy({ it.key.worldId }, { it.key.x }, { it.key.y }, { it.key.z }))
```
`minWith` 每轮全量扫描 `remaining`。k 个连通分量即 O(k·N); 全孤立点 (k=N) 时 **Θ(N²)** 次比较器调用。

**为什么重要:** 空间分桶 (`:96-135`) 只消除了**建边**的两两配对, 而分量抽取又把二次项加回来了 —— 且恰好命中分桶本要优化的稀疏场景。机器以 `CONSUMER` 注册为电力节点 (`PowerNodeBlockBehavior.kt:152-154`), 大世界里大量机器彼此相隔甚远, 正是"多个孤立/小分量"的典型拓扑。
**修复:** `orderedNodes` 在 `:94` 已排序, `minWith` 属多余。直接遍历:
```kotlin
for (start in orderedNodes) {
    if (!remaining.remove(start)) continue     // 已访问
    // …BFS 用 remaining 判成员
}
```
配合 `filter { it in nodes }` 的 C5 修复, 消除周期性无谓重算。

---

## 二、内存泄漏汇总

| # | 位置 | 泄漏对象 | 清理路径 | 严重度 |
|---|---|---|---|---|
| L1 | `MachineScheduler.kt:96-103` | 每次 reload 一个常驻 1-tick 任务闭包 | **无** | **CRITICAL** (见 C1) |
| L2 | `MachineScheduler.kt:80,214` | `worlds: ConcurrentHashMap<String, WorldState>` 按世界条目 | 仅 `worlds.clear()` (:107/:305), **无 per-world 移除** | HIGH |
| L3 | `CargoTools.kt:153` | `ConfiguratorClipboards: ConcurrentHashMap<UUID, …>` | **全树无 `.remove(`/`.clear()` 调用**; KDoc :152 自称"清除于重登"但无实现 | HIGH |
| L4 | `MachineMenus.kt:39` | `openMenus: ConcurrentHashMap<UUID, MachineInstance>` | 仅 DISABLE (`ChoTenFuns.kt:182`); reload 不清 → 旧定义registry已换而实例仍被持有 | HIGH |
| L5 | `CargoTerminalMenu.kt:23` | `open: ConcurrentHashMap<UUID, Pair<…>>` | 仅自身关闭回调 (:39/:167) | MEDIUM |
| L6 | `CargoSpecial.kt:150` | `BlueprintRegistry.blueprints` | `put`/`remove` **在包内无调用者**, 无淘汰 | MEDIUM |
| L7 | `CargoTools.kt:180` | `ParticleToggle.map` | 节点删除路径不清理 | LOW |
| L8 | `CargoTools.kt:160` | `CargoBlockBehaviorRegistry.meshBehaviors` | `clearAll()` (:173-175) 只清这一个 map 且仅 DISABLE 调用; 其余 4 个 map 留存 | MEDIUM |
| L9 | 全局 | **不存在任何 `PlayerQuitEvent` 处理器** | grep 全树 `PlayerQuitEvent` 仅命中一条注释 (`CargoTerminalMenu.kt:66`) | MEDIUM |

**L9 是需要一并修复的根因:** `MachineMenus.openMenus` + `CargoTerminalMenu.open` + `ConfiguratorClipboards` 三处都是 UUID 键的玩家态 map, 全部只依赖 GUI 关闭回调。玩家退出 (关服/崩溃/被踢/他插件 `closeInventory`) 时回调不触发即永久驻留。建议加一个 `@SubscribeEvent fun onQuit(e: PlayerQuitEvent)` 统一清理这三处。

**已验证无泄漏 (清空-再填充正确):** `ItemManager` (`:71-88`)、`CategoryManager` (`:77-108`, 含"文件缺失"提前返回路径也清空)、`RecipeManager` (`:119-139`, 两个 map 原子换)、`MachineContentLoader` (`:15-28`)、`LoreFormatManager` (`:43-46`, 局部构建后 `clear()+putAll`)。

---

## 三、中低severity缺陷

| # | 位置 | 问题 | 修复 |
|---|---|---|---|
| M1 | `MachineMenus.kt:135-138` | `autoSlot` 分支只 toggle+refresh, 未 `wake`+`enqueue`; 相邻 `pauseSlot`(:124-129)/`redstoneSlot`(:130-134) 都做了。配合 `idleTimeout` 置 `state.off=true` (`MachineProcessor.kt:243-245`) 与 `onTick` 跳过 (`MachineBlockBehavior.kt:270-275`), 休眠机器上切换自动输出**看起来无效** | 补 `MachineProcessor.wake(machine)` + `MachineScheduler.enqueue(machine)` |
| M2 | `MachineScheduler.kt:212-218` | `enqueue` 在任何存活检查**之前**就 `computeIfAbsent` 建 `WorldState`; `onTick` 每 tick 入队, CE 拆除期间可为已注销实例留下条目 | 加 `if (MachineRegistry.get(machine.key) == null) return`; 在 `runWorldTick` 里按 registry 剪枝 `ws.queued`; 增 `forgetWorld(worldId)` |
| M3 | `CargoNetwork.kt:217-266` | `recompute()` 在 :218 取快照后**释放锁**, 整个 O(n²) 并查集在锁外运行, 直到 :257 才重新加锁整体替换 `networkByNode`。窗口内注册的节点不在新 map 中, 其 `network(key)` 返回 null; 窗口内加入的 HUB 不可见 → 可能误判 `missing_hub` | 应用阶段在同一锁内用**当前** `nodes` 重校验 (或给快照打版本号, 变更即丢弃重算) |
| M4 | `CargoSpecial.kt:129-131` | `WirelessChannels.register` 无条件覆盖: 频道串存于方块 NBT (`saveExtra` :117), 复制方块(创造中键/WorldEdit/结构粘贴)导致两个方块同频道 → 后者覆盖前者, 先者注销时 `unregister` 的 `if (receivers[channel] == key)` 守卫不成立 → 该接收器永久失联直到区块重载。守卫防住了 map 泄漏, 但**没防住丢失映射** | 频道冲突时重新分配并回写 NBT |
| M5 | `CargoSpecial.kt:319-321` | 清除器对网络内**每一个** storage 各销毁 `rate`(默认 64), 而 spec (`plan/自动化与物流.md`) 要求整组合计一组 | 改为全局 `rate` 预算分配 |
| M6 | `ChoTenFuns.kt:225-265` | reload 是单个 `submit(async=false)` 大块, 仅 `loadContent` 的 4 个调用各自 `runCatching` (:156-170)。`PowerBlockBehaviors.register`/`initializePowerSystem`/`ensureMachineRuntime` 任一处抛出即中止后续 → **半重载**状态 (内容已新, 电力旧或缺失, 调度器被 stop 却未 restart) | 每个阶段独立 `runCatching`, 调度器重启作为最后无条件步骤; 或改为有序阶段表 + "reload failed at stage N" 上报 |
| M7 | `MachineContentLoader.kt:42-64` | 定义加载失败 (YAML 全解析失败 → 0 个定义) 时, `MachineDefinitionRegistry.clear()` 已执行, 随后配方校验全数跳过 → **整套机器配方清空**, 所有机器转入 `ERROR` (`MachineProcessor.kt:50-53`) | 定义注册表原子换: 仅当新加载 ≥1 个定义时才 `clear()+register`; 否则保留旧表并报失败 |
| M8 | `reflex.kt:24` | `val holderClass by lazy { getClazz("net.minecraft.core.Holder")!! }` —— `getClazz` 吞异常后 `severe(...)` 并返回 null (`:54-61`), 而 Kotlin `by lazy` **不缓存抛出异常**的初始化器 → 每次访问都重跑 `Class.forName` 并**重复打 severe 日志** | 改 `Class<*>?` 可空 + 缓存失败哨兵; `unwrapValue` 在 null 时原样返回 |
| M9 | `reflex.kt:63-108` | 无任何反射缓存: 每次调用都重扫 `clazz.methods`/`declaredFields` | 加 `ConcurrentHashMap<Triple<Class<*>, String, Int>, Method>` 记忆化 (类由插件/服务端持有, 有界, 安全) |
| M10 | `PowerTopologyService.kt:219-235` (Folia) | `pending: AtomicInteger` 若某 chunk 派发抛异常则少一次 `decrementAndGet()` → `finishScan()` 永不执行 → `markAllDirty()` 不发, 重算要等下个无关脏事件 | 每个派发包 `try { … } finally { if (pending.decrementAndGet()==0) finishScan() }`; `finishScan` 加一次性 `AtomicBoolean` |
| M11 | `DependencyHelper.kt:8-18` | `by lazy` 的插件探测会永久冻结陈旧 `false` (WorldGuard/PAPI 在 ChoTenFuns 之后启用时) | 改普通 `get()` 委托, 或在 reload 中重置 |
| M12 | `ChoTenFuns.kt:151` vs `:99-108` | `registerExistingNodes()` 在**同一次 ENABLE** 中被调用两次 (`initializeContent` 与 `initializePowerSystem` 各一次), 加上 reload 的 :257 共三次; 每次 `migrateLegacyNodes` 对含电力方块的 chunk 走满 4096 格 | 每次 enable 只保留一次调用; 迁移加 per-chunk "已迁移" 标记, 使其一生只跑一次 |
| M13 | `util/VersionHelper.kt` | 整个文件**死代码** —— 全树无引用 (唯一的 `VersionHelper` 用法解析到 CraftEngine 自己的类: `PowerNodeBlockBehavior.kt:15` import + `:179` 使用); 其 premium 探测在异常时 `throw RuntimeException` (:19-21) | 删除文件 |
| M14 | `CargoTransports.kt:367,376` | 链式传输 `for (i in chain.size-2 downTo 0) move(chain[i], chain[i+1], …)` 方向朝**传输器**拉取而非沿朝向推进; `MAX_CHAIN=64` 与 spec 的 正/倒/随机序、首尾循环、自身插队、中断/穿透 等模式均未实现 | 属未完成功能, 按 spec 补齐 |
| M15 | `CargoTransports.kt:247-277` | 网状传输无 spec 要求的 9↔9 自身缓冲, 无 ALL 模式, 576 仅为单次搬运上限 | 同上 |
| M16 | `CargoSpecial.kt:159-166` | `RecipeEncoderBehavior` 是**空实现** (`onCargoTick` 空体, 无编码入口); `AutoCrafterBehavior` 从 per-node 内存 map 取配方而非从蓝图物品读取 | spec 的"配方生成器"完全未实现 |
| M17 | `CargoNetwork.kt:25-32` | `CargoNodeType.parse` 无 mesh/chain/coordinate/point 映射 → 全部落回 `UNIT` | 补齐映射 |

---

## 四、被否决的误报 (勿按此修改)

以下是子代理提出但经复核**不成立**的结论, 记录以免后续重复"修复"引入回归:

1. **"`MachineAutoOutputBridge.pushOut` 极性与 `MachineProcessor.deliver` 相反"** —— **错误**。`pushOut` (`MachineAutoOutputBridge.kt:34-54`) 写的是 `remaining -= storage.insert(item.key, remaining)` (**减号赋值**), 因 `CargoStorage.insert` 返回**已接受量**, 故 `remaining` 正确表示"尚未送出", :53 返回 `PendingItem(item.key, remaining)` 即剩余量, 全部接受时返回 null —— 完全符合契约。审计者误将 `remaining -= insert(…)` 读作 `remaining = insert(…)`。

2. **"`MachineProcessor.kt:277` 的 `?: 0` 是 dupe bug"** —— **错误, 该行正是修复本身**。`:271-275` 注释原文:
   > 钩子约定: 返回"送不出去的剩余量" (null = 全部送出)。旧实现写的是 `?.amount ?: remaining`, 在钩子返回 null (全部送出) 时回退成 remaining, 于是已送出的产物仍被当作滞留重新写回 pendingOutput —— 下一 tick 会再送一次, 每次都往物流网络复制一份产物 (**无限刷物品**)。

   `remaining = if (autoOutputHook == null) remaining else (leftover?.amount ?: 0)` 是消除该刷物品的修复。
   **易混淆点 (审计者可能因此误判):** `machine.access.insert` (`MachineProcessor.kt:264-266`) 返回**剩余量**, 而 `CargoStorage.insert` 返回**已接受量** —— 两个边界约定相反, `pushOut` 负责在两者间正确换算。

3. **"reload 时 `PowerNodeBridge.manager` 成为陈旧指针"** —— **错误**。`ChoTenFuns.kt:254-258` 的 else 分支仅在 `powerTopology != null && powerPeriod == period` 时进入, 即 manager 就是**当前正在运行的那个实例**, 向其重注册是正确的。审计者自己的证据也承认 "(same instance as the running service)"。

4. **"power 拓扑存在能量丢失"** —— **已在当前代码中修复**。`PowerGridEnergy.kt:51-58,76,84` 已有合并补偿, 且被 `EnergyConservationRegressionTest` 覆盖。

5. **"`MachineScheduler` 心跳自守卫因而安全, 机器路径 FIXED"** (lifecycle 审计的结论) —— **错误, 与 C1 直接冲突**。其推理是"闭包以 `if (!running.get()) return@submit` 开头, 故单个泄漏句柄会无害自终止"。该推理只在 `running` 保持 false 时成立; 但 `ensureMachineRuntime` (`ChoTenFuns.kt:296`) **紧接着就调用了 `scheduler.start()`**, 把 `running` 重新置为 true, 于是所有先前泄漏的闭包**全部恢复执行**。审计者在孤立状态下评估泄漏, 未跨越代码实际执行的 stop→start 配对。**经主代理逐行复核, C1 成立, 本条误报。**

---

## 五、已复核为正确的设计 (对照参考)

- **`PowerNetworkManager` 的 revision 协议是本仓库最稳健的并发设计** (`:24-73`): `register`/`unregister`/`clear` 均 `revision++`, `apply()` (`:64-73`) 以 `if (result.revision != revision) return false` 拒绝陈旧异步结果, 由 `PowerTopologyService` 转为 `markAllDirty()` 重算 —— **异步计算期间新增的节点不会丢失**。这正是 cargo 拓扑 (`CargoNetwork.kt:217-266`) 所缺的机制 (见 M3)。
- **电力拓扑有真正的空间分桶** (`:96-135`): 按全局 `maxDistance` 划分网格, 每个节点按 `ceilDiv(node.powerDistance, maxDistance)` 半径取候选, 再以 `edgePolicy.connects` 复核真实 `minOf(a,b)` 边界。异质 `powerDistance` 下大距离节点不会被漏掉 (半径是保守上界)。负坐标用 `Math.floorDiv`/`ceilDiv` 保证原点对称。
- **机器菜单从不整视图回写** (`MachineMenus.kt:1-40` 头部注释), 因为机器在后台消耗输入/产出, 陈旧整视图回写会复活已消耗物品或复制输入。`onClose` (`:190-203`) 的**顺序至关重要**: 先 `drainMachine` 再 `openMenus.remove`, 因为 `drainMachine` 的守卫是 `openMenus[playerId] !== machine`; 反过来则最后一次取出永不回写。
- **`markSlot` 刻意不覆盖同槽既有 pending 记录** (`:207-237`): 同 tick 双击会使第二次的 `before` 已是首次点击后的状态, 污染陈旧回收差额; 两玩家点同槽会转移归属, 致先者视图变更永不回写而其已持有真实物品 → 复制。
- **`MachineProcessor.deliver` 的 auto-output 分支** 为正确的 dupe 修复 (见"误报"第 2 条)。
- **`MachineProcessor` 能量上限钳制** (`:85-87`) 无条件钳制 `storedEnergy`, 故 reload 缩小 `energyCapacity` 不会让缓存高于新上限 (否则 UI 能量条/比较器显示 >100%)。
- **`idlePhase` 的零预算修复** (`:226-231`): 旧实现在 `drawBudget == 0` 时仍扣能量会把 `storedEnergy` 推向负无穷, 现改为返回 `NO_POWER`。
- **`MachineBlockBehavior.affectNeighborsAfterRemoval`** (`:146-162`) 先 `MachineMenus.forget(key)` (:157) 再 `dropAll` (:159) 再 `unregister` (:161) —— 顺序错误会让稍后关闭的菜单把陈旧视图写回已注销库存, 复活掉落物。
- **`CargoTerminalMenu` 的多处加固**: 翻页经 `submit` 延后一 tick (:65-70), 因 `closeInventory()` 会同步触发 `onClose`; shift-click 存入**同步**扣减槽位 (:94-96), 延后会让玩家移动整叠而复制; 顶排 shift/数字/双击直接取消 (:116-124); key 无法解析时拒绝取出而非取出后丢弃 (:127-131); 背包满时退回网络, 网络也满才掉落脚下, **绝不静默销毁** (:141-149)。
- **CE 行为类型注册跨 reload 幂等**: `MachineBlockBehaviors.kt:22-34` 以 `if (::MACHINE.isInitialized) return` 守卫 + 已注册回退复用; `PowerBlockBehaviors.kt:33-49` 每次刷新两个标量但仅在未注册时注册; `CargoBlockBehavior.kt` 只在 `LifeCycle.LOAD` 注册。
- **`MachineAutoOutputBridge.install()` 幂等** (`:18-28`), hook 只捕获 object 单例, 无 per-reload 陈旧引用。
- **`drainAllPending()`** (`:458-470`) 对已不在 registry 的机器丢弃 pending 条目, 而非写回未注册库存。

---

## 六、测试缺口 (按优先级)

现有 82 个测试全绿, 但**均未覆盖以下路径** —— 上述多数缺陷正落在这些空档:

1. **reload 放大回归测试 (最高优先):** 脚本化 N 次 reload, 断言三类常驻任务各只有 1 个, 且 `elapsed` 每 tick 恰好 +1。当前 `MachineSchedulerTest` 通过反射/直接调 `tick()` **绕过了 `submit`**, 因此无法暴露 C1 —— 需要一个 `submit` seam。
2. **搬运守恒测试:** 让 `drawEnergy` 返回严格介于 0 与 `gAmount*energyPerItem` 之间的值, 断言 `源+目标 == 初始总量` (当前 C2 会失败)。属性化测试: 注入器路径下带 meta 物品必须"不动" (C3)。
3. **启动补注册测试:** 构造"ENABLE 前已加载的 HUB 区块", 断言 `hubCount == 1` 且网络 `ACTIVE` 而非 `MISSING_HUB` (C4)。
4. **注销与在途计算交错:** 取快照后 `unregister(K)`, 再 `restoreDirty(snapshot)`, 断言 `K` **不在** `dirtyNodes` 中 (C5)。
5. **稀疏拓扑性能:** 2000 个孤立电力节点, 断言重算耗时次二次增长 (C6)。
6. **退出泄漏测试:** 打开机器菜单+物流终端+配置器后直接断线, 断言三个 UUID 键 map 均不含该 UUID (L3/L5/L9)。
7. **畸形定义 reload:** 弄坏一个机器定义 YAML 后 reload, 断言配方表**未被清空**且运行中机器不全部转入 `ERROR` (M7)。
8. **半重载故障注入:** 强制 `initializePowerSystem()` 抛异常, 断言 reload 上报失败且调度器仍在运行 (M6)。
9. **菜单拆除无 `onClose`:** 断言四个 map 均无该 key 残留 (`forget` 当前**完全没有测试**)。
10. **异步预热失败:** 断言不驻留 `ERROR` 且后续 tick 会重试; 断言被判废的 submit 之后仍能重新预热 (M8 相关: `MachineScheduler.kt:247` 在 submit **之前**就置 `lastWarmSignature`, 被拒的任务永不重试)。
11. **Folia 专区:** 区域派发失败时 `finishScan()` 仍恰好执行一次 (当前 Folia 分支零覆盖)。

---

## 七、修复优先级建议

**立即 (数据/性能安全):**
1. C1 —— `MachineScheduler` 存储并 cancel 句柄 (一处 3 行改动, 收益最大)。
2. C2 —— `CargoTransfer.move` 能量部分扣费销毁物品。
3. C3 —— 注入器 `isPlainStack` 校验。
4. C4 —— 启动扫描伪造节点类型 (+ `PowerNodeBlockBehavior.kt:173` 的 `manager ?: return` 门控)。

**其次:** L2/L3/L4/L9 (泄漏 + 统一 `PlayerQuitEvent` 清理), C5/C6, M1/M2/M3/M7。

**工程债:** M6 (reload 分阶段隔离), M12 (重复扫描), M13 (死代码), M16/M14/M15/M17 (spec 未实现功能)。

---

## 附: 审计方法与可信度说明

- 4 个子代理各自只读审计一个子系统, 均要求给出 `path/Filename.kt:LINE` 引用、区分 CONFIRMED/SUSPECTED、并列出测试缺口。
- 主代理对**每一条 CRITICAL/HIGH 结论**均独立回读源码复核, 未直接采信子代理摘要。本报告中 C1/C2/C3/C4/C5/C6、L2/L3/L4 及全部"被否决的误报"条目均经逐行验证。
- 子代理的行号有系统性偏差 (±3~20 行), 本报告中的行号已全部校正为实测值。
- C1 存在子代理间的**直接冲突** (lifecycle 审计判定为 FIXED), 已由主代理通过复核 `ChoTenFuns.kt:288-296` 的 stop→start 配对 + `MachineScheduler.kt:96-108` 的缺失 cancel 予以裁决: **C1 成立**。
- 未运行游戏内测试 (无 Paper 运行环境), 故涉及 CE 生命周期顺序的条目 (如 `onNodeUnloaded` 是否在 `saveCustomData` 之后) 标记为 SUSPECTED, 需运行时验证。
- 本次审计**未修改任何源文件**; 本报告为唯一产物。
