package io.github.zzzyyylllty.chotenfun.menu

import taboolib.library.configuration.ConfigurationSection

/**
 * 一个"自定义菜单物品"的原始声明 (未归一化)。
 *
 * 归一化 (把 `material` / `chotenfuns:` / `<provider>:<id>` 解析成可构建的形态)
 * 由 [MenuItemTemplate.resolve] 完成, 而它依赖 [io.github.zzzyyylllty.chotenfun.item.ItemKey]
 * (最终需要 Bukkit 运行时)。这里刻意保持纯数据, 因此可以在离线单测里直接断言。
 *
 * ## 与 CraftEngine 物品配置 (`configuration/items/xxx.yml`) 的关系
 *
 * 形态刻意对齐 CE 的物品定义 (`material` / `data.item_name` / `data.lore` /
 * `custom_model_data` / `item_model`), 便于把资源包里的图标直接抄过来:
 *
 * ```yaml
 * items:
 *   guide/back:
 *     material: barrier
 *     item-model: "chotenfuns:item/gui/back"
 *     custom-model-data: 10002
 *     name: "<#c4797a>返回"
 *     lore:
 *       - "<#9a9aa2>返回上一级菜单"
 *     amount: 1
 *     glint: false
 *     unbreakable: false
 *     damage: 0
 * ```
 *
 * 三种写法都接受 (兼容 CE 的嵌套式):
 *   - 扁平: `name` / `lore` / `glint`
 *   - CE 风格: `data: { item_name: ..., lore: [...] }`
 *   - 坐标式: `item-model` / `item_model` / `model-path`
 *
 * @property material 原版材质 (大小写不敏感; 可为 `material:iron_ingot` / `chotenfuns:ruby` /
 *   `<provider>:<id>` 等任意 item key)
 * @property name 展示名 (MiniMessage; 空串 = 不设置)
 * @property lore 描述行 (MiniMessage)
 * @property itemModel 1.21.2+ 的 item-model (命名空间路径, 如 `chotenfuns:item/gui/back`)
 * @property customModelData 旧版资源包方案 (CustomModelData)
 * @property amount 数量
 * @property glint 附魔光效
 * @property unbreakable 无法破坏
 * @property damage 耐久损耗值 (0 = 不设置; 用于状态图标分档)
 * @property extra 其他未识别的键 (保留扩展)
 */
data class MenuItemTemplate(
    val id: String,
    val material: String,
    val name: String = "",
    val lore: List<String> = emptyList(),
    val itemModel: String? = null,
    val customModelData: Int? = null,
    val amount: Int = 1,
    val glint: Boolean = false,
    val unbreakable: Boolean = false,
    val damage: Int = 0,
    val extra: Map<String, Any> = emptyMap(),
) {

    /**
     * 叠加文本/图标覆盖后得到新的模板 (槽位内联声明用)。
     *
     * 只覆盖"非空"的字段: 槽位里写 `name: ""` 无法清空模板的名字, 想清空请写空格。
     */
    fun overlay(
        name: String? = null,
        lore: List<String>? = null,
        material: String? = null,
        itemModel: String? = null,
        customModelData: Int? = null,
        amount: Int? = null,
    ): MenuItemTemplate = copy(
        name = name ?: this.name,
        lore = lore ?: this.lore,
        material = material?.takeIf { it.isNotBlank() } ?: this.material,
        itemModel = itemModel ?: this.itemModel,
        customModelData = customModelData ?: this.customModelData,
        amount = amount ?: this.amount,
    )

    companion object {

        /** 声明段里"已解析成字段"的键; 其余进 [extra]。 */
        private val KNOWN_KEYS = setOf(
            "material", "item", "id", "type",
            "name", "item-name", "item_name", "display-name", "display_name",
            "lore", "description",
            "item-model", "item_model", "model-path", "model_path", "itemmodel",
            "custom-model-data", "custom_model_data", "cmd", "model-data", "model_data",
            "amount", "count",
            "glint", "shiny", "enchant-glow",
            "unbreakable",
            "damage", "durability",
            "extra", "data",
        )

        /**
         * 解析一个自定义菜单物品 (`items` 段的子节点)。
         *
         * @param id 物品 id (菜单内部引用名)
         * @return 解析成功返回模板; 缺 `material` 返回 null (调用方告警)
         */
        fun parse(id: String, section: ConfigurationSection): MenuItemTemplate? {
            // `data` 段 (CE 风格) 优先于扁平写法: 它是"显式覆盖"
            val data = section.getConfigurationSection("data")
            val material = (
                section.getString("material")
                    ?: section.getString("item")
                    ?: section.getString("Item")
                    ?: data?.getString("material")
                )?.trim()?.takeIf { it.isNotEmpty() } ?: return null

            val name = firstNonEmpty(
                section.getString("name"),
                section.getString("item-name"),
                section.getString("item_name"),
                section.getString("display-name"),
                section.getString("display_name"),
                data?.getString("item_name"),
                data?.getString("item-name"),
                data?.getString("name"),
            ) ?: ""

            val lore = firstNonEmptyList(
                section.getStringList("lore"),
                section.getStringList("description"),
                data?.getStringList("lore"),
                data?.getStringList("description"),
            ) ?: emptyList()

            val itemModel = firstNonEmpty(
                section.getString("item-model"),
                section.getString("item_model"),
                section.getString("itemModel"),
                section.getString("model-path"),
                section.getString("model_path"),
                data?.getString("item_model"),
                data?.getString("item-model"),
            )

            val cmd = firstInt(
                section.getString("custom-model-data"),
                section.getString("custom_model_data"),
                section.getString("model-data"),
                section.getString("model_data"),
                section.getString("cmd"),
                data?.getString("custom_model_data"),
                data?.getString("custom-model-data"),
                data?.getString("model_data"),
            )

            val amount = (firstInt(
                section.getString("amount"),
                section.getString("count"),
                data?.getString("count"),
                data?.getString("amount"),
            ) ?: 1).coerceAtLeast(1)

            val glint = section.getBoolean("glint", false) ||
                section.getBoolean("shiny", false) ||
                section.getBoolean("enchant-glow", false) ||
                (data?.getBoolean("enchantment_glint_override", false) ?: false)

            val unbreakable = section.getBoolean("unbreakable", false) ||
                (data?.getBoolean("unbreakable", false) ?: false)

            val damage = firstInt(
                section.getString("damage"),
                section.getString("durability"),
                data?.getString("damage"),
                data?.getString("max_damage"),
            ) ?: 0

            val extra = LinkedHashMap<String, Any>()
            for (key in section.getKeys(false)) {
                if (key in KNOWN_KEYS) continue
                section.get(key)?.let { extra[key] = it }
            }

            return MenuItemTemplate(
                id = id,
                material = material,
                name = name,
                lore = lore,
                itemModel = itemModel,
                customModelData = cmd,
                amount = amount,
                glint = glint,
                unbreakable = unbreakable,
                damage = damage,
                extra = extra,
            )
        }

        private fun firstNonEmpty(vararg values: String?): String? =
            values.firstOrNull { !it.isNullOrBlank() }?.trim()

        private fun firstNonEmptyList(vararg values: List<String>?): List<String>? =
            values.firstOrNull { it != null && it.isNotEmpty() }

        private fun firstInt(vararg values: String?): Int? =
            values.firstNotNullOfOrNull { it?.trim()?.toIntOrNull() }
    }
}
