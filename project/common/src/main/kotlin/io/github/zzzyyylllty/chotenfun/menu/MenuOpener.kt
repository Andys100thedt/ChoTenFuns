package io.github.zzzyyylllty.chotenfun.menu

import io.github.zzzyyylllty.chotenfun.logger.warningS
import org.bukkit.entity.Player
import taboolib.module.ui.openMenu
import taboolib.module.ui.type.Anvil
import taboolib.module.ui.type.Chest
import taboolib.module.ui.type.Hopper

/**
 * 通用菜单打开器: 打开一个**完全由菜单文件描述**的界面。
 *
 * 没有动态内容的菜单 (商店入口、提示页、导航页) 用不到图鉴/机器那套宿主逻辑,
 * 直接用这个打开:
 *
 * ```yaml
 * menus:
 *   shop_main:
 *     rows: 3
 *     title: "<#6fb3b0>商店"
 *     items:
 *       border: { material: black_stained_glass_pane, name: " " }
 *     layout:
 *       - "#########"
 *       - "##A###B##"
 *       - "#########"
 *     slots:
 *       A: { role: decoration, item: sword-icon }
 *       B: { role: close,  item: close }
 * ```
 *
 * 支持 `chest` / `hopper` / `anvil` 三种容器 (与 TabooLib `BukkitUI` 提供的类型一致);
 * `pageable-chest` 与 `storable-chest` 暂不做通用封装 —— 它们需要数据源,
 * 语义由宿主代码决定 (图鉴/物流各自手写翻页与存取规则)。
 */
object MenuOpener {

    /** 用菜单定义打开界面。 */
    fun open(player: Player, definition: MenuDefinition, placeholders: Map<String, String> = emptyMap()) {
        when (definition.type) {
            MenuDefinition.TYPE_HOPPER -> openHopper(player, definition, placeholders)
            MenuDefinition.TYPE_ANVIL -> openAnvil(player, definition, placeholders)
            else -> openChest(player, definition, placeholders)
        }
    }

    /** 按 id 打开。 */
    fun open(player: Player, menuId: String, placeholders: Map<String, String> = emptyMap()): Boolean {
        val definition = MenuRegistry.getOrFallback(menuId)
        if (definition == null) {
            warningS("Menu '$menuId' is not loaded - check the 'menus/' folder")
            return false
        }
        open(player, definition, placeholders)
        return true
    }

    // ------------------------------------------------------------------ //

    private fun openChest(player: Player, definition: MenuDefinition, placeholders: Map<String, String>) {
        val page = MenuRenderer.PageState(0, 0)
        val title = MenuRenderer.title(definition, placeholders)
        player.openMenu<Chest>(title) {
            rows(definition.resolvedRows)
            onBuild { _, inv ->
                MenuRenderer.paint(player, inv, definition, page, placeholders)
            }
            onClick(lock = true) { event ->
                val slot = definition.slots.firstOrNull { it.index == event.rawSlot } ?: return@onClick
                val action = slot.action ?: definition.defaultAction(slot.role) ?: defaultActionOf(slot.role)
                    ?: return@onClick
                MenuRenderer.run(action, player, handlers)
            }
        }
    }

    private fun openHopper(player: Player, definition: MenuDefinition, placeholders: Map<String, String>) {
        val page = MenuRenderer.PageState(0, 0)
        val title = MenuRenderer.title(definition, placeholders)
        player.openMenu<Hopper>(title) {
            onBuild { _, inv ->
                MenuRenderer.paint(player, inv, definition, page, placeholders)
            }
            onClick(lock = true) { event ->
                val slot = definition.slots.firstOrNull { it.index == event.rawSlot } ?: return@onClick
                val action = slot.action ?: definition.defaultAction(slot.role) ?: defaultActionOf(slot.role)
                    ?: return@onClick
                MenuRenderer.run(action, player, handlers)
            }
        }
    }

    private fun openAnvil(player: Player, definition: MenuDefinition, placeholders: Map<String, String>) {
        // 铁砧容器只有 3 个格 (输入/输入/输出), 布局照常解析, 超出部分自动忽略
        val page = MenuRenderer.PageState(0, 0)
        val title = MenuRenderer.title(definition, placeholders)
        player.openMenu<Anvil>(title) {
            onBuild { _, inv ->
                MenuRenderer.paint(player, inv, definition, page, placeholders)
            }
            onClick(lock = true) { event ->
                val slot = definition.slots.firstOrNull { it.index == event.rawSlot } ?: return@onClick
                val action = slot.action ?: definition.defaultAction(slot.role) ?: defaultActionOf(slot.role)
                    ?: return@onClick
                MenuRenderer.run(action, player, handlers)
            }
        }
    }

    /** 角色 -> 默认动作 (没写 `actions` 段时也能工作)。 */
    private fun defaultActionOf(role: MenuSlotRole): MenuAction? = when (role) {
        MenuSlotRole.CLOSE -> MenuAction(MenuActionType.CLOSE)
        MenuSlotRole.BACK -> MenuAction(MenuActionType.BACK)
        else -> null
    }

    private val handlers = MenuRenderer.ActionHandlers(
        open = { player, menuId, _ -> open(player, menuId) },
        back = { player ->
            player.closeInventory()
            true
        },
    )
}
