# 菜单配置 (menus/)

菜单已经从 `config.yml` 里**完全独立**出来, 全部放在:

```
plugins/ChoTenFuns/menus/
├── _readme.yml              完整语法速查 (纯注释, 不会被加载)
├── guide/
│   ├── main.yml             图鉴主菜单 (分类列表)          -> guide_main
│   ├── category.yml         分类内物品列表                -> guide_category
│   └── item.yml             物品详情 / 配方               -> guide_item
├── machine/
│   └── default.yml          机器界面 (所有机器共用)       -> machine
└── cargo/
    └── terminal.yml         物流终端                     -> cargo_terminal
```

改完后执行 `/ctf reload` 即时生效 (不必重启)。

---

## 1. 为什么拆出来

老版本把菜单写死在 `config.yml` 的 `menu:` 与 `machine.ui:` 段里, 于是:

- 只能改**文本**, 改不了**布局** (槽位是代码里写死的常量);
- 只能改**材质**, 改不了 `item-model` / `custom-model-data` / 附魔光效;
- 图鉴、机器、物流三套界面各用一套互不兼容的配置写法;
- 想加一个新菜单 (商店入口、规则页) 必须写代码。

现在一个菜单 = 一个 yml 段落:

```yaml
id: guide_main
type: chest
rows: 6
title: "<#6d6d76>物品图鉴 <#6fb3b0>分类"

items:                      # 物品模板 (材质/文本/item-model)
  border:
    material: material:black_stained_glass_pane
    name: " "

layout:                     # 布局字符网格 (和 taboowiki 的 map() 一一对应)
  - "#########"
  - "#CCCCCCC#"

chars:                      # 字符 -> 槽位角色
  "#": border
  C: guide-category
```

---

## 2. 取值顺序 (向后兼容)

```
menus/ 下的文件  >  MenuDefaults 内置兜底 (代码里)
```

- `menus/` 里的文件被删掉时, 内置兜底会自动接管 —— 服务器不会因为删错文件就打不开
  `/chotenfun` 或机器界面。
- 文件加载后会在启动/reload 时做一次静态校验 (`MenuApi.validateAndWarn`),
  槽位越界、引用不存在的模板、布局字符没被使用等问题都会在控制台直接指出。
- 手动检查: `/ctfdebug menu check`。

---

## 3. 文件能怎么写

### 3.1 一个文件一个菜单 (最常用)

文件名推导 id: `menus/guide/main.yml` -> `guide_main`。也可以显式写 `id:` 覆盖。

### 3.2 一个文件多个菜单

```yaml
menus:
  shop_main:  { title: "...", layout: [...] }
  shop_detail: { title: "...", layout: [...] }
```

### 3.3 子菜单 (自动继承父级 items)

```yaml
id: shop
items:
  border: { material: black_stained_glass_pane, name: " " }
sub-menus:
  detail:                 # -> shop_detail, 自动带上 border
    title: "详情"
    layout: ["###"]
```

### 3.4 可嵌套文件夹

`menus/seasonal/halloween/shop.yml` -> `seasonal_halloween_shop`。
不同文件夹下的同名文件不会互相覆盖。

---

## 4. 物品模板 (`items`)

```yaml
items:
  back:
    material: material:arrow
    name: "<#6fb3b0>返回"
    lore:
      - "<#9a9aa2>点击返回上一级"
    item-model: "chotenfuns:item/gui/back"   # 1.21.2+
    custom-model-data: 1001                  # 低版本回退
    amount: 1
    glint: false
    unbreakable: false
    damage: 0
```

### 4.1 `material` 支持四种来源

| 写法 | 含义 |
|---|---|
| `diamond` / `material:diamond` | 原版材质 (大小写不敏感) |
| `chotenfuns:ruby_chip` | 本插件的自定义物品 (走 ItemManager, 保留 NBT 标识) |
| `itemsadder:ruby_sword` | 外部物品源 (ItemBridge 注册的任何前缀) |
| `#minecraft:wool` | 物品标签 (取第一个能构建的材质) |

### 4.2 `item-model` 与 `custom-model-data`

- `item-model` 是 1.21.2+ 的资源包模型路径 (如 `chotenfuns:item/gui/back`), 通过反射设置,
  低版本服务端会自动跳过并记一条 warning, **不会崩服**。
- `custom-model-data` 是传统做法, 两者可以同时写 (新版用模型、老版本读 CMD)。
- 也可以写 `item_model` / `model-path` / `cmd` 等等价键名。

### 4.3 CraftEngine 风格写法

习惯 CraftEngine 的服主可以直接照抄:

```yaml
items:
  back:
    material: arrow
    data:
      item_name: "<#6fb3b0>返回"
      lore: ["<#9a9aa2>点击返回"]
```

`data.item_name` / `data.lore` / `data.custom_model_data` 都会被识别。

### 4.4 文本占位符

`name` / `lore` / `title` 里都能用 `%...%`:

| 占位符 | 图鉴 | 机器 | 物流 |
|---|---|---|---|
| `%page%` `%max%` | ✓ | | ✓ |
| `%count%` | 分类数/物品数 | | 物品种类 |
| `%total%` | | | 物品总量 |
| `%category%` `%item%` | ✓ | | |
| `%machine%` `%machine-id%` `%machine-type-name%` | | ✓ | |
| `%status%` `%status-name%` `%state-icon%` | | ✓ | |
| `%progress%` `%progress-bar%` `%time%` `%recipe%` | | ✓ | |
| `%energy%` `%max-energy%` `%energy-bar%` `%grid%` `%grid-max%` | | ✓ | |
| `%idle%` `%idle-drain%` `%redstone%` `%auto-output%` | | ✓ | |
| `%amount%` `%key%` | | | ✓ |

文本先做占位符替换, 再走 MiniMessage (兼容 `&c` / `§c` 老式颜色码), 名称与描述一律关闭斜体。

---

## 5. 布局 (`layout` + `chars` / `slots`)

```yaml
layout:
  - "#########"
  - "#CCCCCCC#"
  - "##P##H##N"

chars:
  "#": border
  C: guide-category
  P: prev-page
  H: close
  N: next-page
```

- 每行最多 9 字符 (超出部分忽略), 行数 = 库存行数。
- **同一个字符可以出现多次**, 它们共享同一份声明 (和 TabooLib `map()` 完全一致)。
- **空格表示留白**: 该格不渲染任何东西。想让整页填满就都写字符。
- `row-offset: 2` 可以让布局从第 3 行开始排 (给顶部留出机器槽位)。
- 需要绝对槽位时用 `slots:`, 它**优先级高于** `chars`:

```yaml
slots:
  4:  { role: decoration, item: info }     # 数字键 = 绝对槽位 0..53
  X:  { role: close, item: close }         # 字符键 = 覆盖 chars 里的 X
```

一个格子可以单独覆盖外观 (不必新建模板):

```yaml
slots:
  4:
    role: decoration
    item: info
    name: "<#e4e4e8>单独改名字"
    lore: ["<#6d6d76>只影响这一格"]
    item-model: "chotenfuns:item/gui/special"
```

---

## 6. 角色表

菜单文件只负责"这格是什么", 具体内容由代码按角色填充。

### 通用

| 角色 | 别名 | 说明 |
|---|---|---|
| `empty` | `none` `blank` | 空槽 |
| `border` | `frame` `fill` `glass` | 装饰边框 |
| `decoration` | `display` `icon` | 纯展示 |
| `prev-page` | `prev` `previous` | 上一页 |
| `next-page` | `next` | 下一页 |
| `page-info` | `page` `pageinfo` | 页码 |
| `back` | `return` | 返回 |
| `close` | `exit` `quit` | 关闭 |
| `open` | `menu` | 打开其他菜单 |
| `command` | `cmd` | 执行指令 |

### 图鉴 (`guide_*`)

| 角色 | 说明 |
|---|---|
| `guide-category` | 本页第 n 个分类 (页大小 = 该角色的格子数) |
| `guide-item` | 本页第 n 件物品 |
| `guide-item-display` | 当前物品大图 |
| `recipe-slot` | 配方原料格 (行优先填 1..9) |
| `recipe-result` | 配方产物格 |
| `recipe-type` | 配方类型图标 |
| `recipe-missing` | 无配方占位 |
| `arrow` | 箭头 |

### 机器 (`machine`)

| 角色 | 说明 |
|---|---|
| `machine-slot` | 真实容器槽 (可放/取) |
| `machine-progress` | 进度 |
| `machine-energy` | 能量 |
| `machine-status` | 状态 |
| `machine-info` | 信息面板 |
| `machine-pause` | 暂停/继续 |
| `machine-redstone` | 红石模式 |
| `machine-auto-output` | 自动输出 |

### 物流 (`cargo_terminal`)

| 角色 | 说明 |
|---|---|
| `cargo-item` | 物品格 |
| `cargo-info` | 信息按钮 |

> 想一页显示更多物品? 直接把 `cargo-item` 铺满 45 格即可, 页大小自动跟着变。

---

## 7. 点击动作 (`action` / `actions`)

单行写法:

```yaml
slots:
  B:
    role: decoration
    item: shop-button
    action: "menu: shop_main"
```

可用的单行动作:

| 写法 | 效果 |
|---|---|
| `close` / `back` / `next-page` / `prev-page` / `refresh` | 内置动作 |
| `menu: <id>` | 打开另一个菜单 |
| `menu: guide_category#weapons` | 带参数的菜单 (分类 id) |
| `player-command: spawn` | 玩家身份执行 |
| `console-command: say hi` | 控制台身份执行 |
| `give: material:diamond 4` | 给物品 |
| `message: <green>你好` | 发消息 |
| `sound: minecraft:ui.button.click` | 播音效 |

完整写法:

```yaml
action:
  type: player-command
  commands: ["spawn", "hat"]
  message: "<green>已传送"
  sound: "minecraft:entity.enderman.teleport"
  permission: "chotenfuns.shop"
```

多行动作会串成一条链 (按顺序执行):

```yaml
slots:
  Buy:
    action:
      - "message: <green>购买成功"
      - "console-command: give %player% diamond 1"
      - "close"
```

角色级默认动作 (`actions:`) 可以省掉逐格书写:

```yaml
actions:
  close: close
  back: "menu: guide_main"
```

---

## 8. 每台机器单独一套皮肤

`machines/*.yml` 里给某台机器指向别的菜单:

```yaml
solar_panel:
  ui:
    menu: machine_solar      # -> menus/machine/solar.yml 的 id
```

没写的机器统一用 `machine` 菜单。**机器容器槽的位置仍然由机器自己的 `ui.layout` 决定**
(那才对应真实库存), 菜单只决定动态图标放哪、长什么样。

机器菜单的额外能力:

```yaml
bar-length: 30              # 进度条/能量条字符数 (4..64)
progress-running: ...       # 按状态切模板: -running / -off / -idle
status-running: ...         # 状态图标按 MachineStatus.key 分档
pause-paused: ...           # 按钮按开关状态分档
auto-output-on: ...
status:                     # 覆盖状态名/图标 (代码里的默认值可被替换)
  running:
    status-name: "满负荷运转"
    state-icon: "⚡"
```

---

## 9. 命令

```
/ctfdebug menu                摘要 (每个菜单的角色统计 + 来源文件)
/ctfdebug menu list           列出全部菜单
/ctfdebug menu show <id>      用字符网格打印某个菜单的布局
/ctfdebug menu check          校验全部菜单
/ctfdebug menu reload         只重载 menus/
/ctfdebug menu open <id>      直接打开一个纯配置菜单
```

`show` 输出示例:

```
menu 'guide_main' (chest), 6 x 9, title=...
       0   1   2   3   4   5   6   7   8
 0  [#] [#] [#] [#] [#] [#] [#] [#] [#]
 1  [#] [C] [C] [C] [C] [C] [C] [C] [#]
 ...
legend: #=border, C=guide-category, P=prev-page, H=close, N=next-page
```

---

## 10. 纯配置菜单 (不写代码)

不带动态内容的菜单 (商店入口、规则页、导航页) 直接用 `menu open` 或
`MenuOpener.open(player, id)` 打开, 代码侧不需要任何配合:

```yaml
id: rules
type: chest
rows: 3
title: "<#6fb3b0>服务器规则"
items:
  border: { material: gray_stained_glass_pane, name: " " }
  book:   { material: written_book, name: "<#e4e4e8>规则", lore: ["<#9a9aa2>请仔细阅读"] }
  ok:     { material: lime_dye, name: "<#7fa87a>我已阅读", item-model: "chotenfuns:item/gui/ok" }
layout:
  - "#########"
  - "#   B   #"
  - "###O#####"
chars:
  "#": border
  B: { role: decoration, item: book }
  O: { role: close, item: ok }
```

`type` 支持 `chest` / `hopper` / `anvil`。

---

## 11. Java API

```kotlin
// 读
val menu = MenuApi.get("guide_main")
val slots = menu?.slots                       // 展开后的格子 (角色/物品/动作)
val dynamic = MenuApi.firstWithRole(MenuSlotRole.MACHINE_PROGRESS)

// 打开
MenuOpener.open(player, "rules")

// 运行时注册 (reload 时同 id 的文件会覆盖)
MenuApi.register(myDefinition)
MenuApi.unregister("my_menu")

// 校验 / 打印
MenuApi.validate(menu).forEach { logger.warning(it) }
MenuApi.draw(menu).forEach { logger.info(it) }

// 只重载菜单
MenuApi.reload()
```

构建物品:

```kotlin
val stack = MenuItemFactory.build(
    template = MenuItemTemplate(
        id = "my-icon",
        material = "chotenfuns:ruby_chip",
        name = "<#6fb3b0>红宝石",
        lore = listOf("<#9a9aa2>数量 %amount%"),
        itemModel = "chotenfuns:item/gui/ruby",
    ),
    placeholders = mapOf("amount" to "3"),
)
```

---

## 12. 故障排查

| 现象 | 原因 / 处理 |
|---|---|
| 菜单里出现空槽 | 布局有空格或没铺满页; `/ctfdebug menu show <id>` 看缺哪格 |
| 材质是石头 | `material` 拼错或引用了不存在的物品 key; 控制台有 warning |
| `item-model` 不生效 | 服务端 < 1.21.2, 控制台会提示一次; 改用 `custom-model-data` |
| 改了文件没生效 | `menus/` 目录是首次启动释放的, 之后**只读不覆盖**; 执行 `/ctf reload` |
| 点格子没反应 | 该格角色是 `decoration`/`border` (只展示), 或需要写 `action:` |
| 机器按钮位置不对 | 机器容器槽由 `machines/*.yml` 的 `ui.layout` 决定, 菜单只放动态图标 |
| 整个菜单不见了 | 执行 `/ctfdebug menu check` / 看控制台 `[ChoTenFuns]` warning |

---

## 13. 与 TabooLib chest-menu 的对应关系

菜单文件的写法刻意贴着 taboowiki 的 `chest-menu` 教程, 方便照文档迁移:

| TabooLib DSL | 菜单文件 |
|---|---|
| `rows(6)` | `rows: 6` |
| `map("###", "#I#")` | `layout: ["###", "#I#"]` |
| `set('#', item)` | `chars: { "#": border }` + `items.border` |
| `set('#', item) { ... }` | `slots: { "#": { item: x, action: "..." } }` |
| `onClick(lock = true)` | 由宿主按角色统一处理 (翻页/关闭/按钮) |
| `onBuild { }` / `onClose { }` | 宿主代码挂在动态角色上 (机器/图鉴/物流) |
| `PageableChest` | 手写翻页 (各菜单的 `page-info`/`prev-page`/`next-page`) |

> 没有用 `PageableChest`: 它的虚拟化在若干服务端版本上关闭回调时机不一致,
> 而机器/物流界面必须精确控制"哪一格回写", 因此统一手写翻页。
