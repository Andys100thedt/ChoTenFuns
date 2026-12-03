package io.github.zzzyyylllty.chotenfun.command

import io.github.zzzyyylllty.chotenfun.ChoTenFun
import io.github.zzzyyylllty.chotenfun.item.ItemManager
import io.github.zzzyyylllty.chotenfun.menu.GuideMenus
import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import taboolib.common.platform.command.CommandBody
import taboolib.common.platform.command.CommandHeader
import taboolib.common.platform.command.PermissionDefault
import taboolib.common.platform.command.mainCommand
import taboolib.common.platform.command.subCommand
import taboolib.common.platform.function.submit
import taboolib.module.lang.sendLang

/**
 * /chotenfuns 主命令
 *
 *   /chotenfuns                      -> 打开物品图鉴 (玩家)
 *   /chotenfuns menu                 -> 打开物品图鉴
 *   /chotenfuns give <player> <item> [amount]
 *   /chotenfuns list                 -> 列出已加载物品
 *   /chotenfuns reload               -> 重载配置与物品/配方
 */
@CommandHeader(
    name = "chotenfuns",
    aliases = ["ctf", "cfun"],
    description = "ChoTenFuns main command",
    permission = "chotenfuns.use",
    permissionDefault = PermissionDefault.TRUE,
)
object CommandChoTenFuns {

    /** 单次 give 命令允许的最大数量 */
    const val MAX_GIVE_AMOUNT = 2304 // 36 组

    @CommandBody
    val main = mainCommand {
        exec<CommandSender> {
            when (val s = sender) {
                is Player -> submit { GuideMenus.openMainMenu(s, 0) }
                else -> s.sendMessage("§bChoTenFuns §7- /chotenfuns menu | give | list | reload")
            }
        }
    }

    @CommandBody
    val menu = subCommand {
        exec<Player> {
            val player = sender
            submit { GuideMenus.openMainMenu(player, 0) }
        }
    }

    @CommandBody(permission = "chotenfuns.admin")
    val give = subCommand {
        dynamic("player") {
            suggestion<Player>(uncheck = true) { _, _ ->
                Bukkit.getOnlinePlayers().map { it.name }
            }
            dynamic("item") {
                suggestion<Player>(uncheck = true) { _, _ ->
                    ItemManager.all.flatMap { listOf(it.id, it.path) }.distinct()
                }
                dynamic("amount", optional = true) {
                    suggestion<Player>(uncheck = true) { _, _ -> listOf("1", "16", "64") }
                    exec<CommandSender> { handleGive(sender, ctx["player"], ctx["item"], ctx["amount"].toIntOrNull() ?: 1) }
                }
                exec<CommandSender> { handleGive(sender, ctx["player"], ctx["item"], 1) }
            }
        }
    }

    // 管理面: 列入已加载物品清单 (与 give/reload 同权限)。
    // 过去缺 permission, 会回落到 @CommandHeader 的 chotenfuns.use
    // (PermissionDefault.TRUE) -> 任意普通玩家可枚举全部物品 id。
    @CommandBody(permission = "chotenfuns.admin")
    val list = subCommand {
        exec<CommandSender> {
            val s = sender
            val items = ItemManager.all
            s.sendMessage("§b已加载 §f${items.size} §b件物品:")
            items.take(20).forEach { item ->
                s.sendMessage("§7 - §a${item.path} §8(${item.category})")
            }
            if (items.size > 20) s.sendMessage("§8... 共 ${items.size} 件")
        }
    }

    @CommandBody(permission = "chotenfuns.admin")
    val reload = subCommand {
        exec<CommandSender> {
            val s = sender
            ChoTenFun.reloadCustomConfig(async = false)
            s.sendMessage("§bChoTenFuns 配置已触发重载")
        }
    }

    private fun handleGive(sender: CommandSender, playerName: String, itemId: String, amount: Int) {
        submit {
            val target = Bukkit.getPlayerExact(playerName)
            if (target == null) {
                sender.sendMessage("§c玩家不在线: $playerName")
                return@submit
            }
            val stack = ItemManager.buildItem(itemId, target)
            if (stack == null) {
                sender.sendMessage("§c未找到物品: $itemId")
                return@submit
            }
            // amount > 64 时拆成多组发放 (原先 coerceIn(1,64) 会静默截断到 64)
            val safeAmount = amount.coerceIn(1, MAX_GIVE_AMOUNT)
            var remaining = safeAmount
            while (remaining > 0) {
                val size = minOf(remaining, stack.maxStackSize)
                remaining -= size
                val part = stack.clone().apply { setAmount(size) }
                target.inventory.addItem(part).values.forEach { leftover ->
                    target.world.dropItemNaturally(target.location, leftover)
                }
            }
            sender.sendMessage("§b已给予 §e${target.name} §f$safeAmount x §a$itemId")
        }
    }
}
