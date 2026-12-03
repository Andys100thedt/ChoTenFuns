package io.github.zzzyyylllty.chotenfun.item

/**
 * ChoTenFuns 物品定义 (从 items 目录下的 yml 读取)
 *
 * @property id          物品 ID, 如 "ruby_sword" 或带命名空间 "chotenfuns:ruby_sword"
 * @property material    原版材质, 如 DIAMOND_SWORD
 * @property name        显示名称 (MiniMessage, 十六进制颜色)
 * @property lore        描述列表 (MiniMessage)
 * @property category    所属分类 ID
 * @property itemModel   1.21.2+ item-model (命名空间路径, 如 "chotenfuns:item/ruby_sword")
 * @property customModelData  CustomModelData (旧版资源包方案 fallback)
 * @property glint       是否附魔光效
 * @property unbreakable 是否无法破坏
 * @property amount      默认给与时数量
 * @property options     其他自定义选项 (保留扩展)
 */
data class ChoTenItem(
    val id: String,
    val material: String,
    val name: String = "",
    val lore: List<String> = emptyList(),
    val category: String = DEFAULT_CATEGORY,
    val itemModel: String? = null,
    val customModelData: Int? = null,
    val glint: Boolean = false,
    val unbreakable: Boolean = false,
    val amount: Int = 1,
    val options: Map<String, Any> = emptyMap(),
) {

    /** 完整命名空间 ID, 用于 NBT 标识 */
    val fullId: String
        get() = if (id.contains(':')) id else "$DEFAULT_NAMESPACE:$id"

    /** 不含命名空间的路径 */
    val path: String
        get() = id.substringAfter(':')

    /** 所属分类 ID (未定义分类时归入其他) */
    fun resolvedCategory(): String = category.ifBlank { DEFAULT_CATEGORY }

    companion object {
        const val DEFAULT_NAMESPACE = "chotenfuns"
        const val DEFAULT_CATEGORY = "other"
    }
}
