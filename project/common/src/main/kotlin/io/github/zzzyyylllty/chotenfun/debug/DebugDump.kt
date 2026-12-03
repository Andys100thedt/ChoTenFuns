package io.github.zzzyyylllty.chotenfun.debug

import io.github.zzzyyylllty.chotenfun.ChoTenFun
import io.github.zzzyyylllty.chotenfun.item.CategoryManager
import io.github.zzzyyylllty.chotenfun.item.ItemManager
import io.github.zzzyyylllty.chotenfun.item.SertralineItemSource
import io.github.zzzyyylllty.chotenfun.machine.MachineDefinitionRegistry
import io.github.zzzyyylllty.chotenfun.machine.MachineRecipeManager
import io.github.zzzyyylllty.chotenfun.machine.MachineRegistry
import io.github.zzzyyylllty.chotenfun.machine.MachineScheduler
import io.github.zzzyyylllty.chotenfun.machine.MachineTypeRegistry
import io.github.zzzyyylllty.chotenfun.power.PowerNodeBridge
import io.github.zzzyyylllty.chotenfun.recipe.RecipeManager
import io.github.zzzyyylllty.chotenfun.util.DependencyHelper
import io.github.zzzyyylllty.chotenfun.util.ExternalItemHelper
import io.github.zzzyyylllty.chotenfun.util.LoreFormatManager
import io.github.zzzyyylllty.chotenfun.cargo.CargoDefinitionRegistry
import io.github.zzzyyylllty.chotenfun.cargo.CargoNetworkManager
import org.bukkit.Material
import taboolib.library.configuration.ConfigurationSection

/**
 * 内容/运行时的**只读**转储。
 *
 * `/ctfdebug dump <对象>` 与 `/ctfdebug content` 共用这一层: 命令 DSL 只负责
 * 参数与输出排版, 真正的"取数"全部在 [dump] 里, 因此:
 *  - 新增一种转储 = 加一个 when 分支, 命令侧零改动;
 *  - 同一份数据可以被状态包 (`/ctfdebug report`) 复用。
 *
 * 所有分支都返回"可读行"列表, 由调用方统一缩进/分页输出。
 */
object DebugDump {

    /** 可用的转储对象 (命令补全用; `machines` / `power` 也可走 [dump])。 */
    val TARGETS = listOf(
        "summary", "content", "machines", "types", "power", "cargo",
        "items", "recipes", "sources", "config", "scheduler", "worlds",
    )

    /**
     * 转储指定对象。未知对象返回 null (调用方负责报错 + 列可用项)。
     */
    fun dump(target: String): List<String>? = when (target.lowercase()) {
        "summary" -> summary()
        "content" -> content()
        "machines" -> machines()
        "types" -> types()
        "power" -> power()
        "cargo" -> cargo()
        "items" -> items()
        "recipes" -> recipes()
        "sources" -> sources()
        "config" -> config()
        "scheduler" -> scheduler()
        "worlds" -> worlds()
        else -> null
    }

    // ------------------------------------------------------------------ //

    /** 一眼看全的总览。 */
    fun summary(): List<String> = buildList {
        add("<#6fb3b0>ChoTenFuns 运行时总览")
        add("uptime: ${DebugCore.uptime()}  JVM: ${DebugCore.jvmUptimeSeconds()}s")
        val (used, total, max) = DebugCore.memoryMb()
        add("heap: ${used}MB / ${total}MB (max ${max}MB)")
        add("dev-mode: ${DebugCore.devMode}  tracing: ${DebugCore.tracing}  marked: ${DebugState.size}")
        add("reload 次数: ${ChoTenFun.reloadTimes}")
        add("")
        add("<#6fb3b0>机器")
        add("  定义: ${MachineDefinitionRegistry.size}  配方: ${MachineRecipeManager.size}  在线实例: ${MachineRegistry.size}")
        add("  类型: ${MachineTypeRegistry.size()}  处理器合计: ${MachineTypeRegistry.all().sumOf { MachineTypeRegistry.handlersOf(it).size }}")
        add("  调度: ${if (MachineScheduler.isRunning()) "运行" else "停止"}  暂停: ${MachineScheduler.paused}" +
            "  ctick: 每 ${MachineScheduler.interval} MC 刻  预算: ${MachineScheduler.budget}/世界")
        add("  上轮处理: ${MachineScheduler.lastProcessed}  队列积压: ${MachineScheduler.lastQueueSize}")
        add("")
        add("<#6fb3b0>电力")
        val manager = PowerNodeBridge.manager
        if (manager == null) {
            add("  未运行 (power.enabled = false)")
        } else {
            val networks = manager.networks()
            add("  节点: ${manager.nodeCount()}  网络: ${networks.size}  周期: ${ChoTenFun.powerPeriod} MC 刻")
            add("  活跃: ${networks.count { it.isUsable }}  缺中枢: ${networks.count { it.reason == "missing_hub" }}" +
                "  中枢冲突: ${networks.count { it.reason == "hub_conflict" }}")
            add("  拓扑 revision: ${manager.currentRevision()}  相位脏: ${manager.hasDirtyNodes()}")
        }
        add("")
        add("<#6fb3b0>物流")
        add("  节点: ${CargoNetworkManager.nodeCount}  网络: ${CargoNetworkManager.networkCount}" +
            "  定义: ${CargoDefinitionRegistry.size()}  心跳: ${if (io.github.zzzyyylllty.chotenfun.cargo.CargoScheduler.running) "运行" else "停止"}")
        add("")
        add("<#6fb3b0>内容")
        add("  物品: ${ItemManager.size}  图鉴配方: ${RecipeManager.recipeCount}  分类: ${CategoryManager.all.size}")
        val sources = ExternalItemHelper.sources()
        add("  外部物品源: ${if (sources.isEmpty()) "无" else sources.joinToString(", ")}")
        add("  Sertraline: ${if (SertralineItemSource.isEnabled()) "启用 (${if (SertralineItemSource.isRegistered()) "已同步" else "未同步"})" else "关闭"}" +
            "  lore 模板: ${listOf("basic", "common").count { LoreFormatManager.hasTemplate(it) }}")
    }

    /** 内置/文件内容清单。 */
    fun content(): List<String> = buildList {
        add("<#6fb3b0>已注册机器定义 (${MachineDefinitionRegistry.size})")
        MachineDefinitionRegistry.definitions().forEach { def ->
            val slots = MachineDefinitionRegistry.slotMap(def)
            add("  <#e4e4e8>${def.id} <#6d6d76>[${def.type.id}] 槽位 ${slots.slots.size} 个")
        }
        add("")
        add("<#6fb3b0>机器配方 (${MachineRecipeManager.size})")
        MachineRecipeManager.all.forEach { recipe ->
            val inputs = if (recipe.inputs.isEmpty()) "无输入" else recipe.inputs.joinToString("+") { "${it.key}×${it.amount}" }
            val by = recipe.byproduct?.let { " +副产 ${it}×${recipe.byproductAmount}" } ?: ""
            add("  <#e4e4e8>${recipe.id} <#6d6d76>${recipe.machineType}: $inputs → ${recipe.output}×${recipe.outputAmount}$by")
        }
        add("")
        add("<#6fb3b0>物品 (${ItemManager.size})")
        ItemManager.all.forEach { item ->
            add("  <#e4e4e8>${item.fullId} <#6d6d76>(${item.category}) ${item.material}")
        }
        add("")
        add("<#6fb3b0>图鉴配方类型 (${RecipeManager.allTypes.size})")
        RecipeManager.allTypes.forEach { type ->
            add("  <#e4e4e8>${type.id} <#6d6d76>${type.material}")
        }
    }

    /** 在线机器实例清单 (按世界)。 */
    fun machines(): List<String> = buildList {
        val all = MachineRegistry.all()
        add("<#6fb3b0>在线机器实例 (${all.size})")
        if (all.isEmpty()) {
            add("  <#6d6d76>无 (没有任何已加载区块里的机器)")
            return@buildList
        }
        all.groupBy { it.key.worldId }.forEach { (worldId, list) ->
            add("  <#6fb3b0>${worldNameOf(worldId)} <#6d6d76>(${list.size} 台)")
            list.sortedWith(compareBy({ it.key.x }, { it.key.y }, { it.key.z })).forEach { m ->
                val mark = if (DebugState.isMarked(m.key)) "<#ffee66>[D] " else ""
                val def = m.definition
                val typeText = def?.type?.id ?: "<#c4797a>定义缺失"
                val job = m.state.job
                val jobText = if (job == null) "" else " <#6d6d76>${job.recipeId} ${job.progress}/${job.totalTicks}"
                add("    $mark<#e4e4e8>${m.machineId} <#6d6d76>@ ${m.key.x},${m.key.y},${m.key.z} <#8a8a92>[$typeText] ${m.state.status.key}$jobText")
            }
        }
    }

    /** 机器类型 + 处理器。 */
    fun types(): List<String> = buildList {
        add("<#6fb3b0>机器类型 (${MachineTypeRegistry.size()})")
        for (type in MachineTypeRegistry.all()) {
            val handlers = MachineTypeRegistry.handlersOf(type).joinToString(",") { it.key }.ifBlank { "-" }
            add("  <#e4e4e8>${type.id} <#6d6d76>角色=${type.energyRole.key} 可选配方=${type.recipeOptional}" +
                " 消耗能量=${type.consumesEnergy} 动态发电=${type.dynamicGeneration} 标记=${type.traits.joinToString(",") { it.key }.ifBlank { "-" }}")
            add("    处理器: $handlers  定义数: ${MachineTypeRegistry.machineCount(type)}")
        }
    }

    /** 电网拓扑全量。 */
    fun power(): List<String> = buildList {
        val manager = PowerNodeBridge.manager
        if (manager == null) {
            add("<#c4797a>电力拓扑未运行 (power.enabled = false 或初始化失败)")
            return@buildList
        }
        val networks = manager.networks()
        add("<#6fb3b0>电网拓扑: ${manager.nodeCount()} 节点 / ${networks.size} 网络 (revision ${manager.currentRevision()})")
        if (networks.isEmpty()) {
            add("  <#6d6d76>暂无网络 —— 节点之间没有连上 (检查 power_distance 与方块位置)")
            return@buildList
        }
        networks.forEach { network ->
            val pool = ChoTenFun.powerGridEnergy.pool(network.identity)
            add("  <#6fb3b0>[${network.identity.substringBefore(':')}] <#6d6d76>${network.nodes.size} 节点" +
                " 中枢×${network.hubCount} 状态=${network.reason}")
            add("    发电 ${network.generationPerTick}B/t  电容 ${network.capacitorCapacity}B" +
                "  池 ${pool?.stored ?: 0L}/${pool?.capacity ?: 0L}B")
            // 只列前若干节点, 防止超大网络刷屏
            network.nodes.take(12).forEach { nodeKey ->
                val node = manager.node(nodeKey)
                val type = node?.type?.name ?: "?"
                add("      · $type @ ${DebugCore.describe(nodeKey.worldId, nodeKey.x, nodeKey.y, nodeKey.z)}" +
                    " <#6d6d76>dist=${node?.powerDistance ?: 0}")
            }
            if (network.nodes.size > 12) add("      <#6d6d76>... 还有 ${network.nodes.size - 12} 个节点")
        }
    }

    /** 物流拓扑全量。 */
    fun cargo(): List<String> = buildList {
        add("<#6fb3b0>物流拓扑: ${CargoNetworkManager.nodeCount} 节点 / ${CargoNetworkManager.networkCount} 网络")
        CargoNetworkManager.networks().forEach { network ->
            add("  <#6fb3b0>[${network.identity.substringAfter(':')}] <#6d6d76>${network.nodeCount} 节点" +
                " 中枢×${network.hubCount} 状态=${network.reason}")
            network.nodes().take(16).forEach { node ->
                val variant = if (node.type == io.github.zzzyyylllty.chotenfun.cargo.CargoNodeType.UNIT) "(${node.variant.key})" else ""
                val storage = node.storage?.let { if (it.isOnline()) "在线" else "离线" } ?: "-"
                add("      · ${node.type.name.lowercase()}@${node.key.x},${node.key.y},${node.key.z}" +
                    " dist=${node.linkDistance} $variant 端点=$storage")
            }
            if (network.nodeCount > 16) add("      <#6d6d76>... 还有 ${network.nodeCount - 16} 个节点")
        }
        if (CargoNetworkManager.nodeCount == 0) add("  <#6d6d76>暂无节点")
    }

    fun items(): List<String> = buildList {
        add("<#6fb3b0>物品 (${ItemManager.size})")
        ItemManager.all.forEach { item ->
            add("  <#e4e4e8>${item.fullId} <#6d6d76>[${item.category}] ${item.material}" +
                (item.itemModel?.let { " model=$it" } ?: "") +
                (item.customModelData?.let { " cmd=$it" } ?: ""))
        }
    }

    fun recipes(): List<String> = buildList {
        add("<#6fb3b0>图鉴配方 (${RecipeManager.recipeCount})")
        RecipeManager.allTypes.forEach { type ->
            add("  <#6fb3b0>${type.id} <#6d6d76>${type.material}")
        }
        add("")
        add("<#6fb3b0>机器配方 (${MachineRecipeManager.size})")
        MachineRecipeManager.all.forEach { r ->
            add("  <#e4e4e8>${r.id} <#6d6d76>[${r.machineType}] ${r.durationTicks}t ${r.energyPerTick}B/t 优先级=${r.priority}")
            add("    输入: ${r.inputs.joinToString(", ") { "${it.key}×${it.amount}" }.ifBlank { "无" }}")
            add("    产出: ${r.output}×${r.outputAmount}" + (r.byproduct?.let { " 副产 $it×${r.byproductAmount}" } ?: ""))
        }
    }

    /** 外部物品源状态。 */
    fun sources(): List<String> = buildList {
        add("<#6fb3b0>外部物品源 (ItemBridge)")
        add("  总开关: ${ExternalItemHelper.enabled}  已挂钩: ${ExternalItemHelper.sources().size}")
        val hooked = ExternalItemHelper.sources()
        if (hooked.isEmpty()) {
            add("  <#6d6d76>没有挂钩任何外部源 (external-items.enabled? 目标插件是否安装?)")
        } else {
            hooked.forEachIndexed { index, name -> add("  ${index + 1}. $name") }
        }
        add("")
        add("<#6fb3b0>Sertraline 物品源")
        add("  开关: ${SertralineItemSource.isEnabled()}  已同步: ${SertralineItemSource.isRegistered()}" +
            "  收录: ${SertralineItemSource.ids().size} 件")
        val sample = SertralineItemSource.ids().take(10)
        if (sample.isNotEmpty()) add("  样例: ${sample.joinToString(", ")}")
        add("")
        add("<#6fb3b0>依赖插件")
        DebugCore.describePlugins().forEach { add("  $it") }
        add("  PAPI: ${DependencyHelper.papi}  Sertraline: ${DependencyHelper.sertraline}  WG: ${DependencyHelper.wg}")
    }

    /** 当前生效的关键配置。 */
    fun config(): List<String> = buildList {
        val config = ChoTenFun.config
        add("<#6fb3b0>config.yml 关键项")
        fun c(path: String, def: String = "-"): String =
            runCatching { config.getString(path, def) ?: def }.getOrDefault(def)
        fun b(path: String, def: Boolean): Boolean =
            runCatching { config.getBoolean(path, def) }.getOrDefault(def)
        fun l(path: String, def: Long): Long =
            runCatching { config.getLong(path, def) }.getOrDefault(def)
        add("  dev-mode: ${b("dev-mode", false)}  lang: ${c("lang", "en_US")}")
        add("  power.enabled: ${b("power.enabled", true)}  recompute-period: ${l("power.recompute-period", 20)}" +
            "  default-power-distance: ${l("power.default-power-distance", 0)}" +
            "  hub-base-capacity: ${l("power.hub-base-capacity", 0)}")
        add("  machine.ctick-interval: ${l("machine.ctick-interval", 10)}  tick-budget: ${l("machine.tick-budget", 256)}" +
            "  async-recipe-match: ${b("machine.async-recipe-match", true)}")
        add("  cargo.recompute-period: ${l("cargo.recompute-period", 20)}")
        add("  external-items.enabled: ${b("external-items.enabled", true)}")
        add("  external-items.priority: ${runCatching { config.getStringList("external-items.priority") }.getOrDefault(emptyList())}")
        add("  item-predicate.id: ${runCatching { config.getStringList("item-predicate.id") }.getOrDefault(emptyList())}")
        add("  item-predicate.write-builtin-id: ${b("item-predicate.write-builtin-id", true)}")
        add("  sertraline.enabled: ${b("sertraline.enabled", true)}  include-private: ${b("sertraline.include-private", false)}")
        add("")
        add("<#6fb3b0>生效值 (可能是 reload 后覆盖的)")
        add("  MachineScheduler: interval=${MachineScheduler.interval} budget=${MachineScheduler.budget}" +
            " asyncMatch=${MachineScheduler.asyncMatch} paused=${MachineScheduler.paused} running=${MachineScheduler.isRunning()}")
        add("  ChoTenFun.devMode=${ChoTenFun.devMode}  powerPeriod=${ChoTenFun.powerPeriod}" +
            "  hubBaseCapacity=${ChoTenFun.powerGridEnergy.hubBaseCapacity()}")
        // 配置项与内存值不一致 = reload 未生效的强信号
        val cfgInterval = l("machine.ctick-interval", 10).coerceAtLeast(1)
        if (cfgInterval != MachineScheduler.interval) {
            add("  <#ffee66>⚠ 配置 ctick-interval=$cfgInterval 与运行时 ${MachineScheduler.interval} 不一致 -> 需要 /ctf reload")
        }
    }

    /** 调度器内部状态 (按世界)。 */
    fun scheduler(): List<String> = buildList {
        add("<#6fb3b0>机器调度器")
        add("  running=${MachineScheduler.isRunning()} paused=${MachineScheduler.paused}")
        add("  interval=${MachineScheduler.interval} MC 刻/轮  budget=${MachineScheduler.budget}/世界/轮  asyncMatch=${MachineScheduler.asyncMatch}")
        add("  lastProcessed=${MachineScheduler.lastProcessed}  lastQueueSize=${MachineScheduler.lastQueueSize}")
        add("  全局轮次: ${MachineScheduler.worldTick()}")
        add("")
        add("<#6fb3b0>各世界")
        val worlds = org.bukkit.Bukkit.getWorlds()
        if (worlds.isEmpty()) {
            add("  <#6d6d76>无世界")
        }
        worlds.forEach { world ->
            val id = world.uid.toString()
            val machines = MachineRegistry.byWorld(id)
            add("  <#e4e4e8>${world.name} <#6d6d76>机器=${machines.size} 轮次=${MachineScheduler.worldTick(id)}" +
                " busy=${MachineScheduler.isWorldBusy(id)} 区块=${world.loadedChunks.size}")
        }
        add("")
        add("<#6fb3b0>物流节拍")
        add("  CargoScheduler: running=${io.github.zzzyyylllty.chotenfun.cargo.CargoScheduler.running}" +
            " dirty=${io.github.zzzyyylllty.chotenfun.cargo.CargoScheduler.isDirty()}" +
            " ctick-interval=${io.github.zzzyyylllty.chotenfun.cargo.CargoBlockEntityController.cargoTickInterval()}")
    }

    /** 世界清单。 */
    fun worlds(): List<String> = buildList {
        add("<#6fb3b0>世界 (${org.bukkit.Bukkit.getWorlds().size})")
        org.bukkit.Bukkit.getWorlds().forEach { world ->
            add("  <#e4e4e8>${world.name} <#6d6d76>${world.uid}")
            add("     环境=${world.environment} 时间=${world.time} 天=${world.fullTime / 24000L}" +
                " 已加载区块=${world.loadedChunks.size} 实体=${world.entities.size} 玩家=${world.players.size}")
        }
    }

    /** worldId -> 世界名 (未加载时回退成短 id, 便于看清是哪个世界的机器)。 */
    private fun worldNameOf(worldId: String): String {
        val world = DebugState.worldOf(worldId)
        return world?.name ?: worldId.take(8) + "…"
    }
}
