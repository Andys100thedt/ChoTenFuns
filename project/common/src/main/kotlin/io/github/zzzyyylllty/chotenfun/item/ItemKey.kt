package io.github.zzzyyylllty.chotenfun.item

import io.github.zzzyyylllty.chotenfun.logger.warningS
import io.github.zzzyyylllty.chotenfun.util.ExternalItemHelper
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack

/**
 * 统一的物品 key。
 *
 * ChoTenFuns 里一切物品引用都是字符串, 历史上只有两种:
 *   `material:iron_ore`     原版材质
 *   `chotenfuns:ruby`       本插件物品
 *
 * 现在新增第三种, 由 ItemBridge 支撑:
 *   `itemsadder:ruby_sword` 第三方物品库物品 (`<provider>:<id>`)
 *   `sertraline:ruby_stew`  Sertraline 物品 (由 [SertralineItemSource] 自动注册清单)
 *
 * 本类型把这三种形态解析成结构化对象, 并提供唯一的构建入口 [build], 让机器配方 /
 * 槽位过滤 / 物流 / 图鉴共用同一套语义, 避免各处重复写前缀判断。
 *
 * ## 裸 ID (无前缀) 的解析顺序
 * 1. `chotenfuns:` —— 本插件物品优先 (向后兼容: 老配置写 `ruby` 一直指本插件)
 * 2. `external-items.priority` 列出的外部源, 再补其余已挂钩源
 * 3. `material:` —— 原版材质兜底
 *
 * 因此 `ruby` → 本插件 ruby; 而 `itemsadder:ruby` 明确指向 ItemsAdder。
 */
sealed interface ItemKey {

    /** 规范化后的 key 串 (小写, 带前缀); 用于配方匹配与签名比较。 */
    val canonical: String

    /** 构建对应 ItemStack; 无法构建返回 null。 */
    fun build(amount: Int, player: Player? = null): ItemStack?

    /** 构建单个样本 (数量取定义默认或 1)。 */
    fun buildSample(player: Player? = null): ItemStack? = build(1, player)

    /** 原版材质 */
    data class Vanilla(val material: Material) : ItemKey {
        override val canonical: String get() = "${ExternalItemHelper.PREFIX_MATERIAL}${material.name.lowercase()}"

        override fun build(amount: Int, player: Player?): ItemStack =
            ItemStack(material, amount.coerceIn(1, material.maxStackSize))
    }

    /** 本插件物品 */
    data class ChoTen(val item: ChoTenItem) : ItemKey {
        override val canonical: String get() = item.fullId

        override fun build(amount: Int, player: Player?): ItemStack {
            val stack = ItemManager.buildItem(item, player)
            stack.amount = amount.coerceIn(1, stack.maxStackSize)
            return stack
        }
    }

    /** 外部物品源 (ItemBridge provider) */
    data class External(val provider: String, val id: String) : ItemKey {
        override val canonical: String get() = "$provider:$id"

        override fun build(amount: Int, player: Player?): ItemStack? {
            // 构建失败 (源未挂钩 / id 不存在) 一律 null, 调用方按"缺物品"处理
            val stack = if (player != null) {
                ExternalItemHelper.build(player, provider, id)
                    ?: ExternalItemHelper.buildNoPlayer(provider, id)
            } else {
                ExternalItemHelper.buildNoPlayer(provider, id)
            } ?: return null
            stack.amount = amount.coerceIn(1, stack.maxStackSize.coerceAtLeast(1))
            return stack
        }
    }

    /** 无法识别的 key (拼错的前缀 / 已卸载的源 / 不存在的材质) */
    data class Unknown(val raw: String) : ItemKey {
        override val canonical: String get() = raw.trim().lowercase()

        override fun build(amount: Int, player: Player?): ItemStack? = null
    }

    companion object {

        /**
         * 解析 key 串。永不抛异常 —— 未知形态返回 [Unknown]。
         *
         * @param allowBareExternal 裸 ID 是否允许回退到外部源 (默认 true)。
         *   配方匹配路径关闭它会更严格 (只有显式前缀才认外部源), 但会破坏
         *   "裸 ID = 本插件物品, 找不到再说" 的直觉, 故默认开启。
         */
        fun parse(raw: String?, allowBareExternal: Boolean = true): ItemKey? {
            val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val lower = s.lowercase()

            if (lower.startsWith(ExternalItemHelper.PREFIX_MATERIAL)) {
                return vanilla(lower.substringAfter(':'))
            }
            if (lower.startsWith(ExternalItemHelper.PREFIX_CHOTEN)) {
                val id = lower.substringAfter(':')
                return ItemManager.get(id)?.let { ChoTen(it) } ?: Unknown(s)
            }
            // 视作原版材质的别名前缀
            if (lower.startsWith("minecraft:") || lower.startsWith("mc:") || lower.startsWith("vanilla:")) {
                return vanilla(lower.substringAfter(':'))
            }

            // 显式外部源: <provider>:<id> —— 只有当该 provider 已挂钩时才认作外部源,
            // 否则说明是拼错的前缀, 交给后续裸 ID/材质逻辑兜底。
            // sertraline 特殊: 清单由 SertralineAllFileLoadPostEvent 自动同步, 即使
            // ItemBridge 的 Sertraline provider 还没挂钩, 也应认作外部源 (构建时才真正需要 provider)。
            val colon = lower.indexOf(':')
            if (colon > 0) {
                val provider = lower.substring(0, colon)
                val id = lower.substring(colon + 1)
                if (id.isNotEmpty()) {
                    if (ExternalItemHelper.hasProvider(provider)) {
                        return External(provider, id)
                    }
                    if (provider == SertralineItemSource.PROVIDER && SertralineItemSource.has(id)) {
                        return External(provider, id)
                    }
                }
            }

            // 裸 ID: chotenfuns 优先
            ItemManager.get(lower)?.let { return ChoTen(it) }

            // 裸 ID: 按优先级找外部源 (provider 的 id 大小写敏感, 用原串试)
            if (allowBareExternal && ExternalItemHelper.enabled) {
                for (provider in ExternalItemHelper.sources()) {
                    if (ExternalItemHelper.has(provider, s)) return External(provider, s)
                }
            }

            // 裸 ID: Sertraline 物品 (清单已同步但 ItemBridge provider 不可用时也能认)
            if (allowBareExternal && SertralineItemSource.has(s)) {
                return External(SertralineItemSource.PROVIDER, s)
            }

            // 原版材质兜底
            vanillaOrNull(lower)?.let { return it }

            return Unknown(s)
        }

        /** 解析并构建; key 无效或构建失败返回 null。 */
        fun build(raw: String?, amount: Int = 1, player: Player? = null): ItemStack? =
            parse(raw)?.build(amount, player)

        private fun vanilla(name: String): ItemKey {
            val mat = matchMaterial(name)
            return if (mat == null || mat.isAir) Unknown("material:$name") else Vanilla(mat)
        }

        private fun vanillaOrNull(name: String): ItemKey? {
            val mat = matchMaterial(name) ?: return null
            return if (mat.isAir) null else Vanilla(mat)
        }

        /** 材质名解析: 先原样, 再小写, 最后大写 (兼容 `iron_ore` / `IRON_ORE`)。 */
        private fun matchMaterial(name: String): Material? =
            Material.matchMaterial(name)
                ?: Material.matchMaterial(name.lowercase())
                ?: Material.matchMaterial(name.uppercase())
    }
}

/**
 * 物品 key 与 ItemStack 互转 (原版 / 本插件 / 外部源 三态)。
 *
 * - [keyOf] 识别一个 ItemStack 属于哪种 key。
 * - [build] 按 key 构建; [maxStackOf] 只取堆叠上限, 避免为拿一个数字构建整件物品。
 */
object ItemKeys {

    /**
     * 识别 ItemStack 的 key。
     *
     * 顺序: 本插件 NBT 标识 → 外部源反查 → 原版材质。
     * 本插件优先是为了让 `chotenfuns:` 物品在同时被某个 provider 认领时仍归属本插件。
     */
    fun keyOf(stack: ItemStack?): ItemKey? {
        if (stack == null || stack.type.isAir) return null
        runCatching { stack.getChoTenId() }.getOrNull()?.let { id ->
            ItemManager.get(id)?.let { return ItemKey.ChoTen(it) }
            // NBT 有标识但定义已卸载 (reload 改名): 仍按本插件 key 返回,
            // 让上层能识别出"这是个失效的本插件物品"而不是误判成原版方块
            return ItemKey.Unknown(id)
        }
        ExternalItemHelper.identify(stack)?.let { key ->
            val provider = key.substringBefore(':')
            val id = key.substringAfter(':')
            if (provider.isNotEmpty() && id.isNotEmpty()) return ItemKey.External(provider, id)
        }
        return ItemKey.Vanilla(stack.type)
    }

    /** 识别为规范化 key 串; 空气/不可识别返回 null。 */
    fun keyStringOf(stack: ItemStack?): String? = keyOf(stack)?.canonical

    /** 按 key 构建 ItemStack。 */
    fun build(key: String?, amount: Int = 1, player: Player? = null): ItemStack? =
        ItemKey.build(key, amount, player)

    /** key 的堆叠上限 (构建失败回退 64)。 */
    fun maxStackOf(key: String?): Int {
        val parsed = ItemKey.parse(key) ?: return 64
        if (parsed is ItemKey.Vanilla) return parsed.material.maxStackSize
        return parsed.build(1)?.maxStackSize ?: 64
    }

    /** 该 key 是否可被解析并构建 (物流预检用)。 */
    fun isBuildable(key: String?): Boolean {
        val parsed = ItemKey.parse(key) ?: return false
        return when (parsed) {
            is ItemKey.Vanilla -> true
            is ItemKey.Unknown -> false
            else -> parsed.build(1) != null
        }
    }

    /** 已知但当前无法构建的 key (外部源未挂钩等) 记一条告警, 便于排查配置。 */
    fun warnUnresolved(raw: String, context: String) {
        val parsed = ItemKey.parse(raw)
        if (parsed is ItemKey.Unknown) {
            warningS("Unresolved item key '$raw' in $context")
        } else if (parsed is ItemKey.External && parsed.build(1) == null) {
            warningS("External item '${parsed.canonical}' in $context could not be built (source not hooked or id missing)")
        }
    }
}
