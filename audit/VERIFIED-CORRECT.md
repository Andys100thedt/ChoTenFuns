# 已复核为“本来就对”的清单 (防止后续“修复”引入回归)

本文件汇总各审计代理与自己逐行复核后确认**正确**的实现。任何修复行动前先读这里。

## 电力

- `EuclideanPowerEdgePolicy` 负坐标/Long 溢出安全 (`PowerEdgePolicy.kt:12-17`)
- 空间分桶正确 (保守半径 + 精确复筛, `Math.floorDiv` 负坐标对称) (`PowerNetworkManager.kt:113-143,184-207`)
- revision/apply 协议: `register`/`unregister`/`clear` 均 `revision++`，`apply` 拒绝陈旧结果 (`PowerNetworkManager.kt:33-51,73-82`)
- `old === node` 时不 `revision++`（重复注册幂等）(`PowerNetworkManager.kt:35-40`)
- `PowerGridEnergyManager.draw`/`deposit` 全程持写锁做 read-modify-write，`stored` 不会为负，无重复扣取 (`PowerGridEnergy.kt:126-155`)
- `draw`/`deposit` 拒绝非 ACTIVE 网络 (`PowerGridEnergy.kt:130,148`)
- 连通分量 BFS 不会死循环 (`remaining.remove` 门控) (`PowerNetworkManager.kt:154-160`)
- `PowerNode.init` 与 Factory 对负值 `coerceAtLeast(0)`
- CE `Palette.hasAny` 四种实现都不会漏（无假阴性）
- CE `onLoad`/`onUnload` 成对；`PowerNodeBlockEntityController.onUnload`/`onRemove` 双路径注销且幂等
- `PowerBlockBehaviors.register` reload 幂等（CE 重复 key 抛异常 → 回退复用）
- `PowerTopologyService.start/stop` 存句柄并 `cancel()`，且只在 `PowerNodeBridge.manager === manager` 时置 null
- `resources/machines/electric.yml` / `generators/basic.yml` 数值符号与内部一致性

## 物流

- `CargoTransfer.move` 物品守恒: `accepted = to.insert(key, payable)`（accepted 约定）→ `shortfall = gAmount - accepted` → `refund`；C2 的“部分电费销毁物品”**已修复**
- 所有 cargo `insert` 调用点用的是 accepted 约定（`remaining -= x.insert(...)`）；唯一的 remaining 约定边界是 `machine.access.insert`（`MachineProcessor.kt:511` 用赋值），两者不冲突
- `CargoUnitStorage.refundInsert` 分层单元回退到输出分区，不会丢
- `CargoUnitStorage` / `VanillaContainerStorage` 的 merge 守卫 (`cur.itemMeta != null && !cur.isSimilar(sample)`) 正确
- `CargoUnitStorage.save/load` 字节往返 + `coerceIn(1, maxStackSize)` 兜底
- `CargoScheduler` 存句柄并 cancel（与 `MachineScheduler` 对照）
- `CargoBlockBehaviors.register` 幂等，且只在 LOAD 阶段注册
- `MachineAutoOutputBridge.install()` 幂等，只捕获 object 单例
- `CargoExistingNodeScan.registerNode` 用真实 `behavior.nodeType`（AUDIT_REPORT **C4 已修复**）
- `CargoListener` 记录仪写入门控 `Flag.OPEN_CONTAINER` 且 fail-closed
- `CargoListener.onQuit` **已清理** `ConfiguratorClipboards`（AUDIT_REPORT **L3 已修复**；L9 的“全树无 PlayerQuitEvent”结论**已过时**）
- `AutoCrafterBehavior` 先查池量再抽电（意图正确）
- `CargoBlockBehavior.dispatchLoad` 先于 `notifyNodeLoaded` 是**正确**顺序：`loadExtra` 先填充 `channels[key]`，`onNodeLoaded` 的 `computeIfAbsent` 随后沿用持久化 UUID
- `CargoTerminalMenu` 取出路径有上限且每条都入包/退回/掉落，无吞弃

## 机器

- `MachineScheduler` 已存 `PlatformTask` 句柄并在 `stop()` 里 `cancel()`（AUDIT_REPORT **C1 已修复**，`MachineScheduler.kt:59,103,113`）
- `MachineProcessor.deliver` 的 auto-output 分支 (`leftover?.amount ?: 0`) 是正确的 dupe 修复（AUDIT_REPORT 误报 2）
- `MachineProcessor` 无条件夹紧 `storedEnergy` 到 `energyCapacity`
- `idlePhase` 在 `drawBudget == 0` 时返回 `NO_POWER` 而非把缓存扣成负（AUDIT_REPORT 已记录修复）
- `MachineBlockBehavior.affectNeighborsAfterRemoval` 的 `forget → dropAll → unregister` 顺序正确
- `MachineMenus.onClose` 的 `drainMachine → openMenus.remove` 顺序正确

## 待复核后补充

（机器/生命周期/API 三份扫描完成后追加）
