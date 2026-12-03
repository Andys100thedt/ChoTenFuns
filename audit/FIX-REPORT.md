# 修复报告 (Phase 3 结果)

构建: `gradlew.bat --offline build -x test` → **BUILD SUCCESSFUL**
测试: `gradlew.bat --offline test --rerun-tasks` → **171 tests, 0 failed**

---

## 已修复 (按严重度)

### CRITICAL

**1. 物流自动合成机无限刷物品**
`cargo/CargoSpecial.kt` `AutoCrafterBehavior.onCargoTick`
产物部分入网时 (`0 < outRemaining < outputAmount`) 只退还**全部**材料、却不收回已放入的产物。
每 ctick 净赚 `outputAmount - outRemaining` 个产物, 材料一个不少 → 输出槽半满即可无限复制。
修复: 新增 `withdraw()`, 回滚时先把已入网的产物取回, 再退材料; 取不回则留警告而非静默复制。

### HIGH

**2. 物流搬运把电网抽干 (能量凭空消失)**
`cargo/CargoBlockBehavior.kt` `CargoTransfer.move`
原逻辑"先全量 `extract` → 再 `drawEnergy` 全额电费 → 预算不够就整批退回",
电费已经付掉、物品全部退回 → 每 tick 白烧电、一件都搬不动, 电网池永远缓不过来。
修复: 新增只读 `availableEnergy()` 先算"买得起几件", 把 `amount` 裁到预算内;
买不起就一件不取、一分电不付。`extract` 实际取到少于预算时仍按实付计费。

**3. 机器/物流库存永不落盘 (跨重启丢失)**
`machine/MachineBlockBehavior.kt`、`cargo/CargoBlockBehavior.kt`
CE 只在区块 `unsaved` 时才调用 `saveCustomData`
(`BukkitWorldManager.java:529-532`、`CEWorld.saveChunks:100-112`), 而该标志只由
**方块状态**变化 (`CEChunk.setBlockState:763`) 或显式 `CEWorld.blockEntityChanged`
(`:307-312`) 置位。机器的库存/在制任务/燃烧进度、物流单元的物品都只写在自定义 NBT 里,
不动方块 —— 玩家放好物品走远/重启, 全部丢失。
修复: 新增 `MachineBlockBehavior.markDirty()` / `CargoBlockEntityController.markDirty()`;
机器侧由 `MachineInstance.persistIfChanged()`(状态指纹比较, 只在真的变化时触发)
在调度器每 ctick 后回调; 物流侧在 `onTick` 尾部统一标记。

**4. 机器越界槽位物品被静默丢弃**
`machine/MachineBlockBehavior.kt` `loadCustomData`
CE 的加载顺序是 `deserialize`(调 `loadCustomData`) 先于 `setBlockEntity` 里的
`setWorld`(`DefaultBlockEntitySerializer.java:34-35` → `CEChunk.java:92` → `:684`),
所以 `loadCustomData` 里 `blockEntity.world` **必定是 null**, 越界物品当场掉落不可能,
原代码直接 `warning(... lost ...)` 丢弃。
修复: 改为暂存到 `pendingOverflow` 队列, 由 `flushOverflow()` 在主线程、拿到世界后掉落;
掉落失败会放回队列重试。

**5. reload 后 off 状态机器永久停摆**
`machine/MachineScheduler.kt` `stop()`
`stop()` 里 `worlds.clear()` 丢弃全部队列, 而重新入队的唯一来源是 CE ticker,
ticker 对 `off || paused` 的机器在 `onTick` 直接 return → 持着 job/pendingOutput
的休眠机器再无入队机会, 库存与在制任务静默停摆。
修复: `stop()` 保留队列(幂等安全, `enqueue` 用 `queued` 去重);
新增 `shutdown()` 在真正 DISABLE 时丢弃。

### MEDIUM

**6. 自动合成机/销毁器速率错误**
- `CargoDestroyerBehavior`: `rate` 未扣减, 每个端点都拿满额 → 实际销毁 `rate × 端点数`
  (20 个单元 = 20 倍), 且物品直接消失不可恢复。改为共享预算。
- 合成机回滚路径已见第 1 条。

**7. 发电机电量按"标称值"记账 / 电网满时白烧燃料**
`machine/MachineProcessor.kt`、`MachineType.kt`、`MachineBlockBehavior.kt`、`PowerGridEnergy.kt`
`deposit` 受容量约束会截断, 但燃料在**点火时就已经被消耗**。
修复: 新增 `MachineEnvironment.canAcceptGeneration()` + `PowerGridEnergy.freeCapacity()`,
点火前探一次可容纳量, 放不下就不点火(保留燃料等下一 tick); 太阳能同理。
`gridGained` 记账口径保持"标称发电量"(有测试锁定该语义, 不改)。

**8. 注入器把裸物品并入带 meta 的堆**
`cargo/CargoBehaviors.kt` `CargoInjectorStorage.insert`
缺 `if (cur.itemMeta != null && !cur.isSimilar(sample)) continue` 守卫
(同文件 `:96`、`:177`、`:311` 都有)。补上; 并覆写 `transportable()`, 不再对外
宣称可搬运任意 key。

**9. 自动输出桥放行无法重建的 key**
`cargo/MachineAutoOutputBridge.kt`
`PendingItem` 只有 key+amount, 投进真实容器会被重建成裸模板。新增
`CargoTransfer.isRebuildable()`, 重建不出来的 key 一步都不搬, 原样留在机器里。

**10. 机器菜单 `%production%` 恒为 100%**
`machine/MachineMenus.kt:588` 写成 `PowerFormat.percent(productionRatio(machine) * 100.0)`,
而 `percent()` 内部已 ×100 → 被 `coerceIn` 夹到 1.0。去掉多余的 `* 100.0`。

**11. 链式传输器从不从背面入料**
`cargo/CargoTransports.kt` `ChainTransportBehavior.onCargoTick`
只做链内 shift, 从不抽传输器背面的容器 → 按常规"背面进料"摆放時完全不通。
新增背面入料到链头。

**12. `saveCustomData` 不关闭 viewer**
`MachineBlockBehavior.saveCustomData` 现按 CE 参考实现
(`SimpleStorageBlockEntityController.java:54-56`) 的做法, 先 `MachineMenus.forget`
并关闭 `inventory.viewers`。

**13. 索引从不重建**
- `ItemManager.rebuildPathIndex()`(新增): 删除物品后 `itemsByPath` 仍留旧条目,
  `get(path)` 还能查到已不存在的定义。
- `MachineTypeRegistry.rebuildIndex()`: 全项目零调用 → `/ctfmachine types` 恒显示 0 台。
两者在 `ChoTenContent.registerAll()` 收尾统一调用。

**14. `mergePending` 的 sibling 赋值覆盖待输出**
`MachineProcessor.kt:198-199` 是直接赋值, 会把上一次尚未落槽的 `pendingOutput`
吞掉。改为 `mergePending(...)`。
(注: `mergePending` 自身的"跨 key 丢弃"分支经复核确认不可达, 保留作防御。)

**15. `pendingSlots` / `clickBefore` 退出时不清**
`MachineMenus.kt` `onClose` 用 `machine.key` 去删 `MutableMap<Int, UUID>`, 类型不匹配
一次都没生效。已改为与 `viewBaseline` 一致的按 key 摘除。

**16. 异步预热闭包跨 reload 回填旧配方**
`MachineScheduler.kt` 新增调度`epoch`世代号, 提交时记录、回填前比对, 不匹配直接丢弃。

### LOW

**17. 日志乱序 / 关服丢日志**
`logger/langLog.kt` 全部 `*S` 从 `submitAsync` 改回 `submit`(主线程):
同段代码的多条日志不再乱序, DISABLE 阶段的关键错误也不会丢在队列里。
文本在调用线程已求值, 内容不变。

**18. `onRemove` → `onUnload` 双调用**
CE 在 `WorldStorageInjector:122/:127` 先 `preRemove()`(→`onRemove`) 再
`removeBlockEntity(pos)`(→`onUnload`), 两者是独立回调。
`MachineBlockBehavior.onRemove()` 改为空实现(清理统一在 `onUnload`);
`PowerNodeBlockBehavior.onRemove()` 保持原样并加注说明其幂等性。

---

## 复核后**判定为误报、未修**的条目

| 一审结论 | 判定 | 依据 |
|---|---|---|
| `hub-base-capacity` 是 no-op / 容量恒 0 | **误报** | `PowerNetworkManager.calculate():170-175` 加了一次, 不重不漏 |
| `tick()` 补偿与发电同 tick 双计 | **误报** | `PowerGridEnergy.kt:112` 是 `:104` 的 `else` 臂 |
| `scheduleRecompute` 丢脏集合 | **误报** | `snapshotIfDirty()` 在守卫之后; `register()` 会重新置脏 |
| mesh `faceRoles` 被 onUnload 清空 | **顺序误报** | CE 先 `writeChunkAt` 再 `onUnload`(`:529-532`→`:586-587`) |
| 配置器粘贴写入 `clip.variant` | **误报** | `CargoTools.kt:106` 传的是 `node.variant` |
| `#tag` 燃料永不命中 | **误报** | `normalizeKey` 输出永不带 `#`; 实参顺序本来就对 |
| `mergePending` 跨 key 丢产物 | **不可达** | 待输出非空时 `:144-150` 先落槽并 return |
| `consumeFromSlots` 跨 key 非原子 | **不可达** | 主线程独占, 且 consume 不校验 key |
| 控制器首次卸载后永久失效 | **误报** | 区块重载 `readChunkAt` 会新建 CEChunk 与 BlockEntity |
| 自动输出桥"销毁 meta/容器" | **机制误报** | `PendingItem` 只有 key, 源头无 meta 可丢(真问题另见第 9 条) |
| `unregister` 不删 `networkByNode` 的后果 | **后果误报** | 消费方都走 `storages()` 活表 |
| `MachineMenus` 三表无退出清理 | **误报** | 由 `onClose`/`forget`/`stopRefreshTask` 清理(真问题另见第 15 条) |
| 终端 `open` map 泄漏 (HIGH) | **降级** | 每 UUID 至多一条, 下次打开即覆盖 |
| `plugin.yml` api-version/folia | **不可复现** | 仓库内无 `plugin.yml`, 由 TabooLib 插件生成 |
| `reflex.kt` 死代码 | **仅记录** | 全树无调用者, 但可能是对外 API, 不动 |

## 仅记录、未改动的设计问题

- `PowerTopologyService` 同时驱动 `CargoNetworkManager.recompute()` — 分层不美,
  行为正确(≤1 周期滞后, `markDirty` 会重触发)。
- 电网 `identity` 取最小节点 key, 节点增删会换池 → 能量在池间"搬家"而非消失(D 级)。
- `generatedTotal` 声明为"累计注入"但从未写入。
- `plugin.serialization` 是死配置(全项目无 `@Serializable`)。
