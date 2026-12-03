package io.github.zzzyyylllty.chotenfun.machine

import io.github.zzzyyylllty.chotenfun.ChoTenFun
import io.github.zzzyyylllty.chotenfun.power.PowerNodeBridge
import io.github.zzzyyylllty.chotenfun.power.PowerNodeKey
import org.bukkit.block.Block
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import taboolib.common.platform.command.CommandBody
import taboolib.common.platform.command.CommandHeader
import taboolib.common.platform.command.PermissionDefault
import taboolib.common.platform.command.mainCommand
import taboolib.common.platform.command.subCommand

/**
 * 机器管理/调试命令 (独立顶级命令, @CommandBody 必须挂在 @CommandHeader
 * 类上才会被 SimpleCommandRegister 注册):
 *
 *   /ctfmachine                  -> 帮助
 *   /ctfmachine info             -> 准星指向的机器详情
 *   /ctfmachine types            -> 已注册的机器类型 / 已安装处理器
 *   /ctfmachine stats            -> 全局统计 + 状态分布
 *   /ctfmachine pause|resume     -> 全局暂停/恢复调度
 *   /ctfmachine wake x y z       -> 唤醒休眠机器 (支持 ~ 相对坐标)
 *   /ctfmachine energy x y z n   -> 设置内部缓存电力 (调试)
 *   /ctfmachine grid             -> 准星机器所在电网
 *   /ctfpower                    -> 电网拓扑调试
 *
 * TabooLib 通过反射构造 PluginCommand 注入 commandMap, plugin.yml 无需 commands 声明。
 */
@CommandHeader(
    name = "ctfmachine",
    aliases = ["ctfm"],
    description = "ChoTenFuns machine admin/debug",
    permission = "chotenfuns.admin",
    permissionDefault = PermissionDefault.OP,
)
object MachineCommand {

    @CommandBody
    val main = mainCommand {
        exec<CommandSender> {
            sender.sendMessage("§b/ctfmachine §7info | types | stats | pause | resume | wake | energy | grid")
        }
    }

    @CommandBody
    val machine = subCommand {
        exec<CommandSender> {
            sender.sendMessage("§b/ctfmachine machine info | types | stats | pause | resume | wake | energy | grid")
        }
        literal("info") {
            exec<Player> {
                val target = getTargetMachine(sender) ?: run {
                    sender.sendMessage("§c准星未指向已加载的 ChoTenFuns 机器 (距离 ≤ 8)")
                    return@exec
                }
                val def = target.definition
                val state = target.state
                sender.sendMessage("§b机器 §f${target.machineId} §7@ §f${target.key.x},${target.key.y},${target.key.z}")
                val capText = def?.let { "§7/§f${PowerFormat.formatEnergy(it.energyCapacity)}" } ?: ""
                val typeText = def?.let { " §7类型: §f${it.type.key}" } ?: ""
                sender.sendMessage(
                    "§7定义: ${if (def != null) "§a已加载" else "§c缺失"} §7状态: §f${state.status.key}" +
                        " §7能量: §f${PowerFormat.formatEnergy(state.storedEnergy)}$capText$typeText"
                )
                state.job?.let { job ->
                    sender.sendMessage("§7任务: §f${job.recipeId} §7进度: §f${job.progress}§7/§f${job.totalTicks} §7(${PowerFormat.percent(job.progressRatio)}%)")
                } ?: sender.sendMessage("§7任务: §8无")
                state.burn?.let { burn ->
                    sender.sendMessage(
                        "§7燃烧: §f${burn.fuelKey} §7剩余: §f${burn.remainingTicks}§7/§f${burn.totalTicks}t" +
                            " §7发电: §f${burn.generationPerTick}§7B/t"
                    )
                }
                sender.sendMessage("§7暂停: §f${state.paused} §7休眠: §f${state.off} §7红石: §f${state.redstoneMode.key} §7空闲: §f${state.idleTicks}t")
            }
        }
        literal("types") {
            exec<CommandSender> {
                val s = sender
                s.sendMessage("§b机器类型:")
                for (machineType in MachineTypeRegistry.all()) {
                    val handlers = MachineTypeRegistry.handlersOf(machineType).joinToString(",") { it.key }
                    val traits = if (machineType.traits.isEmpty()) "" else " §7标记: §f" + machineType.traits.joinToString(",") { it.key }
                    s.sendMessage(
                        "§7 - §f${machineType.key} §7(${machineType.energyRole.key}, §f${MachineTypeRegistry.machineCount(machineType)}§7 机器)" +
                            " §7处理器: §f${handlers.ifBlank { "-" }}$traits"
                    )
                }
                val counts = LinkedHashMap<String, Int>()
                val definitions: List<MachineDefinition> = MachineDefinitionRegistry.definitions()
                for (machineDef in definitions) {
                    val typeId = machineDef.type.id
                    counts[typeId] = (counts[typeId] ?: 0) + 1
                }
                s.sendMessage("§7定义统计: " + counts.entries.joinToString(" ") { "${it.key}×${it.value}" })
            }
        }
        literal("stats") {
            exec<CommandSender> {
                val s = sender
                s.sendMessage("§b机器统计:")
                s.sendMessage("§7 在线实例: §f${MachineRegistry.size} §7队列: §f${MachineScheduler.lastQueueSize} §7上轮处理: §f${MachineScheduler.lastProcessed}")
                s.sendMessage(
                    "§7 ChoTen tick: §f每${MachineScheduler.interval}MC刻 §7预算: §f${MachineScheduler.budget}§7/轮/世界" +
                        " §7异步配方: §f${MachineScheduler.asyncMatch} §7调度暂停: §f${MachineScheduler.paused}"
                )
                // 手写计数: `groupingBy { it }.eachCount()` 会生成 xxx$inlined$groupingBy$1
                // 内部类, Kotlin 增量编译器在重新读取该生成类时抛 AssertionError
                // ("Couldn't load KotlinClass") 导致整模块编译失败。
                val byStatus = HashMap<MachineStatus, Int>()
                for (instance in MachineRegistry.all()) byStatus.merge(instance.state.status, 1, Int::plus)
                byStatus.entries.sortedByDescending { it.value }.forEach { (status, count) ->
                    s.sendMessage("§7  ${status.key}: §f$count")
                }
                val typeCounts = LinkedHashMap<String, Int>()
                for (instance in MachineRegistry.all()) {
                    typeCounts.merge(instance.definition?.type?.id ?: "missing", 1, Int::plus)
                }
                if (typeCounts.isNotEmpty()) {
                    s.sendMessage("§7类型分布: " + typeCounts.entries.sortedByDescending { it.value }.joinToString(" ") { "${it.key}×${it.value}" })
                }
            }
        }
        literal("pause") {
            exec<CommandSender> {
                MachineScheduler.setPaused(true)
                sender.sendMessage("§b机器调度已全局暂停")
            }
        }
        literal("resume") {
            exec<CommandSender> {
                MachineScheduler.setPaused(false)
                sender.sendMessage("§b机器调度已恢复")
            }
        }
        literal("wake") {
            dynamic("x") {
                dynamic("y") {
                    dynamic("z") {
                        exec<Player> {
                            val key = resolveCoord(sender, ctx["x"], ctx["y"], ctx["z"]) ?: run {
                                sender.sendMessage("§c坐标解析失败")
                                return@exec
                            }
                            val target = MachineRegistry.get(key)
                            if (target == null) {
                                sender.sendMessage("§c该位置没有在线机器: $key")
                                return@exec
                            }
                            MachineScheduler.wakeAndEnqueue(target)
                            sender.sendMessage("§b已唤醒并重新入队: §f$target")
                        }
                    }
                }
            }
        }
        literal("energy") {
            dynamic("x") {
                dynamic("y") {
                    dynamic("z") {
                        dynamic("amount") {
                            exec<Player> {
                                val key = resolveCoord(sender, ctx["x"], ctx["y"], ctx["z"]) ?: run {
                                    sender.sendMessage("§c坐标解析失败")
                                    return@exec
                                }
                                val amount = ctx["amount"].toLongOrNull() ?: run {
                                    sender.sendMessage("§c数量必须是整数")
                                    return@exec
                                }
                                val target = MachineRegistry.get(key)
                                if (target == null) {
                                    sender.sendMessage("§c该位置没有在线机器: $key")
                                    return@exec
                                }
                                val cap = target.definition?.energyCapacity ?: 0L
                                target.state.storedEnergy = amount.coerceIn(0L, cap)
                                sender.sendMessage("§b已设置 §f$target §b能量: §f${PowerFormat.formatEnergy(target.state.storedEnergy)}")
                            }
                        }
                    }
                }
            }
        }
        literal("grid") {
            exec<Player> {
                val target = getTargetMachine(sender) ?: run {
                    sender.sendMessage("§c准星未指向已加载的 ChoTenFuns 机器")
                    return@exec
                }
                val manager = PowerNodeBridge.manager
                if (manager == null) {
                    sender.sendMessage("§c电力拓扑未运行 (power.enabled = false?)")
                    return@exec
                }
                val network = manager.network(target.key)
                if (network == null) {
                    sender.sendMessage("§c机器不在任何电网中 (未连接连接器/中枢)")
                    return@exec
                }
                sender.sendMessage("§b电网 §f${network.identity.substringBefore(':')} §7节点: §f${network.nodes.size} §7中枢: §f${network.hubCount} §7状态: §f${network.reason}")
                val pool = ChoTenFun.powerGridEnergy.pool(network.identity)
                sender.sendMessage(
                    "§7发电: §f${PowerFormat.formatEnergy(network.generationPerTick)}§7/t" +
                        " §7容量: §f${PowerFormat.formatEnergy(network.capacitorCapacity)}" +
                        " §7池: ${if (pool != null) "§f${PowerFormat.formatEnergy(pool.stored)}§7/§f${PowerFormat.formatEnergy(pool.capacity)}" else "§8未结算"}"
                )
            }
        }
    }

    @CommandBody
    val power = subCommand {
        exec<CommandSender> {
            val s = sender
            val manager = PowerNodeBridge.manager
            if (manager == null) {
                s.sendMessage("§c电力拓扑未运行 (power.enabled = false?)")
                return@exec
            }
            val networks = manager.networks()
            s.sendMessage("§b电网拓扑: §f${manager.nodeCount()} §7节点, §f${networks.size} §7网络")
            for (network in networks.take(16)) {
                val pool = ChoTenFun.powerGridEnergy.pool(network.identity)
                s.sendMessage(
                    "§7 - §f${network.nodes.size}节点 §7中枢×§f${network.hubCount} §7${network.reason}" +
                        " §7发电§f${PowerFormat.formatEnergy(network.generationPerTick)}§7/t" +
                        " §7池§f${PowerFormat.formatEnergy(pool?.stored ?: 0L)}§7/§f${PowerFormat.formatEnergy(network.capacitorCapacity)}"
                )
            }
            if (networks.size > 16) s.sendMessage("§8... 共 ${networks.size} 个网络")
        }
    }

    // ------------------------------------------------------------------ //

    private fun getTargetMachine(player: Player): MachineInstance? {
        val block: Block? = player.getTargetBlockExact(8)
        val b = block ?: return null
        return MachineRegistry.get(PowerNodeKey(b.world.uid.toString(), b.x, b.y, b.z))
    }

    private fun resolveCoord(player: Player, xRaw: String?, yRaw: String?, zRaw: String?): PowerNodeKey? {
        fun parse(raw: String?, base: Int): Int? = when {
            raw == null -> null
            raw == "~" -> base
            raw.startsWith("~") -> raw.substring(1).toIntOrNull()?.let { base + it }
            else -> raw.toIntOrNull()
        }
        val x = parse(xRaw, player.location.blockX) ?: return null
        val y = parse(yRaw, player.location.blockY) ?: return null
        val z = parse(zRaw, player.location.blockZ) ?: return null
        return PowerNodeKey(player.world.uid.toString(), x, y, z)
    }
}
