package io.github.zzzyyylllty.chotenfun.util

import cn.gtemc.itembridge.api.ItemBridge
import cn.gtemc.itembridge.api.Provider
import cn.gtemc.itembridge.api.context.BuildContext
import cn.gtemc.itembridge.core.BukkitItemBridge
import io.github.zzzyyylllty.chotenfun.logger.fineS
import io.github.zzzyyylllty.chotenfun.logger.infoS
import io.github.zzzyyylllty.chotenfun.logger.severeS
import io.github.zzzyyylllty.chotenfun.logger.warningS
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack

/**
 * 外部物品源桥 (ItemBridge)
 *
 * ChoTenFuns 自身物品 (`chotenfuns:xxx`) 与原版材质 (`material:XXX`) 之外, 还可以把
 * 任意受 ItemBridge 支持的第三方物品库当作**生成源**, 用 `<provider>:<id>` 形式的
 * key 在机器配方 / 槽位过滤 / 物流 / 图鉴中引用:
 *
 *   itemsadder:ruby_sword      ItemsAdder 物品
 *   oraxen:my_pickaxe          Oraxen 物品
 *   mmoitems:SWORD/RUBY        MMOItems 物品
 *   neigeitems:some_item       NeigeItems 物品
 *   craftengine:my_block       CraftEngine 物品
 *   ...
 *
 * 数据流:
 *   - **构建** (key -> ItemStack): [build] / [buildNoPlayer] 把 `provider:id` 交给对应 provider。
 *   - **识别** (ItemStack -> key): [identify] / [keyOf] 反查物品属于哪个 provider, 用于
 *     机器槽位读取与物流搬运 —— 没有这一步, 外部物品放进机器后会变成"无法识别"。
 *
 * 本插件**只做消费方**, 不把自身注册为 Provider (外部插件请继续用 `chotenfuns:` 前缀,
 * 那是本插件物品的私有命名空间, 与 ItemBridge 无关)。
 */
object ExternalItemHelper {

    /** 本插件物品的 key 前缀 */
    const val PREFIX_CHOTEN = "chotenfuns:"

    /** 原版材质的 key 前缀 */
    const val PREFIX_MATERIAL = "material:"

    /** 视作原版材质的别名前缀 */
    private val VANILLA_PREFIXES = setOf("minecraft:", "mc:", "vanilla:")

    /**
     * 内建的非 ItemBridge 源: 这些前缀由本插件自行解析, 不参与 provider 查找。
     * 大小写不敏感 (key 在读取时统一 lowercase)。
     */
    val RESERVED_PREFIXES = setOf("chotenfuns", "material", "minecraft", "mc", "vanilla")

    /**
     * 全部物品源桥。null = ItemBridge 初始化失败 (缺库/异常), 此时外部源静默不可用,
     * 插件其余功能 (纯 chotenfuns:/material:) 不受影响。
     */
    @Volatile
    var bridge: ItemBridge<ItemStack?, Player?>? = null
        private set

    /**
     * 已挂钩的 provider 名 (小写)。用于:
     *   - 判断某前缀是否真的是可用外部源 (而非拼错的 chotenfuns)
     *   - 按配置顺序遍历
     */
    @Volatile
    private var hooked: Set<String> = emptySet()

    /**
     * 物品源解析顺序。
     *
     * 顺序来源 (后者优先级低):
     *   1. `external-items.priority` 显式列出的 provider (按列出顺序)
     *   2. 其余已挂钩 provider (按 ItemBridge 挂钩顺序)
     *
     * 仅在裸 ID (无前缀) 回退查找时使用 —— 带前缀的 key 无需顺序。
     */
    @Volatile
    private var lookupOrder: List<String> = emptyList()

    /** 可用外部源开关 (`external-items.enabled`) */
    @Volatile
    var enabled: Boolean = true
        private set

    /**
     * 初始化 ItemBridge 并挂钩全部受支持的物品库。
     *
     * 必须在插件 ENABLE 阶段调用 (provider 检测依赖目标插件已加载)。
     *
     * @param enabled  `external-items.enabled`, false 时完全不挂钩 (零开销)
     * @param priority `external-items.priority`, 裸 ID 回退查找时的 provider 顺序
     */
    fun init(enabled: Boolean = true, priority: List<String> = emptyList()) {
        this.enabled = enabled
        if (!enabled) {
            bridge = null
            hooked = emptySet()
            lookupOrder = emptyList()
            infoS("External item sources disabled (external-items.enabled = false)")
            return
        }
        val hooks = LinkedHashSet<String>()
        try {
            // 1.0.31 已移除 Builder.onHookSuccess/onHookFailure, 改为 detectSupportedPlugins(
            // 成功回调, 失败回调, 插件过滤)。挂钩失败是常态 (目标插件缺失), 只记 fine 级日志。
            val built = BukkitItemBridge.builder()
                .detectSupportedPlugins(
                    { p: String ->
                        hooks.add(p.lowercase())
                        infoS("Hooked external item source: $p")
                    },
                    { p: String, e: Throwable ->
                        fineS("External item source not hooked: $p (${e.message})")
                    },
                    { _ -> true },
                )
                .build()
            bridge = built
        } catch (e: Throwable) {
            severeS("Failed to initialize ItemBridge: ${e.message}")
            bridge = null
            hooked = emptySet()
            lookupOrder = emptyList()
            return
        }
        hooked = hooks
        lookupOrder = buildOrder(priority, hooks)
        if (hooked.isEmpty()) {
            warningS("ItemBridge initialized but no external item source was detected")
        } else {
            infoS("External item sources ready: ${lookupOrder.joinToString(", ")}")
        }
    }

    /** 组装查找顺序: 显式 priority 在前 (只保留真正挂钩的), 其余挂钩源按原顺序补后。 */
    private fun buildOrder(priority: List<String>, hooks: Set<String>): List<String> {
        val order = ArrayList<String>(hooks.size)
        for (raw in priority) {
            val name = raw.trim().lowercase()
            if (name.isEmpty()) continue
            if (name in RESERVED_PREFIXES) continue
            if (name in hooks && name !in order) order.add(name)
        }
        for (name in hooks) {
            if (name !in order) order.add(name)
        }
        return order
    }

    /** 已挂钩的外部物品源名 (按解析顺序)。 */
    fun sources(): List<String> = lookupOrder

    /** provider 是否已挂钩且可用。 */
    fun hasProvider(plugin: String): Boolean {
        val name = plugin.trim().lowercase().substringBefore(':')
        if (name in RESERVED_PREFIXES) return false
        return bridge?.hasProvider(name) == true
    }

    /** 某外部源是否注册了该物品 id。 */
    fun has(plugin: String, id: String): Boolean =
        bridge?.has(plugin.trim().lowercase(), id) ?: false

    /**
     * 按外部源构建物品。
     *
     * @param plugin provider 名 (外部物品插件名)
     * @param id     该源内的物品 ID
     * @param player 玩家上下文 (依赖玩家变量的物品需要); 可空
     * @return 构建失败 (源不存在 / id 不存在 / provider 抛异常) 返回 null
     */
    fun build(player: Player?, plugin: String, id: String): ItemStack? {
        if (!enabled) return null
        val b = bridge ?: return null
        return try {
            // 显式用 4 参形态 (plugin, id, player, context): 3 参的 default 重载是
            // build(String, P, String) = (plugin, player, id), 容易与直觉的顺序混淆。
            b.build(plugin.trim().lowercase(), id, player, BuildContext.empty())?.orElse(null)
        } catch (e: Throwable) {
            // provider 内部异常不能冒泡到机器 tick / 物流搬运等热路径
            warningS("External item build failed [$plugin:$id]: ${e.message}")
            null
        }
    }

    /** 无玩家上下文构建 (不依赖玩家变量的物品用它, 开销更低)。 */
    fun buildNoPlayer(plugin: String, id: String): ItemStack? {
        if (!enabled) return null
        val b = bridge ?: return null
        return try {
            b.build(plugin.trim().lowercase(), id)?.orElse(null)
        } catch (e: Throwable) {
            warningS("External item build failed [$plugin:$id]: ${e.message}")
            null
        }
    }

    /** 物品是否来自该外部源。 */
    fun `is`(plugin: String, item: ItemStack): Boolean {
        val b = bridge ?: return false
        return runCatching { b.`is`(plugin.trim().lowercase(), item) }.getOrDefault(false)
    }

    /** 物品在该外部源下的 id, 不识别返回 null。 */
    fun idOrNull(plugin: String, item: ItemStack): String? {
        val b = bridge ?: return null
        return runCatching { b.idOrNull(plugin.trim().lowercase(), item) }.getOrNull()
    }

    /**
     * 反查物品来自哪个外部源。
     *
     * 按 [sources] 顺序找第一个能识别该物品的 provider, 返回 `provider:id`
     * (id 取 provider 自己给出的形式)。识别不出 (或未启用) 返回 null。
     */
    fun identify(item: ItemStack): String? {
        if (!enabled) return null
        val b = bridge ?: return null
        if (item.type.isAir) return null
        for (name in lookupOrder) {
            val id = runCatching { b.idOrNull(name, item) }.getOrNull() ?: continue
            if (id.isNotEmpty()) return "$name:$id"
        }
        return null
    }

    /** 全部 provider 对同一物品给出的 id (调试用)。 */
    fun idsOf(item: ItemStack): Map<String, String> {
        val b = bridge ?: return emptyMap()
        return runCatching { b.getIds(item) }.getOrNull() ?: emptyMap()
    }
}
