# ChoTenFuns — Framework/API 误用与版本兼容性审计

审计范围: `E:\ChoTenFuns\project` (Kotlin), Paper 1.21.x 目标, TabooLib 6.3.0, CraftEngine.
只读审计, 未修改任何源文件.

参考源:
- CraftEngine `E:\craft-engine` (`project_version=26.9.2`, `gradle.properties:4`)
- TabooLib `E:\taboolib-6.3.0-75b18a2\taboolib-6.3.0-75b18a2`
- TabooLib wiki `E:\taboowiki-master\taboowiki-master\docs`

---

## 0. 导入枚举 (执行的 grep 模式与结果)

在 `E:\ChoTenFuns\project\common\src\main\kotlin` 上执行:

```
grep '^import '                                   → 505 matches / 250 显示
grep '^import (ink\.ptms|taboolib|io\.papermc|net\.minecraft|org\.bukkit|com\.dh|io\.github\.zzzyyylllty\.chotenfun\.premium)'
                                                  → 178 matches
grep 'serializeAsBytes|deserializeBytes|net\.minecraft\.|CraftBukkit|org\.bukkit\.craftbukkit|Class\.forName|getDeclaredMethod|Reflex\.'
                                                  → 11 matches
grep 'submitAsync|async = true|async=true'        → 13 matches
grep 'unwrapValue|getStaticMethod|getDeclaredField|assembleMCClass|assembleCBClass|isClassExistsSafety|holderClass|util\.ref'
                                                  → 12 matches (全部在 reflex.kt 自身)
grep 'getRegionScheduler|isPrimaryThread|folia|Folia' → 11 matches
grep 'override fun (useOnBlock|useWithoutItem|hasAnalogOutputSignal|getAnalogOutputSignal|affectNeighborsAfterRemoval|onPlace|initControllerId|createBlockEntityController)'
                                                  → 13 matches
```

**重要更正**: 任务描述里的 CraftEngine 命名空间 `ink.ptms.cemetery.*` **在本仓库内匹配数为 0**.
ChoTenFuns 使用的实际命名空间是 `net.momirealms.craftengine.*` (core/bukkit/proxy/libraries).
`grep 'momirealms\.craftengine\.libraries'` 在 `E:\craft-engine` 侧命中 6 处, 其中
`buildSrc/.../RelocationExtension.kt:9` 定义 `val libs = "net.momirealms.craftengine.libraries"`,
并 `:12 relocate("net.momirealms.sparrow.nbt", "$libs.nbt")`、`:16 relocate("net.momirealms.antigrieflib", "$libs.antigrieflib")`.
因此 ChoTenFuns 引用的 `net.momirealms.craftengine.libraries.nbt.CompoundTag` 与
`net.momirealms.craftengine.libraries.antigrieflib.Flag` **在运行时是正确的重定位名** (源码侧是
`net.momirealms.sparrow.nbt.CompoundTag` / `net.momirealms.antigrieflib.Flag`). 这不是缺陷.

---

## 1. CE 方块实体生命周期

### [SEVERITY: HIGH] `onRemove()` 转发到 `onUnload()` → CE 在破坏方块时对同一控制器触发两次 `onUnload`
- choften: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineBlockBehavior.kt:278-280`
- reference: `E:\craft-engine\bukkit\src\main\java\net\momirealms\craftengine\bukkit\plugin\injector\WorldStorageInjector.java:118-128` (+ `chunk.removeBlockEntity(pos)` 在同段), 以及 `E:\craft-engine\core\src\main\java\net\momirealms\craftengine\core\block\entity\BlockEntityController.java:77-91`
- status: CONFIRMED
- dup-tag: NEW
- symptom: 破坏机器方块时, `MachineBlockEntityController.onUnload()` 执行两次: 电网节点被 `unregisterMachineNode` 两次、`MachineRegistry.unregister` 两次、`MachineMenus.forget` 两次、`inventory.viewers.forEach { closeInventory() }` 两次. 当前各下游大多幂等 (`PowerNetworkManager.unregister` 判 `nodes.remove(key) != null`, `MachineRegistry.unregister` 返回可空), 故不会立即崩, 但 `closeInventory()` 在 `onRemove` 阶段对已被销毁的容器重复调用, 以及在 `onUnload` 里读取 `blockEntity.world` 已处于拆除中间态, 属契约违反; 后续任何在 `onUnload` 里加"一次性"副作用的改动都会变成重复扣减/重复掉落类 bug.
- evidence:
  - ChoTenFuns (`MachineBlockBehavior.kt:278-280`):
    ```kotlin
    override fun onRemove() {
        onUnload()
    }
    ```
  - CE (`WorldStorageInjector.java:119-128`):
    ```java
    if (blockEntity != null) {
        try {
            if (chunk.isLoaded()) {
                blockEntity.preRemove();          // :122 → controller.onRemove()
            }
        } catch (Throwable t) { ... }
        chunk.removeBlockEntity(pos);             // :127
    }
    ```
  - CE (`BlockEntity.java:118-120`): `public void preRemove() { this.controller.onRemove(); }`
  - CE (`CEChunk.java:486-496`):
    ```java
    public void removeBlockEntity(BlockPos blockPos) {
        BlockEntity blockEntity = this.blockEntities.remove(blockPos.asLong());
        if (blockEntity != null) {
            // 与 onLoad 成对：只有区块处于激活状态（即触发过 onLoad）时才触发 onUnload
            if (this.activated) {
                try {
                    blockEntity.controller.onUnload();      // :492
    ```
  - CE javadoc (`BlockEntityController.java:86-91`) 明确 `onRemove` 与 `onUnload` 是**两个独立回调**:
    ```java
    /**
     * 方块实体失效时触发：区块卸载（deactivateAllBlockEntities）或被移除。
     * 与 onLoad 成对：只在区块处于激活状态时触发的移除才会收到 onUnload。
     */
    public void onUnload() { }
    ```
- root cause: 作者把 CE 的 `onRemove()`（"方块即将被移除", 在 `removeBlockEntity` **之前**调用）当成了 `onUnload()` 的别名, 于是写了 `onRemove() { onUnload() }`。但 CE 的移除路径是 `preRemove() → onRemove()` 紧接着 `removeBlockEntity() → onUnload()`, 两者必然成对出现, 转发即造成重复。正确做法是让 `onRemove` 只做"移除前"的清理（落盘前的最后一次状态同步 / 掉落), 把节点注销留给 `onUnload`。
- fix: 移除转发, 让 `onRemove` 只承担移除前清理:
  ```kotlin
  override fun onRemove() {
      // CE 会在 preRemove() 之后紧接着 removeBlockEntity() → onUnload(),
      // 因此这里绝不能转发 onUnload (会双重注销/双重 close)。
      val instance = live ?: return
      // 仅做"移除前"需要的动作, 例如把待输出物品记入待掉落列表
      MachineMenus.forget(instance.key)
  }
  ```
  `PowerNodeBlockEntityController`（`PowerNodeBlockBehavior.kt:351-354`）有同样问题, 应一并改为空实现或只做移除前动作。

---

### [SEVERITY: HIGH] `saveCustomData` 未按 CE 契约先关闭所有查看者 → 区块卸载时菜单仍持有引用, 且与 `MachineMenus` 的虚库存双写
- choften: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineBlockBehavior.kt:302-365` (`saveCustomData`) 与 `:205` (`Bukkit.createInventory`)
- reference: `E:\craft-engine\bukkit\src\main\java\net\momirealms\craftengine\bukkit\block\entity\SimpleStorageBlockEntityController.java:53-84` (+ `:56` `InventoryUtils.close(this.inventory)`, `:82` `if (!super.blockEntity.isValid()) return null`)
- status: CONFIRMED
- dup-tag: NEW
- symptom: CE 的参考实现对自家容器在 `saveCustomData` 里**第一件事**就是 `InventoryUtils.close(inventory)`; ChoTenFuns 的机器库存是真实的 `Bukkit.createInventory(...)`, 在 `saveCustomData` 期间不关闭任何查看者, 于是区块卸载/停服落盘时, 玩家界面上仍显示着这台机器的槽位快照, 而内存实例已被 `onUnload` 注销 → 玩家在"幽灵界面"里继续点击, `MachineMenus.drainAllPending` 因 `MachineRegistry.get(key) == null` 丢弃回写（该守卫是对的, 见 `MachineMenus.kt:464-466`）, 物品表现为"点了没反应/被吞"。
- evidence:
  - CE (`SimpleStorageBlockEntityController.java:53-61`):
    ```java
    @Override
    public void saveCustomData(CompoundTag tag) {
        // 保存前先把所有打开此容器的玩家界面关闭
        InventoryUtils.close(this.inventory);
        CompoundTag data = new CompoundTag();
        data.putInt("data_version", VersionHelper.WORLD_VERSION);
        ...
    }
    ```
  - CE (`SimpleStorageBlockEntityController.java:81-84`):
    ```java
    public Inventory inventory() {
        if (!super.blockEntity.isValid()) return null;
        return this.inventory;
    }
    ```
  - ChoTenFuns (`MachineBlockBehavior.kt:302-304`) 无任何 close:
    ```kotlin
    override fun saveCustomData(data: CompoundTag) {
        val instance = live ?: return
        val stateMap = MachineCodec.serialize(instance.state)
    ```
  - ChoTenFuns (`MachineBlockBehavior.kt:216`): `fun inventory(): Inventory = inventory` — 无 `isValid()` 守卫。
- root cause: 作者自建真实 Bukkit 库存而不是走 CE 的 `createContainer`, 因此绕过了 CE 在 `saveCustomData` 中"先关界面再存档"的既定纪律; 同时 `inventory()` 直接返回实例, 不检查 `blockEntity.isValid()`, 使"已失效但尚未 onUnload"的窗口内仍可读写库存。
- fix:
  ```kotlin
  override fun saveCustomData(data: CompoundTag) {
      val instance = live ?: return
      // CE 契约: 保存前关闭所有打开此容器的界面
      runCatching { inventory.viewers.toList().forEach { it.closeInventory() } }
      ...
  }
  fun inventory(): Inventory? = if (blockEntity.isValid()) inventory else null
  ```

---

### [SEVERITY: MEDIUM] CE 的 `affectedNeighborsAfterRemoval` / `getAnalogOutputSignal` 版本相关 `args[]` 索引: 代码在 1.21.5+ 上取到的是旧布局, 但 26.9.2 已同时支持两套
- choften: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineBlockBehavior.kt:114-118` 与 `:149-152`; `power/PowerNodeBlockBehavior.kt:72-78`
- reference: `E:\craft-engine\core\src\main\java\net\momirealms\craftengine\core\block\behavior\BlockBehavior.java:259-276` (`affectNeighborsAfterRemoval` 1.21.5+ 布局变化) 与 `:195-204` (`getAnalogOutputSignal`)
- status: CONFIRMED (索引对 1.21.5+ 的 `affectNeighborsAfterRemoval` 而言)
- dup-tag: NEW
- symptom: 在 MC 1.21.5+ 上, `affectNeighborsAfterRemoval` 的 `args` 从 5 元变为 4 元 (`args[3]` 是 `boolean movedByPiston` 而非 `BlockState`), 且 `args[1]` 仍是 `level`、`args[2]` 仍是 `pos` —— 这两个位置**恰好未变**, 因此 ChoTenFuns 的 `args.getOrNull(1)`/`args.getOrNull(2)` 取值在 1.21.5+ 仍正确。**但** `getAnalogOutputSignal` 在 1.20-1.21.x 全程稳定为 `args[1]=Level, args[2]=BlockPos`, 而 `PowerNodeBlockBehavior.onPlace` 的 `args[1]=Level` 在 1.20.4 与 1.20.5+ 之间发生过语义变化。实际风险点是: 代码完全没有 `VersionHelper.isOrAbove1_21_5` 之类的分支, 一旦上游 CE 调整布局即静默错位 (`fromBlockPos` 拿到一个 boolean 会返回错误坐标或抛异常, 被 `runCatching` 吞掉 → 节点永不注销)。
- evidence:
  - CE (`BlockBehavior.java:259-276`):
    ```java
    /**
     * --- 1.20 - 1.21.4 ---<br>
     * <code>args[0]</code>: BlockState (state)<br>
     * <code>args[1]</code>: Level (level)<br>
     * <code>args[2]</code>: BlockPos (pos)<br>
     * <code>args[3]</code>: BlockState (newState)<br>
     * <code>args[4]</code>: boolean (movedByPiston)<br>
     * <p>
     * --- 1.21.5+ ---<br>
     * <code>args[0]</code>: BlockState (state)<br>
     * <code>args[1]</code>: ServerLevel (level)<br>
     * <code>args[2]</code>: BlockPos (pos)<br>
     * <code>args[3]</code>: boolean (movedByPiston)<br>
     */
    public void affectNeighborsAfterRemoval(Object thisBlock, Object[] args) {
    ```
  - `BlockBehavior.java:195-204`: `getAnalogOutputSignal` 的 `args[1]=Level, args[2]=BlockPos`（无版本分支）。
  - `BlockBehavior.java:139-157`: `onPlace` 有 `--- 1.20 - 1.20.4 ---` 与 `--- 1.20.5+ ---` 两个分支, **`args[3]` 从 `BlockState oldState` 变为 `boolean movedByPiston`**。
  - ChoTenFuns (`MachineBlockBehavior.kt:114-117`):
    ```kotlin
    override fun getAnalogOutputSignal(thisBlock: Any?, args: Array<out Any?>): Int {
        val world = args.getOrNull(1) ?: return 0
        val posArg = args.getOrNull(2) ?: return 0
        val pos = LocationUtils.fromBlockPos(posArg)
    ```
  - ChoTenFuns (`PowerNodeBlockBehavior.kt:59-62`):
    ```kotlin
    override fun onPlace(thisBlock: Any?, args: Array<out Any?>) {
        val state = args.getOrNull(0) ?: return
        val world = args.getOrNull(1) ?: return
        val posArg = args.getOrNull(2) ?: return
    ```
- root cause: 全部 `args[]` 访问都是魔法下标, 没有任何版本分支或命名常量。当前布局下(1.20–1.21.x + CE 26.9.2)这几处**恰好**正确, 所以不是现存 bug, 而是"零版本护栏"的兼容性隐患 —— 与 CE 自己在 `BukkitBlockBehavior.java:24-29` 用 `VersionHelper.isOrAbove1_21_2 ? 1 : 3` 显式区分索引的做法形成对照。
- fix: 用 CE 已提供的版本常量替代魔法下标, 并对不支持的分支显式跳过:
  ```kotlin
  // 与 CE 自己的写法一致 (BukkitBlockBehavior.java:24-29)
  private val levelIndex = 1                       // 1.20–26.x 恒为 1
  private val posIndex   = 2                       // 1.20–26.x 恒为 2
  // affectNeighborsAfterRemoval 的 args[3] 已跨版本变化: 不要读取它
  ```
  更稳妥: 不改索引, 但在 `registerExistingNodes` 的兜底逻辑里保证"注销失败"可被下一轮扫描纠正（已有 `markAllDirty`）, 并在 `Log` 里对被吞掉的 `fromBlockPos` 异常打一次 warning 而不是 `getOrNull() ?: return`。

---

### [SEVERITY: MEDIUM] `CargoBlockEntityController.loadCustomData` 直接持有 CE 传入的 `CompoundTag` 引用, 违反 `BlockEntity` 的"反序列化 tag 生命周期"约定
- choften: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/cargo/CargoBlockBehavior.kt:230-233` (存引用) 与 `:178,190-191` (onLoad 时才读)
- reference: `E:\craft-engine\core\src\main\java\net\momirealms\craftengine\core\world\chunk\serialization\DefaultBlockEntitySerializer.java:27-42` (+ `:35` `blockEntity.loadCustomData(data)`, `:38` `BlockEntity.inactive(pos, blockState, data)`)
- status: CONFIRMED
- dup-tag: NEW
- symptom: 机器路径 (`MachineBlockBehavior.kt:367-418`) 在 `loadCustomData` 里**立刻**把 tag 解析成 `MachineState` 并暂存值对象, 这是安全的; 物流路径却把整个 `CompoundTag` 存进字段 `pendingNbt`, 直到 `onLoad`（区块激活时, 可能相隔任意长时间）才读。CE 的 `InactiveBlockEntityController`（`InactiveBlockEntityController.java:8-21`）也把 `CompoundTag` 长期持有, 说明 tag 本身不会失效; 但 `deserialize` 在 `:30` 用 `tag.getCompound(i)` 取出的是 **ListTag 的子视图**, ChoTenFuns 把 `chotenfun_cargo` 写在**整个 block-entity tag 的根**上（`CargoBlockBehavior.kt:226-228` 传的是 `data` 本身）, 意味着 `pendingNbt` 等于整个 block entity 存档根节点 —— 若同一方块上有第二个 behavior（CE 支持 `DualController`/`CompositeController`, 见 `BlockEntityController.java:109-116`）向同一根节点写入, 物流的 `pendingNbt` 会看到**别人的键**, 反之亦然。
- evidence:
  - ChoTenFuns (`CargoBlockBehavior.kt:230-233`):
    ```kotlin
    override fun loadCustomData(data: CompoundTag) {
        // loadCustomData 先于 onLoad (区块反序列化): 暂存引用, onLoad 建档后应用
        pendingNbt = data
    }
    ```
  - ChoTenFuns (`CargoBlockBehavior.kt:190-191`):
    ```kotlin
    pendingNbt?.let { behavior.dispatchLoad(it, k) }
    pendingNbt = null
    ```
  - ChoTenFuns (`CargoBlockBehavior.kt:226-228`): `override fun saveCustomData(data: CompoundTag) { behavior.dispatchSave(data, key) }` — 直接把**根** tag 传入, 不做子节点隔离。对照机器路径 `MachineBlockBehavior.kt:364` 有 `data.put("chotenfun_machine", root)` 的命名空间隔离。
  - CE (`DefaultBlockEntitySerializer.java:29-36`) 证实 `loadCustomData(data)` 的 `data` 是整个 block entity 的根 tag, 且紧接着 `activateAllBlockEntities()` 才调 `onLoad` (`CEChunk.java:507-522`)。
- root cause: 物流控制器没有像机器控制器那样在写入侧建立 `chotenfun_cargo` 子树, 也没有在读取侧立刻把需要的值拷贝出来; 这使 `pendingNbt` 依赖"根 tag 永远不被别人改动"这一未承诺前提。
- fix: 与机器路径对齐 —— 写入侧包一层子标签, 读取侧立刻拷贝:
  ```kotlin
  override fun saveCustomData(data: CompoundTag) {
      val k = key ?: return
      val root = CompoundTag()
      behavior.dispatchSave(root, k)
      data.put("chotenfun_cargo", root)     // 命名空间隔离
  }
  override fun loadCustomData(data: CompoundTag) {
      pendingNbt = data.getCompound("chotenfun_cargo")   // 只留自己那棵子树
  }
  ```

---

## 2. 调度器 / 线程亲和性

### [SEVERITY: MEDIUM] 所有日志函数走 `submitAsync` → 控制台消息由异步线程发送, 且在 `ENABLE` 之前调用时被静默丢弃
- choften: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/logger/langLog.kt:25-53`
- reference: `E:\taboolib-6.3.0-75b18a2\taboolib-6.3.0-75b18a2\platform\platform-bukkit-impl\src\main\kotlin\taboolib\platform\BukkitExecutor.kt:56-75` (+ `:34-36` `@Awake(LifeCycle.ENABLE) override fun start() { started = true ... }`)
- status: CONFIRMED
- dup-tag: NEW
- symptom: 两个后果。(1) `infoS/warningS/severeS/debugS/fineS` 全部 `submitAsync { consoleSender.sendStringAsComponent(...) }`, 真实服务端上是 `runTaskLaterAsynchronously`, 即每条日志都由异步线程调用 `Audience.sendMessage` —— 与主线程日志不同步, 输出可能乱序, 且在 Folia 上与全局日志状态无同步保证。(2) 更实际: `BukkitExecutor.submit` 在 `started == false`（即 `LifeCycle.ENABLE` 之前）只把任务塞进 `tasks` 队列而不执行; `ChoTenFuns.kt:61-81` 的 `@Awake(LifeCycle.LOAD) registerPowerBehaviorType()` 里的 `warning(...)`（走 TabooLib 原生的 `warning`, 不是本项目 `langLog`）是安全的, 但 `PowerBlockBehaviors.register`/`MachineBlockBehaviors.register` 内部用的正是 `taboolib.common.platform.function.warning`, 而**本项目**所有 `xxxS` 日志若在 LOAD 阶段触发, 会被排队到 ENABLE 才吐出来, 表现为启动初期关键报错"迟到"。
- evidence:
  - ChoTenFuns (`langLog.kt:37-41`):
    ```kotlin
    fun infoS(message: String) {
        submitAsync {
            ChoTenFun.consoleSender.sendStringAsComponent("<#9a9aa2>$prefix [<#6fb3b0>INFO</#6fb3b0>]</gray> <reset>$message")
        }
    }
    ```
  - TabooLib (`BukkitExecutor.kt:34-36`): `@Awake(LifeCycle.ENABLE) override fun start() { started = true ...`
  - TabooLib (`BukkitExecutor.kt:56-75`):
    ```kotlin
    override fun submit(runnable: PlatformExecutor.PlatformRunnable): PlatformExecutor.PlatformTask {
        val task = createRunningTask(runnable)
        return if (started) {
            ...
            task.platformTask()
        } else {
            tasks += task            // 未 start 之前只排队
            BukkitPlatformTask { ... }
        }
    }
    ```
  - TabooLib (`BukkitExecutor.kt:106-112`): `if (async) { ... instance.runTaskTimerAsynchronously(...) } else { instance.runTaskTimer(...) }`
  - TabooLib wiki `docs/basic-tech/scheduler/index.mdx:683-686`: “异步任务（`async = true`）不受 Folia 区域限制，但不能直接操作游戏世界”.
  - 对照：`PowerNodeBlockBehavior.kt:22-23` 使用的是 TabooLib 原生 `info`/`warning`（同步、主线程、无排队），与本项目 `langLog` 行为不一致。
- root cause: 把"日志"当成"可能阻塞的 IO"而一律异步化, 但 Bukkit 日志本身是同步且线程安全的; 异步化只带来乱序与 ENABLE 前的排队丢失, 没有收益。项目内还存在两套日志路径（原生 `warning` vs `xxxS`）导致同一阶段的输出时序不一致。
- fix: 日志恢复同步直发, 不再 `submitAsync`:
  ```kotlin
  fun infoS(message: String) = ChoTenFun.consoleSender.sendStringAsComponent("...")
  fun warningS(message: String) = ChoTenFun.consoleSender.sendStringAsComponent("...")
  ```
  若确实担心主线程开销, 用 `taboolib.common.platform.function.info/severe/warning`（TabooLib 原生、同步、无排队）即可。

---

### [SEVERITY: MEDIUM] 异步配方预热闭包写入 `machine.asyncRecipe` 但无世代号, 与 `PowerTopologyService` 的 revision 协议不一致
- choften: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/machine/MachineScheduler.kt:286-302`
- reference: `E:\taboolib-6.3.0-75b18a2\taboolib-6.3.0-75b18a2\common-platform-api\src\main\kotlin\taboolib\common\platform\service\PlatformExecutor.kt:16-19` (+ `interface PlatformTask { fun cancel() }`) 与 `E:\taboolib-6.3.0-75b18a2\taboolib-6.3.0-75b18a2\common-platform-api\src\main\kotlin\taboolib\common\platform\function\Executor.kt:52-60`
- status: CONFIRMED
- dup-tag: [ALREADY-IN-AUDIT C5]（同类缺陷, 但 C5 只覆盖电力服务; 本处是机器预热路径）
- symptom: `submit(async = true) { ... machine.asyncRecipe = signature to matched }` 的返回值被丢弃（无句柄、`PlatformTask` 也只有 `cancel()` 而没有 `isCancelled()`）, 且写入侧只用 `signature` 做"值校验"而没有"是否已被更新的提交取代"的判定。同一台机器在同一 tick 序列里连续两次签名变化时, 先发出的慢任务后返回, 会用**旧签名 + 旧结果**覆盖 `asyncRecipe`; 主线程 `step` 虽会比对签名, 但 `lastWarmSignature` 已在 `:282` 被**提交前**就更新为最新签名, 于是被拒的预热永不重试（与审计报告"测试缺口第 10 条"描述一致）。
- evidence:
  - ChoTenFuns (`MachineScheduler.kt:282-302`):
    ```kotlin
    machine.lastWarmSignature = signature        // :282 提交前就更新
    val inputSnap = ...
    submit(async = true) {                        // :286 返回值丢弃
        ...
        val matched = MachineRecipeManager.match(...)
        // 结果回填 (带签名; 主线程 step 时验证签名一致才使用)
        machine.asyncRecipe = signature to matched   // :301 无条件覆盖
    }
    ```
  - TabooLib (`PlatformExecutor.kt:16-19`):
    ```kotlin
    interface PlatformTask {
        fun cancel()
    }
    ```
    即**没有** `isCancelled()`, 无法查询"我是否已过期", 必须自建世代号。
  - TabooLib wiki `docs/basic-tech/scheduler/index.mdx:54-56`: “**返回值:** `PlatformExecutor.PlatformTask`：可用于取消任务的任务对象”.
  - 对照本项目自身更稳健的实现: `PowerNetworkManager.kt:73-74` `apply()` 用 `if (result.revision != revision) return@write false` 拒绝陈旧异步结果。
- root cause: 异步回填只做"输入签名一致"的单向校验, 缺少"这次提交是否仍是最新提交"的世代判定; 而 `PlatformTask` 不提供 `isCancelled()`, 恰好说明作者本应自建计数器（`PowerNetworkManager` 已经这么做了, 但机器路径没有复用该模式）。
- fix:
  ```kotlin
  // 每台机器一个世代号
  machine.warmGeneration.incrementAndGet().let { gen ->
      machine.lastWarmSignature = signature
      submit(async = true) {
          val matched = MachineRecipeManager.match(...)
          submit {
              if (machine.warmGeneration.get() == gen) {   // 仅最新一次提交可回填
                  machine.asyncRecipe = signature to matched
              }
          }
      }
  }
  ```

---

### [SEVERITY: LOW] `PowerTopologyService` 的 `submitAsync` worker 在 `stop()` 后仍向已 `clear()` 的 manager 写回
- choften: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/power/PowerTopologyService.kt:56-80` 与 `:29-38`
- reference: `E:\taboolib-6.3.0-75b18a2\taboolib-6.3.0-75b18a2\common-platform-api\src\main\kotlin\taboolib\common\platform\service\PlatformExecutor.kt:16-19`
- status: CONFIRMED
- dup-tag: [ALREADY-IN-AUDIT C5]
- symptom: 已由旧审计报告 C5 完整记录并给出严重度修正（LOW-MEDIUM）。此处仅补充框架侧依据: `PlatformTask` 只有 `cancel()`, 因此 `submitAsync` 的句柄即便保存也无法查询"是否已跑完", `stop()` 无条件 `manager.clear()` (`:37`) 后 worker 的 `submit { }` 回主线程仍会走 `else` 分支 `manager.restoreDirty(snapshot)` (`:64`)。
- evidence:
  - ChoTenFuns (`PowerTopologyService.kt:29-38`): `running = false; task?.cancel(); task = null; ... manager.clear()`
  - ChoTenFuns (`PowerTopologyService.kt:61-65`): `if (running) { if (!manager.apply(result)) manager.markAllDirty() } else { manager.restoreDirty(snapshot) }`
  - TabooLib (`PlatformExecutor.kt:16-19`): `interface PlatformTask { fun cancel() }` — 无 `isCancelled()`。
- root cause: 同 C5 —— 缺少世代号; 框架层面无法替代。
- fix: 见 AUDIT_REPORT.md C5 的修复（`restoreDirty` 前 `filter { it in nodes }`, 或 `running == false` 时改用 `markAllDirty()`）。

---

## 3. TabooLib / Bukkit API 签名核对

### [SEVERITY: LOW] `reflex.kt` 整体为死代码, 且其中的 NMS 反射约定与 Paper 1.21.x 无版本护栏
- choften: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/util/reflex.kt:1-119`
- reference: `E:\taboolib-6.3.0-75b18a2\taboolib-6.3.0-75b18a2\common-util\src\main\kotlin\taboolib\common\reflect\Reflex.kt:13` (`@Deprecated("Use taboolib.library.reflex.Reflex")`) 与 `E:\taboolib-6.3.0-75b18a2\taboolib-6.3.0-75b18a2\build.gradle.kts:74` (`relocate("org.tabooproject", "taboolib.library")`)
- status: CONFIRMED
- dup-tag: [ALREADY-IN-AUDIT M8]（M8 只覆盖 `:24` 的 `by lazy` 重复日志; 本条补充"整个文件无调用者")
- symptom: `grep` 在 `project/common/src/main/kotlin` 上对 `unwrapValue|getStaticMethod|getDeclaredField|assembleMCClass|assembleCBClass|isClassExistsSafety|holderClass` 的 12 处命中**全部落在 reflex.kt 自身**, 树内零调用者。因此 `:24` 的 `net.minecraft.core.Holder` 反射、`:12` 的 `org.bukkit.craftbukkit.` 前缀、`assembleCBClass` 的注释"因为是 paper 1.21.4+ 所以说不考虑 v1_x_R_x"都是纯负担。TabooLib 侧 `taboolib.library.reflex.Reflex` 的导入本身是正确的（`taboolib.common.reflect.Reflex` 的 KDoc 明确写着 "Use taboolib.library.reflex.Reflex"）, 但该 `ref` 别名也无人使用。
- evidence:
  - ChoTenFuns (`reflex.kt:19-24`):
    ```kotlin
    // 因为是paper 1.21.4+所以说不考虑v1_x_R_x
    return CB_PREFIX + className
    }
    val holderClass by lazy { getClazz("net.minecraft.core.Holder") }
    ```
  - ChoTenFuns (`reflex.kt:10-12`): `val ref = Reflex` / `const val MC_PREFIX = "net.minecraft."` / `const val CB_PREFIX = "org.bukkit.craftbukkit."`
  - TabooLib (`common-util/.../taboolib/common/reflect/Reflex.kt:13`): `@Deprecated("Use taboolib.library.reflex.Reflex")`
  - 对照 TabooLib 官方 nms-proxy 文档目录 `docs/basic-tech/nms-proxy/index.mdx` 存在, 即 TabooLib 提供了正规的 NMS 代理层, 无需自建反射。
- root cause: 早期实现遗留; `assembleCBClass` 直接拼接 `org.bukkit.craftbukkit.` 在现代 Paper 上是错的（真实包名带版本后缀如 `org.bukkit.craftbukkit.v1_21_R3` 或 Paper 的 `1_21_R1` 形式), 只因无人调用才未爆。
- fix: 删除 `util/reflex.kt`（与 M13 对 `VersionHelper.kt` 的处理一致）; 若将来需要 NMS, 走 `taboolib.module.nms` / `taboolib.library.reflex.Reflex`。

---

### [SEVERITY: LOW] `plugin.yml` 由 TabooLib 6.2 模板生成, `api-version: 1.13` 与实际使用的 1.21.x Paper-only API 不匹配
- choften: `plugin/build/libs/ChoTenFuns-0.0.1-Premium.jar!/plugin.yml:1-16`（构建产物）
- reference: `E:\ChoTenFuns\build.gradle.kts:115` (`implementation("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")`) 与 CE 侧 `E:\craft-engine\bukkit\src\main\java\net\momirealms\craftengine\bukkit\plugin\scheduler\impl\FoliaExecutor.java:33` (`Bukkit.getRegionScheduler()`)
- status: CONFIRMED
- dup-tag: NEW
- symptom: 产物 `plugin.yml` 内容为 `api-version: 1.13`、`folia-supported: true`, 且头部注释是 `#         Powered by TabooLib 6.2         #`, 而 `build.gradle.kts:55` 声明 `taboolib = "6.3.0-0e96352"` —— 说明该 `plugin.yml` 来自过期的 TabooLib 模板缓存。`api-version: 1.13` 会让 Paper 以 Legacy 语义处理物品/材质名等, 与代码里使用的 `ItemStack.serializeAsBytes()`（Paper-only）、`Bukkit.getRegionScheduler()`（Folia-only, `PowerNodeBlockBehavior.kt:234`）、Adventure `Audience`（`langLog.kt:6,57`）不匹配。声明 `folia-supported: true` 而 `MachineScheduler` 的心跳在 Folia 上走 `GlobalRegionScheduler`（`BukkitExecutor.kt:165`）却去改各区自己的机器库存, 是超出当前实现的承诺。
- evidence:
  - 产物 `plugin.yml`:
    ```yaml
    #         Powered by TabooLib 6.2         #
    name: ChoTenFuns
    main: io.github.zzzyyylllty.chotenfun.taboolib.platform.BukkitPlugin
    version: 0.0.1
    depend:
      - 'CraftEngine'
    softdepend:
      - 'PlaceHolderAPI'
    api-version: 1.13
    description: ChoTen chotenfun plugin.
    folia-supported: true
    ```
  - `build.gradle.kts:55`: `taboolib = "6.3.0-0e96352"`
  - `build.gradle.kts:115`: `implementation("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")`
  - ChoTenFuns (`PowerNodeBlockBehavior.kt:234`): `Bukkit.getRegionScheduler().execute(plugin, target.world, target.chunkX, target.chunkZ) {`
  - CE 同样调用 `Bukkit.getRegionScheduler()`（`FoliaExecutor.java:33`）, 证实这是 Folia/Paper 专属 API。
  - TabooLib wiki `docs/basic-tech/scheduler/index.mdx:683`: “异步任务（`async = true`）不受 Folia 区域限制，但不能直接操作游戏世界”.
- root cause: TabooLib Gradle 插件生成的 `plugin.yml` 模板版本落后于 `taboolib` 版本配置, 且 `api-version` 未随 `paper-api` 依赖一起上调; `folia-supported` 被无条件打开而没有逐处审查区域亲和性。
- fix: 在 `plugin/build.gradle.kts` 的 `taboolib { ... }` 中显式设置
  ```kotlin
  taboolib {
      // 不依赖模板默认值
      // 若 Gradle 插件不暴露 api-version, 在 plugin/src/main/resources/plugin.yml 提供并覆盖
  }
  ```
  并新增 `plugin/src/main/resources/plugin.yml` 覆盖生成产物, 至少 `api-version: '1.21'`; 若未真正审计过 Folia 区域亲和性, 将 `folia-supported` 置 `false`（当前 `MachineScheduler.runWorldTick` 经 `GLOBAL_REGION_SCHEDULER` 跨区改机器库存, 不满足 Folia 契约）。

---

## 4. 已核对正确（无缺陷）的 API 用法

| API | ChoTenFuns 位置 | 参考源 | 结论 |
|---|---|---|---|
| `PlatformExecutor.PlatformTask.cancel()` | `MachineScheduler.kt:59,113-114`; `CargoScheduler.kt:20,51`; `PowerTopologyService.kt:17,31`; `MachineMenus.kt:458,447` | `PlatformExecutor.kt:16-19` | 句柄已存储并 cancel; M-级 C1 已在当前代码修复 |
| `submit(period=…)` 周期任务应手动 cancel | 同上 | `Executor.kt:33-42`; wiki `scheduler/index.mdx:80-91` | 四处均正确 |
| `submitAsync` 返回句柄 | `PowerTopologyService.kt:56`（返回值未存, 见 C5） | `Executor.kt:52-60` | 签名一致 |
| CE `BlockBehaviorFactory.create(BlockDefinition, ConfigSection)` | `MachineBlockBehavior.kt:172-183`; `PowerNodeBlockBehavior.kt:81-111`; `CargoBlockBehavior.kt:258-301` | `BlockBehaviors.java:16-31`, `BlockBehaviorFactory` | 签名一致 |
| CE `BlockBehaviors.register(Key, factory)` + `BuiltInRegistries.BLOCK_BEHAVIOR_TYPE` | `PowerBlockBehaviors.kt:36-48`; `MachineBlockBehaviors.kt:22-34` | `BlockBehaviors.java:16-21`; `BuiltInRegistries.java:115` | 一致; 重复注册回退分支正确 |
| CE key 格式 `namespace:id` | `Key.of("chotenfun:machine")` (`MachineBlockBehaviors.kt:24`) | `Key.java:44,52` (`of` 默认 minecraft 命名空间, `ce` 默认 craftengine); `BlockBehaviors.fromConfig` 用 `Key.ce(type)` | `chotenfun:machine` 含冒号 → 两侧 namespace 均为 `chotenfun`, **匹配** |
| CE `EntityBlock.initControllerId` / `createBlockEntityController` | `MachineBlockBehavior.kt:72-77`; `PowerNodeBlockBehavior.kt:52-57`; `CargoBlockBehavior.kt:67-72` | `BlockEntity.java:30` (`((EntityBlock) blockState.behavior()).createBlockEntityController(this)`) | 一致 |
| CE `BlockEntityController.createTickerHelper` | `MachineBlockBehavior.kt:288-290`; `CargoBlockBehavior.kt:214-216` | `BlockEntityController.java:104-106` | 一致 |
| `createBlockEntityTicker` 返回 `null` = 不 tick | `CargoBlockBehavior.kt:213` | `BlockEntityController.java:96-98` (`return null` 默认) | 一致 |
| `onLoad` 时 `blockEntity.world` 已赋值 | `MachineBlockBehavior.kt:221`; `PowerNodeBlockBehavior.kt:342` | `CEChunk.java:684` (`blockEntity.setWorld(this.world)`) 先于 `:477/:518` 的 `onLoad()` | **正确** |
| `onLoad` 中查询邻居被支持 | `PowerNodeBridge.register` | `CEChunk.java:509-513` 注释 “onLoad may query neighbors” | 正确 |
| 区块卸载时存档发生在 `onUnload` 之前 | `MachineBlockBehavior.kt:262-276` 依赖此序 | `BlockEntity.java:69-74` (`saveAsTag` → `saveCustomData`) + `CEChunk.java:534-543` (`deactivateAllBlockEntities` → `onUnload`) | 正确（REFERENCE_SOURCES.md §2.1 结论成立） |
| `saveCustomData` / `loadCustomData` 调用先于 `onLoad` | `MachineBlockBehavior.kt:367-418` 用 `pendingState` 暂存 | `DefaultBlockEntitySerializer.java:34-35` (`new BlockEntity` → `loadCustomData`), `CEChunk.java:518` (`onLoad` 稍后) | 顺序假设**正确** |
| `CEChunk.blockEntities()` / `sections()` / `addBlockEntity` / `getBlockEntity` / `chunkPos` | `PowerNodeBlockBehavior.kt:253,293,326,329,294-295` | `CEChunk.java:473,694,720,806,811`; `CESection.java:8-9,55,74` | 全部存在且签名一致 |
| `CESection.statesContainer.hasAny(predicate)` | `PowerNodeBlockBehavior.kt:300-302` | `PalettedContainer.java:195`; `CESection.java:9` | 一致 |
| `BlockStateUtils.getOptionalCustomBlockState` | `PowerNodeBlockBehavior.kt:63` | `BlockStateUtils.java:137` | 一致 |
| `LocationUtils.fromBlockPos` | `MachineBlockBehavior.kt:117,151`; `PowerNodeBlockBehavior.kt:64,77` | `LocationUtils.java:69` | 一致 |
| `LevelProxy.INSTANCE.getWorld(level)` | `MachineBlockBehavior.kt:191`; `CargoBlockBehavior.kt:153`; `PowerNodeBlockBehavior.kt:175` | CE 自用同法: `SimpleStorageBlockBehavior.java:121` `LevelProxy.INSTANCE.getWorld(world)` | 一致 |
| `BukkitCraftEngine.instance().antiGriefProvider().test(player, Flag.OPEN_CONTAINER, location)` | `MachineBlockBehavior.kt:89-92`; `CargoTools.kt:54-55` | `RelocationExtension.kt:16` (`antigrieflib` → `$libs.antigrieflib`); 与 CE 内置容器同法 | 一致 |
| `VersionHelper.hasFoliaPatch` | `PowerNodeBlockBehavior.kt:191` | `VersionHelper.java:23,119` | 一致 |
| `Bukkit.getRegionScheduler().execute(plugin, world, cx, cz, r)` | `PowerNodeBlockBehavior.kt:234` | `FoliaExecutor.java:33` (`Bukkit.getRegionScheduler().execute(this.plugin.javaPlugin(), world, x, z, r)`) | 一致（但见 §api-version 条目对 `folia-supported` 的保留） |
| TabooLib `Configuration.reload()` / `getInt` / `getLong` / `getStringList` | `ChoTenFuns.kt:254,132-133,143` | `Configuration.kt:87`; `ConfigurationSection.kt:122,131,284` | 一致 |
| `Configuration` 非线程安全 → reload 放主线程 | `ChoTenFuns.kt:247-252` | `ConfigFile.kt:144` `override fun reload()` | 处理正确（作者已注释说明） |
| `PlayerSelectLocaleEvent` / `SystemSelectLocaleEvent` 的 `locale` 可写 | `ChoTenFuns.kt:236-245` | `PlayerSelectLocaleEvent.kt:13` (`var locale: String`); `SystemSelectLocaleEvent.kt:12` (`var locale: String`) | 一致 |
| `ItemStack.getItemTag(onlyCustom=true)` | `ItemTagKeys.kt:68`; `CargoTools.kt:221,237`; `ItemManager.kt`; `DebugCore.kt` | `NMSItemTag.kt:13` (`fun ItemStack.getItemTag(onlyCustom: Boolean = true)`) | 一致; `getDeep("chotenfuns.id")` 与文档 “键带 `.` 表示嵌套路径” 相符 |
| `taboolib.library.reflex.Reflex` | `reflex.kt:5` | `build.gradle.kts:74` (`relocate("org.tabooproject", "taboolib.library")`); `common-util/.../Reflex.kt:13` 的建议写法 | **导入正确**（该文件本身无调用者，见 §3） |
| `BukkitProxyEvent` 构造即调 `Bukkit.isPrimaryThread()` | `MachineEvents.kt:120-130` 的 `fireSafely` 防护 | `BukkitProxyEvent.kt:15` (`open class BukkitProxyEvent : Event(!Bukkit.isPrimaryThread())`) | 作者的防护注释与实现**完全正确** |
| `CompoundTag.getCompound/getList/getInt/getLong/getBool/isEmpty` | `MachineBlockBehavior.kt:368-429` | CE 自用同法: `SimpleStorageBlockEntityController.java:66-69` | 一致 |
| `ConfigSection.getString(key, def)` / `getInt` / `getLong` / `containsKey` | `MachineBlockBehavior.kt:174,179`; `PowerNodeBlockBehavior.kt:83-97`; `CargoBlockBehavior.kt:260-292` | `ConfigSection.java:290,552,586,92` | 全部存在 |
| 无 `net.minecraft.*` 直接 NMS 引用（除 reflex.kt） | 全树 grep `net\.minecraft\.` 仅命中 `reflex.kt:11,24` | — | 正确（未引入 NMS 版本脆弱点） |
| 无未重定位的 shading | 解包 `ChoTenFuns-0.0.1-Premium.jar`: `io/github/zzzyyylllty/chotenfun/library/{itembridge,arim,jackson}` 存在; `cn/gtemc`、`top/maplex` 仅空目录项 | `plugin/build.gradle.kts:19-35` 的 relocate 列表 | **重定位生效** |

---

## 附: 未能定论 / 已丢弃的候选

1. **CE `CompoundTag.putByteArray(byte[])`** — ChoTenFuns 在 `MachineBlockBehavior.kt:354` 与 `CargoBehaviors.kt:249` 调用, 参考侧仅能确认 `getByteArray` (`FurniturePersistentData.java:111`) 与 `ByteArrayTag` 类存在 (`ItemCrypto.java:3`), 本机无 Sparrow NBT jar (`grep` 不到), **无法读到 `putByteArray` 的声明**, 故不作为 finding。
2. **`ItemStack.serializeAsBytes()` 的 Paper 版本门槛** — 该 API 在 `paper-api:1.21.4` 上可用且项目以 `implementation` 引入, 属 Paper-only 但这与项目"targets Paper"一致; 仅在 `api-version` 条目中作为佐证引用, 不单列。
3. **`net.momirealms.craftengine.libraries.nbt.CompoundTag` 命名空间** — 经 `RelocationExtension.kt:9-13` 证实为正确运行时名, **不是缺陷**（见 §0 更正）。
4. **`getAnalogOutputSignal` / `affectNeighborsAfterRemoval` 的 `args[1]`/`args[2]`** — 在当前 1.20–26.x 布局下**都是对的**, 因此只以"零版本护栏"的中危隐患形式记录, 不声称现存错位。
