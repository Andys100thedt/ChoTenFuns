package io.github.zzzyyylllty.chotenfun.item

import org.bukkit.inventory.ItemStack
import taboolib.module.nms.getItemTag

/**
 * ChoTenFuns 物品 NBT 标识
 *
 * ## 读取 (判定)
 * 判定一件物品是不是 ChoTenFuns 物品时, 按 [idKeys] 的顺序依次读 NBT, 第一个非空值就是它的 ID。
 *
 * 默认顺序:
 * 1. `sertraline_id` —— 扁平顶层键。Sertraline 等外部物品库会把物品 ID 写在这里,
 *    它们生成物品后 ChoTenFuns 可以直接认出并用起来。
 * 2. `chotenfuns.id` —— 本插件自己的复合标签 `chotenfuns: { id: "..." }`。
 *
 * 顺序即优先级: 外部库写的键在前, 本插件自己的键兜底。两个键都指向同一件物品时以靠前的为准。
 * 键可以带 `.` 表示嵌套路径 (TabooLib `getDeep` 语义), 不带 `.` 则是顶层扁平键。
 * 列表可在 config.yml 的 `item-predicate.id` 中覆盖。
 *
 * ## 写入 (生成)
 * 本插件生成物品时是否额外写入 `chotenfuns.id` 由 `item-predicate.write-builtin-id` 控制:
 * - `true` (默认): 写入, 保留完整的自我标识, 与旧版本行为一致。
 * - `false`: 不写。适合搭配外部物品库 —— 物品完全由外部库标识, 避免两套 ID 并存。
 *
 * 注意: 无论该开关如何设置, **读取**始终包含 `chotenfuns.id`(除非在 `item-predicate.id` 中删掉),
 * 因此老存档物品不会因为关闭写入而失去识别。
 */
object ItemTagKeys {

    /** 内置物品 ID 深度键 (chotenfuns -> id) */
    const val ITEM_ID = "chotenfuns.id"

    /** chotenfuns 复合标签根键, 未来所有物品数据都写在这下面 */
    const val ROOT = "chotenfuns"

    /** 外部物品库常用的扁平 ID 键 (Sertraline 等) */
    const val EXTERNAL_ID = "sertraline_id"

    /** 默认读取顺序, 可在 config.yml `item-predicate.id` 覆盖 */
    val DEFAULT_ID_KEYS: List<String> = listOf(EXTERNAL_ID, ITEM_ID)

    /**
     * 当前生效的读取键顺序 (按优先级)。
     *
     * 由 [ItemPredicate] 在插件启用时按配置初始化; 未经初始化时使用 [DEFAULT_ID_KEYS]。
     */
    @Volatile
    var idKeys: List<String> = DEFAULT_ID_KEYS

    /**
     * 生成物品时是否写入内置 `chotenfuns.id`。
     *
     * `false` 时仅依赖外部物品库的键标识物品; 读取侧不受影响。
     */
    @Volatile
    var writeBuiltinId: Boolean = true
}

/**
 * 按当前键顺序读取物品的 ChoTenFuns ID。
 *
 * 依次尝试 [ItemTagKeys.idKeys] 中的每个键, 返回第一个非空值; 全部未命中返回 null。
 */
fun ItemStack.getChoTenId(): String? {
    if (type.isAir) return null
    return runCatching {
        val tag = getItemTag()
        for (key in ItemTagKeys.idKeys) {
            val value = tag.getDeep(key)?.asString()
            if (!value.isNullOrBlank()) return@runCatching value
        }
        null
    }.getOrNull()
}

/** 判断物品是否为 ChoTenFuns 物品 */
fun ItemStack.isChoTenItem(): Boolean = getChoTenId() != null
