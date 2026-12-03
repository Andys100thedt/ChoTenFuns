package io.github.zzzyyylllty.chotenfun.recipe

import io.github.zzzyyylllty.chotenfun.item.ItemKey
import io.github.zzzyyylllty.chotenfun.menu.GuideMenus
import io.github.zzzyyylllty.chotenfun.util.toComponent
import org.bukkit.Material
import org.bukkit.inventory.ItemStack
import taboolib.library.xseries.XMaterial

/**
 * 配方展示图标构建 (仅展示)
 */
object RecipeTypeIcon {

    /** 配方类型图标 */
    fun recipeTypeIcon(type: ChoTenRecipeType?): ItemStack {
        if (type == null) {
            return GuideMenus.buildIcon(
                XMaterial.BOOK,
                "<#9a9aa2>未知配方类型",
                listOf("<#6d6d76>未在 recipe_types.yml 中定义"),
            )
        }
        val material = XMaterial.matchXMaterial(type.material).orElse(XMaterial.CRAFTING_TABLE)
        return GuideMenus.buildIcon(
            material = material,
            name = type.name.ifBlank { "<#e4e4e8>${type.id}" },
            lore = type.description.ifEmpty { listOf("<#6d6d76>${type.id}") },
            cmd = type.customModelData,
        )
    }

    /** 箭头分隔 */
    fun arrow(): ItemStack = GuideMenus.buildIcon(
        XMaterial.SPECTRAL_ARROW,
        "<#6fb3b0>➜",
        emptyList(),
    )

    /**
     * 原料图标:
     *   chotenfuns:xxx    -> ItemManager 构建
     *   <provider>:<id>   -> 外部物品源构建 (ItemBridge)
     *   material:XXX      -> 原版材质
     *   ""                -> 灰色玻璃板占位
     *   未知              -> 屏障占位
     */
    fun ingredientIcon(ingredient: String): ItemStack {
        val s = ingredient.trim()
        if (s.isEmpty()) return placeholder()

        // 统一走 ItemKey: 外部源 / 本插件物品直接构建, 原版材质再补一层显示名处理
        return when (val key = ItemKey.parse(s)) {
            null -> placeholder()
            is ItemKey.Unknown -> unknownItem(s)
            is ItemKey.Vanilla -> vanillaIcon(key.material)
            else -> key.buildSample() ?: unknownItem(s)
        }
    }

    /** 原版材质图标 (补一层可读显示名)。 */
    private fun vanillaIcon(material: Material): ItemStack {
        if (material.isAir) return unknownItem(material.name)
        val stack = ItemStack(material)
        val meta = stack.itemMeta ?: return stack
        meta.displayName(GuideMenus.noItalic("<#e4e4e8>${material.name.lowercase().replace('_', ' ')}"))
        stack.itemMeta = meta
        return stack
    }

    private fun unknownItem(raw: String): ItemStack = GuideMenus.buildIcon(
        XMaterial.BARRIER,
        "<#c4797a>未知物品",
        listOf("<#6d6d76>$raw"),
    )

    private fun placeholder(): ItemStack = GuideMenus.buildIcon(
        XMaterial.GRAY_STAINED_GLASS_PANE,
        "<#6d6d76> ",
        emptyList(),
    )
}
