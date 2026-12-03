package io.github.zzzyyylllty.chotenfun.menu

import io.github.zzzyyylllty.chotenfun.item.CategoryManager
import io.github.zzzyyylllty.chotenfun.item.ChoTenItem
import io.github.zzzyyylllty.chotenfun.item.ItemManager
import io.github.zzzyyylllty.chotenfun.recipe.RecipeManager
import org.bukkit.Material

/**
 * 内置**兜底菜单**。
 *
 * 正常情况下所有菜单都来自 `plugins/ChoTenFuns/menus/` 下的 yml (可任意自定义)。
 * 但玩家指令 `/chotenfun` 不该因为有人误删了 `guide.yml` 就报错 —— 因此这里
 * 用代码注册一份最小可用的兜底定义:
 *
 *  - 只在注册表里**找不到**同名菜单时使用 ([MenuRegistry.getOrFallback]);
 *  - 不会被 `/ctf reload` 清掉 (注册在 [MenuRegistry.registerFallback]);
 *  - 一旦 `menus/` 下出现同 id 的菜单, 文件立即接管。
 */
object MenuDefaults {

    /** 图鉴主菜单 id (文件与兜底共用)。 */
    const val GUIDE_MAIN = "guide_main"

    /** 图鉴分类菜单 id。 */
    const val GUIDE_CATEGORY = "guide_category"

    /** 图鉴详情菜单 id。 */
    const val GUIDE_ITEM = "guide_item"

    /** 机器菜单 id。 */
    const val MACHINE = "machine"

    /** 物流终端菜单 id。 */
    const val CARGO_TERMINAL = "cargo_terminal"

    /** 全部内置兜底 id。 */
    val IDS: List<String> = listOf(GUIDE_MAIN, GUIDE_CATEGORY, GUIDE_ITEM, MACHINE, CARGO_TERMINAL)

    /** 注册全部兜底菜单 (幂等)。 */
    fun registerAll() {
        MenuRegistry.registerFallback(guideMain())
        MenuRegistry.registerFallback(guideCategory())
        MenuRegistry.registerFallback(guideItem())
        MenuRegistry.registerFallback(machine())
        MenuRegistry.registerFallback(cargoTerminal())
    }

    // ------------------------------------------------------------------ //
    // 图鉴
    // ------------------------------------------------------------------ //

    private fun guideMain(): MenuDefinition = MenuDefinition(
        id = GUIDE_MAIN,
        type = MenuDefinition.TYPE_CHEST,
        rows = 6,
        title = "<#6fb3b0>物品图鉴 <#6d6d76>- <#e4e4e8>分类",
        source = "built-in fallback",
        items = CommonItems.all + mapOf(
            "info" to MenuItemTemplate(
                id = "info",
                material = "BOOK",
                name = "<#6fb3b0>ChoTenFuns 物品图鉴",
                lore = listOf("<#9a9aa2>浏览全部自定义物品", "<#9a9aa2>点击物品查看配方"),
            ),
            "category" to MenuItemTemplate(
                id = "category",
                material = "CHEST",
                name = "<#e4e4e8>%category%",
                lore = listOf("<#9a9aa2>%count% 件物品", "<#6d6d76>左键查看"),
            ),
        ),
        layout = MenuLayout(
            rows = listOf(
                "#########",
                "#########",
                "#########",
                "#########",
                "#       #",
                "##P#B#C##",
            ),
            chars = mapOf(
                '#' to MenuSlot(index = -1, char = '#', role = MenuSlotRole.BORDER, item = "border"),
                'P' to MenuSlot(index = -1, char = 'P', role = MenuSlotRole.PREV_PAGE, item = "prev-page"),
                'N' to MenuSlot(index = -1, char = 'N', role = MenuSlotRole.NEXT_PAGE, item = "next-page"),
                'I' to MenuSlot(index = -1, char = 'I', role = MenuSlotRole.PAGE_INFO, item = "page-info"),
                'B' to MenuSlot(index = -1, char = 'B', role = MenuSlotRole.BACK, item = "back"),
                'C' to MenuSlot(index = -1, char = 'C', role = MenuSlotRole.CLOSE, item = "close"),
                'K' to MenuSlot(index = -1, char = 'K', role = MenuSlotRole.GUIDE_CATEGORY, item = "category"),
            ),
            explicit = listOf(
                MenuSlot(index = 4, role = MenuSlotRole.DECORATION, item = "info"),
                MenuSlot(index = 46, role = MenuSlotRole.PREV_PAGE, item = "prev-page"),
                MenuSlot(index = 48, role = MenuSlotRole.PAGE_INFO, item = "page-info"),
                MenuSlot(index = 49, role = MenuSlotRole.BACK, item = "back"),
                MenuSlot(index = 50, role = MenuSlotRole.CLOSE, item = "close"),
                MenuSlot(index = 52, role = MenuSlotRole.NEXT_PAGE, item = "next-page"),
            ),
        ),
    )

    private fun guideCategory(): MenuDefinition = MenuDefinition(
        id = GUIDE_CATEGORY,
        type = MenuDefinition.TYPE_CHEST,
        rows = 6,
        title = "<#6fb3b0>%category% <#6d6d76>- <#e4e4e8>物品",
        source = "built-in fallback",
        items = CommonItems.all + mapOf(
            "info" to MenuItemTemplate(
                id = "info",
                material = "BOOK",
                name = "<#6fb3b0>%category%",
                lore = listOf("<#9a9aa2>共 %count% 件物品"),
            ),
            "item" to MenuItemTemplate(
                id = "item",
                material = "PAPER",
                name = "<#e4e4e8>%item%",
                lore = listOf("<#6d6d76>左键查看配方"),
            ),
        ),
        layout = MenuLayout(
            explicit = listOf(
                MenuSlot(index = 4, role = MenuSlotRole.DECORATION, item = "info"),
                MenuSlot(index = 45, role = MenuSlotRole.PREV_PAGE, item = "prev-page"),
                MenuSlot(index = 48, role = MenuSlotRole.PAGE_INFO, item = "page-info"),
                MenuSlot(index = 49, role = MenuSlotRole.BACK, item = "back"),
                MenuSlot(index = 50, role = MenuSlotRole.CLOSE, item = "close"),
                MenuSlot(index = 53, role = MenuSlotRole.NEXT_PAGE, item = "next-page"),
            ),
        ),
    )

    private fun guideItem(): MenuDefinition = MenuDefinition(
        id = GUIDE_ITEM,
        type = MenuDefinition.TYPE_CHEST,
        rows = 6,
        title = "<#6fb3b0>%item%",
        source = "built-in fallback",
        items = CommonItems.all + mapOf(
            "item-display" to MenuItemTemplate(
                id = "item-display",
                material = "PAPER",
                name = "<#e4e4e8>%item%",
            ),
            "recipe-type" to MenuItemTemplate(
                id = "recipe-type",
                material = "CRAFTING_TABLE",
                name = "<#d6c68a>%type%",
            ),
            "recipe-slot" to MenuItemTemplate(
                id = "recipe-slot",
                material = "GRAY_STAINED_GLASS_PANE",
                name = "<#6d6d76> ",
            ),
            "recipe-result" to MenuItemTemplate(
                id = "recipe-result",
                material = "PAPER",
                name = "<#e4e4e8>%item%",
            ),
            "recipe-missing" to MenuItemTemplate(
                id = "recipe-missing",
                material = "BARRIER",
                name = "<#c4797a>暂无配方",
                lore = listOf("<#6d6d76>该物品没有已登记的配方"),
            ),
            "arrow" to MenuItemTemplate(
                id = "arrow",
                material = "SPECTRAL_ARROW",
                name = "<#6fb3b0>➜",
            ),
        ),
        layout = MenuLayout(
            explicit = listOf(
                MenuSlot(index = 4, role = MenuSlotRole.GUIDE_ITEM_DISPLAY, item = "item-display"),
                MenuSlot(index = 15, role = MenuSlotRole.RECIPE_TYPE, item = "recipe-type"),
                MenuSlot(index = 10, role = MenuSlotRole.RECIPE_SLOT, item = "recipe-slot"),
                MenuSlot(index = 11, role = MenuSlotRole.RECIPE_SLOT, item = "recipe-slot"),
                MenuSlot(index = 12, role = MenuSlotRole.RECIPE_SLOT, item = "recipe-slot"),
                MenuSlot(index = 19, role = MenuSlotRole.RECIPE_SLOT, item = "recipe-slot"),
                MenuSlot(index = 20, role = MenuSlotRole.RECIPE_SLOT, item = "recipe-slot"),
                MenuSlot(index = 21, role = MenuSlotRole.RECIPE_SLOT, item = "recipe-slot"),
                MenuSlot(index = 28, role = MenuSlotRole.RECIPE_SLOT, item = "recipe-slot"),
                MenuSlot(index = 29, role = MenuSlotRole.RECIPE_SLOT, item = "recipe-slot"),
                MenuSlot(index = 30, role = MenuSlotRole.RECIPE_SLOT, item = "recipe-slot"),
                MenuSlot(index = 23, role = MenuSlotRole.ARROW, item = "arrow"),
                MenuSlot(index = 25, role = MenuSlotRole.RECIPE_RESULT, item = "recipe-result"),
                MenuSlot(index = 48, role = MenuSlotRole.PREV_PAGE, item = "prev-page"),
                MenuSlot(index = 49, role = MenuSlotRole.BACK, item = "back"),
                MenuSlot(index = 50, role = MenuSlotRole.CLOSE, item = "close"),
                MenuSlot(index = 52, role = MenuSlotRole.NEXT_PAGE, item = "next-page"),
            ),
        ),
    )

    // ------------------------------------------------------------------ //
    // 机器 / 物流
    // ------------------------------------------------------------------ //

    private fun machine(): MenuDefinition = MenuDefinition(
        id = MACHINE,
        type = MenuDefinition.TYPE_CHEST,
        rows = 6,
        // `ui.title` 里的 %machine% / %status% 会被 [MachineMenus] 填上
        title = "<#6d6d76>机器 <#6fb3b0>%machine% <#6d6d76>(<#e4e4e8>%status%<#6d6d76>)",
        source = "built-in fallback",
        items = CommonItems.all + mapOf(
            "progress" to MenuItemTemplate(
                id = "progress",
                material = "LIME_STAINED_GLASS_PANE",
                name = "<#7fa87a>进度 %progress%%",
                lore = listOf("<#9a9aa2>%progress-bar%", "<#9a9aa2>剩余 <#6fb3b0>%time%<#9a9aa2> 秒", "<#9a9aa2>配方 <#d6c68a>%recipe%"),
            ),
            "energy" to MenuItemTemplate(
                id = "energy",
                material = "LIGHTNING_ROD",
                name = "<#d6c68a>能量 %energy%<#6d6d76> / %max-energy%",
                lore = listOf("<#9a9aa2>%energy-bar%", "<#9a9aa2>电网 <#6fb3b0>%grid%<#6d6d76>/<#6fb3b0>%grid-max%"),
            ),
            "status" to MenuItemTemplate(
                id = "status",
                material = "YELLOW_STAINED_GLASS_PANE",
                name = "<#d6c68a>%status-name%",
                lore = listOf("<#9a9aa2>%status%"),
            ),
            "info" to MenuItemTemplate(
                id = "info",
                material = "BOOK",
                name = "<#6fb3b0>%machine%",
                lore = listOf("<#9a9aa2>类型 <#e4e4e8>%type%", "<#9a9aa2>状态 <#e4e4e8>%status-name%"),
            ),
            "pause" to MenuItemTemplate(
                id = "pause",
                material = "CLOCK",
                name = "<#c2a06a>%pause%",
                lore = listOf("<#9a9aa2>点击切换暂停/继续"),
            ),
            "redstone" to MenuItemTemplate(
                id = "redstone",
                material = "REPEATER",
                name = "<#c2a06a>红石模式: <#e4e4e8>%redstone%",
                lore = listOf("<#9a9aa2>点击切换 忽略/有信号/无信号"),
            ),
            "auto-output" to MenuItemTemplate(
                id = "auto-output",
                material = "HOPPER",
                name = "<#6fb3b0>自动输出: <#e4e4e8>%auto-output%",
                lore = listOf("<#6d6d76>物流网络接入后生效"),
            ),
        ),
        layout = MenuLayout(
            rows = listOf(
                "#########",
                "#########",
                "#########",
                "#########",
                "#########",
                "#########",
            ),
            chars = mapOf(
                '#' to MenuSlot(index = -1, char = '#', role = MenuSlotRole.BORDER, item = "border"),
            ),
            explicit = listOf(
                MenuSlot(index = 45, role = MenuSlotRole.MACHINE_PAUSE, item = "pause"),
                MenuSlot(index = 46, role = MenuSlotRole.MACHINE_REDSTONE, item = "redstone"),
                MenuSlot(index = 47, role = MenuSlotRole.MACHINE_AUTO_OUTPUT, item = "auto-output"),
                MenuSlot(index = 53, role = MenuSlotRole.CLOSE, item = "close"),
            ),
        ),
        sounds = mapOf("click" to "minecraft:ui.button.click"),
    )

    private fun cargoTerminal(): MenuDefinition = MenuDefinition(
        id = CARGO_TERMINAL,
        type = MenuDefinition.TYPE_CHEST,
        rows = 6,
        title = "<#6d6d76>物流终端 <#6fb3b0>%count%<#6d6d76>种 <#6d6d76>(<#e4e4e8>%page%<#6d6d76>/<#e4e4e8>%max%)",
        source = "built-in fallback",
        items = CommonItems.all + mapOf(
            "item" to MenuItemTemplate(
                id = "item",
                material = "PAPER",
                name = "<#e4e4e8>%item%",
                lore = listOf("<#9a9aa2>共 <#6fb3b0>%amount%<#9a9aa2> 件", "<#6d6d76>左键取一组 / 右键取一件"),
            ),
            "terminal-info" to MenuItemTemplate(
                id = "terminal-info",
                material = "CHEST",
                name = "<#6fb3b0>物流终端",
                lore = listOf("<#9a9aa2>物品种类: <#e4e4e8>%count%", "<#9a9aa2>Shift+点击背包物品 = 存入"),
            ),
        ),
        layout = MenuLayout(
            rows = listOf(
                "#########",
                "#########",
                "#########",
                "#########",
                "#########",
                "#########",
            ),
            chars = mapOf(
                '#' to MenuSlot(index = -1, char = '#', role = MenuSlotRole.BORDER, item = "border"),
            ),
            explicit = listOf(
                MenuSlot(index = 45, role = MenuSlotRole.PREV_PAGE, item = "prev-page"),
                MenuSlot(index = 49, role = MenuSlotRole.CARGO_INFO, item = "terminal-info"),
                MenuSlot(index = 53, role = MenuSlotRole.NEXT_PAGE, item = "next-page"),
            ),
        ),
    )
}

/**
 * 所有菜单都会用到的通用图标 (边框/翻页/返回/关闭)。
 *
 * 这些 id 在随包发布的 yml 里也有同名声明; 兜底定义里再写一份, 是为了让
 * "整个 menus/ 目录被删掉" 这种极端情况也能正常打开菜单。
 */
object CommonItems {

    val border = MenuItemTemplate(
        id = "border",
        material = "GRAY_STAINED_GLASS_PANE",
        name = "<#6d6d76> ",
    )

    val prevPage = MenuItemTemplate(
        id = "prev-page",
        material = "ARROW",
        name = "<#6fb3b0>上一页 <#e4e4e8>(%page%)",
        lore = listOf("<#9a9aa2>点击查看上一页"),
    )

    val nextPage = MenuItemTemplate(
        id = "next-page",
        material = "SPECTRAL_ARROW",
        name = "<#6fb3b0>下一页 <#e4e4e8>(%page%)",
        lore = listOf("<#9a9aa2>点击查看下一页"),
    )

    val pageInfo = MenuItemTemplate(
        id = "page-info",
        material = "CLOCK",
        name = "<#d6c68a>第 %page% / %max% 页",
    )

    val back = MenuItemTemplate(
        id = "back",
        material = "BARRIER",
        name = "<#c4797a>返回",
        lore = listOf("<#9a9aa2>返回上一级菜单"),
    )

    val close = MenuItemTemplate(
        id = "close",
        material = "STRUCTURE_VOID",
        name = "<#c4797a>关闭菜单",
        lore = listOf("<#9a9aa2>点击关闭"),
    )

    val all: Map<String, MenuItemTemplate> = mapOf(
        "border" to border,
        "prev-page" to prevPage,
        "next-page" to nextPage,
        "page-info" to pageInfo,
        "back" to back,
        "close" to close,
    )

    /** 材质回退 (菜单文件写坏时用)。 */
    fun fallbackMaterial(name: String): Material = when (name) {
        "border" -> Material.GRAY_STAINED_GLASS_PANE
        "prev-page" -> Material.ARROW
        "next-page" -> Material.SPECTRAL_ARROW
        "page-info" -> Material.CLOCK
        "back" -> Material.BARRIER
        "close" -> Material.STRUCTURE_VOID
        else -> Material.STONE
    }
}

/**
 * 纯数据侧的"分类 / 物品清单"快照 (菜单渲染的输入, 不触碰 Bukkit)。
 *
 * 之所以放在菜单包里: 图鉴菜单的翻页参数 (`%count%`/`%page%`) 必须能在没有
 * Bukkit 的环境里算出来, 因此分页逻辑做成纯函数, 便于单测。
 */
object MenuContentIndex {

    /** 按 priority -> id 排序的全部分类 id。 */
    fun categoryIds(): List<String> = CategoryManager.all.map { it.id }

    /** 某个分类下的物品 (按 id 排序)。 */
    fun itemsIn(categoryId: String): List<ChoTenItem> = CategoryManager.itemsIn(categoryId)

    /** 全部物品。 */
    fun allItems(): List<ChoTenItem> = ItemManager.all

    /** 某物品的展示名 (走 MiniMessage 原文, 供占位符用)。 */
    fun itemName(item: ChoTenItem): String = item.name.ifBlank { item.path }

    /** 某物品的配方数量 (仅展示用)。 */
    fun recipeCount(itemId: String): Int = RecipeManager.getRecipes(itemId).size

    /** 分页: 返回总页数 (至少 1)。 */
    fun pageCount(total: Int, pageSize: Int): Int {
        if (pageSize <= 0) return 1
        if (total <= 0) return 1
        return (total + pageSize - 1) / pageSize
    }

    /** 取一页切片 (页码越界自动夹取)。 */
    fun <T> slice(list: List<T>, page: Int, pageSize: Int): List<T> {
        if (pageSize <= 0 || list.isEmpty()) return emptyList()
        val maxPage = pageCount(list.size, pageSize) - 1
        val safe = page.coerceIn(0, maxPage)
        val from = safe * pageSize
        return list.subList(from, minOf(from + pageSize, list.size))
    }
}
