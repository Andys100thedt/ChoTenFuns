# 第二阶段: 复核裁决表 (verification verdicts)

> 每个条目: 一审结论 → 复核裁决 → 采取的行动。
> 复核者为两个独立代理 + 主代理逐行回读。**误报一律不修**。

## 一、我方裁决 (推翻一审)

| # | 一审结论 | 复核裁决 | 依据 |
|---|---|---|---|
| V1 | (verify-cargo) `CargoBlockBehavior.kt:71-72` 每方块只建一个控制器 → 首次区块卸载后永久失效 (CRITICAL) | **WRONG** | 区块重载时 `CEChunk.load()` → `readChunkAt` (`BukkitWorldManager.java:650`) 会 `DefaultChunkSerializer.deserialize` **新建 CEChunk 与 BlockEntity**, 新 BlockEntity 的控制器是新对象; 旧 CEChunk 已 `removeLoadedChunk` (`CEWorld.java:134-136`)。不存在"复用失效控制器"。 |
| V2 | (scan-power #1) `power.hub-base-capacity` 是 no-op / 容量恒 0 (CRITICAL) | **WRONG(机制)**, 仅字段命名误导 | `PowerNetworkManager.calculate():170-175` 已把 `hubBaseCapacity` 加进 `capacity`, `:179` 存进 `capacitorCapacity`; 加一次, 不重复、不遗漏。 |
| V3 | (scan-power #2) `tick()` 补偿与发电同一 tick 双计 | **WRONG** | `PowerGridEnergy.kt:112` 是 `:104` `if` 的 `else` 臂, 互斥。 |
| V4 | (scan-power #4) `scheduleRecompute` 单飞竞争丢脏集合 | **WRONG** | `snapshotIfDirty()` 在守卫**之后**才调用; 且 `register()` 会重新置脏。 |
| V5 | (scan-cargo) mesh faceRoles 被 onUnload 清空后才 loadExtra | **WRONG(顺序)** | CE 先 `writeChunkAt` 再 `onUnload` (`BukkitWorldManager.java:529-532` → `:586-587`)。 |
| V6 | (scan-cargo #20) 配置器粘贴写入 `clip.variant` | **WRONG** | `CargoTools.kt:106` 传的是 `node.variant`(目标自身), 与注释一致。 |
| V7 | (scan-cargo #21) 终端 `open` map 泄漏 (HIGH) | **降级 LOW** | 每 UUID 至多一条, 下次打开即覆盖。 |
| V8 | (scan-cargo #16) `unregister` 不删 `networkByNode` 的后果 | **机制成立, 后果 WRONG** | 消费者都走 `CargoNetwork.storages()` 活表; 仅 `network(key)` 陈旧。 |
| V9 | (scan-machine #1) 燃料产物被 `mergePending` 丢弃 (HIGH) | **确实可达** | 发电机点火分支早于落槽 (`MachineProcessor.kt:136-154`), `pendingOutput` 非空时仍会点火。 |
| V10 | (scan-cargo #12) 自动输出桥"销毁 meta/容器物品" | **WRONG(机制)** | `PendingItem` 只有 key+amount, 源头就没有 meta 可丢。真问题在别处, 见 FIX-1。 |

## 二、采纳的确认项 (进入修复)

| ID | 缺陷 | 严重度 | 位置 |
|---|---|---|---|
| FIX-1 | `CargoTransfer.move` 先付全部电费再决定能搬几件 → 电网被抽干、物品退回、能量凭空消失 | HIGH | `CargoBlockBehavior.kt:320-355` |
| FIX-2 | `CargoTransfer.move` 的 `shortfall = gAmount - accepted` 把"没付电费的部分"重复退回 → 刷物品 | **CRITICAL** | 同上 `:345` |
| FIX-3 | `CargoInjectorStorage.insert` 缺 merge 守卫 → 裸物品并入带 meta 的堆 | MEDIUM(被 FIX-3b 拦住) | `CargoBehaviors.kt:433` |
| FIX-3b | `CargoInjectorStorage` 未覆写 `transportable` → 对外宣称可搬运任意 key | MEDIUM | `CargoBehaviors.kt` |
| FIX-4 | `MachineAutoOutputBridge` 把不可重建的 key 交给真实容器 | MEDIUM | `MachineAutoOutputBridge.kt:34` |
| FIX-5 | `#tag` 燃料永不命中 (文档承诺可用) | MEDIUM | `MachineDefinition.kt:210-215` |
| FIX-6 | `ItemManager.itemsByPath` 删除物品后不收缩 | MEDIUM | `ItemManager.kt:61-95` |
| FIX-7 | `MachineTypeRegistry.rebuildIndex` 无调用者 → `/ctfmachine types` 恒 0 | LOW/MEDIUM | `MachineType.kt:349` |
| FIX-8 | `MachineMenus:585` `percent(ratio*100)` 重复乘 100 | HIGH(展示) | `MachineMenus.kt:585` |
| FIX-9 | 物流/机器改库存后不标脏区块 → 跨会话丢状态 | HIGH | 需在写入点调 `blockEntityChanged` |
| FIX-10 | `onRemove` 转发 `onUnload` → CE 双回调 | MEDIUM | `MachineBlockBehavior.kt:278-280`, `PowerNodeBlockBehavior.kt:351-354` |
| FIX-11 | `saveCustomData` 不关闭 viewer (CE 参考实现首行就 close) | MEDIUM | `MachineBlockBehavior.kt:302` |
| FIX-12 | 各 `*S` 日志走 `submitAsync` → 乱序/关服后仍投递 | MEDIUM | `langLog.kt:25-53` |
| FIX-13 | `MachineMenus` 三张 per-machine 表无退出清理 | MEDIUM | `MachineMenus.kt:47-62` |
| FIX-14 | `PowerTopologyService` 作为载体的物流重算 (分层问题, 不修) | — | 记录 |

## 三、明确不修 (记录在案)

- `reflex.kt` 全树无调用者 (死代码) — 删除有风险 (可能是对外 API), 仅记录。
- `PowerTopologyService` 里驱动 `CargoNetworkManager.recompute()` — 分层不美, 但行为正确。
- 组件口径: `PowerGridEnergy.kt` 的 `identity` 抖动 — 复核判定 LOW, 且改动面大, 仅记录。

---

## 四、最终结果

本计划中的 FIX-1 ~ FIX-14 已全部落地 (FIX-14 经复核为设计记录, 不改代码)。
逐条说明、判定为误报而未修的条目、以及实现细节见 **[FIX-REPORT.md](FIX-REPORT.md)**。

验收: `gradlew.bat --offline build` → BUILD SUCCESSFUL; 171 tests, 0 failures, 0 errors。
