# 主代理独立复核 (lead verification) — 关键框架语义

只记录**我自己读源码得出**的结论, 供第二阶段与最终修复对齐。

## CE 方块实体保存/失效时序 (决定性, 推翻两份报告的部分结论)

链路 (全部为 CraftEngine `E:\craft-engine` 源码):

1. 区块卸载: `BukkitWorldManager.handleChunkUnload`
   (`bukkit/.../world/BukkitWorldManager.java:525-588`)
   ```
   529:  if (ceChunk.isUnsaved()) {
   531:      world.worldDataStorage().writeChunkAt(pos, ceChunk);   // 先序列化
   532:      ceChunk.setUnsaved(false);
   586:  ceChunk.unload();
   587:  ceChunk.deactivateAllBlockEntities();                     // 之后才 onUnload
   ```
2. `CEChunk.deactivateAllBlockEntities` (`core/.../CEChunk.java:534-543`)
   ```
   536:  this.blockEntities.values().forEach(e -> {
   537:      e.setValid(false);            // 先置无效
   539:      e.controller.onUnload();      // 再回调
   ```
3. `CEChunk.removeBlockEntity` (`CEChunk.java:486-501`)
   ```
   487:  BlockEntity blockEntity = this.blockEntities.remove(...);   // 先移除
   492:      blockEntity.controller.onUnload();
   497:      blockEntity.setValid(false);                              // 之后才置无效
   ```
4. 序列化只写有效实体: `DefaultBlockEntitySerializer.serialize` (`:17-25`)
   ```
   20:  if (entity.isValid()) { result.add(entity.saveAsTag()); }
   ```
5. 服务器停止保存: `CEWorld.saveChunks` (`core/.../CEWorld.java:100-112`) — **不** deactivate, 故 `onUnload` 在保存之后执行。

### 由此得出的确定结论

- **`saveCustomData` 在 `onUnload` 之前执行**(两条卸载路径都是)。因此:
  - 报告 "mesh faceRoles 被 onUnload 清空后才 loadExtra" —— **不成立**(顺序是 save → unload)。
  - 报告 "跨会话丢失 mesh 角色" —— 只在 `CEChunk.setBlockState` 把区块标脏时才写盘;
    ChoTenFuns 自己改槽位/角色时**从不**调用 `CEWorld.blockEntityChanged(pos)`,
    而 `setUnsaved` 触发点只有 `CEChunk.setBlockState` (`:763`)、`CEWorld.blockEntityChanged` (`:310`)、
    `WorldStorageInjector` (`:97,177`)、`BukkitWorldManager:760`。**这才是真实缺陷**: 脏标记漏标。
- **`onRemove` → `onUnload` 转发是重复调用**: `WorldStorageInjector` 先 `blockEntity.preRemove()` (`:122` / `:183`)
  再 `chunk.removeBlockEntity(pos)` (`:127` / `:187`) → `onUnload`。CE 的 javadoc 明确二者是独立回调
  (`BlockEntityController.java:77-91`)。下游幂等, 故为 MEDIUM 级契约违反。
- **`removeBlockEntity` 路径下 `isValid` 在 `onUnload` 期间仍为 true**(`:497` 在 `:492` 之后),
  故在 `onUnload` 里再触发保存是可行的。
- **区块卸载期间 `onLoad` 与保存的先后**: `WorldStorageInjector` (`:97`) 与 `BukkitWorldManager` (`:760`)
  在加载时会把区块标脏, 故玩家改动过的区块卸载时通常会被保存; 但**只改库存不动方块的区块**不会。

## 与报告冲突/需要修正的条目

| 报告条目 | 我的结论 |
|---|---|
| scan-cargo `[HIGH] mesh faceRoles 被 onUnload 清空` | **WRONG**(save 在 unload 之前)。改判为 `saveExtra 只在有值时返回`, 真正缺陷是脏标记漏标。 |
| scan-api `[HIGH] saveCustomData 未关闭 viewer` | **CONFIRMED**(CE 参考实现 `SimpleStorageBlockEntityController.java:54-61` 首行 `InventoryUtils.close`) |
| scan-api `[HIGH] onRemove 转发 onUnload → 双重回调` | **CONFIRMED**, 但降为 MEDIUM(幂等) |
| scan-machine `[HIGH] 燃料产物被 mergePending 丢弃` | 可达性见验证代理结论 |
| scan-lifecycle `[HIGH] ItemManager path 索引从不重建` | 部分成立: `chotenfuns:` 物品重注册时会覆盖, 但**被删除**的物品不会从 `itemsByPath` 移除 |
| scan-lifecycle `[MEDIUM] #tag 燃料永不命中` | **CONFIRMED 且我自己复现**: `MachineDefinition.fuelFor` 把物品 key 与标签 key 传反 |
| scan-machine `[HIGH] percent 重复乘 100` | **CONFIRMED 且我自己复现**: `MachineMenus.kt:585` 对比 `:519`/`:581` |

## 我另外发现的 (报告未提)

- `PowerGridEnergyManager.hubBaseCapacity` 被 `PowerTopologyService`/`ChoTenFuns` 反复 `setHubBaseCapacity` 写入,
  而 `tick()` 读的是 `network.capacitorCapacity`; `PowerNetworkManager.calculate():175` 又已把
  `hubBaseCapacity` 加进同一字段 —— **两处相加的假设互斥**, 需定一处真源。
- `ChoTenFuns.kt` reload 路径会 `powerGridEnergy.clear()`(共享池), 导致 reload 后电网能量归零并被
  `tick()` 重新"免费"灌入一期发电。
