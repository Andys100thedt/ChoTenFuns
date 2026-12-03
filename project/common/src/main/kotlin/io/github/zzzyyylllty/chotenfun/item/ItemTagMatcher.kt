package io.github.zzzyyylllty.chotenfun.item

import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Tag
import org.bukkit.inventory.ItemStack

/**
 * 物品标签 (`#tag`) 匹配。
 *
 * 燃料表 / 配方 / 槽位过滤都可以用 `#tag` 形式一次匹配一批物品, 例如:
 *
 * ```yaml
 * fuels:
 *   - {item: "#minecraft:coals", burn: 1600, generation: 32}
 * ```
 *
 * 匹配按原版物品标签 ([ItemStack.isSimilar]-无关的 tags 查询) 进行, 因此标签内容
 * 完全由数据包 / 其他插件定义, ChoTenFuns 不维护自己的标签表。
 *
 * 注意: 只匹配"物品标签", 不匹配方块标签 (发电机的燃料是物品)。
 */
object ItemTagMatcher {

    /** 标签 key 前缀 (`#`); 也接受 `#minecraft:coals` / `#coals` 两种写法。 */
    const val PREFIX = "#"

    /** 该 key 是否是标签引用。 */
    fun isTag(key: String?): Boolean = key?.trim()?.startsWith(PREFIX) == true

    /**
     * 判断物品 key 是否命中标签引用。
     *
     * @param itemKey   规范化后的物品 key (`material:coal` / `chotenfuns:ruby` / 外部源)
     * @param tagKey    标签引用 (`#minecraft:coals`)
     */
    fun matches(itemKey: String, tagKey: String): Boolean {
        if (!isTag(tagKey)) return false
        val tagName = tagKey.trim().removePrefix(PREFIX).trim().lowercase()
        if (tagName.isEmpty()) return false
        val stack = ItemKeys.build(itemKey, 1) ?: return false
        return matchesStack(stack, tagName)
    }

    /** 判断 ItemStack 是否命中标签引用 (含无命名空间的简写: 先原版命名空间, 再 bukkit/chotenfuns)。 */
    fun matchesStack(stack: ItemStack, tagKey: String): Boolean {
        val tag = resolveTag(tagKey) ?: return false
        return runCatching { tag.isTagged(stack.type) }.getOrDefault(false)
    }

    /**
     * 解析标签引用为 Bukkit [Tag]。
     *
     * 走 `Bukkit.getTag("items", key, Material)` —— 1.21 的物品标签注册表名为
     * `items` (与 [Registry.ITEM] 对应); 标签不存在时返回 null, 调用方按"不匹配"处理。
     */
    fun resolveTag(tagKey: String): Tag<Material>? {
        for (key in candidateKeys(tagKey)) {
            val tag = runCatching { Bukkit.getTag(ITEM_REGISTRY, key, Material::class.java) }.getOrNull()
            if (tag != null) return tag
        }
        return null
    }

    /** 1.21 物品标签注册表名。 */
    private const val ITEM_REGISTRY = "items"

    /**
     * 解析标签引用的候选 [NamespacedKey] (无命名空间时依次给 minecraft / bukkit / chotenfuns)。
     * 校验与匹配共用, 保证两者语义一致。
     */
    fun candidateKeys(tagKey: String): List<NamespacedKey> {
        if (!isTag(tagKey)) return emptyList()
        val tagName = tagKey.trim().removePrefix(PREFIX).trim().lowercase()
        if (tagName.isEmpty()) return emptyList()
        val colon = tagName.indexOf(':')
        return if (colon > 0) {
            listOfNotNull(NamespacedKey.fromString(tagName))
        } else {
            listOf(NamespacedKey.minecraft(tagName), NamespacedKey("bukkit", tagName), NamespacedKey("chotenfuns", tagName))
        }
    }

    /**
     * 校验用: 该标签引用在服务端是否真实存在。
     *
     * 只在内容加载时调用 (不进入 tick 热路径)。标签为空通常意味着数据包写错了
     * 标签名, 值得一条告警。
     */
    fun tagExists(tagKey: String): Boolean = resolveTag(tagKey) != null
}
