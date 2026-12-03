# ChoTenFuns 物流系统 (Cargo)

物流方块本体同样是外部 CraftEngine 方块定义, 通过 behavior 接入。与机器/电力同一套
基础设施: ChoTen tick 节拍 (`machine.ctick-interval`, 默认 10 MC 刻)、`MachineItemKeys`
物品 key 解析、`PowerNodeBridge` 电网接入。

## CE 方块接入

物流节点走 **YML 文件注册**: 插件首次启动把 `resources/cargo/*.yml` 释放到
`dataFolder/cargo/`, 递归扫描 (支持文件夹嵌套; 每个文件根节点 = 一个物流节点,
一个文件可声明多个); `/ctf reload` 全量重读, 删文件/删节点即注销。
内置定义见 `core.yml` (中心/链接)、`units.yml` (单元)、`transports.yml` (传输)、
`machines.yml` (加工)。

CE 方块用 `cargo: <节点id>` 引用定义, 定义里的类别决定行为类型与是否挂 ticker
(纯拓扑/交互节点零节拍开销, 节约性能):

```yaml
behavior:
  type: chotenfun:cargo_hub   # 或 cargo_link / cargo_transport / cargo_storage / cargo_machine
  cargo: cargo_hub            # 引用 dataFolder/cargo/ 里的节点 id
```

类别 → CE 行为类型 (`CargoCategory`):

| 类别 | 行为类型 | ticker | 适用 cargo-type |
|---|---|---|---|
| `hub` | `chotenfun:cargo_hub` | 不 tick | hub |
| `link` | `chotenfun:cargo_link` | 不 tick | bridge / injector / terminal |
| `transport` | `chotenfun:cargo_transport` | tick | point_single / point / mesh / chain / coordinate / wireless_tx / wireless_rx |
| `storage` | `chotenfun:cargo_storage` | 仅 layered/stacked 变体 tick | unit |
| `machine` | `chotenfun:cargo_machine` | tick | recipe_encoder / auto_crafter / auto_crafter_reserve / destroyer |

`chotenfun:cargo` 保留为兼容入口: 按定义类别自动决定 tick, 且支持**内联参数**
(不写 `cargo:` 引用, 直接铺字段)。定义文件字段:

```yaml
my_node:                     # 根节点 = 节点 id
  cargo-type: point          # 行为实现类型 (可写 type)
  node-type: access          # 可选, 省略从 cargo-type 推断
  category: transport        # 可选, 省略从 cargo-type 推断
  link-distance: 8           # 拓扑连接距离 (欧氏, 与电力同算法)
  variant: layered           # 仅 unit 变体
  params:                    # 透传参数段 (也可顶层平铺, params 优先)
    rate: 64                 # 传输器: 每 ChoTen tick 传输件数
    facing: north            # 朝向 (north/south/east/west/up/down)
    filter: "material:iron_ore" # 传输器模板过滤 (省略 = 放行全部)
    energy-per-item: 1       # 按传输计费 (B/件); 0 = 免电
    energy-per-craft: 50     # 自动合成机每次合成计费 (B)
    template: "material:dirt"# 清除器/编码器模板 (空 = 不工作)
```

CE 方块内联覆写示例 (link-distance/variant/params 键可被方块段覆盖):

```yaml
behavior:
  type: chotenfun:cargo_transport
  cargo: cargo_point
  rate: 128                  # 覆写定义里的 rate
```

## cargo-type 一览 (plan/自动化与物流.md)

| cargo-type | 功能 |
|---|---|
| `hub` | 物流中枢 (每网络恰好 1 个; 兼电力 consumer 计费入口) |
| `bridge` | 物流连接桥 (扩展连接距离) |
| `unit` | 物流储存单元 54 槽 (`variant` 决定变体) |
| `injector` | 物流注入器 (接入相邻原版容器) |
| `point_single` | 单格对点传输器 (范围 1, 64 件/轮硬编码) |
| `point` | 对点传输器 (范围 8) |
| `mesh` | 网状传输器 (网络↔相邻容器; 未配 facing 不工作; 输入优先+滞回防振荡) |
| `chain` | 链式传输器 (沿朝向连续容器链, tail-first 逐段流动) |
| `coordinate` | 坐标传输器 (NBT 目标; 跨世界; 无过滤) |
| `wireless_tx` | 无线发射器 (模板匹配, NBT 频道) |
| `wireless_rx` | 无线接收器 (频道登记) |
| `recipe_encoder` | 物流配方生成器 (蓝图编码入口; GUI 后置) |
| `auto_crafter` | 物流自动合成机 (蓝图配方, 网络凑材料) |
| `auto_crafter_reserve` | 自动合成机-预留 (网络产物 ≥ 一组停机) |
| `destroyer` | 物流清除器 (模板销毁; 空 = 不工作) |
| `terminal` | 物流终端 (检索/存取 GUI; 右键打开) |

## 网络规则 (与电力系统同构)

- **拓扑**: 欧氏距离 ≤ min(两端 link-distance) 连边, 同连通分量 = 一个物流网;
  并查集聚合, 独立心跳重算 (`cargo.recompute-period`, 默认 20 tick; 脏标记驱动,
  与 `power.enabled` 解耦)。
- **中枢资格**: 0 个 (`missing_hub`) 或 >1 个 (`hub_conflict`) 时网络冻结;
  冻结网络的传输器/合成机全部停摆。
- **计费**: 中枢方块在 onLoad 时注册为**电力 consumer**; 传输器搬运从
  "来源节点所在物流网 → 中枢 → 电力网池" 扣电 (`energy-per-item` B/件)。
  电力网断供/缺中枢/物流网冻结 → 停摆 (移动原子回退, 不丢物品)。
- **节拍**: 全部物流逻辑按 ChoTen tick 推进; 仅 transport/machine 类别 (及
  layered/stacked 储存单元) 挂 CE ticker, hub/link/plain 单元零节拍开销;
  ticker 门控 (区块加载才在线), 主线程串行, 不重叠。

## 单元变体语义

| variant | 语义 |
|---|---|
| plain | 54 槽通用 |
| layered | 前 27 槽只进, 后 27 槽只出 |
| limited | 同类物品已有槽满后不再开新槽 |
| stacked | 每 ChoTen tick 合并同类堆 (向前合并) |
| 组合 | `layered_limited` / `layered_stacked` / `limited_stacked` / `layered_limited_stacked` |

物品持久化: Paper `serializeAsBytes` (完整 meta), 失败回退 key+count。

## 搬运原子性

`CargoTransfer.move`: extract → 按件计费 (电费不足整批退回) → insert (拒收部分退回来源)。
`AutoCrafter`: 材料凑齐 → 计费 (先查池量, 不够不抽) → 产出入网 (放不下全量退还,
优先还原来源端点, 拒收部分散到其余端点) → 副产物尽力而为。

## 后置 (第二阶段)

- ~~检索/制造节点 GUI (终端)~~ 已实现 (`cargo-type: terminal`)
- ~~机器 auto-output 钩子接线~~ 已实现 (面板开关 + 物流端点/相邻容器)

## 第二阶段新增

### 物流终端 (`cargo-type: terminal`)
右键打开 GUI: 网络全部端点物品汇总 (存量降序); 左键取一组 / 右键取一件;
Shift+点击背包物品存入网络; 45/53 格翻页。

### 机器自动输出
机器面板 auto-output 开关打开后, 待输出滞留自动尝试: 物流网络端点 → 相邻原版容器。
全部失败保留滞留 (OUTPUT_FULL 不变)。

### 工具物品 (chotenfuns: id)
- `chotenfuns:cargo_configurator` 配置器: 潜行+右键复制 cargo 节点配置,
  右键粘贴 (同类型: 连接距离/变体)。
- `chotenfuns:cargo_painter` 绘制器: 右键切换节点粒子显示 (内存开关)。
- `chotenfuns:cargo_recorder` 位置记录仪: 潜行+右键容器记录目标,
  再普通右键坐标传输器写入目标 (跨世界)。

### 网状传输器六方向角色
- `/ctfcargo mesh` 查看; `/ctfcargo mesh <方向> <input|output|none>` 配置
  (`all` = 全方向); NBT 持久化 (face-roles)。
- input = 相邻容器→网络; output = 网络→相邻容器; none (默认) = 该向不工作。

### 命令
`/ctfcargo stats | net | mesh` (别名 /ctfc; 权限 chotenfuns.admin, 默认 OP)。
