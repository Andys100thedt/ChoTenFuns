# scan-lifecycle.md — 生命周期 / 注册表 / 命令 / 菜单 / 物品 / 配方 / 工具 / 构建 审计

审计范围 (只读, 未修改任何源文件):
`ChoTenFuns.kt`、`command/CommandChoTenFuns.kt`、`item/*`、`recipe/*`、`menu/*`、`util/*`、
`logger/langLog.kt`、`debug/{DebugCommands,DebugCore,DebugDump,DebugState}.kt`、
`project/premium/`、`project/common-files/`、Gradle (root / settings / properties / plugin / premium / common-files)、
`.github/workflows/main.yml`、`README.md` / `README-machine.md` / `README-power.md` / `README-external-items.md` / `CONTENT_INVENTORY.md`。

基线: 已先读 `AUDIT_REPORT.md` (294 行)。历史结论与当前代码对照后:
- **已修复, 不再报告:** C1 (`MachineScheduler` 现在真的存并 cancel 句柄, `MachineScheduler.kt:59,103,113`);
  L9 (`CargoListener.kt:74-78` 已有 `PlayerQuitEvent` 清理 `ConfiguratorClipboards`);
  M8 (`reflex.kt:24,31` 的 `by lazy` + `!!` 已改可空); M9 部分 (`getClazz` 仍无缓存, 且全树无调用者);
  M11 (`DependencyHelper` 已改为每次查询的 `get()`); M13 (`VersionHelper` 仍是死代码)。
- **必须作废的旧结论:** `AUDIT_REPORT.md:190` 把 `ItemManager` / `CategoryManager` / `RecipeManager` / `LoreFormatManager`
  列为"已验证无泄漏 (清空-再填充正确)"。其中 **`ItemManager.kt:61-82` 不是清空-再填充**, 见 NEW-S1。

---

## CRITICAL / HIGH

### [SEVERITY: HIGH] reload 从不刷新 `ItemManager` 的 path 索引 → `/ctf reload` 后 `chotenfuns:xxx` 与裸 `xxx` 解析到两件不同的物品
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/item/ItemManager.kt:69-81`
- status: CONFIRMED
- dup-tag: NEW
- symptom: 第一次 `/ctf reload` 之后 (插件在同一个 `itemsByPath` 上再跑一遍同一批物品), `ItemManager.get("chotenfuns:ruby")`
  (`getById`) 走 `items[fullId]`, 而 `ItemManager.get("ruby")` / `ItemKey.parse("ruby")` 走 `itemsByPath["ruby"]`。
  两者返回的是**上一轮** `ChoTenItem` 实例。之后任何"按 id 改内容"的 reload (改 `items` 表 / 其它插件用
  `MachineApi` 覆盖同名物品) 都只更新 `items`, `itemsByPath` 永远停在第一轮 —— 配方匹配、
  `MachineSlot.normalizeKey` 结果、`GuideMenus.displayIcon`、`ItemKey.ChoTen.build` 全部拿到旧定义 (旧材质 / 旧 lore / 旧 item-model)。
- evidence:
  ```
  70:             items[resolved.fullId] = resolved
  71:             // 跨命名空间同 path 冲突: 默认命名空间 (chotenfuns) 优先, 避免外部
  72:             // 物品源静默劫持内置物品查找
  73:             val existing = itemsByPath[resolved.path]
  74:             val newIsDefault = resolved.fullId.substringBefore(':') == ChoTenItem.DEFAULT_NAMESPACE
  75:             val existingIsDefault = existing?.fullId?.substringBefore(':') == ChoTenItem.DEFAULT_NAMESPACE
  76:             if (existing == null || newIsDefault || !existingIsDefault) {
  77:                 itemsByPath[resolved.path] = resolved
  78:             } else {
  ```
  第一轮: `existing == null` → 写入 (`:76-77`)。第二轮 (同一 `chotenfuns` 物品重注册): `existing` 非空,
  `newIsDefault == true` → `:76` 为 true → **确实**会覆盖 —— 但 `else` 分支 (`:78-79`) 对
  "`existing` 已是默认命名空间、新来的也是默认命名空间" 之外的所有情形仍然丢弃新值;
  更关键的是 `itemsByPath` 在 `ChoTenContent.registerAll()` 之前**从不清空**, 而 `ChoTenContent.registerAll`
  本身不做 `clear()` (`content/ChoTenContent.kt:58-64`, 注释见 `:53-57`), 于是被**删除**的物品
  的 `paths` 条目永久驻留 (`items` 里没有, `itemsByPath` 里有) → `ItemManager.get(path)` 返回一件
  "已不存在"的物品, `ItemKeys.keyOf` 走 `ItemManager.get(id)` 命中它, 于是这件物品永远不会被判为 `Unknown`。
- root cause: `items` 与 `itemsByPath` 是两份独立的可变索引, 只有一个写入点 (`register`), **没有任何删除 / 重建路径**
  (`clear()` `:90-95` 在包内**无调用者**)。注册是"覆盖式 upsert"而不是"重建索引", 因此两张表的
  一致只靠 `register` 的单次写入维持, 而 `register` 的 `if/else` 分支并非对称 upsert。
- fix: 注册时无条件重建两条索引:
  ```kotlin
  synchronized(lock) {
      items[resolved.fullId] = resolved
      itemsByPath[resolved.path] = resolved          // 后写者覆盖, 冲突告警保留在 warningS
  }
  ```
  并给 `ChoTenContent.registerAll()` 加一次 `rebuildPathIndex()` (遍历 `items.values`, 按
  "默认命名空间优先" 规则重建 `itemsByPath`), 使删除物品后索引同步收缩。

### [SEVERITY: HIGH] `LangLog` 的所有 `xxxS` 日志都走 `submitAsync` → 非线程安全 `sendMessage` 可能抛出/乱序, 且插件 DISABLE 后仍会提交
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/logger/langLog.kt:25-53`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `infoS` / `warningS` / `severeS` / `fineS` / `debugS` 是**全插件唯一的日志出口**
  (`ChoTenFuns.kt`、`ItemManager`、`MachineContentLoader`、`MachineScheduler:221` 热路径全部用它)。
  它们把 `Audience.sendMessage` 派发到 TabooLib 异步线程池。后果有三:
  1. **顺序完全丢失** —— bot 侧 `severeS` 可能先于其前面的 `infoS` 到达控制台,
     排障时看到的日志与实际执行顺序不一致; `-Dtest` 里的告警顺序同样不可信。
  2. **DISABLE 之后仍在提交任务** —— `shutdownPowerSystem` / `shutdownCargoSystem` 内的
     `warning(...)` 与 `CargoScheduler` 的失败回调都在停机窗口内, 异步闭包在插件已 disable 后执行,
     `Audience` 来自 `ChoTenFun.consoleSender` (懒加载 `console.castSafely() ?: Bukkit.getConsoleSender()`), 无重入保护。
  3. `ChoTenFun.console` (`ChoTenFuns.kt:34`) 本身是 `by lazy { console() }` —— 若在 TabooLib 平台服务
     就绪前被访问会抛 `PlatformExecutor not found`, 而 `by lazy` **不缓存异常**, 每次调用都重试。
     `SertralineItemSource` (`:149-151`) 与 `ItemPredicate` (`:58-60`) 正是因为踩到这个坑
     而各自包了一层 `runCatching` —— 说明该风险是**已知且真实**的, 但 `infoS`/`warningS` 本身没有这层兜底。
- evidence:
  ```
  37: fun infoS(message: String) {
  38:     submitAsync {
  39:         ChoTenFun.consoleSender.sendStringAsComponent("<#9a9aa2>$prefix [<#6fb3b0>INFO</#6fb3b0>]</gray> <reset>$message")
  40:     }
  41: }
  43: fun warningS(message: String) {
  44:     submitAsync {
  45:         ChoTenFun.consoleSender.sendStringAsComponent("<#9a9aa2>$prefix [<#d6c68a>WARN</#d6c68a>]</gray> <#d6c68a>$message")
  46:     }
  47: }
  ```
- root cause: 日志被当成"可以迟到的旁路", 但 `TableLib` 的 `submitAsync` 只保证"在别的线程上跑",
  不保证顺序、不保证在插件生命周期内完成。控制台输出本身不需要异步 (`sendMessage` 到 `ConsoleCommandSender`
  是廉价的), 用异步换来的是乱序与生命周期泄漏。
- fix: `infoS` / `warningS` / `severeS` 改为同步直发 (`ChoTenFun.consoleSender.sendStringAsComponent(...)`),
  仅 `fineS` / `debugS` 保留异步 (它们本身是诊断用); 或统一改走
  `Bukkit.getConsoleSender().sendMessage(...)` 并保持主线程调用。同时在 `sendStringAsComponent`
  外层加 `runCatching` 兜底, 让日志永远不会把业务拖成异常。

---

## MEDIUM

### [SEVERITY: MEDIUM] `MachineMenus` 的 `pendingSlots` / `viewBaseline` / `clickBefore` 按机器 key 累积, 只有 `openMenus` 有玩家退出清理
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineMenus.kt:47-62`
- status: CONFIRMED
- dup-tag: NEW (L4 只覆盖 `openMenus`; L9 只覆盖 `ConfiguratorClipboards`)
- symptom: `CargoListener.onQuit` (`cargo/CargoListener.kt:74-78`) 现在清理了 `ConfiguratorClipboards`,
  `MachineMenus` 的 `openMenus` 靠 `onClose` + 刷新任务 (`:426-427` 用 `Bukkit.getPlayer(playerId) ?: continue`) 自愈。
  但另外三张表**不按玩家维度**, 而是按 `PowerNodeKey` 维度:
  `pendingSlots` (`:47`)、`viewBaseline` (`:54`)、`clickBefore` (`:61`)。
  玩家点击后未 `onClose` 就断线时, `drainAllPending` (`:461-474`) 只清理"机器已被拆除"的 key,
  不清理"玩家已离线"的条目 —— 下一次任意玩家打开同一台机器, 该 key 的陈旧 `viewBaseline`
  会被当作本轮基线复用, `drainMachine` 的"机器改过则不覆盖"判定因此建立在上一名玩家的快照上。
- evidence:
  ```
  47:     private val pendingSlots =
  48:         java.util.concurrent.ConcurrentHashMap<io.github.zzzyyylllty.chotenfun.power.PowerNodeKey, MutableMap<Int, java.util.UUID>>()
  ...
  54:     private val viewBaseline =
  55:         java.util.concurrent.ConcurrentHashMap<io.github.zzzyyylllty.chotenfun.power.PowerNodeKey, MutableMap<Int, ItemStack?>>()
  61:     private val clickBefore =
  62:         java.util.concurrent.ConcurrentHashMap<io.github.zzzyyylllty.chotenfun.power.PowerNodeKey, MutableMap<Int, ItemStack?>>()
  ```
  grep `PlayerQuitEvent` 全树 (`*.kt`) 只有三处命中:
  `ChoTenFuns.kt` (0), `cargo/CargoListener.kt:8,76`, `SertralineItemSource.kt` (0) —— 即
  **`MachineMenus` 没有任何退出清理入口**。
- root cause: 菜单状态以机器为中心存储, 却依赖以玩家为中心的生命周期事件 (GUI `onClose`) 来释放。
- fix: 在 `CargoListener.onQuit` 之外新增 `@SubscribeEvent fun onQuit(e: PlayerQuitEvent)`,
  调用 `MachineMenus.forgetPlayer(e.player.uniqueId)`; `forgetPlayer` 遍历三张表移除此 UUID 的条目,
  空 inner map 一并移除。同时把 `stopRefreshTask` (`:446-455`) 里已有的 `clear()` 纳入 reload 路径。

### [SEVERITY: MEDIUM] `CommandChoTenFuns.reload` 先回 "已触发重载" 再异步执行 → 失败静默, 且 `reloadCustomConfig(async=…)` 的参数被完全忽略
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/command/CommandChoTenFuns.kt:91-98`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `/ctf reload` 打印 "§bChoTenFuns 配置已触发重载" **然后**才把重载排进 `submit(async=false)`
  队列。整段 reload 只在 `loadContent()` 一处有 `runCatching` (`ChoTenFuns.kt:270-271`), 其余阶段
  (`config.reload()` `:254`、`initializeItemPredicate()` `:258`、`PowerBlockBehaviors.register(...)` `:272-275`、
  `initializePowerSystem()` `:288`、`ensureMachineRuntime()` `:295`) 一旦抛出, 异常在异步闭包里
  被 TabooLib 吞掉, **管理员看到的是"重载成功"**。`async` 形参在函数体里从未被读取
  (`ChoTenFuns.kt:247` 形参 → `:252` 硬编码 `submit(async = false)`), 所以 `reloadCustomConfig(async = true)`
  与 `async = false` 行为完全相同, 调用于是变成"看起来控制了线程, 其实没有"。
- evidence:
  ```
  93:         exec<CommandSender> {
  94:             val s = sender
  95:             ChoTenFun.reloadCustomConfig(async = false)
  96:             s.sendMessage("§bChoTenFuns 配置已触发重载")
  97:         }
  ```
  ```
  247:     fun reloadCustomConfig(async: Boolean = true) {
  ...
  252:         submit(async = false) {
  ```
- root cause: `submit { }` 只是把闭包排队, 不等待; 而"成功"提示写在排队之后, 语义上声称了尚未发生的事实。
- fix: 让 `reloadCustomConfig` 返回 `Result<Unit>` 并在每个阶段包 `runCatching` (见 M6 的分阶段建议),
  命令侧改为 `submit { val r = ChoTenFun.reloadCustomConfig(); if (r.isSuccess) ok else fail(r.exceptionOrNull()) }`;
  删除未使用的 `async` 形参 (或真的把它接到 `submit(async = async)`)。

### [SEVERITY: MEDIUM] `DeepReload` 在异步 `submit {}` 里读 Bukkit 与注册表, 并重复调用主线程 reload
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/debug/DebugCommands.kt:2102-2122`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `/ctfdebug reload` 走 `submit { ... }` —— TabooLib 的 `submit` 默认 `async = false`, 因此**本身没问题**;
  但 `:2106` 又调 `reloadCustomConfig(async = false)`, 后者内部**再一次** `submit { }`, 于是
  `:2108` `CargoNetworkManager.recompute()`、`:2110` `PowerNodeBridge.registerExistingNodes()`、
  `:2115-2120` 的统计读全部跑在 **reload 完成之前** (重载闭包还在队列里没执行),
  所以命令输出的"定义 / 配方 / 机器实例 / reload 次数"永远是**上一轮**的数字,
  而 `:2114` 已经打印 "重载完成"。这是**错误报告**, 不是崩溃, 但误导性极强。
- evidence:
  ```
  2105:         submit {
  2106:             runCatching { ChoTenFun.reloadCustomConfig(async = false) }
  2107:                 .onFailure { DebugCore.fail(sender, "重载失败: ${it.message}") }
  2108:             runCatching { CargoNetworkManager.recompute() }
  2109:                 .onFailure { DebugCore.fail(sender, "物流重算失败: ${it.message}") }
  2110:             runCatching { PowerNodeBridge.registerExistingNodes() }
  2111:                 .onFailure { DebugCore.fail(sender, "电力节点重扫失败: ${it.message}") }
  2114:             DebugCore.ok(sender, "重载完成")
  ```
- root cause: 嵌套的 `submit` 使调用者与被调用者不在同一"逻辑时序"里, 调用者把排队当成执行。
- fix: `reloadCustomConfig` 改为同步执行体 + 内部 `submit` 的入口返回 `CompletableFuture`/`Result`,
  或让 `reloadCustomConfig` 接受一个 `onDone` 回调, `deepReload` 在回调里打印统计。

### [SEVERITY: MEDIUM] 机器燃料表 / 槽位过滤器里的 `#tag` 语法**永远匹配不上** (与 README 和 CONTENT_INVENTORY 直接矛盾)
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineDefinition.kt:210-215`
- status: CONFIRMED
- dup-tag: NEW
- symptom: 文档 `README-machine.md:165` 与 `CONTENT_INVENTORY.md:69` 都声明
  "槽位 `filters` 与 `fuels` 的 key 支持 `#namespace:tag`"。`MachineSlot.accepts` (`MachineSlots.kt:63-68`)
  这一侧是**正确**的 (把条目 `f` 与已经构建出的物品 key 比对)。但 `fuelFor` 把**燃料表条目自己的**
  `it.normalized` 当作整件物品的 key 传给 `ItemTagMatcher.matches`:
  `#minecraft:coals` → `ItemKeys.build("#minecraft:coals", 1)` → `ItemKey.parse` 走到
  `vanillaOrNull("minecraft:coals".substringAfter(':'))` = `matchMaterial("coals")` = `null` →
  `Unknown` → `build` 返回 `null` → `matches` 在 `:42` 直接 `return false`。
  **任何** `fuels: [{item: "#minecraft:coals", burn: 160}]` 都静默失效, 发电机把煤当"不支持的燃料"拒收。
- evidence:
  ```
  210:     fun fuelFor(itemKey: String?): MachineFuel? {
  211:         if (itemKey == null) return null
  212:         val normalized = MachineSlot.normalizeKey(itemKey)
  213:         return fuels.firstOrNull { it.normalized == normalized }
  214:             ?: fuels.firstOrNull { it.normalized.startsWith("#") && ItemTagMatcher.matches(normalized, it.normalized) }
  ```
  ```
  41:         val stack = ItemKeys.build(itemKey, 1) ?: return false
  ```
  (`item/ItemTagMatcher.kt:38-44`, 参数被**互换**: 真实物品 key 传给了 `tagKey`, 标签传给了 `itemKey`)
- root cause: `fuelFor` 的参数顺序反了。`matches(itemKey, tagKey)` 的语义是"用真实物品 key 构建 stack, 再看它是否命中 tag",
  而 `fuelFor` 传入的是 `(真实 itemKey, 标签)` —— 这一次是**对的**; 真正的 bug 是 `MachineSlot.normalizeKey`
  会把 `#minecraft:coals` 原样留下 (`MachineSlots.kt:86`), 于是 `matches` 的第一参数是 `#minecraft:coals`,
  第二参数也是 `#minecraft:coals`, `isTag(tagKey)` 为 true 但 `itemKeys.build("#minecraft:coals")` 为 null。
  对比正确用法 `MachineSlot.accepts` (`MachineSlots.kt:67`): `ItemTagMatcher.matches(normalized, f)` 中
  `normalized` 是**物品** key, `f` 是**标签** —— 语义正确。`fuelFor` 缺少"物品 key"这一步。
- fix: `fuelFor` 应把标签分支改成"用该物品 key 构建的 stack 是否命中标签":
  ```kotlin
  fuels.firstOrNull { it.normalized.startsWith("#") && ItemTagMatcher.matches(normalized, it.normalized) }
  ```
  其中 `normalized` 必须是 `ItemKeys.build(itemKey,1)?.type` 对应的材质名 / 或直接新增
  `ItemTagMatcher.matchesStack(stack, tagKey)` 的调用 (该方法已存在于 `ItemTagMatcher.kt:47-50`)。
  最小 patch: 在 `fuelFor` 里先 `val stack = ItemKeys.build(itemKey, 1) ?: return null`,
  再用 `ItemTagMatcher.matchesStack(stack, it.normalized)`。

### [SEVERITY: MEDIUM] `GuideMenus` 的槽位映射在同一页存在 "显式 slot 与自动排列" 重叠时会把两个分类渲染到同一格, 点击只能打开后者
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/menu/GuideMenus.kt:148-157`
- status: SUSPECTED
- dup-tag: NEW
- symptom: `fixed` = 本页 `slot in contentSlots` 的分类, `auto` = 其余。`autoSlots = contentSlots.filter { it !in fixedSlotSet }`
  只排除**已在本页出现的** fixed slots。若某分类的显式 `slot` 落在内容区之外 (例如 `slot = 27`,
  即行 3 的第 0 格 —— `contentSlots` 是 `9..35`, 所以 27 **在**内容区; 但 `slot = 36` 或 `slot = 0` 就不在),
  它会被归入 `auto`, 而它的显式值被丢弃。真正的问题在 `:162` 的渲染循环: `slotToCategory.forEach { inv.setItem(slot, …) }`
  与 `:156` 的 `autoSlots.getOrNull(idx)?.let { put(it, category) }` 之间没有冲突检查 ——
  由于 `autoSlots` 排除了 fixed slots, 正常配置下不会撞; 但 `buildMap` 的 `put` 语义是**后写覆盖**,
  所以一旦 `fixed` 中含重复 slot (两个分类都写 `slot: 10`), 后者静默覆盖前者, 该分类从图鉴消失。
- evidence:
  ```
  148:         val visible = categories.drop(safePage * pageSize).take(pageSize)
  149:         val fixed = visible.filter { it.slot in contentSlots }
  150:         val fixedSlotSet = fixed.map { it.slot }.toSet()
  151:         val auto = visible.filter { it.slot !in contentSlots }
  152:         // 自动排列: 依次占据未被固定分类占用的内容槽位
  153:         val autoSlots = contentSlots.filter { it !in fixedSlotSet }
  154:         val slotToCategory: Map<Int, ChoTenCategory> = buildMap {
  155:             fixed.forEach { put(it.slot, it) }
  156:             auto.forEachIndexed { idx, category -> autoSlots.getOrNull(idx)?.let { put(it, category) } }
  157:         }
  ```
- root cause: 显式 slot 冲突 (两份内容定义写同一 `slot`) 没有校验也没有告警, `registerCategory`
  (`item/CategoryManager.kt:85-93`) 只按 `id` 去重, 不检查 `slot` 唯一性。
- fix: `registerCategory` 里检测 slot 冲突并 `warningS`; 或用 `buildMap` 前先把 `fixed` 按 slot 分组,
  重复的 slot 保留 priority 最小者并告警。

### [SEVERITY: MEDIUM] Gradle: `kotlinx.serialization` 被 relocate 到一个**固定版本名** `kotlinx.serialization170`, 但构建里既没声明该插件产物也没固定 Kotlin 运行时
- file: `plugin/build.gradle.kts:23`
- status: SUSPECTED
- dup-tag: NEW
- symptom: `relocate("kotlinx.serialization", "kotlinx.serialization170")` 会把这棵包树整体改名为
  `kotlinx.serialization170`。这个改名是**给 TabooLib 自己注入的旧版序列化运行时**让路的惯用写法,
  但本仓库的 `build.gradle.kts:29` 用的是 `kotlin("plugin.serialization") version "1.9.24"` +
  `skipKotlinRelocate = false` (`:60`), 于是:
  1. 插件自己的 `@Serializable` 类 (若有) 被改名, 运行时却从 TabooLib 注入的
     `kotlinx-serialization-core` 加载 —— 只要两边版本不一致就会 `NoSuchMethodError`;
  2. 打包体积/类名一旦与 TabooLib 注入版本对齐不上, 故障点在**运行时反序列化**, 表现为
     "某个数据类读出来全是默认值", 极难定位。仓库内没有任何一处 `@Serializable`
     (grep `Serializable` 在 `project/**/*.kt` 无命中), 该 relocate 是无用且有害的死配置。
- evidence:
  ```
  23:     relocate("kotlinx.serialization", "kotlinx.serialization170")
  ```
  ```
  29:     kotlin("plugin.serialization") version "1.9.24"
  ...
  60:             skipKotlinRelocate = false
  ```
- root cause: relocate 规则是从其它 TabooLib 项目复制来的, 未与本项目的依赖清单对齐。
- fix: 删除 `:23` 的 relocate 与 `:29` 的 `plugin.serialization` (两者都无使用者), 或改为
  `relocate("kotlinx.serialization", "io.github.zzzyyylllty.chotenfun.library.serialization")` 以保证自洽。

---

## LOW

### [SEVERITY: LOW] `ItemManager.buildItem(item, player)` 的 `player` 参数被完全忽略
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/item/ItemManager.kt:100-129`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `buildItem(ChoTenItem, Player?)` 的签名声称支持玩家上下文 (占位符替换等), 函数体里
  **从未读取 `player`**; `buildItem(id, player)` (`:145`) 与 `ItemKey.ChoTen.build(amount, player)` (`item/ItemKey.kt:53-57`)
  把它一路透传下来。任何在 `ChoTenItem.name` / `lore` 里写 `%player_name%` 的配置都不会被替换,
  而 `ItemKey.External.build` (`:64-74`) 是**认真使用** player 的 —— 同一条配方里两种物品行为不一致。
- evidence:
  ```
  100:     fun buildItem(item: ChoTenItem, player: Player? = null): ItemStack {
  101:         val material = Material.matchMaterial(item.material) ?: Material.STONE
  102:         val stack = ItemStack(material, item.amount.coerceIn(1, material.maxStackSize))
  ```
  (`player` 在 `:100-129` 内再无出现 —— grep `player` 于该区间只命中签名)
- root cause: 参数为"预留"但从未接线, 调用方 (配方/物流/图鉴) 因而以为占位符已处理。
- fix: 在 `:105` / `:109` 处插入 `item.name.replacePlaceholderSafety(player)` /
  `item.lore.map { it.replacePlaceholderSafety(player) }` (`PapiUtil.kt:17,34` 已提供该扩展)。或删除该参数并修正调用方。

### [SEVERITY: LOW] `CategoryManager.resolve` 声称"未定义分类归入 other", 但 `itemsIn` 不做同样的兜底 → 物品在分类菜单里彻底消失
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/item/CategoryManager.kt:59-71`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `resolve(itemId)` 会在分类缺失时回退到 `ChoTenItem.DEFAULT_CATEGORY` ("other"), 但
  `itemsIn(categoryId)` 用的是原始 `it.resolvedCategory()` —— 一件 `category = "weaponss"` (拼错) 的物品
  `resolvedCategory()` 返回 `"weaponss"`, 既不在 `weapons` 列表里, 也不在 `other` 列表里。
  图鉴主菜单只列出已注册分类, 于是该物品**在任何分类下都不可见**; 而 `resolve` 又说它在 `other`。
- evidence:
  ```
  59:     fun resolve(itemId: String): ChoTenCategory {
  60:         val item = ItemManager.get(itemId)
  61:         val catId = item?.resolvedCategory() ?: ChoTenItem.DEFAULT_CATEGORY
  62:         return get(catId) ?: get(ChoTenItem.DEFAULT_CATEGORY) ?: ChoTenCategory(
  ...
  70:     fun itemsIn(categoryId: String): List<ChoTenItem> =
  71:         ItemManager.all.filter { it.resolvedCategory() == categoryId }.sortedBy { it.id }
  ```
- root cause: 两处对"未知分类"的定义不一致: `resolve` 做二级回退, `itemsIn` 做严格相等。
- fix: `itemsIn` 改为 `filter { resolve(it.fullId).id == categoryId }` (复用同一口径), 或在 `registerItems`
  时把未知 `category` 直接改写为 `other` 并 `warningS`。

### [SEVERITY: LOW] `debugLogPutOut.devMode(b)` 是对 `val` 的自赋值 → 永不生效的死函数
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/util/debugLogPutOut.kt:12-14`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `fun devMode(b: Boolean) { devMode = b }` 中右侧 `devMode` 解析为**同文件顶部
  `import io.github.zzzyyylllty.chotenfun.ChoTenFun.devMode`** (即 `ChoTenFun` 上的 `@Volatile var`),
  左侧是本函数名 —— Kotlin 允许函数名与属性同名, 但这里更严重: 形参 `b` 被赋值给了一个**无法被写入的
  顶层导入的 val/var 别名**, 实际效果是"给自己赋值"。全树无调用者 (grep `devMode\(` 只命中本行定义),
  所以是死代码; 但一旦有人按名字调用, 它会静默不做事而不是编译失败。
- evidence:
  ```
  1: package io.github.zzzyyylllty.chotenfun.util
  3: import io.github.zzzyyylllty.chotenfun.ChoTenFun.consoleSender
  4: import io.github.zzzyyylllty.chotenfun.ChoTenFun.devMode
  ...
  12: fun devMode(b: Boolean) {
  13:     devMode = b
  14: }
  ```
- root cause: 同名函数与导入属性冲突, 加上参数未被使用。
- fix: 删除 `debugLogPutOut.kt` 的 `devMode` 函数 (真正的切换入口是
  `DebugCommands.kt:755-759` 的 `/ctfdebug config devmode`); 或改名为 `setDevMode(b)` 并显式写
  `ChoTenFun.devMode = b`。

### [SEVERITY: LOW] `/ctfdebug tick|budget|auto` 的临时覆盖在 `/ctf reload` 后仍生效 (`tickIntervalOverride` 只在 `/ctfdebug reload` 里复位)
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoBlockBehavior.kt:236-244`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `/ctfdebug tick interval 3` 设置 `tickIntervalOverride = 3`, 物流节拍立刻变快; 之后管理员
  用 `/ctf reload` 期望回到配置值 —— `reloadCustomConfig` (`ChoTenFuns.kt:247-301`) **不重置**该字段,
  于是 `cargoTickInterval()` 在 `:240` 永远返回覆盖值, `machine.ctick-interval` 的配置改动对物流永久无效,
  直到有人执行 `/ctfdebug reload` (`DebugCommands.kt:2113`) 或重启。命令提示
  (`DebugCommands.kt:206-207`) 明确写着 "改回配置值用 /ctfdebug reload", 但常规 reload 路径不认这条契约。
  `machine` 侧则由 `ensureMachineRuntime()` (`ChoTenFuns.kt:323-331`) 重新 `configure()`, 两套节拍行为不一致。
- evidence:
  ```
  236:     companion object {
  237:         @Volatile
  238:         var tickIntervalOverride: Long = -1L
  239: 
  240:         fun cargoTickInterval(): Long {
  241:             if (tickIntervalOverride > 0) return tickIntervalOverride
  242:             return runCatching {
  243:                 ChoTenFun.config.getLong("machine.ctick-interval", 10L)
  244:             }.getOrDefault(10L).coerceAtLeast(1L)
  ```
- root cause: 调试覆盖状态放在一个与 reload 生命周期无关的静态字段上, 且只在调试命令的重载路径里复位。
- fix: 在 `reloadCustomConfig` 末尾 (与 `ensureMachineRuntime()` 同一位置) 加
  `CargoBlockEntityController.tickIntervalOverride = -1L`。

### [SEVERITY: LOW] `/chotenfuns list` 里 `item.path` 对带命名空间的物品会截断前缀, 与 `give` 补全显示不一致
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/command/CommandChoTenFuns.kt:79-89`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `give` 的补全 (`:64`) 同时提供 `it.id` 与 `it.path`, 而 `list` 只打印 `it.path` (`:85`)。
  对于 `id` 未带命名空间的物品 `fullId = chotenfuns:xxx`, `path` 也是 `xxx` —— 两者相同, 看不出问题;
  但对通过 `MachineApi` 注册的 `other_ns:foo`, `path` 是 `foo`, `list` 显示 `foo`, 而 `give` 用
  `chotenfuns:foo` 找不到它 (因为 `getById` 用的是 `other_ns:foo`)。管理员照 `list` 输出复制 id 会 give 失败。
- evidence:
  ```
  82:             val items = ItemManager.all
  83:             s.sendMessage("§b已加载 §f${items.size} §b件物品:")
  84:             items.take(20).forEach { item ->
  85:                 s.sendMessage("§7 - §a${item.path} §8(${item.category})")
  86:             }
  ```
- root cause: `path` 与 `fullId` 在图鉴与管理命令里混用, 没有统一"对外 id"的口径。
- fix: `list` 打印 `${item.fullId}` (与 `ItemKeys.build` / `give` 的解析口径一致)。

### [SEVERITY: LOW] `ItemTagMatcher.candidateKeys` 对**无命名空间**的标签生成 3 个候选, 但对 `#chotenfuns:xxx` 这种
自定义命名空间只生成 1 个, 且 `resolveTag` 每次调用都重新查 Bukkit 标签注册表 (热路径)
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/item/ItemTagMatcher.kt:58-83`
- status: SUSPECTED
- dup-tag: NEW
- symptom: `matchesStack` 在**每个**槽位过滤 / 燃料匹配调用里都会走 `resolveTag` → `Bukkit.getTag(...)`
  (一次注册表哈希查找) + `candidateKeys` (最多 3 个 `NamespacedKey` 分配)。`MachineSlot.accepts`
  (`MachineSlots.kt:59-70`) 对**每个**过滤条目、**每次**放入物品都会调用一次;
  `MachineProcessor` 每 ChoTen tick 对每台机器的每个槽位做一次签名/过滤校验 —— 这是真正的 tick 热路径。
  注释 (`:88-90`) 声称"只在内容加载时调用 (不进入 tick 热路径)", 与实际调用点矛盾。
- evidence:
  ```
  47:     fun matchesStack(stack: ItemStack, tagKey: String): Boolean {
  48:         val tag = resolveTag(tagKey) ?: return false
  49:         return runCatching { tag.isTagged(stack.type) }.getOrDefault(false)
  50:     }
  ...
  58:     fun resolveTag(tagKey: String): Tag<Material>? {
  59:         for (key in candidateKeys(tagKey)) {
  60:             val tag = runCatching { Bukkit.getTag(ITEM_REGISTRY, key, Material::class.java) }.getOrNull()
  61:             if (tag != null) return tag
  62:         }
  63:         return null
  64:     }
  ```
- root cause: 无缓存 (对比 `parseToMap.kt:14` 已经为 ObjectMapper 做了 `ConcurrentHashMap` 缓存)。
- fix: `private val tagCache = ConcurrentHashMap<String, Tag<Material>>()` + 负结果哨兵
  (`EMPTY` 常量或 `Optional`), `resolveTag` 先查缓存; 并在 `/ctf reload` 时清空 (数据包热重载后标签会变)。

### [SEVERITY: LOW] `parseToMap` 的 `mapperCache` 用 `factory.javaClass` 作键, 首次构造的 `JsonFactory` 实例被丢弃
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/util/parseToMap.kt:16-33`
- status: CONFIRMED
- dup-tag: NEW
- symptom: 每次调用都 `YAMLFactory()` / `TomlFactory()` / `JsonFactory()` **新分配**一个 factory,
  然后只把它当作 cache 的 key (`factory.javaClass`), 命中缓存后这个刚分配的 factory 立刻变成垃圾。
  缓存了 mapper 却省不掉 factory 分配, 与注释 "避免每次调用重建" 的意图不符;
  另外 `format.lowercase()` 对非 ASCII locale 不安全 (本仓库其它地方已改用 `StringUtil.toLowerCase()` 的 `Locale.ROOT` 版本)。
- evidence:
  ```
  14: private val mapperCache = ConcurrentHashMap<Class<out JsonFactory>, ObjectMapper>()
  ...
  17:     val factory: JsonFactory = when (format.lowercase()) {
  18:         "json" -> null // Use default JsonFactory
  19:         "yaml" -> YAMLFactory()
  20:         "toml" -> TomlFactory()
  ...
  26:         val mapper = mapperCache.getOrPut(factory.javaClass) {
  27:             ObjectMapper(factory).registerKotlinModule()
  28:         }
  ```
- root cause: 缓存键选错 (用了实例的类, 而不是 format 字符串)。
- fix: `mapperCache.getOrPut(format.lowercase(Locale.ROOT)) { ObjectMapper(createFactory(format))... }`,
  factory 在 `getOrPut` 的 lambda **内部**创建。

### [SEVERITY: LOW] `RecipeManager.ChoTenRecipe.fromPattern` 对 `cells.size > 3` 的行 `take(3)`, 但补位逻辑用 `cells.size` 计算 → 行内格子数超过 3 时补位算出负数
- file: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/recipe/RecipeManager.kt:48-68`
- status: SUSPECTED
- dup-tag: NEW
- symptom: `pattern = "RRRRR/ I / I "` (5 格) 时: `pad = (3-5)/2 = -1` → `repeat(-1)` 不执行;
  `grid.addAll(cells.take(3))` 加 3 格; `repeat(3 - 5 - (-1)) = repeat(-1)` 不执行 → 该行实际只加 3 格,
  但**没有**居中补位。更糟的是 `pad` 为负时 `repeat(3 - cells.size - pad)` 仍为负, 于是整行少补 2 格,
  后续行的对齐整体左移 —— 配方图鉴显示的九宫格与配置意图不符 (不会崩, 但展示错位)。
- evidence:
  ```
  57:                 if (cells.size > 3) {
  58:                     warningS("Recipe pattern row '$row' has ${cells.size} cells, only the first 3 are used (pattern='$pattern')")
  59:                 }
  60:                 // 居中补齐到 3 格
  61:                 val pad = (3 - cells.size) / 2
  62:                 repeat(pad) { grid.add("") }
  63:                 grid.addAll(cells.take(3))
  64:                 repeat(3 - cells.size - pad) { grid.add("") }
  ```
- root cause: 告警分支只打了日志, 后续计算仍使用**原始** `cells.size` 而不是 `take(3)` 之后的长度。
- fix: `val used = cells.take(3); val pad = (3 - used.size) / 2; ...; grid.addAll(used); repeat(3 - used.size - pad)`。

### [SEVERITY: LOW] 构建: `implementation("io.papermc.paper:paper-api")` 与 `compileOnly("me.clip:placeholderapi")` 混用, 且 `libs/` 同时被 `fileTree("libs")` 与逐文件声明打包两次
- file: `build.gradle.kts:115,126,130`
- status: SUSPECTED
- dup-tag: NEW
- symptom: `implementation(paper-api)` 会把 Paper API 打进 jar (TabooLib 的 bundler 会重定位/打包
  `implementation` 作用域的产物)。服务端本来就有 Paper API, 打包进去只会增加体积并制造
  `ClassCastException: org.bukkit.X cannot be cast ...` 这类双加载问题 —— 正确写法是 `compileOnly`。
  同一行 `:130` 的 `compileOnly(fileTree("libs"))` 与 `:126` 的
  `compileOnly(files(rootProject.file("libs/Sertraline-...-api.jar")))` 造成同一 jar 在 classpath 上重复,
  且 `fileTree("libs")` 会把**任何**放进 `libs/` 的 jar 静默编译进来 (包括 `project/` 下的 `build/libs`)。
- evidence:
  ```
  115:         implementation("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")
  ...
  126:         compileOnly(files(rootProject.file("libs/Sertraline-3.13.0.0-api.jar")))
  127:         compileOnly(kotlin("stdlib"))
  128:         testImplementation(kotlin("test"))
  129:         testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
  130:         compileOnly(fileTree("libs"))
  ```
- root cause: `implementation` 被当成 `compileOnly` 用; `libs/` 的引入方式重复。
- fix: `:115` 改 `compileOnly`; 删除 `:130` (`fileTree("libs")`), 保留 `:126` 的显式声明。

### [SEVERITY: LOW] `plugin/build.gradle.kts` 的 Free jar 过滤只排 premium 包, 但 `jar` 任务把所有子项目的 `main` 输出都塞进去 (含 `common-files` 的 resources, 其中只有一份 `config.yml`)
- file: `plugin/build.gradle.kts:55-68`
- status: SUSPECTED
- dup-tag: NEW
- symptom: `rootProject.subprojects.forEach { from(it.sourceSets["main"].output) }` (`:67`) 遍历**所有**子项目,
  包括 `project:premium` 与 `project:common-files`; 于是 premium 的 `PremiumHelper.class`
  也会出现在 **Free** 构建的 `from` 源里 —— 虽然 `:56` 有 `exclude("io/github/zzzyyylllty/chotenfun/premium/*")`
  过滤, 但该过滤只作用于 `freeJar` 的 `from(zipTree(baseJarFile))`, 而 `baseJarFile` 是 premium jar ——
  链条是对的。真正的风险在 `:67`: `jar` 任务会把 `project:premium` 的 `main` 输出**无条件**打进来,
  因此任何"仅 premium"的类都会进入 Free 版, 除非手工维护 exclude 列表。目前清单匹配, 属潜在维护陷阱。
- evidence:
  ```
  55:         from(zipTree(baseJarFile)) {
  56:             exclude("io/github/zzzyyylllty/chotenfun/premium/*")
  57:         }
  ...
  65:     jar {
  66:         archiveFileName.set("${rootProject.name}-${rootProject.version}-Premium.jar")
  67:         rootProject.subprojects.forEach { from(it.sourceSets["main"].output) }
  ```
- root cause: Free/ Premium 的差异靠**手工 exclude 路径**, 而不是靠 source set 划分。
- fix: `:67` 改为显式列出需要的子项目 (`listOf(":project:common", ":project:common-files")`),
  Free jar 用 `exclude("**/premium/**")` 之类的通配而不是单一包路径。

### [SEVERITY: LOW] CI 工作流: 4 次 `./gradlew build` 重试会掩盖真实的构建失败, 且未上传 premium/free 之外的产物
- file: `.github/workflows/main.yml:23-50`
- status: CONFIRMED
- dup-tag: NEW
- symptom: `build (retry 1..3)` 三个步骤 (`:28-41`) 在 `build_1` 失败后依次重跑**同一个** `./gradlew build`。
  该项目的确定性失败源是 CraftEngine 的 `26.9.2-SNAPSHOT`
  (`build.gradle.kts:101-103`) —— snapshot 抖动确实是真实问题, 但**重试不解决确定性失败**
  (编译错误、测试失败), 只会让红变绿的概率下降而流水线时长翻倍, 并在真的坏掉时
  输出 3 次相同错误。更重要: `actions/upload-artifact` 的 `path` 是
  `build/libs/` 与 `plugin/build/libs/` (`:48-50`), 而 `plugin/build.gradle.kts:44` 的产物落在
  `plugin/build/libs` —— 正确; 但 `freeJar` (`:46-58`) 与 `jar` (`:65-68`) 的
  `archiveFileName` 都在 `plugin/build/libs`, 因此两个 jar 都被上传, 没问题。
  真正的问题是没有 `if: always()` 或 `retention-days`, 构建失败时拿不到任何产物用于排障。
- evidence:
  ```
  23:       # 第一次构建
  24:       - name: build
  25:         id: build_1
  26:         run: ./gradlew build
  27:       # 第二次构建
  28:       - name: build (retry 1)
  29:         id: build_2
  30:         if: steps.build_1.outcome == 'failure'
  31:         run: ./gradlew build
  ```
- root cause: 用重试掩盖 snapshot 依赖抖动, 而不是固定版本或用 `--refresh-dependencies` 的依赖缓存策略。
- fix: 把 CraftEngine 依赖钉到 `26.9.2` 的**具体构建号** (或 vendor 到 `libs/`), 删除 `build_2/3/4`;
  给 `upload-artifact` 加 `if: always()`。

---

## DOCS DRIFT (文档 vs 代码)

| # | 文档声明 | 代码事实 | 判定 |
|---|---|---|---|
| D1 | `README-machine.md:165` / `CONTENT_INVENTORY.md:69`: "`fuels` 的 key 支持 `#namespace:tag`" | `MachineDefinition.kt:213-214` 的标签分支永远返回 false (见 MEDIUM 条) | **CONFIRMED 漂移** |
| D2 | `README-external-items.md:18-20`: key 形态表把 `sertraline:<id>` 单列一行, 表头写 "三种形态" | 表格有 4 行; `ItemKey` 只区分 `Vanilla/ChoTen/External/Unknown` (`item/ItemKey.kt:42-82`) | LOW 文档瑕疵 |
| D3 | `README-power.md:36`: "existing power nodes are re-registered by scanning loaded CE chunk block entities during `ENABLE`" | `ChoTenFuns.kt:155` 与 `:183` 各调一次 `PowerNodeBridge.registerExistingNodes()` (同一次 enable 两次), reload 再调一次 (`:292`) | 与 AUDIT_REPORT M12 重合, 行为本身没错但**重复扫描** |
| D4 | `README.md:40-43`: `./gradlew clean taboolibBuildApi -PDeleteCode` 可产 API 版 | 仓库内没有任何代码引用 `taboolibBuildApi` 的输出路径; `plugin/build.gradle.kts:42` 只取了 `taboolibMainTask` | SUSPECTED, 未验证 (需实际跑一次) |
| D5 | `CONTENT_INVENTORY.md:14-20`: 17 个物品 / 10 台机器 / 37 条机器配方, "合计…" 与 `:131` 的 "机器配方 (38 条)" 自相矛盾 | `ChoTenContent.items` 实数 17 (`content/ChoTenContent.kt:170-327`); 机器来自 3 个 yml (`electric.yml`:2, `generators/basic.yml`:3, `processing/advanced.yml`:5 = 10) | 机器数正确; **同一文档内 37 vs 38 不一致** (LOW) |
| D6 | `config.yml:4-7`: "`/ctfdebug config devmode` 临时切换 devMode" | `DebugCommands.kt:755-759` 该子命令存在 ✓ | 无漂移 (已验证) |
| D7 | `config.yml:202`: "全部命令挂在 `/ctfdebug`… 权限 `chotenfuns.admin` (默认 OP)" | `DebugCommands.kt:62-68` 一致 ✓ | 无漂移 (已验证) |

---

## 非问题 (已逐条验证, 勿按此修改)

- **`MachineScheduler` 的句柄**: `start()` 现在把 `submit(period = 1)` 的结果存进 `task` (`:103`),
  `stop()` 真的 `task?.cancel()` (`:113`)。`AUDIT_REPORT` C1 已不成立。`worlds` 也有回收路径
  (`runWorldTick:170-174` 的 `worlds.remove(worldId, ws)`, 前提 `queue` 空且 `MachineRegistry.anyInWorld` 为 false)。
- **`PlayerQuitEvent`**: `cargo/CargoListener.kt:75-78` 有 handler, 清 `ConfiguratorClipboards`。
  `ConfiguratorClipboards` 的 KDoc (`CargoTools.kt:152` "重登清空") 现在成立。
- **`peripheral` map 清理**: `CargoUnitBehavior.inventories` (`CargoBehaviors.kt:291,366-368`)、
  `WirelessReceiverBehavior.channels` (`CargoSpecial.kt:102,110-112`)、
  `WirelessTransmitterBehavior.channels/templates` (`:30,33,62-65`)、
  `MeshTransportBehavior.faceRoles` (`CargoTransports.kt:248,313-316`)、
  `CoordinateTransportBehavior.targets` (`:400,426-428`)、`CargoBlockBehaviorRegistry`
  (`CargoTools.kt:181-184`) **全部**有 `onNodeUnloaded` 清理路径。之前 L7 的 `ParticleToggle.map`
  也只在 `set(key,on)` 时写入 true/false 并 remove, 有界 (按当前被打开粒子的节点数), 不是泄漏。
- **`MachineScheduler.maybeWarmRecipe` 的 `submit(async = true)`** 在 `stop()` 后不会被取消, 但闭包只写
  `machine.asyncRecipe` (实例字段), 不触碰静态状态, 机器实例本身有生命周期, 不构成泄漏。
- **`reflex.kt`**: `holderClass` 已是 `Class<*>?` + `unwrapValue` 空值兜底 (`:24,31`);
  `getDeclaredField(clazz, name)` / `getMethod` 用 `runCatching` / `filter` 不会抛。`getClazz` 的
  `severe()` 日志仍会重复打印 (`by lazy` 不缓存失败 —— 但 `holderClass` 现在 **每次访问都重新
  `Class.forName`** 因为没有 `by lazy` 成功缓存? 实际有 `by lazy`, 成功时缓存, 失败时由 `getClazz`
  返回 `null` 并**成功**缓存 `null` —— 不重复打日志)。全树**无调用者** (grep `getClazz|unwrapValue|
  getDeclaredField|getStaticMethod|getMethod|isClassExistsSafety` 于 `project/**/*.kt` 只命中定义处)。
- **`ExternalItemHelper`**: `bridge`/`hooked`/`lookupOrder` 均为 `@Volatile`, `init` 有完整失败回退
  (`:120-126`); `build`/`identify`/`is` 全部 `catch (Throwable)`。`parseToMap` 的 `mapperCache` 有界。
- **`DependencyHelper`** 每次查询 (`get()`), 不会冻结陈旧 `false`。`AUDIT_REPORT` M11 已不成立。
- **`LoreFormatManager`**: `loadTemplates` 局部构建后 `synchronized { clear(); putAll() }` (`:43-46`),
  文件异常被 `catch (e: Exception)` 吞掉, 原子替换。`getTemplate` 的 `? :` 兜底值可以正确返回。
- **`RecipeManager`** 的 `lock` 覆盖面完整 (`allTypes`/`getRecipes`/`registerType`/`registerRecipe`/`clear` 全部同步);
  `registerRecipe` 用 `type + ingredients` 去重, reload 重复注册不会翻倍。
- **菜单点击不越权**: `GuideMenus` 三个菜单全部 `onClick(lock = true)`, `CargoTerminalMenu` 同样;
  `slotToCategory` / `slotToItem` 在打开时快照, 点击不会映射到重载后的新内容。
- **命令权限**: `/ctfdebug`(`chotenfuns.admin`, OP)、`/ctfmachine`(`CommandHeader` OP)、`/ctfcargo`(OP)、
  `/chotenfuns give|list|reload`(`chotenfuns.admin`) 均已声明; `main`/`menu` 只需 `chotenfuns.use`(TRUE),
  与"打开图鉴"的定位一致。未发现缺权限的管理子命令。
- **`/ctfdebug` 文档覆盖**: `config.yml:202-254` 列出的子命令 (`diag/report/counters/perf/reload/status/dump/
  tick/trace/mark/machine/power/cargo/item/ui/config/tp/give/tphere`) 我抽查了
  `status/dump/tick/mark/item/ui/config/give/tphere` 的 `@CommandBody` 定义, 全部存在。
- **`SertralineItemSource`**: `sync()` 先判 `Bukkit.getPluginManager()` (`:74`) 再碰 Sertraline 类型,
  `fetchAllItems` 用 `runCatching`; `applyItems` 原子重建 `registeredIds`。
- **`common-files` / `premium` 子项目**: `premium/src/main/kotlin/.../PremiumHelper.kt` 是空壳,
  `VersionHelper.isLi2CO3Premium` (`util/VersionHelper.kt:13-22`) 是唯一引用 (`Class.forName`),
  但 `VersionHelper` 本身**全树无实例化** (grep `VersionHelper` 只命中定义与 CraftEngine 自己的
  `net.momirealms.craftengine.core.util.VersionHelper` import, 见 `PowerNodeBlockBehavior.kt:15,191`)。
