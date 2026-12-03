# 外部物品源 (ItemBridge)

ChoTenFuns 的物品引用不止原版材质与本插件物品 —— 通过 [ItemBridge](https://github.com/jhqwqmc/ItemBridge)
可以把**任意受支持的第三方物品库**当成生成源, 在机器配方、槽位过滤、物流与图鉴里直接引用它们的物品。

本插件只做**消费方**: 从外部源取物品。不把自身注册为 ItemBridge Provider
(其他插件要引用本插件物品, 仍请用 `chotenfuns:` 前缀, 那是本插件自己的命名空间)。

---

## 一、key 的三种形态

一切物品引用都是字符串 key, 现在共有三类:

| 形态 | 含义 | 示例 |
|---|---|---|
| `material:<材质>` | 原版材质 | `material:iron_ore` |
| `chotenfuns:<id>` | 本插件物品 | `chotenfuns:ruby_sword` |
| `<provider>:<id>` | **外部物品源** | `itemsadder:ruby_sword` |
| `sertraline:<id>` | Sertraline (自动注册) | `sertraline:ruby_sword` |

`minecraft:` / `mc:` / `vanilla:` 都是 `material:` 的别名, 大小写不敏感。

### 裸 ID (无前缀) 的解析顺序

写 `ruby` 这种不带前缀的 key 时, 按以下顺序查找:

1. **本插件物品** (`chotenfuns:`) —— 优先, 保证老配置语义不变
2. **`external-items.priority` 中列出的外部源**, 再补其余已挂钩源
3. **原版材质** —— 兜底

所以 `ruby` 仍指本插件物品; 要明确指向外部源就写全 `itemsadder:ruby`。

> 只有当 provider **已挂钩**时, `<provider>:<id>` 才被认作外部源。否则 (比如把
> `chotenfuns` 拼错成 `chotnfuns:ruby`) 它会走上面的裸 ID 流程兜底, 而不是变成一个
> 永远构建失败的外部源 —— 这样报错信息更有指向性。

---

## 二、配置

`config.yml`:

```yaml
external-items:
  # 总开关。false = 完全不挂钩任何物品库 (零开销)
  enabled: true
  # 裸 ID 回退查找时的物品源顺序 (只影响不带前缀的写法)
  # 未列出的已挂钩源按挂钩顺序补在其后; chotenfuns / material 始终优先, 无需列出
  priority:
    - craftengine
    - itemsadder
    - oraxen
    - neigeitems
    - mmoitems
```

启动时会把挂钩结果打到控制台:

```
[ChoTenFuns] Hooked external item source: ItemsAdder
[ChoTenFuns] External item sources ready: craftengine, itemsadder, oraxen
```

没检测到任何外部源时会提示 `ItemBridge initialized but no external item source was detected`。

---

## 二·五、物品判定 (`item-predicate`)

ChoTenFuns 判定"一件物品是不是自己的物品"时, 读的不是某个写死的 NBT 键, 而是**一份可配置的键列表**:

```yaml
item-predicate:
  # 依次读取这些 NBT 键, 第一个非空值即物品 ID (顺序 = 优先级)
  id:
    - sertraline_id
    - chotenfuns.id
  # 本插件生成物品时是否额外写入 chotenfuns.id
  write-builtin-id: true
```

默认顺序的含义:

| 键 | 形态 | 来源 |
|---|---|---|
| `sertraline_id` | 顶层扁平键 | 外部物品库 (Sertraline 等) 生成物品时写入 |
| `chotenfuns.id` | 嵌套键 (`chotenfuns: { id: ... }`) | 本插件自己的复合标签 |

键带 `.` 表示嵌套路径 (TabooLib `getDeep` 语义), 不带 `.` 则是顶层扁平键 —— 两种形态共用同一次读取, 不需要区分。

**为什么把外部键放前面**: 外部库生成的物品会带上它们自己的 ID 键, ChoTenFuns 直接读出来就能用于配方、物流与图鉴, 无需额外的兼容层或转换脚本。顺序即优先级, 靠前的键先命中。

**`write-builtin-id`** 控制本插件生成物品时是否写入 `chotenfuns.id`:

- `true` (默认) —— 写入, 保留完整的自我标识, 与旧版本行为一致。
- `false` —— 不写。适合物品完全交由外部物品库标识的部署, 避免两套 ID 并存。

> 关闭写入**不会**影响读取: `id` 列表里仍然有 `chotenfuns.id`, 因此老存档里已经带有该标签的物品不会失去识别。只有新生成的物品才不再写它。

要接入其他物品库, 把它的 ID 键加进 `id` 列表即可, 例如 `my_lib_id`。列表中的空白项会被丢弃, 重复项只保留首次出现的位置; 若列表全部无效或留空, 回退到默认顺序。


---

## 二·六、Sertraline 自动物品源

Sertraline **无需手写清单**: 本插件监听 `SertralineAllFileLoadPostEvent`, 在该事件里调用
`Sertraline.api().getAllItems()`, 把它的全部物品自动注册为一个 ItemBridge 物品源。

```yaml
sertraline:
  # 总开关。false = 不监听 Sertraline 事件, 不注册任何 Sertraline 物品
  enabled: true
  # 是否把 `__` 开头的私人物品也纳入物品源
  #   false (默认) 跳过 (私人物品只在特定玩家上下文成立)
  #   true         全部收录
  include-private: false
```

注册后可直接引用:

```yaml
# 机器配方 / 槽位过滤 / 物流 / 图鉴 里都可用
"items":
  type: sertraline:my_item      # 显式前缀
"other": my_item                # 裸 ID (chotenfuns 物品优先, 找不到再回退 Sertraline)
```

要点:

- **事件驱动**: 每次 Sertraline 完成一轮文件加载 (含 `/sertraline reload`) 都会重新同步,
  新增/改名的物品立刻生效, 不需要重启服务器。
- **`published = false` 也同步**: 该字段表示本轮加载失败、沿用了上一份可用数据,
  此时 `getAllItems()` 拿到的仍是完整且可用的物品表, 所以照样同步。
- **未安装时零影响**: 事件监听器的参数类型是 `Any`, 不引用任何 Sertraline 类;
  TabooLib 找不到事件类时只打一条 warning 并跳过, 不会抛 `NoClassDefFoundError`。
- **构建仍走 ItemBridge**: 本对象只维护"清单"(用于 key 识别与裸 ID 回退),
  key → `ItemStack` 由 ItemBridge 1.0.31 内置的 `sertraline` provider 负责。
- **依赖声明**: `libs/Sertraline-3.13.0.0-api.jar` 以 `compileOnly` 方式声明 (不打包),
  编译时需要它, 运行时由服务端的 Sertraline 提供; 缺这个 jar 也不影响你在别处改代码,
  只要不重新编译引用它的部分即可。
- **身份键**: Sertraline 生成的物品带顶层的 `sertraline_id`, 已默认排在
  `item-predicate.id` 第一位 (见上一节), 所以它们放进机器能被正确识别。


---

## 三、可用在哪里

`<provider>:<id>` 与 `chotenfuns:` / `material:` **完全并列**, 以下位置都支持:

### 机器配方 (代码注册)

```kotlin
MachineRecipe(
    id = "electric_assembler_alloy",
    machineType = "electric_furnace",
    inputs = listOf(
        RecipeItem.of("itemsadder:ruby_dust", 2),   // 外部源物品
        RecipeItem.of("material:iron_ingot"),
    ),
    catalyst = RecipeItem.of("oraxen:catalyst_core"),  // 催化剂同样支持
    output = "chotenfuns:ruby",
    outputAmount = 1,
    byproduct = "material:slag",
    durationTicks = 100L,
    energyCost = 200L,
)
```

输入 / 催化剂 / 产出 (含副产物) 都接受外部源 key。

### 槽位过滤 (代码注册)

```kotlin
MachineUiConfig(
    charRoles = mapOf('I' to SlotRole.INPUT),
    charFilters = mapOf(
        'I' to listOf(
            "itemsadder:ruby_ore",
            "material:iron_ore",
        ),
    ),
)
```

### 物流

物流网络以 key 为单位搬运物品, 外部源物品**可直接进出现有物流体系**, 无需额外配置。
识别与重建都走同一条 key 通路:

- 物品 → key: 先查本插件 NBT 标识, 再按 `priority` 顺序问各外部源, 最后回退原版材质
- key → 物品: 交给对应 provider 构建

### 图鉴配方 (`recipes/*.yml`)

```yaml
ingredients:
  R: "itemsadder:ruby"
  I: "material:iron_ingot"
```

图鉴图标会用外部源真实构建出的物品显示 (带其名称/lore/模型), 与机器配方用的是同一套解析。

---

## 四、支持的物品库

ItemBridge 1.0.31 内置 31 个 provider, 包括:

CraftEngine, ItemsAdder, Oraxen, MMOItems, MythicMobs, NeigeItems, Slimefun, Zaphkiel,
Nexo, Nova, Eco, ExecutableItems, HeadDatabase, HMCCosmetics, MagicGem, PxRpg, Ratziel,
SXItem, AzureFlow, CustomFishing, Sertraline 等。

Provider 名 (key 的前缀) 就是插件名的小写形式, 例如 `itemsadder` / `oraxen` / `mmoitems`。
各库自身的 id 写法 (如 MMOItems 的 `TYPE/ID`) 由该 provider 决定, 本插件原样透传。

---

## 五、行为说明与已知限制

- **构建失败一律返回 null**, 不会抛异常到机器 tick / 物流搬运等热路径。上游 provider
  内部报错会被捕获并打一条 `External item build failed [provider:id]` 告警。
- **物品识别依赖 provider 的 `is`/`id` 实现**。若某个库无法反查自己产出的物品,
  该物品放进机器后会被当成原版物品 (回退 `material:`) —— 这是上游实现决定的,
  不是本插件的解析问题。
- **`isPlainStack` 物流无损校验**: 物流按 key 重建物品, 会丢附魔/改名/损伤等 meta。
  外部源物品只有在其 provider 能无损重建时才能安全参与传输; 带自定义 meta 的物品
  一律不参与传输 (宁可不动, 也不静默降级玩家资产)。
- **`external-items.enabled: false`** 时外部源 key 一律解析失败, 之前用外部源写的配方
  会匹配不到 —— 这属于预期行为, 适合临时禁用某个库排查问题。
- **reload 顺序**: 物品源在插件 ENABLE 阶段 (所有插件加载完毕后) 挂钩一次。
  新增/移除一个物品库插件后需要重启服务器, 而不是 `/ctf reload`。
  Sertraline 是例外 —— 它有自己的加载事件, `/sertraline reload` 后清单会自动重新同步。

---

## 六、开发者接口

`io.github.zzzyyylllty.chotenfun.util.ExternalItemHelper`:

```kotlin
// 初始化 (插件 ENABLE 阶段自动调用)
ExternalItemHelper.init(enabled = true, priority = listOf("itemsadder"))

// 按外部源构建
ExternalItemHelper.build(player, "itemsadder", "ruby_sword")   // 带玩家上下文 (可空)
ExternalItemHelper.buildNoPlayer("oraxen", "my_pickaxe")       // 无玩家上下文, 开销更低

// 查询
ExternalItemHelper.hasProvider("itemsadder")     // 该源是否已挂钩
ExternalItemHelper.has("itemsadder", "ruby_sword") // 该源是否注册了此 id
ExternalItemHelper.identify(itemStack)           // ItemStack -> "provider:id", 识别不出返回 null
ExternalItemHelper.sources()                     // 已挂钩源 (按解析顺序)
```

`io.github.zzzyyylllty.chotenfun.item.ItemKey` —— 统一 key 解析层:

```kotlin
val key = ItemKey.parse("itemsadder:ruby_sword")   // ItemKey.External / ChoTen / Vanilla / Unknown
key?.canonical                                      // 规范化串, 用于配方匹配
key?.build(amount = 4, player = null)               // -> ItemStack?

ItemKeys.keyOf(itemStack)      // ItemStack -> ItemKey (本插件 NBT 优先, 再外部源, 最后原版)
ItemKeys.maxStackOf("itemsadder:ruby_sword")  // 堆叠上限
ItemKeys.isBuildable(key)      // 是否可解析并构建
```

`Unknown` 形态表示"认得这是某个前缀, 但没人能构建它" (源未挂钩 / id 不存在),
与"完全无法识别"区分开, 便于排查配置。

`io.github.zzzyyylllty.chotenfun.item.SertralineItemSource` —— Sertraline 清单:

```kotlin
SertralineItemSource.configure(enabled = true, includePrivate = false)  // 由 config.yml 驱动
SertralineItemSource.sync("manual")        // 立即同步一次, 返回物品数 (未安装返回 -1)
SertralineItemSource.has("ruby_sword")     // 清单里是否有该 id (大小写不敏感)
SertralineItemSource.originalId("ruby_sword") // -> Sertraline 里的原始 id (保留大小写)
SertralineItemSource.ids()                 // 全部 id
```

`ItemKey.parse` 对 `sertraline:<id>` 有一条**特例**: ItemBridge 的 `sertraline` provider
尚未挂钩 (例如 Sertraline 的加载晚于本插件) 时, 只要该 id 已在本清单中, 依然认作外部源;
裸 ID 回退链也在外部源之后、原版材质之前插入了一次 Sertraline 清单查找。
