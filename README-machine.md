# ChoTenFuns 电力机器系统

方块本体是外部 CraftEngine 方块定义, ChoTenFuns 只注册行为类型与机器内容。

## 1. 把一个 CE 方块接入机器系统

```yaml
# CE 方块定义 (blocks/*.yml)
behavior:
  type: chotenfun:machine
  machine: electric_furnace   # 机器定义 id (由内部 API 注册, 见第 2 节)
  node_type: consumer         # 可选: 电网角色, 默认 consumer; none = 不接电网
  power_distance: 8           # 可选: 电网连接距离 (默认 power.default-power-distance)
```

行为类型在插件 LOAD 阶段注册, 早于 CE 解析方块配置; `power.enabled: false` 时机器仍可用 (只是永远取不到电网电)。

## 2. 机器定义

机器支持 **两种注册形式**, 可以混用:

1. **文件注册** (内置示例全部采用): 插件在 ENABLE 与 `/ctf reload` 时递归扫描
   `plugins/ChoTenFuns/machines/` 下全部 `*.yml` / `*.yaml` (**支持任意层级文件夹
   嵌套**, 首次启动会从 jar 释放内置示例)。**每个文件的根节点就是一台机器**,
   因此一个文件可以声明任意多台机器:

   ```yaml
   # machines/electric.yml
   electric_furnace:                      # 根节点 = 机器 id
     name: "<#c2a06a>电炉"
     ...                                  # 见下方字段
     recipes: { ... }                     # 机器配方挂在机器节点下 (见 §3)
   electric_crusher:
     name: "<#c2a06a>粉碎机"
     ...
   ```

2. **API 注册**: 外部插件运行时调用
   `MachineContentLoader.registerMachines(definitions)` 或
   `MachineApi.registerMachine(definition)` 追加机器。

reload 语义: 文件注册的内容每次 reload 全量重读; 上一轮从文件加载、本轮已消失
的 id 会被**注销** (删文件 = 删机器)。API 注册的条目不受影响, 但与文件同 id 时
文件覆盖 API。

### 2.1 文件注册: 字段说明

```yaml
electric_furnace:                        # 根节点 = 机器 id
  name: "<#c2a06a>电炉"
  type: standard                         # 机器类型 (见 2.2), 省略默认 standard
  group: electric_furnace                # 配方分组 (默认同 id)
  energy:                                # 能量字段 (也可顶层平铺: max-draw: 40)
    capacity: 5000                       # 内部缓存电力上限 (B)
    max-draw: 40                         # 每 tick 最大从电网取电 (B)
    idle-drain: 1                        # 待机消耗 (B/tick), 0 = 无
    idle-timeout: 1200                   # 空闲多久后自动休眠 (tick), 0 = 永不
  auto-output: false                     # 是否显示自动输出开关 (物流预留)
  comparator-fill: energy                # 比较器输出模式 (默认 energy)
  ui:
    rows: 3                              # 界面行数 (省略取布局行数)
    title: "<#6d6d76>电炉 <#c2a06a>%machine%"
    layout:                              # 布局; 字符 -> 槽位角色 (char-roles) / 图标
      - "#########"
      - "#I#X#O#WS"
      - "#####N#KR"
    char-roles:                          # 布局字符的角色覆盖 (合并进默认映射)
      I: input
      O: output
      X: display
    char-filters:                        # 布局字符的槽位过滤
      I: ["material:iron_ore", "material:gold_ore"]
    row-offset: 0                        # 布局首行对应的库存行 (0 基)
    progress-char: X                     # 进度图标 (默认 X; 空串/none = 禁用)
    energy-char: W                       # 能量图标 (默认 W)
    status-char: S                       # 状态图标 (默认 S)
    info-char: N                         # 信息面板 (默认 N)
    pause-char: K                        # 暂停按钮 (默认 K)
    redstone-char: R                     # 红石模式按钮 (默认 R)
    auto-output-char: A                  # 自动输出按钮 (默认 A)
  slots:                                 # 显式槽位 (与 ui 布局叠加, 显式优先)
    - { index: 11, role: input, filter: ["material:iron_ore"] }
```

槽位角色: `input` `output` `fuel` `energy` `upgrade` `catalyst` `byproduct` `container` `display` `locked`。`display`/`locked` 不可放入/取出。

### 2.2 机器类型 (`type`, 见 `plan/电力机器.md`)

所有机器都有 `capacity` (可储存的能量)。`type` 段决定电能行为, **省略时默认 `standard`**;

| type | 语义 | 配方 | 电能行为 |
| --- | --- | --- | --- |
| `standard` | 标准机器 | 必需 | 用电; 耗电按配方 `energy` 固定 |
| `variable` | 可变耗能机器 | 必需 | 用电; 耗电随配方动态 (`energy` 即每 tick 耗电) |
| `material_generator` | 材料生成器 | 可无 `inputs` | 用电; 只输出物品 |
| `solar` | 太阳能发电机 | 不需要 | 发电; 上方不能有完整方块遮挡 |
| `fuel` | 标准发电机 | 不需要 | 发电; 消耗燃料, 发电量固定 |
| `dynamic` | 可变发电机 | 不需要 | 发电; 不同燃料发电量不同 |

> 表中的 `dynamic` 是 `MachineType.DYNAMIC_FUEL` 的注册 id (文件里写 `dynamic`,
> 兼容旧写法 `dynamic_fuel`; 代码注册时请直接用该常量)。

类型可动态扩展: `MachineTypeRegistry.register(type)` + `MachineTypeRegistry.registerHandler(typeId, handler)`。
未知类型不会禁用机器, 只告警一次并回退到 `standard`。

#### 发电机: 燃料表 `fuels`

```yaml
coal_generator:
  name: "<#9a9aa2>燃煤发电机"
  type: fuel                             # 或 dynamic (可变发电机)
  generation:
    per-tick: 20                         # 基础发电量 / tick (燃料没写 generation 时用)
    multiplier: 1.0                      # 可选: 发电量系数
  ui:
    layout: ["#########", "#FCXOOOOW", "#####N#KR"]
    char-roles: { F: fuel, O: output }
    char-filters: { F: ["#minecraft:coals", "material:lava_bucket"] }
  fuels:                                 # 列表写法 (完整字段)
    - item: material:coal
      burn: 160                          # 燃烧时长 (ChoTen tick)
      generation: 20                     # 可选: 该燃料的发电量 (覆盖 per-tick)
      output: material:bucket            # 可选: 燃尽产出
      output-amount: 1
      byproduct: material:blaze_powder   # 可选: 副产物
      byproduct-amount: 1
```

燃料表也支持 **map 简写** (key = 物品, 数值 = 燃烧时长; 或挂完整 map):

```yaml
  fuels:
    material:coal: 160
    material:blaze_rod: { burn: 240, byproduct: material:blaze_powder }
```

> 发电机不自储电 (capacity 0), 发出的电直接进电网 —— 发电机的 `max-draw` 固定为 0。

燃尽产出/副产物走正常的待输出流程, 在下一次 tick 落入输出槽/副产物槽。

#### 太阳能: `solar` (或 `energy.solar`)

```yaml
solar_generator:
  name: "<#6fb3b0>太阳能发电机"
  type: solar
  generation: { per-tick: 8 }            # 晴天正午基准发电量 / tick
  solar:
    night-factor: 0.0                    # 夜晚系数 (0 = 夜间不发电)
    world-factors:                       # 按 Bukkit 世界名覆盖系数; 支持 "*" 通配
      world: 1.0
      world_the_end: 0.5
      world_nether: 0.0
```

实际上限还乘机器上方的天空光等级 (0~1)。**上方有完整方块遮挡时不发电**, 状态报 `BLOCKED` (`no-sunlight`)。

#### 输出速率: `production-per-tick`

配方可加 `production-per-tick` (默认 1) 表示"每个产物需要累计多少 tick 的产出", 用于低产速配方:
`production-per-tick: 4` = 每 4 tick 攒够 1 份产物。

#### 物品标签

槽位 `filters` 与 `fuels` 的 key 支持 `#命名空间:标签` 匹配原版物品标签, 例如 `"#minecraft:coals"`、`"#minecraft:planks"`。

## 3. 机器配方

**文件注册**: 机器配方挂在机器节点的 `recipes` 段下, 子键是配方 id (全局唯一);
`machine` 字段可省略, 默认就是所属机器 (因此配方可以引用**另一个文件**里声明
的机器):

```yaml
electric_furnace:
  name: "<#c2a06a>电炉"
  ...
  recipes:
    smelt_iron:
      inputs: ["material:iron_ore*2"]    # 字符串 ("key*数量", 数量省略为 1)
                                         # 或 { item: key, amount: n }; 材料生成器可留空
      catalyst: material:blaze_rod       # 可选, 不消耗
      output: material:iron_ingot
      output-amount: 1
      byproduct: material:slag           # 可选副产物
      byproduct-amount: 1
      duration: 100                      # tick (duration-ticks 亦可)
      energy: 200                        # 总耗电 (B), 按 tick 均摊 (向上取整)
      energy-per-tick: 5                 # 可选: 每 tick 耗电覆盖 (variable 机器常用)
      production-per-tick: 1.0           # 可选: 每份产物需要累计的 tick 数 (默认 1)
      priority: 0                        # 同输入多配方时大者优先
```

**API 注册**: 外部插件运行时调用
`MachineContentLoader.registerRecipes(recipes)` 或
`MachineApi.registerRecipe(recipe)`。文件注册同 id 时覆盖 API 注册。

key 格式: `material:XXX` (原版) / `chotenfuns:xxx` (本插件物品)。

> `inputs` 只有 `type: material_generator` 的机器可以省略; 其他类型缺 `inputs` 会被跳过并告警。

## 4. 运行模型

- **ChoTen tick**: 机器不按 MC tick 运算, 而是按可配置周期推进 — 默认 **每 10 MC 游戏刻一轮** (`machine.ctick-interval`)。配方 `duration`、`idle-drain`、`idle-timeout`、`max-draw` 均按 ChoTen tick 计 (如 `duration: 100` = 100 轮 = 50 秒)。
- **每世界独立任务**: 每个世界独立运行自己的 ChoTen tick 计数、队列与预算, 互不影响。
- **不并发重叠**: 调度不用固定周期定时器 (Bukkit 上 period=10 时, 15 tick 未完成的下一轮会在异步线程池并发开始); 而是**主线程心跳逐刻检查**: 到期且上一轮跑完 → 立即开跑; 上一轮没跑完 → 顺延到跑完后的下一刻; 跑得快也不加速, 严格按间隔节拍。同一世界永远串行。
- **状态机**: `IDLE / RUNNING / NO_POWER / NO_INPUT / OUTPUT_FULL / BLOCKED / ERROR`。
- **能量**: 机器有内部缓存 (capacity)。每轮优先从电网把缓存充满 (受 max-draw 限制), 再从缓存扣加工/待机耗电; 电网断供时靠缓存继续, 耗尽后 NO_POWER (进度保留)。
- **休眠**: 空闲超过 idle-timeout 轮自动休眠 (不再入队, 零开销)。右键/命令/红石变化唤醒。
- **持久化**: 进度/缓存/暂停/红石模式/滞留产物/槽内物品全部存 CE 方块实体 NBT, 重启/区块卸载后恢复。
- **调度**: 需求驱动 — 只推进已加载区块中非休眠的机器; 每轮每世界最多处理 `machine.tick-budget` (默认 256) 台, 公平轮询; 输入变化时异步预热配方匹配。

## 5. 机器 UI

右键打开。布局字符决定一切: 容器槽可放取 (带过滤), 图标槽只读, 按钮槽点击生效 (暂停/红石模式/自动输出)。进度/能量/状态图标每 10 tick 自动刷新, 支持 MiniMessage 与占位符:

```
%machine% %machine-id% %status% %status-name% %state-icon%
%progress% %progress-bar% %time% %time-ticks% %recipe% %recipe-name%
%energy% %energy-raw% %max-energy% %max-energy-raw% %energy-bar%
%grid% %grid-max% %grid-bar% %idle% %idle-drain% %idle-timeout% %max-draw%
%off% %paused% %redstone% %auto-output%
%machine-type% %machine-type-name% %energy-role%
%generation% %generation-raw% %max-generation% %generated% %generated-raw%
%burn% %burn-remaining% %burn-remaining-ticks% %burn-total% %burn-progress% %burn-bar%
%production% %production-bar% %production-per-tick%
```

`%energy-role%` 输出 `用电` / `发电` / `太阳能发电`; `%generation%` 是**本 tick** 发电量, `%max-generation%` 是定义里的基准值;
`%burn%` 是当前燃烧的燃料 key (未燃烧为 `-`), `%production%` 是可变产速的产出进度。

样式全部可在 `config.yml` 的 `machine.ui.*` 覆盖 (材料/名称/lore/条长)。

## 6. 电网要求

机器根据 `type` 决定电网角色: 用电器 (`standard`/`variable`/`material_generator`) 注册为 **CONSUMER**, 发电机 (`fuel`/`dynamic_fuel`/`solar`) 注册为 **GENERATOR**。

电网需要: 发电机 (`generation_rate`) + 中枢 (恰好 1 个, 提供基础容量) + 可选电容 (`energy_capacity`)。缺中枢/多中枢时网络冻结。参见 `README-power.md`。

发电机的电直接注入所在电网的能量池 (`PowerGridEnergy.deposit`), 受池容量夹紧 —— 池满了之后多余的电**本 tick 丢弃** (不会堆积)。因此实际发电量取决于电网是否吃得下。

## 7. 命令

| 命令 | 说明 |
| --- | --- |
| `/ctfmachine` | 帮助 (别名 `/ctfm`) |
| `/ctfmachine info` | 准星指向的机器详情 |
| `/ctfmachine stats` | 全局统计 + 状态分布 |
| `/ctfmachine pause` / `resume` | 全局暂停/恢复调度 |
| `/ctfmachine wake <x> <y> <z>` | 唤醒休眠机器 (支持 `~`) |
| `/ctfmachine energy <x> <y> <z> <n>` | 设置内部缓存 (调试) |
| `/ctfmachine grid` | 准星机器所在电网 |
| `/ctfmachine types` | 列出全部机器类型 + 每种类型的机器数 |

权限: `chotenfuns.admin`。

## 8. 扩展 API

```kotlin
MachineApi.registerMachine(definition)          // 运行时注册 (reload 后被文件覆盖)
MachineApi.registerRecipe(recipe)
MachineApi.getMachine("electric_furnace")
MachineApi.machineAt(worldId, x, y, z)          // 区块未加载时 null
MachineApi.statusAt(...) / energyAt(...)
MachineApi.placeholder(machine, "energy")       // 供 PAPI 等
MachineApi.setSchedulerPaused(true)
```

事件 (全部主线程, TabooLib 监听):

- `MachineStartEvent(machineId, recipeId, location)`
- `MachineCompleteEvent(machineId, recipeId, output, byproduct, location)`
- `MachineStatusChangeEvent(machineId, previous, current, location)`
- `MachineBurnStartEvent(machineId, fuelKey, burnTicks, generationPerTick, location)`
- `MachineBurnFinishEvent(machineId, fuelKey, location)`

> 事件派发全程做了防护: 构造或 `call()` 抛异常都不会影响机器 tick (只记录一条 warning)。
