# ChoTenFuns — 参考源码 / 逆向查阅索引

本文件记录**外部依赖与本仓库审计所需的参考源码位置**, 供后续复用。
配合 `AUDIT_REPORT.md` (同目录) 使用: 审计报告中标记为 SUSPECTED、需查上游实现才能定论的条目,
答案大多在这几个目录里。

最后更新依据: ChoTenFuns 全功能审计 (见 `AUDIT_REPORT.md`)。

---

## 一、参考源码路径总表

| 路径 | 内容 | 规模 | 用途 |
|---|---|---|---|
| `E:\craft-engine` | CraftEngine (CE) **本体 Java 源码** | 2974 文件 / 18.3 MB / **2657 个 .java** | **最关键**。CE 的行为/方块实体生命周期、`BlockEntityController` 回调契约、区块存档时序 |
| `E:\craft-engine-WIKI` | CE 官方文档站 (Docusaurus) | 878 文件 / 27.1 MB / 346 .mdx | YAML 配置格式、内建 behavior 列表 |
| `E:\taboolib-6.3.0-75b18a2` | TabooLib **源码** (注意**多一层嵌套目录**, 见下) | 1186 文件 / 14.2 MB / 808 .kt | `submit`/`PlatformTask` 调度契约、反射/工具类 |
| `E:\taboowiki-master` | TabooLib 文档站源码 | 304 文件 / 11.8 MB / 48 .md + 38 .mdx | TabooLib 用法文档 |

> **重要**: TabooLib 实际根目录是 `E:\taboolib-6.3.0-75b18a2\taboolib-6.3.0-75b18a2\`
> (解压后多套了一层同名目录)。写工具路径时务必带上这一层, 否则所有相对路径都会落空。

本仓库自身: `E:\ChoTenFuns` (Kotlin, `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/`)。

---

## 二、已用这些源码**定论**的问题 (结论 + 出处)

### 2.1 CE 区块卸载时, 存档发生在 `onUnload` **之前** → 我方"暂存待存"怀疑**不成立**

审计中列为 SUSPECTED 的条目: "`CargoUnitBehavior.onNodeUnloaded` 直接移除 54 格容器而不保存,
正确性取决于 CE 是否在 `onUnload` 之前调用 `saveCustomData`"。

**定论: 不是 bug, 数据会先存。**

调用链 (全部在 `E:\craft-engine`):

1. `core/src/main/java/net/momirealms/craftengine/core/block/entity/BlockEntity.java:69-74`
   ```java
   public CompoundTag saveAsTag() {
       CompoundTag tag = new CompoundTag();
       this.saveCustomData(tag);   // :71 → 转发到 controller.saveCustomData
       this.savePos(tag);
       return tag;
   }
   ```
2. `bukkit/src/main/java/net/momirealms/craftengine/bukkit/world/BukkitWorldManager.java:528-536` — 区块卸载入口:
   ```java
   if (ceChunk.isUnsaved()) {
       world.worldDataStorage().writeChunkAt(pos, ceChunk);   // :531 序列化方块实体 → saveCustomData
       ceChunk.setUnsaved(false);
   }
   ```
3. 同一方法尾部 `BukkitWorldManager.java:586-587`:
   ```java
   ceChunk.unload();
   ceChunk.deactivateAllBlockEntities();   // → 逐个 controller.onUnload()
   ```

**顺序 = `writeChunkAt` (存) → `unload()` → `deactivateAllBlockEntities()` → `onUnload()`。**
故控制器在 `onUnload` 里释放库存是安全的。

### 2.2 `onUnload` / `onLoad` 的精确语义 (官方 Javadoc)

`core/src/main/java/net/momirealms/craftengine/core/block/entity/BlockEntityController.java:80-91`:

```java
/**
 * 方块实体在已加载区块中生效时触发：区块加载（activateAllBlockEntities）或放置进已激活区块。
 */
public void onLoad() { }

/**
 * 方块实体失效时触发：区块卸载（deactivateAllBlockEntities）或被移除。
 * 与 onLoad 成对：只在区块处于激活状态时触发的移除才会收到 onUnload。
 */
public void onUnload() { }
```

实现在 `core/src/main/java/net/momirealms/craftengine/core/world/chunk/CEChunk.java`:
- `activateAllBlockEntities()` (:507-532): 先对全部实体 `setValid(true)`, 再逐个 `replaceOrCreateTickingBlockEntity` → `createDynamicBlockEntityRenderer` → `controller.onLoad()`, 每个 `onLoad` 独立 `try/catch` 并 warn (:517-521); 末尾 `activated = true`。
  - 注释 (:509-510) 说明了**为什么**要先批量置 valid: "onLoad may query neighbors. Restore all cached entities before a lookup can mistake a not-yet-activated neighbor for an invalid entity and remove it." —— 即 `onLoad` 中查询邻居是**被支持**的用法。
- `deactivateAllBlockEntities()` (:534-543): 逐个 `setValid(false)` → `controller.onUnload()` (同样独立 try/catch)。**此路径不调用 `saveCustomData`**。
- `unload()` (:837-842): 仅从 `world.removeLoadedChunk(this)` 并翻转 `loaded`/`isEntitiesLoaded` 标志 —— **纯内存操作, 不落盘**。这进一步印证存档发生在更外层 (2.1 的 `writeChunkAt`)。

**给本仓库的启示:** `MachineBlockBehavior` / `CargoBlockBehavior` 的 `onLoad`/`onUnload` 用法与 CE 契约一致; `pendingNbt` 兜底 `loadCustomData` 先于 `onLoad` 的做法与 `CEChunk.java:87-91` 的反序列化路径吻合 (先 `DefaultBlockEntitySerializer.deserialize` 建实体, 激活时才 `onLoad`)。

### 2.3 `EntityBlock` 标记接口 → 决定是否分配方块实体

`core/src/main/java/net/momirealms/craftengine/core/block/behavior/EntityBlock.java` 是空标记接口;
`bukkit/.../block/behavior/BukkitBlockBehavior.java:18` 为其 Bukkit 侧基类。

这解释了本仓库 `PowerNodeBlockBehavior.Factory.create` (`PowerNodeBlockBehavior.kt:104-109`) 在
`power.enabled == false` 时返回 `InertPowerNodeBlockBehavior` (不实现 `EntityBlock`) 的意图:
**不注册标记接口 = CE 不分配方块实体 = 零内存/零存档开销, 也不会有 `onLoad`/`onUnload` 回调。**
该设计是正确的; 但由此产生的副作用见审计报告 C4 (cargo 补注册被一并跳过)。

### 2.4 TabooLib `submit()` 返回的句柄**确实可取消**

审计 C1 (MachineScheduler 泄漏) 依赖"`submit(period=1)` 的返回值是可取消的句柄"。已从框架源码确认:

`E:\taboolib-6.3.0-75b18a2\taboolib-6.3.0-75b18a2\common-platform-api\src\main\kotlin\taboolib\common\platform\service\PlatformExecutor.kt:10-19`:
```kotlin
interface PlatformExecutor {
    fun submit(runnable: PlatformRunnable): PlatformTask
    fun start()

    class PlatformRunnable(val now: Boolean, val async: Boolean, val delay: Long, val period: Long, val executor: PlatformTask.() -> Unit)

    interface PlatformTask {
        fun cancel()          // ← 唯一的成员方法: 只有 cancel, 没有 isCancelled
    }
}
```

`common-platform-api/src/main/kotlin/taboolib/common/platform/function/Executor.kt:34-42`:
```kotlin
fun submit(now: Boolean = false, async: Boolean = false, delay: Long = 0, period: Long = 0,
           executor: PlatformExecutor.PlatformTask.() -> Unit): PlatformExecutor.PlatformTask
```
(`submitAsync` 同文件 :53-59, 等价于 `async = true`。)

Bukkit 侧实现 `platform/platform-bukkit-impl/src/main/kotlin/taboolib/platform/BukkitExecutor.kt:56-75`:
`submit()` 在服务器已启动时返回 `task.platformTask()` (:65), 即包裹真实 `BukkitRunnable`
(`BukkitRunningTask`, :93-104) 的可取消句柄; `Folia` 下切 `FoliaRunningTask` (:78)。

**两条结论:**
1. `cancel()` 是真实且有效的 —— 本仓库 `MachineScheduler.start()` (`MachineScheduler.kt:99`) 丢弃返回值
   是纯粹的漏写, 没有任何框架层面的理由。修复见审计报告 C1。
2. `PlatformTask` **只有 `cancel()`, 没有 `isCancelled()`** —— 因此"异步 worker 是否已完成"无法查询,
   凡需在 worker 回调里判断自己是否已过期的场景必须自建 generation 计数器
   (见审计报告 C5 / `PowerTopologyService.kt:56-80`)。

---

## 三、待查清单 (后续遇到问题时的检索入口)

| 想查的问题 | 去哪里 | 关键符号 |
|---|---|---|
| CE 方块实体何时保存/加载 | `E:\craft-engine\core\...\block\entity\BlockEntity.java`, `...\world\chunk\CEChunk.java` | `saveAsTag`, `loadCustomData`, `activateAllBlockEntities`, `deactivateAllBlockEntities` |
| 区块加载/卸载钩子顺序 | `E:\craft-engine\bukkit\...\world\BukkitWorldManager.java` | `writeChunkAt`, `ceChunk.unload`, `deactivateAllBlockEntities` |
| 某 behavior 的 YAML 字段 | `E:\craft-engine-WIKI\docs\configuration\block\behaviors\*.mdx` | 逐文件对照 (40+ 内建 behavior) |
| 自定义 behavior 接口方法表 | `E:\craft-engine\core\...\block\behavior\` | `BlockBehavior`, `EntityBlock`, `BukkitBlockBehavior` |
| 参考实现: 自建带库存的方块 | `E:\craft-engine\bukkit\...\block\entity\SimpleStorageBlockEntityController.java` | `saveCustomData` :54, `loadCustomData` :64 |
| 参考实现: 抽屉 (多控制器/复合) | `E:\craft-engine\bukkit\...\block\entity\DrawerBlockEntityController.java` | :117-123 抽象生命周期, `DualController`/`CompositeController` |
| 复合控制器的回调转发顺序 | `E:\craft-engine\core\...\block\entity\BlockEntityController.java:118-200` | `DualController` 全部转发给 first 再 second |
| TabooLib 调度 API | `E:\taboolib-...\common-platform-api\...\function\Executor.kt` | `submit`, `submitAsync` |
| TabooLib 反射工具 | `E:\taboolib-...\common-reflex\`, 本仓库 `util/reflex.kt` | 注意本仓库 `reflex.kt:24` 的 `by lazy { ...!! }` 隐患 (审计 M8) |
| Folia 兼容 | 四个目录全搜 `Folia` / `RegionScheduler` / `isFolia` | CE: `FoliaRunningTask`; 本仓库: `PowerNodeBlockBehavior.kt:179` |

---

## 四、检索命令速查 (Windows / pwsh)

```powershell
# TabooLib 真实根目录 (注意双层嵌套)
$tl = 'E:\taboolib-6.3.0-75b18a2\taboolib-6.3.0-75b18a2'

# CE: 找某个回调的所有实现
Get-ChildItem -Path 'E:\craft-engine' -Recurse -Filter *.java |
  Select-String -Pattern 'saveCustomData|loadCustomData' |
  Select-Object Path,LineNumber,Line

# CE Wiki: 找某个 YAML 字段的文档
Get-ChildItem -Path 'E:\craft-engine-WIKI\docs' -Recurse -Filter *.mdx |
  Select-String -Pattern 'block_entity|block_behaviors'

# TabooLib: 找接口与实现
Get-ChildItem -Path $tl -Recurse -Include *.kt,*.java |
  Select-String -Pattern 'interface PlatformTask' -Context 3,3
```

> 提示: 本机 `pwsh` 默认 `JAVA_HOME` 指向 JDK 25, 而项目用 Kotlin 1.9.24,
> 直接跑 Gradle 会报 `IllegalArgumentException: 25.0.2`。
> 构建/测试务必先 `$env:JAVA_HOME="C:\Program Files\Eclipse Adoptium\jdk-21.0.11+10"`。

---

## 五、其他

- `E:\craft-engine` 与 `E:\craft-engine-WIKI` 均为独立 git 仓库 (各自含 `.git`), 升级后接口可能变化;
  本文件记录的**行号以当前快照为准**, 复用时优先按**符号名**检索而非行号。
- `E:\taboolib-6.3.0-75b18a2` 是发布包解压, 含 `.claude/skills/` (TabooLib 自带的 AI 技能文档,
  如 `taboolib-multiblocks/SKILL.md`) 与 `CLAUDE.md`, 排查多结构实现时可参考。
- 审计报告与本文件均在 `E:\ChoTenFuns\`; 二者均不修改任何源码。
