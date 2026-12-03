# ChoTenFuns 内容清单 (机器 / 物品统计)

> 统计对象: 内置内容由插件在 ENABLE 与 `/ctf reload` 时通过内部 API 注册, 定义集中在
> `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/content/ChoTenContent.kt`
> (纯数据表 `categories` / `items` / `recipeTypes` / `recipes` / `machines` / `machineRecipes`)。
> 随包发布的 `src/main/resources` 已不再包含任何 yml 定义, `dataFolder` 下的 yml 也不再被读取。
> 因此下方数量即服务端启动后实际注册到的条目数。

## 总数速览

| 类别 | 数量 | 来源 |
| --- | ---: | --- |
| **机器** | **10** | `ChoTenContent.machines` |
| **物品** | **17** | `ChoTenContent.items` |
| 机器配方 | 37 | `ChoTenContent.machineRecipes` |
| 图鉴配方 (仅展示, 不实现合成) | 4 | `ChoTenContent.recipes` |
| 物品分类 | 5 | `ChoTenContent.categories` |
| 配方类型 | 4 | `ChoTenContent.recipeTypes` |

**合计: 10 台机器 + 17 个物品 (另有 37 条机器配方 / 4 条图鉴配方 / 5 个分类 / 4 种配方类型)。**

> 注: 图鉴配方仅读取 + 图鉴展示, 不实现实际合成; 配方类型同样仅用于图鉴展示。
> 5 个分类不是物品, 独立计数。

---

## 一、机器 (10 台)

### 示例机器 (2 台)

| ID | 名称 | 分组 | capacity | max-draw | idle-drain | idle-timeout | auto-output |
| --- | --- | --- | ---: | ---: | ---: | ---: | --- |
| `electric_furnace` | 电炉 | electric_furnace | 5000 | 40 | 1 | 1200 | false |
| `electric_crusher` | 电力破碎机 | electric_crusher | 10000 | 60 | 2 | 600 | (默认) |

### 基础机器产线 (3 台)

| ID | 名称 | 分组 | capacity | max-draw | idle-drain | idle-timeout | auto-output |
| --- | --- | --- | ---: | ---: | ---: | ---: | --- |
| `electric_grinder` | 电力磨粉机 | electric_grinder | 10000 | 60 | 2 | 600 | true |
| `electric_compressor` | 电力压缩机 | electric_compressor | 8000 | 80 | 2 | 600 | true |
| `electric_assembler` | 电力装配台 | electric_assembler | 20000 | 120 | 4 | 1200 | true |

### 电力机器 (发电类, 5 台)

| ID | 名称 | type | 电能角色 | generation | capacity | max-draw |
| --- | --- | --- | --- | ---: | ---: | ---: |
| `coal_generator` | 燃煤发电机 | `fuel` | 发电 | 20 | 0 | — |
| `fuel_generator` | 燃油发电机 | `dynamic_fuel` | 发电 | 10 (兜底) | 0 | — |
| `solar_generator` | 太阳能发电机 | `solar` | 发电 | 8 (晴天正午) | 0 | — |
| `water_collector` | 大气集水器 | `material_generator` | 用电 | — | 4000 | 30 |
| `arc_furnace` | 电弧炉 | `variable` | 用电 | — | 30000 | 200 |

### 机器类型 (plan/电力机器.md)

`type` 段决定机器的电能行为; 省略时默认 `standard`。类型可由 `MachineTypeRegistry.register` 动态扩展。

| type | 语义 | 配方 | 电能 |
| --- | --- | --- | --- |
| `standard` (标准机器) | 输入输出按配方, 耗电固定 | 必需 | 耗电 = 配方 `energy` |
| `variable` (可变耗能机器) | 输入输出按配方, 耗电动态 | 必需 | 耗电 = 配方 `energy` (逐 tick) |
| `material_generator` (材料生成器) | 只输出物品 | 可无 `inputs` | 耗电 = 配方 `energy` |
| `solar` (太阳能发电机) | 上方无完整方块遮挡才工作 | 无 | 发电 = `energy.solar` 按世界/亮度折算 |
| `fuel` (标准发电机) | 烧燃料, 发电量固定 | 无 | 发电 = `energy.generation` |
| `dynamic_fuel` (可变发电机) | 烧燃料, 发电量随燃料变 | 无 | 发电 = `fuels[].generation` |

- **燃料表** `fuels`: 每个条目 `burn-ticks` (燃烧时长, 单位 ChoTen tick)、可选 `generation`、`output`/`output-amount` (燃尽产出)、`byproduct`/`byproduct-amount` (副产物)。
- **太阳能** `energy.solar`: `night-factor` (夜晚系数) + `world-factors` (按世界 ID 的倍率, 支持 `*` 通配)。亮度由宿主按天空光等级折算。
- **物品标签**: 槽位 `filters` 与 `fuels` 的 key 支持 `#namespace:tag` 形式匹配原版物品标签, 例如 `"#minecraft:coals"`。

### 产线定位

- **破碎机** `electric_crusher`: 原矿/锭 → 粉 (副产物槽 `P: byproduct`)
- **磨粉机** `electric_grinder`: 矿石 → 2x 粉; 粉 → 更细粉+副产
- **压缩机** `electric_compressor`: 粉 → 锭 (免熔炼), 锭 → 板, 板+粉 → 齿轮
- **电炉** `electric_furnace`: 矿石 → 锭 (传统线, 与磨粉线并列)
- **装配台** `electric_assembler`: 板 + 粉 + 电路 → 强化齿轮 / 高级电路 / 红宝石套装件 (双输入格 A+B)
- **燃煤发电机** `coal_generator`: 煤/木炭/煤炭块/烈焰棒/岩浆桶 → 电 (烈焰棒副产烈焰粉, 岩浆桶还空桶)
- **燃油发电机** `fuel_generator`: 燃料发电量各不相同 (煤 20 / 烈焰棒 40 / 岩浆桶 60 每 tick)
- **太阳能发电机** `solar_generator`: 白天发电、夜晚停摆, 主世界 ×1.0 / 末地 ×0.5 / 下界 ×0.0
- **大气集水器** `water_collector`: 纯耗电产水 (无输入配方) —— 材料生成器示例
- **电弧炉** `arc_furnace`: 高耗能快冶炼 (每 tick 160~240 电) —— 可变耗能机器示例

> 方块本体由外部 CraftEngine 定义, 通过 `behavior.type: chotenfun:machine` + `machine: <id>` 接入; 本插件只注册行为类型与机器内容, 不提供方块 ID / 模型 / 材质。

---

## 二、物品 (17 个, `ChoTenContent.items`)

### 红宝石系列 (5)

| ID | 名称 | material | category | 备注 |
| --- | --- | --- | --- | --- |
| `ruby_sword` | 红宝石之剑 | NETHERITE_SWORD | weapons | glint, unbreakable, CMD 1001 |
| `ruby_pickaxe` | 红宝石镐 | NETHERITE_PICKAXE | tools | glint |
| `ruby` | 红宝石 | RED_DYE | materials | |
| `ruby_chunk` | 红宝石碎块 | REDSTONE | materials | |
| `ruby_stew` | 红宝石炖汤 | SUSPICIOUS_STEW | food | amount: 1 |

### 粉类中间产物 (5)

| ID | 名称 | material | category |
| --- | --- | --- | --- |
| `iron_dust` | 铁粉 | GUNPOWDER | materials |
| `gold_dust` | 金粉 | GLOWSTONE_DUST | materials |
| `dust_dust` | 石英粉 | SUGAR | materials |
| `copper_dust` | 铜粉 | RED_SAND | materials |
| `netherite_scrap_dust` | 远古碎屑粉 | BROWN_DYE | materials |

### 板类 (3)

| ID | 名称 | material | category |
| --- | --- | --- | --- |
| `iron_plate` | 铁板 | IRON_INGOT | materials |
| `gold_plate` | 金板 | GOLD_INGOT | materials |
| `copper_plate` | 铜板 | COPPER_INGOT | materials |

### 零件与电路 (4)

| ID | 名称 | material | category | 备注 |
| --- | --- | --- | --- | --- |
| `iron_gear` | 铁齿轮 | SHEARS | materials | |
| `advanced_gear` | 强化齿轮 | FLOWER_BANNER_PATTERN | materials | glint |
| `circuit_basic` | 基础电路 | REPEATER | materials | |
| `circuit_advanced` | 高级电路 | COMPARATOR | materials | glint |

> 判定方式: NBT `chotenfuns.id` = 物品 ID (ItemTag)。字段支持 `material` / `name` / `lore` / `category` / `item-model` / `custom-model-data` / `glint` / `unbreakable` / `amount`。

---

## 三、机器配方 (38 条)

### 示例配方 (7 条)

| 配方 ID | 机器 | 输入 | 输出 | duration | energy |
| --- | --- | --- | --- | ---: | ---: |
| `electric_furnace_smelt_iron` | electric_furnace | material:iron_ore | material:iron_ingot | 100 | 200 |
| `electric_furnace_smelt_gold` | electric_furnace | material:gold_ore | material:gold_ingot | 100 | 200 |
| `electric_furnace_smelt_copper` | electric_furnace | material:copper_ore | material:copper_ingot | 120 | 240 |
| `electric_furnace_smelt_sand` | electric_furnace | material:sand | material:glass | 80 | 120 |
| `electric_furnace_smelt_ruby` | electric_furnace | chotenfuns:ruby_chunk*4 | chotenfuns:ruby | 200 | 800 |
| `electric_crusher_iron` | electric_crusher | material:iron_ingot | material:raw_iron (+副产 gravel) | 60 | 120 |
| `electric_crusher_cobblestone` | electric_crusher | material:cobblestone | material:gravel | 40 | 60 |

### 基础产线配方 (20 条)

**磨粉机 (7)**

| 配方 ID | 输入 | 输出 | duration | energy |
| --- | --- | --- | ---: | ---: |
| `electric_grinder_iron` | material:iron_ore | chotenfuns:iron_dust ×2 | 40 | 160 |
| `electric_grinder_gold` | material:gold_ore | chotenfuns:gold_dust ×2 | 40 | 160 |
| `electric_grinder_copper` | material:copper_ore | chotenfuns:copper_dust ×2 | 40 | 160 |
| `electric_grinder_quartz` | material:quartz_block | material:quartz ×4 | 40 | 120 |
| `electric_grinder_blaze` | material:blaze_rod | material:blaze_powder ×2 | 40 | 120 |
| `electric_grinder_bone` | material:bone | material:bone_meal ×5 | 30 | 80 |
| `electric_grinder_amethyst` | material:amethyst_shard | material:quartz | 60 | 160 |

**压缩机 (8)**

| 配方 ID | 输入 | 输出 | duration | energy |
| --- | --- | --- | ---: | ---: |
| `electric_compressor_iron_ingot` | chotenfuns:iron_dust*2 | material:iron_ingot | 30 | 120 |
| `electric_compressor_gold_ingot` | chotenfuns:gold_dust*2 | material:gold_ingot | 30 | 120 |
| `electric_compressor_copper_ingot` | chotenfuns:copper_dust*2 | material:copper_ingot | 30 | 120 |
| `electric_compressor_iron_plate` | material:iron_ingot*2 | chotenfuns:iron_plate | 40 | 200 |
| `electric_compressor_gold_plate` | material:gold_ingot*2 | chotenfuns:gold_plate | 40 | 200 |
| `electric_compressor_copper_plate` | material:copper_ingot*2 | chotenfuns:copper_plate | 40 | 200 |
| `electric_compressor_coal_block` | material:coal*9 | material:coal_block | 60 | 100 |
| `electric_compressor_snow_block` | material:snowball*4 | material:snow_block | 30 | 60 |

**装配台 (5)**

| 配方 ID | 输入 A + B | 输出 | duration | energy |
| --- | --- | --- | ---: | ---: |
| `electric_assembler_iron_gear` | iron_plate*2 + iron_ingot*2 | chotenfuns:iron_gear | 80 | 400 |
| `electric_assembler_advanced_gear` | iron_gear*2 + circuit_basic | chotenfuns:advanced_gear | 160 | 1200 |
| `electric_assembler_circuit_basic` | copper_ingot*2 + redstone*2 | chotenfuns:circuit_basic ×2 | 100 | 500 |
| `electric_assembler_circuit_advanced` | circuit_basic*2 + ruby | chotenfuns:circuit_advanced | 200 | 1500 |
| `electric_assembler_ruby_sword_core` | ruby*2 + advanced_gear | material:netherite_scrap (+副产 experience_bottle ×2) | 240 | 2000 |

> 时长/能量按 **ChoTen tick** 计 (`machine.ctick-interval` 默认 10 MC 刻), 即 `duration: 40` = 40 轮 = 默认配置下 20 秒。

### 电力配方 (10 条)

发电机 (`fuel` / `dynamic_fuel`) **不需要配方** —— 燃料、时长、发电量与产出全部写在机器定义的 `fuels` 段。

**大气集水器 (2) — 材料生成器, 无输入配方示例**

| 配方 ID | 输入 | 输出 | duration | energy |
| --- | --- | --- | ---: | ---: |
| `water_collector_water` | (无) | material:water_bucket | 200 | 25 |
| `water_collector_snow` | material:ice | material:snowball ×8 | 60 | 15 |

**电弧炉 (8) — 可变耗能机器**

| 配方 ID | 输入 | 输出 | duration | energy |
| --- | --- | --- | ---: | ---: |
| `arc_furnace_iron` | material:iron_ore | material:iron_ingot | 30 | 180 |
| `arc_furnace_gold` | material:gold_ore | material:gold_ingot | 30 | 180 |
| `arc_furnace_copper` | material:copper_ore | material:copper_ingot | 30 | 160 |
| `arc_furnace_dust_iron` | chotenfuns:iron_dust | material:iron_ingot | 20 | 120 |
| `arc_furnace_dust_gold` | chotenfuns:gold_dust | material:gold_ingot | 20 | 120 |
| `arc_furnace_dust_copper` | chotenfuns:copper_dust | material:copper_ingot | 20 | 100 |
| `arc_furnace_glass` | material:sand | material:glass | 15 | 80 |
| `arc_furnace_plate` | material:iron_ingot + material:coal | chotenfuns:iron_plate ×2 | 80 | 240 |

> `arc_furnace_plate` 额外使用 `production-per-tick: 4` 演示低产速配方的批量攒产 (默认 1)。

---

## 四、图鉴配方 (4 条, `ChoTenContent.recipes`, 仅展示不实现)

| 配方 ID | type | 写法 | 原料 |
| --- | --- | --- | --- |
| `ruby_sword` | crafting_table | pattern `" R / R / I "` | R=chotenfuns:ruby, I=STICK |
| `ruby_pickaxe` | crafting_table | pattern `"RRR/ I / I "` | R=chotenfuns:ruby, I=STICK |
| `ruby` | ruby_forge | ingredients | ruby_chunk ×4 |
| `ruby_stew` | furnace | ingredients | ruby_chunk + BOWL |

---

## 五、物品分类 (5, `ChoTenContent.categories`)

| ID | 名称 | material | slot | priority |
| --- | --- | --- | ---: | ---: |
| `weapons` | 武器 | DIAMOND_SWORD | 10 | 1 |
| `tools` | 工具 | IRON_PICKAXE | 11 | 2 |
| `materials` | 材料 | IRON_INGOT | 12 | 3 |
| `food` | 食物 | COOKED_BEEF | 13 | 4 |
| `other` | 其他 | CHEST | 15 | 99 |

## 六、配方类型 (4, `ChoTenContent.recipeTypes`)

| ID | 名称 | material |
| --- | --- | --- |
| `crafting_table` | 工作台 | CRAFTING_TABLE |
| `furnace` | 熔炉 | FURNACE |
| `smithing_table` | 锻造台 | SMITHING_TABLE |
| `ruby_forge` | 红宝石锻造炉 | BLAST_FURNACE (标注 "即将推出", 目前仅展示) |

---

## 七、菜单 (5, `menus/` 下 YML 文件)

界面已从 `config.yml` 独立到 `plugins/ChoTenFuns/menus/`, 详见 [`README-menu.md`](README-menu.md)。

| 菜单 ID | 文件 | 行数 | 用途 |
| --- | --- | ---: | --- |
| `guide_main` | `menus/guide/main.yml` | 6 | 图鉴主菜单 (分类列表, 21 格/页) |
| `guide_category` | `menus/guide/category.yml` | 6 | 分类内物品列表 (27 格/页) |
| `guide_item` | `menus/guide/item.yml` | 6 | 物品详情 + 3x3 配方展示 |
| `machine` | `menus/machine/default.yml` | 6 | 机器界面 (所有机器共用, 可被 `ui.menu` 覆盖) |
| `cargo_terminal` | `menus/cargo/terminal.yml` | 6 | 物流终端 (36 格/页) |

槽位角色分布:

| 菜单 | 主要角色 |
| --- | --- |
| `guide_main` | `guide-category` x21, `page-info`, `prev-page`, `next-page`, `close`, `decoration` |
| `guide_category` | `guide-item` x27, `page-info`, `prev-page`, `next-page`, `back`, `close` |
| `guide_item` | `recipe-slot` x9, `recipe-result`, `recipe-type`, `arrow`, `guide-item-display`, `back`, `close` |
| `machine` | `machine-info`, `machine-progress`, `machine-energy`, `machine-status`, `machine-pause`, `machine-redstone`, `machine-auto-output` |
| `cargo_terminal` | `cargo-item` x36, `cargo-info`, `prev-page`, `next-page`, `close` |

> 角色之外的格子由 `items.border` 装饰铺满, 布局里每个格子都必须声明角色
> (否则游戏里会露出空槽, 测试 `bundled menus cover every slot` 会拦住这种配置)。

---

## 附: 分类归属统计

| category | 物品数 | 物品 ID |
| --- | ---: | --- |
| weapons | 1 | ruby_sword |
| tools | 1 | ruby_pickaxe |
| materials | 14 | ruby, ruby_chunk, iron_dust, gold_dust, dust_dust, copper_dust, netherite_scrap_dust, iron_plate, gold_plate, copper_plate, iron_gear, advanced_gear, circuit_basic, circuit_advanced |
| food | 1 | ruby_stew |
| other | 0 | (作为未分类兜底分类, 无显式物品) |
| **合计** | **17** | |

---

*统计依据: `project/common/src/main/kotlin/io/github/zzzyyylllty/chotenfun/content/ChoTenContent.kt` 的纯数据表*
*统计方式: 计数 `ChoTenContent` 中各纯数据表的元素个数; 与 `ChoTenContentTest` 的断言一一对应*
